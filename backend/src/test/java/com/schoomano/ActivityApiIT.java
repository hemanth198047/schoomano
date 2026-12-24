package com.schoomano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B20: activities and seats run by the campus, attendance taken by the leader, guardians see their own child. */
class ActivityApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String YEAR = "15000000-0000-4000-8000-000000000001";
    static final String ANAYA = "13000000-0000-4000-8000-000000000020";
    static final String YEAR2_ONLY = "13000000-0000-4000-8000-000000000021";

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, String who) {
        return b.header("Authorization", dev(who));
    }

    private static void staff(String id, String subject, String role) throws Exception {
        ownerUpdate("""
            insert into person (id, tenant_id, school_ref, given_name, family_name) values ('13000000-0000-4000-8000-000000000%1$s', '%2$s', 'STF-IT-%1$s', '%3$s', 'Staff')
              on conflict (id) do nothing;
            insert into identity (tenant_id, person_id, issuer, subject, email)
              values ('%2$s', '13000000-0000-4000-8000-000000000%1$s', 'dev', '%3$s', '%3$s@example.invalid') on conflict do nothing;
            insert into role_grant (tenant_id, person_id, role_key, scope_level, scope_id, reason)
              select '%2$s', '13000000-0000-4000-8000-000000000%1$s', '%4$s', 'CAMPUS', '%5$s', 'it'
               where not exists (select 1 from role_grant where person_id = '13000000-0000-4000-8000-000000000%1$s');
            """.formatted(id, TENANT, subject, role, CAMPUS));
    }

    private String create(String url, String who, String body) throws Exception {
        return mvc.perform(json(post(url), who, body)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    }

    @Test
    void campusRunsActivitiesLeaderTakesAttendanceGuardianSeesOwnChild() throws Exception {
        staff("e01", "dev-ac-e01", "campus_admin");
        staff("e02", "dev-ac-e02", "teacher");
        String list = "/api/v1/academic-years/" + YEAR + "/activities";

        // Running activities is for the campus office; a teacher can look but not create.
        mvc.perform(json(post(list), "dev-ac-e02", "{\"name\":\"IT Chess\",\"kind\":\"CLUB\",\"capacity\":1}")).andExpect(status().isNotFound());
        mvc.perform(json(post(list), "dev-meera", "{\"name\":\"IT Chess\",\"kind\":\"CLUB\",\"capacity\":1}")).andExpect(status().isNotFound());
        mvc.perform(json(post(list), "dev-ac-e01", "{\"name\":\"IT Chess\",\"kind\":\"BAND\",\"capacity\":1}")).andExpect(status().isBadRequest());
        String activity = JsonPath.read(create(list, "dev-ac-e01", "{\"name\":\"IT Chess\",\"kind\":\"CLUB\",\"capacity\":1,\"leadName\":\"Mr Rao\"}"), "$.id");
        mvc.perform(json(post(list), "dev-ac-e01", "{\"name\":\"IT Chess\",\"kind\":\"CLUB\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("duplicate_activity"));
        mvc.perform(as(get(list), "dev-ac-e02")).andExpect(status().isOk());

        // Only students enrolled that year join, and the seat limit holds.
        String members = "/api/v1/activities/" + activity + "/members";
        mvc.perform(json(post(members), "dev-ac-e02", "{\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(members), "dev-ac-e01", "{\"studentId\":\"" + YEAR2_ONLY + "\"}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_member"));
        String member = JsonPath.read(create(members, "dev-ac-e01", "{\"studentId\":\"" + ANAYA + "\"}"), "$.id");
        mvc.perform(json(post(members), "dev-ac-e01", "{\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isConflict());
        mvc.perform(as(get(members), "dev-ac-e02")).andExpect(status().isOk()).andExpect(jsonPath("$[0].studentId").value(ANAYA));

        // The leader opens a session and marks who came; a retry is harmless; strangers and the future are refused.
        String today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).toString();
        String sessions = "/api/v1/activities/" + activity + "/sessions";
        mvc.perform(json(post(sessions), "dev-meera", "{\"sessionDate\":\"" + today + "\"}")).andExpect(status().isNotFound());
        String session = JsonPath.read(create(sessions, "dev-ac-e02", "{\"sessionDate\":\"" + today + "\",\"topic\":\"Openings\"}"), "$.id");
        mvc.perform(json(post(sessions), "dev-ac-e02", "{\"sessionDate\":\"" + today + "\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("duplicate_session"));
        String marks = "/api/v1/activity-sessions/" + session + "/attendance";
        mvc.perform(json(post(marks), "dev-meera", "{\"marks\":[{\"studentId\":\"" + ANAYA + "\",\"present\":true}]}")).andExpect(status().isNotFound());
        mvc.perform(json(post(marks), "dev-ac-e02", "{\"marks\":[{\"studentId\":\"" + YEAR2_ONLY + "\",\"present\":true}]}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("not_a_member"));
        mvc.perform(json(post(marks), "dev-ac-e02", "{\"marks\":[{\"studentId\":\"" + ANAYA + "\",\"present\":true}]}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.recorded").value(1)).andExpect(jsonPath("$.alreadyRecorded").value(0));
        mvc.perform(json(post(marks), "dev-ac-e02", "{\"marks\":[{\"studentId\":\"" + ANAYA + "\",\"present\":false}]}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.recorded").value(0)).andExpect(jsonPath("$.alreadyRecorded").value(1));
        mvc.perform(as(get(marks), "dev-ac-e02")).andExpect(status().isOk()).andExpect(jsonPath("$[0].present").value(true));
        mvc.perform(as(get(sessions), "dev-ac-e02")).andExpect(status().isOk()).andExpect(jsonPath("$[0].present").value(1));
        String future = JsonPath.read(create(sessions, "dev-ac-e02", "{\"sessionDate\":\"2999-01-01\"}"), "$.id");
        mvc.perform(json(post("/api/v1/activity-sessions/" + future + "/attendance"), "dev-ac-e02",
            "{\"marks\":[{\"studentId\":\"" + ANAYA + "\",\"present\":true}]}")).andExpect(status().isBadRequest());
        assertEquals(1, ownerCount("select count(*) from activity_attendance where student_person_id = '" + ANAYA + "' and session_id = '" + session + "'"));

        // Guardians see their own child's activities; the restricted guardian and other schools do not.
        mvc.perform(as(get("/api/v1/students/" + ANAYA + "/activities"), "dev-meera")).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].name").value("IT Chess")).andExpect(jsonPath("$[0].sessions").value(1)).andExpect(jsonPath("$[0].attended").value(1));
        mvc.perform(as(get("/api/v1/students/" + ANAYA + "/activities"), "dev-karan")).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/v1/students/" + ANAYA + "/activities"), "dev-other")).andExpect(status().isNotFound());

        // Withdrawing frees the seat; closing stops further joins and sessions.
        mvc.perform(post("/api/v1/activity-members/" + member + "/withdraw").header("Authorization", dev("dev-ac-e02"))).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/activity-members/" + member + "/withdraw").header("Authorization", dev("dev-ac-e01"))).andExpect(status().isOk());
        mvc.perform(post("/api/v1/activity-members/" + member + "/withdraw").header("Authorization", dev("dev-ac-e01"))).andExpect(status().isConflict());
        mvc.perform(as(get("/api/v1/students/" + ANAYA + "/activities"), "dev-meera")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(post("/api/v1/activities/" + activity + "/close").header("Authorization", dev("dev-ac-e02"))).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/activities/" + activity + "/close").header("Authorization", dev("dev-ac-e01"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("CLOSED"));
        mvc.perform(post("/api/v1/activities/" + activity + "/close").header("Authorization", dev("dev-ac-e01"))).andExpect(status().isConflict());
        mvc.perform(json(post(members), "dev-ac-e01", "{\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("activity_closed"));
    }

    @Test
    void leadersRecordAchievementsCampusEditsTheActivityAndWrongEntriesAreVoided() throws Exception {
        staff("e01", "dev-ac-e01", "campus_admin");
        staff("e02", "dev-ac-e02", "teacher");
        String list = "/api/v1/academic-years/" + YEAR + "/activities";
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        String activity = JsonPath.read(create(list, "dev-ac-e01", "{\"name\":\"IT Quiz Club\",\"kind\":\"CLUB\",\"capacity\":2,\"leadName\":\"Mr Rao\"}"), "$.id");
        mvc.perform(json(post("/api/v1/activities/" + activity + "/members"), "dev-ac-e01", "{\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isCreated());

        // Editing the activity: the campus office only; empty lead clears; limits stay sensible.
        String edit = "/api/v1/activities/" + activity;
        mvc.perform(json(patch(edit), "dev-ac-e02", "{\"capacity\":5}")).andExpect(status().isNotFound());
        mvc.perform(json(patch(edit), "dev-meera", "{\"capacity\":5}")).andExpect(status().isNotFound());
        mvc.perform(json(patch(edit), "dev-ac-e01", "{\"capacity\":0}")).andExpect(status().isBadRequest());
        mvc.perform(json(patch(edit), "dev-ac-e01", "{\"capacity\":5,\"leadName\":\"Ms Iyer\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.capacity").value(5)).andExpect(jsonPath("$.leadName").value("Ms Iyer")).andExpect(jsonPath("$.name").value("IT Quiz Club"));
        mvc.perform(json(patch(edit), "dev-ac-e01", "{\"leadName\":\"\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.capacity").value(5)).andExpect(jsonPath("$.leadName").doesNotExist());

        // The leader records an achievement for a member; not for a stranger, not in the future, not by a guardian.
        String ach = "/api/v1/activities/" + activity + "/achievements";
        String good = "{\"studentId\":\"" + ANAYA + "\",\"title\":\"Winner, inter-school quiz\",\"level\":\"DISTRICT\",\"achievedOn\":\"" + today + "\"}";
        mvc.perform(json(post(ach), "dev-meera", good)).andExpect(status().isNotFound());
        mvc.perform(json(post(ach), "dev-other", good)).andExpect(status().isNotFound());
        mvc.perform(json(post(ach), "dev-ac-e02", good.replace(ANAYA, YEAR2_ONLY))).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_achievement"));
        mvc.perform(json(post(ach), "dev-ac-e02", good.replace(today.toString(), today.plusDays(2).toString()))).andExpect(status().isBadRequest());
        mvc.perform(json(post(ach), "dev-ac-e02", good.replace("DISTRICT", "GALACTIC"))).andExpect(status().isBadRequest());
        String id = JsonPath.read(mvc.perform(json(post(ach), "dev-ac-e02", good)).andExpect(status().isCreated())
            .andExpect(jsonPath("$.studentName").exists()).andExpect(jsonPath("$.level").value("DISTRICT")).andReturn().getResponse().getContentAsString(), "$.id");

        // The guardian sees their child's achievement; the restricted guardian and other schools do not.
        mvc.perform(as(get("/api/v1/students/" + ANAYA + "/achievements"), "dev-meera")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id=='" + id + "')]").isNotEmpty());
        mvc.perform(as(get("/api/v1/students/" + ANAYA + "/achievements"), "dev-karan")).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/v1/students/" + ANAYA + "/achievements"), "dev-other")).andExpect(status().isNotFound());
        mvc.perform(as(get(ach), "dev-ac-e02")).andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(id));

        // B177: the certificate carries the facts for the child's guardian and the staff, not for strangers.
        String cert = "/api/v1/activity-achievements/" + id + "/certificate";
        mvc.perform(as(get(cert), "dev-meera")).andExpect(status().isOk()).andExpect(jsonPath("$.title").value("Winner, inter-school quiz"))
            .andExpect(jsonPath("$.serial").value("ACH-" + id.substring(0, 8).toUpperCase())).andExpect(jsonPath("$.campusName").isNotEmpty());
        mvc.perform(as(get(cert), "dev-karan")).andExpect(status().isNotFound());
        mvc.perform(as(get(cert), "dev-other")).andExpect(status().isNotFound());

        // A wrong entry is voided by the office with a real reason, once; the child's list drops it, the staff list keeps it.
        String voidUrl = "/api/v1/activity-achievements/" + id + "/void";
        mvc.perform(json(post(voidUrl), "dev-ac-e02", "{\"reason\":\"Entered for the wrong event\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(voidUrl), "dev-ac-e01", "{\"reason\":\"short\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(voidUrl), "dev-ac-e01", "{\"reason\":\"Entered for the wrong event\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.voided").value(true));
        mvc.perform(json(post(voidUrl), "dev-ac-e01", "{\"reason\":\"Entered for the wrong event\"}")).andExpect(status().isConflict());
        mvc.perform(as(get("/api/v1/students/" + ANAYA + "/achievements"), "dev-meera")).andExpect(jsonPath("$[?(@.id=='" + id + "')]").isEmpty());
        mvc.perform(as(get(cert), "dev-ac-e01")).andExpect(status().isNotFound());
        mvc.perform(as(get(ach), "dev-ac-e01")).andExpect(jsonPath("$[0].voided").value(true));

        // A closed activity cannot be edited any more.
        mvc.perform(json(post("/api/v1/activities/" + activity + "/close"), "dev-ac-e01", "{}")).andExpect(status().isOk());
        mvc.perform(json(patch(edit), "dev-ac-e01", "{\"capacity\":9}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("activity_closed"));
    }

    @Test
    void guardianConsentOpensTheDoorToAnActivityThatAsksForIt() throws Exception {
        staff("e01", "dev-ac-e01", "campus_admin");
        String list = "/api/v1/academic-years/" + YEAR + "/activities";
        try {
            String activity = JsonPath.read(create(list, "dev-ac-e01", "{\"name\":\"IT Consent club\",\"kind\":\"CLUB\",\"requiresConsent\":true}"), "$.id");
            mvc.perform(as(get(list), "dev-ac-e01")).andExpect(jsonPath("$[?(@.id=='" + activity + "')].requiresConsent").value(true));
            String members = "/api/v1/activities/" + activity + "/members";
            String consent = "/api/v1/activities/" + activity + "/consent";
            String give = "{\"studentId\":\"" + ANAYA + "\",\"decision\":\"GIVEN\",\"note\":\"Happy for her to join\"}";

            // Without an answer the office cannot add her; the guardian sees the offer with no answer yet.
            mvc.perform(json(post(members), "dev-ac-e01", "{\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("consent_needed"));
            mvc.perform(as(get("/api/v1/students/" + ANAYA + "/activity-consents"), "dev-meera")).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.activityId=='" + activity + "')].decision").value("NONE"));

            // Only her guardian answers, for her own child, and a decline still keeps her out.
            mvc.perform(json(post(consent), "dev-karan", give)).andExpect(status().isNotFound());
            mvc.perform(json(post(consent), "dev-ac-e01", give)).andExpect(status().isNotFound());
            mvc.perform(json(post(consent), "dev-meera", give.replace("GIVEN", "DECLINED"))).andExpect(status().isOk()).andExpect(jsonPath("$.replacedEarlier").value(false));
            mvc.perform(json(post(members), "dev-ac-e01", "{\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isConflict());
            mvc.perform(json(post(consent), "dev-meera", give)).andExpect(status().isOk()).andExpect(jsonPath("$.replacedEarlier").value(true));
            mvc.perform(json(post(members), "dev-ac-e01", "{\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isCreated());

            // Staff see the latest answer and that she is in; a free activity takes no consent.
            mvc.perform(as(get("/api/v1/activities/" + activity + "/consents"), "dev-ac-e01")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].decision").value("GIVEN")).andExpect(jsonPath("$[0].member").value(true));
            mvc.perform(as(get("/api/v1/activities/" + activity + "/consents"), "dev-meera")).andExpect(status().isNotFound());
            String free = JsonPath.read(create(list, "dev-ac-e01", "{\"name\":\"IT Free club\",\"kind\":\"CLUB\"}"), "$.id");
            mvc.perform(json(post("/api/v1/activities/" + free + "/consent"), "dev-meera", give)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("no_consent_needed"));
        } finally {
            ownerUpdate("alter table activity_member disable trigger user; alter table activity_consent disable trigger user; alter table activity disable trigger user;"
                + "delete from activity_member where activity_id in (select id from activity where name in ('IT Consent club', 'IT Free club'));"
                + "delete from activity_consent where activity_id in (select id from activity where name in ('IT Consent club', 'IT Free club'));"
                + "delete from activity where name in ('IT Consent club', 'IT Free club');"
                + "alter table activity_member enable trigger user; alter table activity_consent enable trigger user; alter table activity enable trigger user;");
        }
    }

    @Test
    void staffAreAppointedLeadersAndSeeTheirActivities() throws Exception {
        staff("e01", "dev-ac-e01", "campus_admin");
        staff("e02", "dev-ac-e02", "teacher");
        staff("e03", "dev-ac-e03", "teacher");
        String teacher = "13000000-0000-4000-8000-000000000e02";
        mvc.perform(json(put("/api/v1/campuses/" + CAMPUS + "/staff/" + teacher), "dev-ac-e01",
            "{\"employeeNo\":\"E-IT-AC02\",\"designation\":\"Teacher\",\"employmentType\":\"FULL_TIME\",\"joinedOn\":\"2020-04-01\"}")).andExpect(status().isOk());
        String list = "/api/v1/academic-years/" + YEAR + "/activities";
        try {
            String activity = JsonPath.read(create(list, "dev-ac-e01", "{\"name\":\"IT Leader club\",\"kind\":\"CLUB\"}"), "$.id");
            String url = "/api/v1/activities/" + activity + "/leaders";
            String body = "{\"personId\":\"" + teacher + "\"}";

            // Only the office appoints; a leader must be staff of the campus; once each.
            mvc.perform(json(post(url), "dev-ac-e02", body)).andExpect(status().isNotFound());
            mvc.perform(json(post(url), "dev-ac-e01", "{\"personId\":\"" + ANAYA + "\"}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("unknown_leader"));
            String id = JsonPath.read(mvc.perform(json(post(url), "dev-ac-e01", body)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
            mvc.perform(json(post(url), "dev-ac-e01", body)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("already_leader"));
            assertEquals(1, ownerCount("select count(*) from notice n join notice_delivery d on d.notice_id = n.id where n.title = 'You lead IT Leader club' and d.channel = 'IN_APP' and d.recipient_person_id = '" + teacher + "'"));

            // The leader finds it under their activities; another teacher does not; the list shows the leader.
            String mine = "/api/v1/academic-years/" + YEAR + "/my-activities";
            mvc.perform(as(get(mine), "dev-ac-e02")).andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id=='" + activity + "')].name").value("IT Leader club"));
            mvc.perform(as(get(mine), "dev-ac-e03")).andExpect(jsonPath("$[?(@.id=='" + activity + "')]").isEmpty());
            mvc.perform(as(get(url), "dev-ac-e03")).andExpect(status().isOk()).andExpect(jsonPath("$[0].personId").value(teacher));

            // Ending is the office's; it ends once; afterwards it is no longer theirs.
            mvc.perform(json(post("/api/v1/activity-leaders/" + id + "/end"), "dev-ac-e02", "{}")).andExpect(status().isNotFound());
            mvc.perform(json(post("/api/v1/activity-leaders/" + id + "/end"), "dev-ac-e01", "{}")).andExpect(status().isOk());
            mvc.perform(json(post("/api/v1/activity-leaders/" + id + "/end"), "dev-ac-e01", "{}")).andExpect(status().isConflict());
            mvc.perform(as(get(mine), "dev-ac-e02")).andExpect(jsonPath("$[?(@.id=='" + activity + "')]").isEmpty());
        } finally {
            ownerUpdate("alter table activity_leader disable trigger user; alter table activity disable trigger user;"
                + "delete from activity_leader where activity_id in (select id from activity where name = 'IT Leader club');"
                + "delete from activity where name = 'IT Leader club';"
                + "alter table activity_leader enable trigger user; alter table activity enable trigger user;");
        }
    }
}
