package com.schoomano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B155: a transport route can carry a fee, invoiced once to each student on it. */
class RouteFeeApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String YEAR = "15000000-0000-4000-8000-000000000001";
    static final String ANAYA = "13000000-0000-4000-8000-000000000020";

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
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
    void theRouteFeeIsInvoicedOncePerStudentOnTheRouteAndThenFixed() throws Exception {
        // Other tests may have left this child on a route; this one needs a clean start.
        ownerUpdate("update transport_assignment set status = 'ENDED', ended_on = current_date where student_person_id = '" + ANAYA + "' and status = 'ACTIVE'");
        staff("6a1", "dev-rf-6a1", "campus_admin");
        staff("6a2", "dev-rf-6a2", "finance_officer");
        String route = JsonPath.read(mvc.perform(json(post("/api/v1/campuses/" + CAMPUS + "/routes"), "dev-rf-6a1",
            "{\"name\":\"IT Fee Route\",\"driverName\":\"Fee Driver\"}")).andExpect(status().isCreated())
            .andExpect(jsonPath("$.feePaise").value(0)).andReturn().getResponse().getContentAsString(), "$.id");
        String stop = JsonPath.read(mvc.perform(json(post("/api/v1/routes/" + route + "/stops"), "dev-rf-6a1",
            "{\"name\":\"Fee Stop\",\"pickupTime\":\"07:15\"}")).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString(), "$.stops[0].id");
        String assignment = JsonPath.read(mvc.perform(json(post("/api/v1/academic-years/" + YEAR + "/transport-assignments"), "dev-rf-6a1",
            "{\"studentId\":\"" + ANAYA + "\",\"routeId\":\"" + route + "\",\"stopId\":\"" + stop + "\"}")).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString(), "$.id");
        String batch = "transport-" + route + "-" + YEAR;
        try {
            String url = "/api/v1/routes/" + route + "/invoices";
            String due = "{\"academicYearId\":\"" + YEAR + "\",\"dueOn\":\"" + java.time.LocalDate.now().plusDays(14) + "\"}";
            mvc.perform(json(post(url), "dev-rf-6a2", due)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("no_fee"));
            mvc.perform(json(put("/api/v1/routes/" + route + "/fee"), "dev-rf-6a1", "{\"feePaise\":-1}")).andExpect(status().isBadRequest());
            mvc.perform(json(put("/api/v1/routes/" + route + "/fee"), "dev-rf-6a2", "{\"feePaise\":240000}")).andExpect(status().isNotFound());
            mvc.perform(json(put("/api/v1/routes/" + route + "/fee"), "dev-rf-6a1", "{\"feePaise\":240000}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.feePaise").value(240000));

            mvc.perform(json(post(url), "dev-rf-6a1", due)).andExpect(status().isNotFound());
            mvc.perform(json(post(url), "dev-meera", due)).andExpect(status().isNotFound());
            mvc.perform(json(post(url), "dev-rf-6a2", due)).andExpect(status().isOk())
                .andExpect(jsonPath("$.invoiced").value(1)).andExpect(jsonPath("$.totalPaise").value(240000));
            mvc.perform(json(post(url), "dev-rf-6a2", due)).andExpect(status().isOk())
                .andExpect(jsonPath("$.invoiced").value(0)).andExpect(jsonPath("$.alreadyInvoiced").value(1));
            assertEquals(1, ownerCount("select count(*) from invoice where batch_key = '" + batch + "' and total_paise = 240000"));
            assertEquals(1, ownerCount("select count(*) from invoice_line l join invoice i on i.id = l.invoice_id where i.batch_key = '" + batch
                + "' and l.description = 'Transport: IT Fee Route'"));
            mvc.perform(json(put("/api/v1/routes/" + route + "/fee"), "dev-rf-6a1", "{\"feePaise\":100000}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("fee_fixed"));
        } finally {
            mvc.perform(post("/api/v1/transport-assignments/" + assignment + "/end").header("Authorization", dev("dev-rf-6a1")));
            ownerUpdate("""
                alter table invoice_line disable trigger invoice_line_immutable;
                delete from invoice_line where invoice_id in (select id from invoice where batch_key = '%1$s');
                delete from invoice where batch_key = '%1$s';
                alter table invoice_line enable trigger invoice_line_immutable;
                """.formatted(batch));
        }
    }
}
