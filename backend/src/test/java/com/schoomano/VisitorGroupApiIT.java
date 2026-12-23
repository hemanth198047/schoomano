package com.schoomano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B177: a group is booked in with one request, long stays are listed, hosts reminded, and the register read for a date range. */
class VisitorGroupApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String HOST = "13000000-0000-4000-8000-0000000003a2";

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

    @Test
    void groupsLongStaysAndHostReminders() throws Exception {
        staff("3a1", "dev-vg-3a1", "campus_admin");
        staff("3a2", "dev-vg-3a2", "teacher");
        mvc.perform(json(put("/api/v1/campuses/" + CAMPUS + "/staff/" + HOST), "dev-vg-3a1",
            "{\"employeeNo\":\"E-IT-3A2\",\"designation\":\"Teacher\",\"employmentType\":\"FULL_TIME\",\"joinedOn\":\"2020-04-01\"}")).andExpect(status().isOk());
        String base = "/api/v1/campuses/" + CAMPUS + "/visits";
        String body = "{\"guests\":[{\"name\":\"Group Guest One\"},{\"name\":\"Group Guest Two\",\"phone\":\"9800000002\"}],\"organisation\":\"Audit Co\","
            + "\"purpose\":\"Annual audit\",\"hostPersonId\":\"" + HOST + "\",\"idChecked\":\"EMPLOYEE_ID\"}";

        // Only the office books a group in; the list is limited to 25 and to staff of the campus as host.
        mvc.perform(json(post(base + "/group"), "dev-vg-3a2", body)).andExpect(status().isNotFound());
        mvc.perform(json(post(base + "/group"), "dev-meera", body)).andExpect(status().isNotFound());
        mvc.perform(json(post(base + "/group"), "dev-vg-3a1", body.replace("\"guests\":[{\"name\":\"Group Guest One\"},", "\"guests\":[")
            .replace("{\"name\":\"Group Guest Two\",\"phone\":\"9800000002\"}]", "]"))).andExpect(status().isBadRequest());
        mvc.perform(json(post(base + "/group"), "dev-vg-3a1", body.replace(HOST, "13000000-0000-4000-8000-000000000999")))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("unknown_host"));
        mvc.perform(json(post(base + "/group"), "dev-vg-3a1", body)).andExpect(status().isCreated()).andExpect(jsonPath("$.checkedIn").value(2));
        assertEquals(2, ownerCount("select count(*) from visitor_visit where purpose = 'Annual audit' and checked_out_at is null"));
        assertEquals(1, ownerCount("select count(*) from notice n join notice_delivery d on d.notice_id = n.id where n.title = 'A group of 2 is here to see you' and d.channel = 'IN_APP' and d.recipient_person_id = '" + HOST + "'"));

        // Nobody has been inside three hours yet; once the clock is wound back both show, the host is told once per press.
        mvc.perform(as(get(base + "/long-stay"), "dev-vg-3a1")).andExpect(status().isOk()).andExpect(jsonPath("$[?(@.visitorName=='Group Guest One')]").isEmpty());
        mvc.perform(as(get(base + "/long-stay"), "dev-vg-3a2")).andExpect(status().isNotFound());
        ownerUpdate("alter table visitor_visit disable trigger user");
        try {
            ownerUpdate("update visitor_visit set checked_in_at = clock_timestamp() - interval '5 hours' where purpose = 'Annual audit'");
        } finally {
            ownerUpdate("alter table visitor_visit enable trigger user");
        }
        mvc.perform(as(get(base + "/long-stay"), "dev-vg-3a1")).andExpect(jsonPath("$[?(@.visitorName=='Group Guest One')].minutesInside").isNotEmpty());
        mvc.perform(json(post(base + "/remind-hosts?hours=3"), "dev-vg-3a2", "{}")).andExpect(status().isNotFound());
        mvc.perform(json(post(base + "/remind-hosts?hours=3"), "dev-vg-3a1", "{}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.hosts").value(1)).andExpect(jsonPath("$.visitors").value(2));
        assertEquals(1, ownerCount("select count(*) from notice n join notice_delivery d on d.notice_id = n.id where n.title = 'Your visitor is still inside' and d.channel = 'IN_APP' and d.recipient_person_id = '" + HOST + "'"));
        mvc.perform(json(post(base + "/remind-hosts?hours=0"), "dev-vg-3a1", "{}")).andExpect(status().isBadRequest());

        // The register for a date range: the principal and office may read it, teachers may not; the range is capped.
        String today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).toString();
        String reg = base + "/register?from=" + today + "&to=" + today;
        mvc.perform(as(get(reg), "dev-vg-3a1")).andExpect(status().isOk()).andExpect(jsonPath("$[?(@.visitorName=='Group Guest One')].purpose").value("Annual audit"));
        mvc.perform(as(get(reg), "dev-vg-3a2")).andExpect(status().isNotFound());
        mvc.perform(as(get(base + "/register?from=2026-01-01&to=2026-12-31"), "dev-vg-3a1")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("range_too_long"));
    }
}
