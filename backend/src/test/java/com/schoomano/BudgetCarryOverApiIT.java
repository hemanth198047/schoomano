package com.schoomano;

import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B162: a year's budgets can start from an earlier year's. */
class BudgetCarryOverApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String YEAR = "15000000-0000-4000-8000-000000000001";
    static final String OLD = "15000000-0000-4000-8000-0000000006f1";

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
    void budgetsStartFromAnEarlierYear() throws Exception {
        staff("6f1", "dev-bco-6f1", "finance_officer");
        ownerUpdate("""
            insert into academic_year (id, tenant_id, campus_id, label, starts_on, ends_on, status)
              values ('%1$s', '%2$s', '%3$s', 'IT 2023-24 carry', '2023-04-01', '2024-03-31', 'CLOSED') on conflict do nothing;
            insert into budget (tenant_id, campus_id, academic_year_id, category, amount_paise) values
              ('%2$s', '%3$s', '%1$s', 'ZZ carry lab', 500000), ('%2$s', '%3$s', '%1$s', 'ZZ carry sports', 250000);
            """.formatted(OLD, TENANT, CAMPUS));
        String url = "/api/v1/academic-years/" + YEAR + "/budgets/carry-over";
        String body = "{\"fromYearId\":\"" + OLD + "\",\"mode\":\"SAME\"}";
        try {
            mvc.perform(json(post(url), "dev-ravi", body)).andExpect(status().isNotFound());
            mvc.perform(json(post(url), "dev-meera", body)).andExpect(status().isNotFound());
            mvc.perform(json(post(url), "dev-bco-6f1", "{\"fromYearId\":\"" + YEAR + "\",\"mode\":\"SAME\"}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("same_year"));
            mvc.perform(json(post(url), "dev-bco-6f1", "{\"fromYearId\":\"" + OLD + "\",\"mode\":\"HALF\"}")).andExpect(status().isBadRequest());
            mvc.perform(json(post(url), "dev-bco-6f1", body)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].category").value(hasItem("ZZ carry lab")))
                .andExpect(jsonPath("$[?(@.category=='ZZ carry lab')].amountPaise").value(hasItem(500000)));
            // Doing it again changes nothing: a category that already has a budget is left alone.
            ownerUpdate("update budget set amount_paise = 700000 where academic_year_id = '" + YEAR + "' and category = 'ZZ carry lab'");
            mvc.perform(json(post(url), "dev-bco-6f1", "{\"fromYearId\":\"" + OLD + "\",\"mode\":\"UNSPENT\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.category=='ZZ carry lab')].amountPaise").value(hasItem(700000)));
            mvc.perform(get("/api/v1/academic-years/" + YEAR + "/budgets").header("Authorization", dev("dev-bco-6f1"))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.category=='ZZ carry sports')].amountPaise").value(hasItem(250000)));
        } finally {
            ownerUpdate("""
                delete from budget where category like 'ZZ carry%%';
                delete from academic_year where id = '%s';
                """.formatted(OLD));
        }
    }
}
