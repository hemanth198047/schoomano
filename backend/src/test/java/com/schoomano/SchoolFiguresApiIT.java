package com.schoomano;

import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B164: homework, admissions and staff figures for a range; small classes are counted, not listed. */
class SchoolFiguresApiIT extends ApiITSupport {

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
    void figuresAreForThoseWhoRunTheCampusAndHideSmallClasses() throws Exception {
        staff("5a1", "dev-sf-5a1", "campus_admin");
        String url = "/api/v1/academic-years/" + YEAR + "/analytics/school";
        mvc.perform(get(url).header("Authorization", dev("dev-ravi"))).andExpect(status().isNotFound());
        mvc.perform(get(url).header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
        mvc.perform(get(url + "?from=2026-01-01&to=2026-12-31").header("Authorization", dev("dev-sf-5a1"))).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_range"));

        String sec = ownerString("select md5('section-CBSE-K12-5-A')::uuid");
        String sci = ownerString("select s.id from subject s join programme p on p.id = s.programme_id where p.code = 'CBSE-K12' and s.code = 'SCI'");
        String due = ownerString("select (current_date + 1)::text");
        String hw = JsonPath.read(mvc.perform(json(post("/api/v1/sections/" + sec + "/homework"), "dev-ravi",
            "{\"subjectId\":\"" + sci + "\",\"title\":\"ZZ figures homework\",\"dueOn\":\"" + due + "\"}")).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString(), "$.id");
        try {
            String to = ownerString("select (current_date + 5)::text");
            mvc.perform(get(url + "?to=" + to).header("Authorization", dev("dev-sf-5a1"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.homework.set").value(greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.homework.hiddenSmallClasses").value(greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.homework.classes", hasSize(0)))
                .andExpect(jsonPath("$.admissions.enquiries").isNumber())
                .andExpect(jsonPath("$.staff.activeStaff").isNumber())
                .andExpect(jsonPath("$.staff.byType").isArray());
        } finally {
            ownerUpdate("update homework set status = 'CANCELLED' where id = '" + hw + "'");
        }
    }
}
