package com.schoomano;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B158: term weights and the weighted year summary. */
class AnnualReportApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String YEAR = "15000000-0000-4000-8000-000000000001";
    static final String ANAYA = "13000000-0000-4000-8000-000000000020";
    static final String PROGRAMME = "14000000-0000-4000-8000-000000000001";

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
    void termWeightsMustAddUpAndTheYearSummaryWaitsForEveryTerm() throws Exception {
        staff("6d1", "dev-ar-6d1", "campus_admin");
        String t1 = ownerString("select id::text from academic_term where academic_year_id = '" + YEAR + "' and programme_id = '" + PROGRAMME + "' order by starts_on limit 1");
        String t2 = ownerString("select id::text from academic_term where academic_year_id = '" + YEAR + "' and programme_id = '" + PROGRAMME + "' order by starts_on desc limit 1");
        String url = "/api/v1/academic-years/" + YEAR + "/programmes/" + PROGRAMME + "/term-weights";
        String sec = ownerString("select md5('section-CBSE-K12-8-A')::uuid::text");
        String ok = "{\"weights\":[{\"termId\":\"" + t1 + "\",\"weightPercent\":40},{\"termId\":\"" + t2 + "\",\"weightPercent\":60}]}";

        // Only the office sets weights; they must add up to 100 and cover exactly this programme's terms.
        mvc.perform(json(put(url), "dev-meera", ok)).andExpect(status().isNotFound());
        mvc.perform(json(put(url), "dev-ravi", ok)).andExpect(status().isForbidden());
        mvc.perform(json(put(url), "dev-ar-6d1", ok.replace("60", "50"))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("weights_not_100"));
        mvc.perform(json(put(url), "dev-ar-6d1", "{\"weights\":[{\"termId\":\"" + t1 + "\",\"weightPercent\":100}]}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("wrong_terms"));

        // Before any weights, the year's summary asks for them.
        mvc.perform(as(get("/api/v1/sections/" + sec + "/annual-summary"), "dev-ravi")).andExpect(status().isOk())
            .andExpect(jsonPath("$.ready").value(false)).andExpect(jsonPath("$.blockers[0]").value(org.hamcrest.Matchers.containsString("term weights")));
        mvc.perform(json(put(url), "dev-ar-6d1", ok)).andExpect(status().isOk()).andExpect(jsonPath("$[0].weightPercent").value(40)).andExpect(jsonPath("$[1].weightPercent").value(60));
        mvc.perform(as(get(url), "dev-ravi")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        mvc.perform(as(get(url), "dev-meera")).andExpect(status().isNotFound());

        // With weights but terms still open or empty, nothing is combined.
        mvc.perform(as(get("/api/v1/sections/" + sec + "/annual-summary"), "dev-ravi")).andExpect(status().isOk())
            .andExpect(jsonPath("$.ready").value(false)).andExpect(jsonPath("$.students.length()").value(0));
        mvc.perform(as(get("/api/v1/sections/" + sec + "/annual-summary"), "dev-meera")).andExpect(status().isNotFound());
    }
}
