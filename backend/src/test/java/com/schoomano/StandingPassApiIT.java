package com.schoomano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B184: a staff member vouches for a regular guest on named weekdays; the gate checks them in once a day. */
class StandingPassApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    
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
    void aRegularGuestIsCheckedInAgainstAStandingPass() throws Exception {
        staff("4c1", "dev-sp-4c1", "campus_admin");
        staff("4c2", "dev-sp-4c2", "teacher");
        staff("4c3", "dev-sp-4c3", "teacher");
        for (String[] p : new String[][] {{"4c2", "E-IT-4C2"}, {"4c3", "E-IT-4C3"}}) {
            mvc.perform(json(put("/api/v1/campuses/" + CAMPUS + "/staff/13000000-0000-4000-8000-000000000" + p[0]), "dev-sp-4c1",
                "{\"employeeNo\":\"" + p[1] + "\",\"designation\":\"Teacher\",\"employmentType\":\"FULL_TIME\",\"joinedOn\":\"2020-04-01\"}")).andExpect(status().isOk());
        }
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        String base = "/api/v1/campuses/" + CAMPUS + "/standing-passes";
        String body = "{\"visitorName\":\"IT Vendor\",\"organisation\":\"Paper Co\",\"purpose\":\"Weekly delivery\",\"weekdays\":[1,2,3,4,5,6,7],"
            + "\"validFrom\":\"" + today + "\",\"validUntil\":\"" + today.plusDays(90) + "\"}";
        try {
            // Staff vouch; parents cannot; the period and weekdays are checked.
            mvc.perform(json(post(base), "dev-meera", body)).andExpect(status().isNotFound());
            mvc.perform(json(post(base), "dev-sp-4c2", body.replace(today.plusDays(90).toString(), today.plusDays(400).toString()))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_period"));
            mvc.perform(json(post(base), "dev-sp-4c2", body.replace("[1,2,3,4,5,6,7]", "[1,1]"))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_weekdays"));
            mvc.perform(json(post(base), "dev-sp-4c2", body.replace("[1,2,3,4,5,6,7]", "[8]"))).andExpect(status().isBadRequest());
            String id = JsonPath.read(mvc.perform(json(post(base), "dev-sp-4c2", body)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.host").value("dev-sp-4c2 Staff")).andReturn().getResponse().getContentAsString(), "$.id");

            // The host sees it; another teacher does not; the gate sees it for today.
            mvc.perform(as(get(base + "?view=mine"), "dev-sp-4c2")).andExpect(jsonPath("$[?(@.id=='" + id + "')].visitorName").value("IT Vendor"));
            mvc.perform(as(get(base + "?view=mine"), "dev-sp-4c3")).andExpect(jsonPath("$[?(@.id=='" + id + "')]").isEmpty());
            mvc.perform(as(get(base + "?view=today"), "dev-sp-4c2")).andExpect(status().isNotFound());
            mvc.perform(as(get(base + "?view=today"), "dev-sp-4c1")).andExpect(jsonPath("$[?(@.id=='" + id + "')].visitorName").value("IT Vendor"));

            // The gate checks the guest in once a day; the host is told; the visit shows inside.
            mvc.perform(json(post("/api/v1/standing-passes/" + id + "/arrive"), "dev-sp-4c2", "{}")).andExpect(status().isNotFound());
            mvc.perform(json(post("/api/v1/standing-passes/" + id + "/arrive"), "dev-sp-4c1", "{}")).andExpect(status().isOk());
            mvc.perform(json(post("/api/v1/standing-passes/" + id + "/arrive"), "dev-sp-4c1", "{}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("already_arrived"));
            assertEquals(1, ownerCount("select count(*) from visitor_visit where visitor_name = 'IT Vendor' and checked_out_at is null"));
            mvc.perform(as(get(base + "?view=today"), "dev-sp-4c1")).andExpect(jsonPath("$[?(@.id=='" + id + "')]").isEmpty());

            // Only the host ends it; after that the gate cannot use it.
            mvc.perform(json(post("/api/v1/standing-passes/" + id + "/end"), "dev-sp-4c3", "{}")).andExpect(status().isNotFound());
            mvc.perform(json(post("/api/v1/standing-passes/" + id + "/end"), "dev-sp-4c2", "{}")).andExpect(status().isOk());
            mvc.perform(json(post("/api/v1/standing-passes/" + id + "/end"), "dev-sp-4c2", "{}")).andExpect(status().isConflict());
            mvc.perform(json(post("/api/v1/standing-passes/" + id + "/arrive"), "dev-sp-4c1", "{}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("pass_ended"));
        } finally {
            ownerUpdate("alter table standing_pass_arrival disable trigger user; alter table standing_visitor_pass disable trigger user; alter table visitor_visit disable trigger user;"
                + "delete from standing_pass_arrival where pass_id in (select id from standing_visitor_pass where visitor_name = 'IT Vendor');"
                + "delete from standing_visitor_pass where visitor_name = 'IT Vendor';"
                + "delete from visitor_visit where visitor_name = 'IT Vendor';"
                + "alter table standing_pass_arrival enable trigger user; alter table standing_visitor_pass enable trigger user; alter table visitor_visit enable trigger user;");
        }
    }
}
