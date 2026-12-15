package com.schoomano;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B128: the attendant records route incidents, the office closes them and tells the guardians once. */
class TransportIncidentApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String YEAR = "15000000-0000-4000-8000-000000000001";
    static final String ANAYA = "13000000-0000-4000-8000-000000000020";
    static final String VIVAAN = "13000000-0000-4000-8000-000000000021";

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
    void theAttendantReportsTheOfficeClosesAndTellsGuardiansOnce() throws Exception {
        staff("f31", "dev-ti-f31", "campus_admin");
        staff("f32", "dev-ti-f32", "transport_attendant");
        ownerUpdate("""
            insert into transport_route (id, tenant_id, campus_id, name, driver_name) values ('2a000000-0000-4000-8000-0000000000c1', '%1$s', '%2$s', 'IT Incident Route', 'Ramesh Driver')
              on conflict do nothing;
            insert into route_stop (id, tenant_id, route_id, sequence, name, pickup_time) values ('2b000000-0000-4000-8000-0000000000c1', '%1$s', '2a000000-0000-4000-8000-0000000000c1', 1, 'Lake Gate', '07:10')
              on conflict do nothing;
            update transport_assignment set status = 'ENDED', ended_on = current_date where student_person_id = '%4$s' and status = 'ACTIVE';
            insert into transport_assignment (tenant_id, academic_year_id, student_person_id, route_id, stop_id)
              values ('%1$s', '%3$s', '%4$s', '2a000000-0000-4000-8000-0000000000c1', '2b000000-0000-4000-8000-0000000000c1');
            """.formatted(TENANT, CAMPUS, YEAR, ANAYA));
        String route = "2a000000-0000-4000-8000-0000000000c1";
        String create = "/api/v1/routes/" + route + "/incidents";
        String body = "{\"kind\":\"BREAKDOWN\",\"severity\":\"MAJOR\",\"description\":\"The bus broke down near the lake gate\"}";

        mvc.perform(json(post(create), "dev-meera", body)).andExpect(status().isNotFound());
        mvc.perform(json(post(create), "dev-ti-f32", body.replace("BREAKDOWN", "FIRE"))).andExpect(status().isBadRequest());
        mvc.perform(json(post(create), "dev-ti-f32", body.replace("}", ",\"occurredAt\":\"2999-01-01T00:00:00Z\"}"))).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_time"));
        String made = mvc.perform(json(post(create), "dev-ti-f32", body)).andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("OPEN"))
            .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(made, "$.id");

        // Looking at the log is for transport staff; telling guardians and closing are for the office.
        String list = "/api/v1/campuses/" + CAMPUS + "/incidents";
        mvc.perform(as(get(list), "dev-meera")).andExpect(status().isNotFound());
        mvc.perform(as(get(list + "?status=OPEN"), "dev-ti-f31")).andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id=='" + id + "')].route").value("IT Incident Route"));
        mvc.perform(as(post("/api/v1/incidents/" + id + "/notify"), "dev-ti-f32")).andExpect(status().isNotFound());
        long before = ownerCount("select count(*) from notice where kind = 'TRANSPORT' and title like 'Bus breakdown%'");
        mvc.perform(as(post("/api/v1/incidents/" + id + "/notify"), "dev-ti-f31")).andExpect(status().isOk())
            .andExpect(jsonPath("$.notifiedCount").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)));
        org.junit.jupiter.api.Assertions.assertTrue(ownerCount("select count(*) from notice where kind = 'TRANSPORT' and title like 'Bus breakdown%'") > before);
        mvc.perform(as(post("/api/v1/incidents/" + id + "/notify"), "dev-ti-f31")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("already_notified"));

        // Behaviour incidents are logged but never sent.
        String behaviour = JsonPath.read(mvc.perform(json(post(create), "dev-ti-f32", body.replace("BREAKDOWN", "BEHAVIOUR")))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(as(post("/api/v1/incidents/" + behaviour + "/notify"), "dev-ti-f31")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("not_sendable"));

        // Closing needs a note, only the office may, and it happens once.
        String close = "/api/v1/incidents/" + id + "/close";
        mvc.perform(json(post(close), "dev-ti-f32", "{\"resolution\":\"Replacement bus sent\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(close), "dev-ti-f31", "{\"resolution\":\"ok\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(close), "dev-ti-f31", "{\"resolution\":\"Replacement bus sent\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("RESOLVED")).andExpect(jsonPath("$.resolution").value("Replacement bus sent"));
        mvc.perform(json(post(close), "dev-ti-f31", "{\"resolution\":\"Replacement bus sent\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("already_closed"));
        ownerUpdate("update transport_assignment set status = 'ENDED', ended_on = current_date where route_id = '" + route + "' and status = 'ACTIVE'");
    }
}
