package com.schoomano;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.schoomano.platform.NoticeDispatcher;
import com.schoomano.platform.SmsSender;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B7: announcements, who is reached, inbox, SMS with a stand-in sender, and notices made from outbox events. */
@Import(NoticeApiIT.Capture.class)
class NoticeApiIT extends ApiITSupport {

    static final String NORTH = "12000000-0000-4000-8000-000000000001";
    static final String NORTH_YEAR = "15000000-0000-4000-8000-000000000001";
    static final String CBSE = "14000000-0000-4000-8000-000000000001";
    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String ZOYA = "13000000-0000-4000-8000-000000000701";

    static final List<String[]> TEXTS = new CopyOnWriteArrayList<>();

    @TestConfiguration
    static class Capture {
        @Bean
        @Primary
        SmsSender captureSms() {
            return new SmsSender() {
                @Override
                public void sendOtp(String phone, String code) { }

                @Override
                public void sendText(String phone, String text) {
                    TEXTS.add(new String[] {phone, text});
                }
            };
        }
    }

    @Autowired
    NoticeDispatcher dispatcher;

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, String who) {
        return b.header("Authorization", dev(who));
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return as(b, who).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    /** Zoya in Grade 5 B, with an active guardian, a notices-only restricted guardian and a suspended one. */
    private static void fixture() throws Exception {
        ownerUpdate("""
            insert into person (id, tenant_id, school_ref, given_name, family_name) values
              ('13000000-0000-4000-8000-000000000701', '%1$s', 'STU-IT-701', 'Zoya', 'Synthetic')
              on conflict (id) do nothing;
            insert into student_enrollment (tenant_id, student_person_id, campus_id, academic_year_id, programme_id, class_section_id)
              select '%1$s', '13000000-0000-4000-8000-000000000701', '12000000-0000-4000-8000-000000000001',
                     '15000000-0000-4000-8000-000000000001', '14000000-0000-4000-8000-000000000001', md5('section-CBSE-K12-5-B')::uuid
               where not exists (select 1 from student_enrollment where student_person_id = '13000000-0000-4000-8000-000000000701');
            """.formatted(TENANT));
        String[][] guardians = {{"711", "ACTIVE", "true"}, {"712", "RESTRICTED", "false"}, {"713", "SUSPENDED", "true"}};
        for (String[] g : guardians) {
            String id = "13000000-0000-4000-8000-000000000" + g[0];
            ownerUpdate("""
                insert into person (id, tenant_id, school_ref, given_name, family_name, mobile_e164)
                  values ('%1$s', '%2$s', 'GRD-IT-%3$s', 'Parent%3$s', 'Synthetic', '+919820000%3$s') on conflict (id) do nothing;
                insert into identity (tenant_id, person_id, issuer, subject, email)
                  values ('%2$s', '%1$s', 'dev', 'dev-g%3$s', 'g%3$s@example.invalid') on conflict do nothing;
                insert into guardian_relationship (tenant_id, guardian_person_id, student_person_id, relationship_type, status,
                                                   can_view_attendance, can_view_academic, can_pay_fees, can_give_consent, can_receive_notices)
                  select '%2$s', '%1$s', '%4$s', 'GUARDIAN', '%5$s', %6$s, %6$s, %6$s, %6$s, true
                   where not exists (select 1 from guardian_relationship where guardian_person_id = '%1$s');
                """.formatted(id, TENANT, g[0], ZOYA, g[1], g[2]));
        }
    }

    @Test
    void announcementsReachTheRightPeopleOnceAndSmsIsLockScreenSafe() throws Exception {
        fixture();
        String section = ownerString("select md5('section-CBSE-K12-5-B')::uuid::text");
        String url = "/api/v1/campuses/" + NORTH + "/notices";

        // Whole-campus notices are office-only; parents cannot send at all.
        mvc.perform(json(post(url), "dev-ravi", "{\"title\":\"Sports day\",\"body\":\"Friday at 9\"}")).andExpect(status().isForbidden());
        mvc.perform(json(post(url), "dev-g711", "{\"title\":\"Hello\",\"body\":\"x\",\"sectionId\":\"" + section + "\"}")).andExpect(status().isNotFound());

        String body = "{\"title\":\"Sports day moved\",\"body\":\"Now on Friday at 9am.\",\"sectionId\":\"" + section + "\"}";
        String notice = JsonPath.read(mvc.perform(json(post(url), "dev-ravi", body)).andExpect(status().isCreated())
            .andExpect(jsonPath("$.people").value(2)).andReturn().getResponse().getContentAsString(), "$.id");

        // Active and notices-only guardians see it; the suspended guardian does not.
        mvc.perform(as(get("/api/v1/notices/mine"), "dev-g711")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.title=='Sports day moved')]", hasSize(1)));
        mvc.perform(as(get("/api/v1/notices/mine"), "dev-g712")).andExpect(jsonPath("$[?(@.title=='Sports day moved')]", hasSize(1)));
        mvc.perform(as(get("/api/v1/notices/mine"), "dev-g713")).andExpect(jsonPath("$", hasSize(0)));

        // Reading is personal.
        List<String> ids = JsonPath.read(mvc.perform(as(get("/api/v1/notices/mine"), "dev-g711")).andReturn().getResponse().getContentAsString(),
            "$[?(@.title=='Sports day moved')].id");
        String delivery = ids.get(0);
        mvc.perform(as(post("/api/v1/notices/" + delivery + "/read"), "dev-g712")).andExpect(status().isNotFound());
        mvc.perform(as(post("/api/v1/notices/" + delivery + "/read"), "dev-g711")).andExpect(status().isNoContent());
        mvc.perform(as(get("/api/v1/notices/mine"), "dev-g711")).andExpect(jsonPath("$[?(@.id=='" + delivery + "')].read").value(hasItem(true)));
        // B109: the sender sees who has read it, unread first; the sent list counts reads; parents cannot look.
        mvc.perform(as(get("/api/v1/notices/" + notice + "/receipts"), "dev-ravi")).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(2)))
            .andExpect(jsonPath("$[0].readAt").doesNotExist()).andExpect(jsonPath("$[1].readAt").exists());
        mvc.perform(as(get(url), "dev-ravi")).andExpect(jsonPath("$[?(@.id=='" + notice + "')].read").value(hasItem(1)))
            .andExpect(jsonPath("$[?(@.id=='" + notice + "')].people").value(hasItem(2)));
        mvc.perform(as(get("/api/v1/notices/" + notice + "/receipts"), "dev-g711")).andExpect(status().isNotFound());

        // B110: saved wording is shared by the campus's senders, one per title, and removable by its author.
        String templates = "/api/v1/campuses/" + NORTH + "/notice-templates";
        String template = JsonPath.read(mvc.perform(json(post(templates), "dev-ravi", "{\"title\":\"Holiday notice\",\"body\":\"School is closed tomorrow.\"}"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.by").isNotEmpty()).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(json(post(templates), "dev-ravi", "{\"title\":\"holiday NOTICE\",\"body\":\"Again\"}")).andExpect(status().isConflict());
        mvc.perform(as(get(templates), "dev-ravi")).andExpect(jsonPath("$[?(@.id=='" + template + "')].title").value(hasItem("Holiday notice")));
        mvc.perform(as(get(templates), "dev-g711")).andExpect(status().isNotFound());
        mvc.perform(as(delete("/api/v1/notice-templates/" + template), "dev-g711")).andExpect(status().isNotFound());
        mvc.perform(as(delete("/api/v1/notice-templates/" + template), "dev-ravi")).andExpect(status().isNoContent());
        mvc.perform(as(get(templates), "dev-ravi")).andExpect(jsonPath("$[?(@.id=='" + template + "')]", hasSize(0)));

        // SMS goes out through the dispatcher (back-dated past any quiet hours) and names no child.
        ownerUpdate("update notice_delivery set send_after = now() - interval '1 minute' where channel = 'SMS' and status = 'PENDING'");
        TEXTS.clear();
        dispatcher.runOnce();
        assertTrue(TEXTS.stream().anyMatch(t -> t[0].equals("+919820000711") && t[1].startsWith("Schoomano: Sports day moved")), "sms to active guardian");
        assertTrue(TEXTS.stream().anyMatch(t -> t[0].equals("+919820000712")), "sms to notices-only guardian");
        assertFalse(TEXTS.stream().anyMatch(t -> t[0].equals("+919820000713")), "sms to suspended guardian");
        assertTrue(TEXTS.stream().allMatch(t -> t[1].length() <= 160));
        mvc.perform(as(get(url), "dev-asha")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id=='" + notice + "')].smsSent").value(hasItem(2)))
            .andExpect(jsonPath("$[?(@.id=='" + notice + "')].audience").value(hasItem(containsString("Grade 5"))));
        mvc.perform(as(get(url), "dev-meera")).andExpect(status().isNotFound());
    }

    @Autowired
    com.schoomano.api.NoticeScheduler scheduler;

    @Test
    void aNoticeCanGoToEveryChildOfOneProgramme() throws Exception {
        fixture();
        String section = ownerString("select md5('section-CBSE-K12-5-B')::uuid::text");
        String url = "/api/v1/campuses/" + NORTH + "/notices";
        String other = "14000000-0000-4000-8000-000000000002";
        String title = "\"title\":\"CBSE exam week\",\"body\":\"Papers start Monday.\"";

        // Teachers write to their own class only; a class and a programme cannot be mixed; the programme must be this campus's.
        mvc.perform(json(post(url), "dev-ravi", "{" + title + ",\"programmeId\":\"" + CBSE + "\"}")).andExpect(status().isForbidden());
        mvc.perform(json(post(url), "dev-asha", "{" + title + ",\"programmeId\":\"" + CBSE + "\",\"sectionId\":\"" + section + "\"}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("one_audience"));
        mvc.perform(json(post(url), "dev-asha", "{" + title + ",\"programmeId\":\"" + other + "\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(url), "dev-g711", "{" + title + ",\"programmeId\":\"" + CBSE + "\"}")).andExpect(status().isNotFound());

        String notice = JsonPath.read(mvc.perform(json(post(url), "dev-asha", "{" + title + ",\"programmeId\":\"" + CBSE + "\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(as(get("/api/v1/notices/mine"), "dev-g711")).andExpect(jsonPath("$[?(@.title=='CBSE exam week')]", hasSize(1)));
        mvc.perform(as(get("/api/v1/notices/mine"), "dev-g712")).andExpect(jsonPath("$[?(@.title=='CBSE exam week')]", hasSize(1)));
        mvc.perform(as(get("/api/v1/notices/mine"), "dev-g713")).andExpect(jsonPath("$[?(@.title=='CBSE exam week')]", hasSize(0)));
        mvc.perform(as(get(url), "dev-asha")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id=='" + notice + "')].audience").value(hasItem(org.hamcrest.Matchers.not("Whole campus"))));

        // Scheduled, it keeps its programme and shows as such in the waiting list.
        String later = JsonPath.read(mvc.perform(json(post(url), "dev-asha", "{\"title\":\"Later exam note\",\"body\":\"x\",\"programmeId\":\"" + CBSE
            + "\",\"sendAt\":\"" + java.time.OffsetDateTime.now().plusHours(3) + "\"}")).andExpect(status().isCreated())
            .andExpect(jsonPath("$.scheduled").value(true)).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(as(get(url + "/scheduled"), "dev-asha")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id=='" + later + "')].audience").value(hasItem(org.hamcrest.Matchers.not("Whole campus"))));
        mvc.perform(as(post("/api/v1/notices/scheduled/" + later + "/cancel"), "dev-asha")).andExpect(status().is2xxSuccessful());
    }

    @Test
    void aNoticeCanGoToOneFamilyOnly() throws Exception {
        fixture();
        String section = ownerString("select md5('section-CBSE-K12-5-B')::uuid::text");
        String url = "/api/v1/campuses/" + NORTH + "/notices";
        String title = "\"title\":\"Meeting request\",\"body\":\"Please see the principal.\"";
        String family = ",\"familyOfStudentId\":\"" + ZOYA + "\"";

        // Only office staff, one audience at a time, and only a child enrolled at this campus.
        mvc.perform(json(post(url), "dev-ravi", "{" + title + family + "}")).andExpect(status().isForbidden());
        mvc.perform(json(post(url), "dev-asha", "{" + title + family + ",\"sectionId\":\"" + section + "\"}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("one_audience"));
        mvc.perform(json(post(url), "dev-asha", "{" + title + ",\"familyOfStudentId\":\"13000000-0000-4000-8000-000000000001\"}"))
            .andExpect(status().isNotFound());
        mvc.perform(json(post(url), "dev-g711", "{" + title + family + "}")).andExpect(status().isNotFound());

        // Zoya's active guardian and the restricted one who receives notices are told; the suspended one and other families are not.
        String notice = JsonPath.read(mvc.perform(json(post(url), "dev-asha", "{" + title + family + "}"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.people").value(2)).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(as(get("/api/v1/notices/mine"), "dev-g711")).andExpect(jsonPath("$[?(@.title=='Meeting request')]", hasSize(1)));
        mvc.perform(as(get("/api/v1/notices/mine"), "dev-g712")).andExpect(jsonPath("$[?(@.title=='Meeting request')]", hasSize(1)));
        mvc.perform(as(get("/api/v1/notices/mine"), "dev-g713")).andExpect(jsonPath("$[?(@.title=='Meeting request')]", hasSize(0)));
        mvc.perform(as(get("/api/v1/notices/mine"), "dev-meera")).andExpect(jsonPath("$[?(@.title=='Meeting request')]", hasSize(0)));
        mvc.perform(as(get(url), "dev-asha")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id=='" + notice + "')].audience").value(hasItem("Family of Zoya")));

        // Scheduled, it keeps its family.
        String later = JsonPath.read(mvc.perform(json(post(url), "dev-asha", "{\"title\":\"Later meeting\",\"body\":\"x\"" + family
            + ",\"sendAt\":\"" + java.time.OffsetDateTime.now().plusHours(3) + "\"}")).andExpect(status().isCreated())
            .andExpect(jsonPath("$.scheduled").value(true)).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(as(get(url + "/scheduled"), "dev-asha")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id=='" + later + "')].audience").value(hasItem("Family of Zoya")));
        mvc.perform(as(post("/api/v1/notices/scheduled/" + later + "/cancel"), "dev-asha")).andExpect(status().is2xxSuccessful());
    }

    @Test
    void aNoticeCanBeScheduledCancelledAndIsSentWhenItsTimeComes() throws Exception {
        fixture();
        String section = ownerString("select md5('section-CBSE-K12-5-B')::uuid::text");
        String url = "/api/v1/campuses/" + NORTH + "/notices";
        java.time.OffsetDateTime in2h = java.time.OffsetDateTime.now().plusHours(2);
        String body = "\"body\":\"Bring your kit.\",\"sectionId\":\"" + section + "\"";

        // Too soon is refused; a good time is accepted and reaches no one yet.
        mvc.perform(json(post(url), "dev-ravi", "{\"title\":\"Kit reminder\"," + body + ",\"sendAt\":\"" + java.time.OffsetDateTime.now().plusMinutes(1) + "\"}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_send_time"));
        String first = JsonPath.read(mvc.perform(json(post(url), "dev-ravi", "{\"title\":\"Kit reminder\"," + body + ",\"sendAt\":\"" + in2h + "\"}"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.scheduled").value(true)).andReturn().getResponse().getContentAsString(), "$.id");
        String second = JsonPath.read(mvc.perform(json(post(url), "dev-ravi", "{\"title\":\"Changed my mind\"," + body + ",\"sendAt\":\"" + in2h.plusDays(1) + "\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(as(get("/api/v1/notices/mine"), "dev-g711")).andExpect(jsonPath("$[?(@.title=='Kit reminder')]", hasSize(0)));

        // The writer sees what is waiting; parents cannot look or cancel.
        String list = "/api/v1/campuses/" + NORTH + "/notices/scheduled";
        mvc.perform(as(get(list), "dev-ravi")).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(2)))
            .andExpect(jsonPath("$[0].title").value("Kit reminder")).andExpect(jsonPath("$[0].mine").value(true));
        mvc.perform(as(get(list), "dev-g711")).andExpect(status().isNotFound());
        mvc.perform(as(post("/api/v1/notices/scheduled/" + second + "/cancel"), "dev-g711")).andExpect(status().isNotFound());
        mvc.perform(as(post("/api/v1/notices/scheduled/" + second + "/cancel"), "dev-ravi")).andExpect(status().isOk());
        mvc.perform(as(post("/api/v1/notices/scheduled/" + second + "/cancel"), "dev-ravi")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("already_settled"));
        mvc.perform(as(get(list), "dev-ravi")).andExpect(jsonPath("$", hasSize(1)));

        // The writer moves a waiting notice; too soon is refused; parents cannot.
        String move = "/api/v1/notices/scheduled/" + first + "/time";
        mvc.perform(as(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(move), "dev-ravi").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
            .content("{\"sendAt\":\"" + java.time.OffsetDateTime.now().plusMinutes(1) + "\"}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_send_time"));
        mvc.perform(as(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(move), "dev-g711").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
            .content("{\"sendAt\":\"" + in2h.plusHours(5) + "\"}")).andExpect(status().isNotFound());
        mvc.perform(as(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(move), "dev-ravi").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
            .content("{\"sendAt\":\"" + in2h.plusHours(5) + "\"}")).andExpect(status().isOk());
        mvc.perform(as(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/notices/scheduled/" + second + "/time"), "dev-ravi")
            .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"sendAt\":\"" + in2h.plusHours(5) + "\"}")).andExpect(status().isConflict());

        // Nothing goes out early. When the time comes the notice is sent once, to the people in the class then.
        assertEquals(0, scheduler.runOnce());
        ownerUpdate("alter table notice_scheduled disable trigger notice_scheduled_check; "
            + "update notice_scheduled set send_at = now() - interval '1 minute' where title = 'Kit reminder'; "
            + "alter table notice_scheduled enable trigger notice_scheduled_check");
        assertEquals(1, scheduler.runOnce());
        mvc.perform(as(get("/api/v1/notices/mine"), "dev-g711")).andExpect(jsonPath("$[?(@.title=='Kit reminder')]", hasSize(1)));
        mvc.perform(as(get("/api/v1/notices/mine"), "dev-g713")).andExpect(jsonPath("$[?(@.title=='Kit reminder')]", hasSize(0)));
        assertEquals(0, scheduler.runOnce());
        mvc.perform(as(get(list), "dev-ravi")).andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void absenceAndSubstitutionEventsBecomeNoticesForTheRightPeople() throws Exception {
        fixture();
        String section = ownerString("select md5('section-CBSE-K12-5-B')::uuid::text");
        int before = JsonPath.<List<?>>read(mvc.perform(as(get("/api/v1/notices/mine"), "dev-g712")).andReturn().getResponse().getContentAsString(), "$").size();

        // Ravi marks Zoya absent; the outbox event becomes an attendance notice for the guardian who may see attendance.
        mvc.perform(as(post("/api/v1/sections/" + section + "/attendance/batches"), "dev-ravi").header("Idempotency-Key", "key-NOTICE001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"date\":\"2026-10-06\",\"source\":\"WEB\",\"marks\":[{\"studentId\":\"" + ZOYA + "\",\"status\":\"ABSENT\",\"baseVersion\":0}]}"))
            .andExpect(status().isOk());
        // Events become notices when the dispatcher runs; after 21:00 India time their SMS wait for morning, so the
        // first pass creates them, then they are back-dated and the second pass sends them (any time of day).
        TEXTS.clear();
        dispatcher.runOnce();
        ownerUpdate("update notice_delivery set send_after = now() - interval '1 minute' where channel = 'SMS' and status = 'PENDING'");
        dispatcher.runOnce();
        mvc.perform(as(get("/api/v1/notices/mine"), "dev-g711")).andExpect(jsonPath("$[?(@.kind=='ATTENDANCE')].body").value(hasItem(containsString("Zoya was marked absent"))));
        // The notices-only guardian and the suspended one are not told.
        int after = JsonPath.<List<?>>read(mvc.perform(as(get("/api/v1/notices/mine"), "dev-g712")).andReturn().getResponse().getContentAsString(), "$").size();
        assertEquals(before, after);
        mvc.perform(as(get("/api/v1/notices/mine"), "dev-g713")).andExpect(jsonPath("$[?(@.kind=='ATTENDANCE')]", hasSize(0)));
        // SMS about attendance never names the child.
        assertTrue(TEXTS.stream().anyMatch(t -> t[0].equals("+919820000711")));
        assertTrue(TEXTS.stream().noneMatch(t -> t[1].contains("Zoya")));
        // Running again changes nothing.
        dispatcher.runOnce();
        mvc.perform(as(get("/api/v1/notices/mine"), "dev-g711")).andExpect(jsonPath("$[?(@.kind=='ATTENDANCE')]", hasSize(1)));
    }
}
