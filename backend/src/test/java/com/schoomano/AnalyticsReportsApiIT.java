package com.schoomano;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B171: assessment figures, monthly trend, campus comparison, saved report views and alert thresholds. */
class AnalyticsReportsApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String YEAR = "15000000-0000-4000-8000-000000000001";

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
    void figuresViewsAndThresholdsAreForThoseWhoRunTheCampus() throws Exception {
        staff("5c1", "dev-ar-5c1", "campus_admin");
        String who = "dev-ar-5c1";
        String base = "/api/v1/academic-years/" + YEAR + "/analytics";
        for (String path : new String[] {"/assessments", "/trend", "/alerts"}) {
            mvc.perform(get(base + path).header("Authorization", dev("dev-ravi"))).andExpect(status().isNotFound());
            mvc.perform(get(base + path).header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
        }
        mvc.perform(get(base + "/assessments").header("Authorization", dev(who))).andExpect(status().isOk())
            .andExpect(jsonPath("$.classes").isArray()).andExpect(jsonPath("$.subjects").isArray()).andExpect(jsonPath("$.terms").isArray());
        mvc.perform(get(base + "/trend").header("Authorization", dev(who))).andExpect(status().isOk()).andExpect(jsonPath("$").isArray());
        mvc.perform(get("/api/v1/analytics/campuses").header("Authorization", dev("dev-ravi"))).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
        mvc.perform(get("/api/v1/analytics/campuses").header("Authorization", dev(who))).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].campus").value("North Campus")).andExpect(jsonPath("$[0].enrolled").isNumber());

        String saved = "/api/v1/campuses/" + CAMPUS + "/analytics/saved-reports";
        try {
            mvc.perform(json(post(saved), "dev-ravi", "{\"name\":\"Last week\",\"rangeDays\":7}")).andExpect(status().isNotFound());
            mvc.perform(json(post(saved), who, "{\"name\":\"X\",\"rangeDays\":7}")).andExpect(status().isBadRequest());
            mvc.perform(json(post(saved), who, "{\"name\":\"Long\",\"rangeDays\":200}")).andExpect(status().isBadRequest());
            String id = JsonPath.read(mvc.perform(json(post(saved), who, "{\"name\":\"Last week\",\"rangeDays\":7}")).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(), "$.id");
            mvc.perform(json(post(saved), who, "{\"name\":\"Last week\",\"rangeDays\":14}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("name_taken"));
            mvc.perform(get(saved).header("Authorization", dev(who))).andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].rangeDays").value(7));
            mvc.perform(delete("/api/v1/analytics/saved-reports/" + id).header("Authorization", dev("dev-ravi"))).andExpect(status().isNotFound());
            mvc.perform(delete("/api/v1/analytics/saved-reports/" + id).header("Authorization", dev(who))).andExpect(status().isOk());
            mvc.perform(get(saved).header("Authorization", dev(who))).andExpect(jsonPath("$", hasSize(0)));

            String th = "/api/v1/campuses/" + CAMPUS + "/analytics/thresholds";
            mvc.perform(json(put(th + "/ATTENDANCE_PERCENT"), "dev-ravi", "{\"minPercent\":90}")).andExpect(status().isNotFound());
            mvc.perform(json(put(th + "/ATTENDANCE_PERCENT"), who, "{\"minPercent\":0}")).andExpect(status().isBadRequest());
            mvc.perform(json(put(th + "/MOOD"), who, "{\"minPercent\":50}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("unknown_metric"));
            mvc.perform(json(put(th + "/ATTENDANCE_PERCENT"), who, "{\"minPercent\":100}")).andExpect(status().isOk());
            mvc.perform(json(put(th + "/ATTENDANCE_PERCENT"), who, "{\"minPercent\":95}")).andExpect(status().isOk());
            mvc.perform(json(put(th + "/FEES_COLLECTED_PERCENT"), who, "{\"minPercent\":100}")).andExpect(status().isOk());
            mvc.perform(get(th).header("Authorization", dev(who))).andExpect(jsonPath("$", hasSize(2)));
            mvc.perform(get(base + "/alerts").header("Authorization", dev(who))).andExpect(status().isOk()).andExpect(jsonPath("$").isArray());
            mvc.perform(delete(th + "/FEES_COLLECTED_PERCENT").header("Authorization", dev(who))).andExpect(status().isOk());
            mvc.perform(get(th).header("Authorization", dev(who))).andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].minPercent").value(95));
        } finally {
            ownerUpdate("delete from analytics_saved_report; delete from analytics_threshold");
        }
    }
}
