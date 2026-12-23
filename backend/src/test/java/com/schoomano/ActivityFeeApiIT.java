package com.schoomano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B150: an activity can carry a fee, invoiced once to each active member. */
class ActivityFeeApiIT extends ApiITSupport {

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
    void theActivityFeeIsInvoicedOncePerActiveMemberAndThenFixed() throws Exception {
        staff("7d1", "dev-af-7d1", "campus_admin");
        staff("7d2", "dev-af-7d2", "finance_officer");
        String activity = JsonPath.read(mvc.perform(json(post("/api/v1/academic-years/" + YEAR + "/activities"), "dev-af-7d1",
            "{\"name\":\"IT Fee Club\",\"kind\":\"CLUB\",\"capacity\":5}")).andExpect(status().isCreated())
            .andExpect(jsonPath("$.feePaise").value(0)).andReturn().getResponse().getContentAsString(), "$.id");
        String batch = "activity-" + activity;
        try {
            String url = "/api/v1/activities/" + activity + "/invoices";
            String due = "{\"dueOn\":\"" + java.time.LocalDate.now().plusDays(14) + "\"}";
            mvc.perform(json(post("/api/v1/activities/" + activity + "/members"), "dev-af-7d1", "{\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isCreated());

            // Nothing to invoice without a fee; the fee is set by the activity's managers.
            mvc.perform(json(post(url), "dev-af-7d2", due)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("no_fee"));
            mvc.perform(json(patch("/api/v1/activities/" + activity), "dev-af-7d1", "{\"feePaise\":-5}")).andExpect(status().isBadRequest());
            mvc.perform(json(patch("/api/v1/activities/" + activity), "dev-af-7d2", "{\"feePaise\":120000}")).andExpect(status().isNotFound());
            mvc.perform(json(patch("/api/v1/activities/" + activity), "dev-af-7d1", "{\"feePaise\":120000}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.feePaise").value(120000));

            // Billing needs fee rights: the campus office alone, a guardian and a stranger are told nothing.
            mvc.perform(json(post(url), "dev-af-7d1", due)).andExpect(status().isNotFound());
            mvc.perform(json(post(url), "dev-meera", due)).andExpect(status().isNotFound());
            mvc.perform(json(post(url), "dev-af-7d2", due)).andExpect(status().isOk())
                .andExpect(jsonPath("$.invoiced").value(1)).andExpect(jsonPath("$.totalPaise").value(120000));
            mvc.perform(json(post(url), "dev-af-7d2", due)).andExpect(status().isOk())
                .andExpect(jsonPath("$.invoiced").value(0)).andExpect(jsonPath("$.alreadyInvoiced").value(1));
            assertEquals(1, ownerCount("select count(*) from invoice where batch_key = '" + batch + "' and total_paise = 120000"));
            assertEquals(1, ownerCount("select count(*) from invoice_line l join invoice i on i.id = l.invoice_id where i.batch_key = '" + batch
                + "' and l.description = 'Activity: IT Fee Club'"));
            mvc.perform(get("/api/v1/students/" + ANAYA + "/invoices").header("Authorization", dev("dev-meera"))).andExpect(status().isOk());

            // Once billed, the fee is fixed.
            mvc.perform(json(patch("/api/v1/activities/" + activity), "dev-af-7d1", "{\"feePaise\":90000}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("fee_fixed"));
        } finally {
            ownerUpdate("""
                alter table activity_member disable trigger activity_member_check;
                delete from activity_member where activity_id = '%2$s';
                alter table activity_member enable trigger activity_member_check;
                alter table invoice_line disable trigger invoice_line_immutable;
                delete from invoice_line where invoice_id in (select id from invoice where batch_key = '%1$s');
                delete from invoice where batch_key = '%1$s';
                alter table invoice_line enable trigger invoice_line_immutable;
                """.formatted(batch, activity));
        }
    }
}
