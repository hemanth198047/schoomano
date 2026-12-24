package com.schoomano;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B214: success paths of read endpoints that no other test reached, so a broken query or mapping shows up. */
class SuccessPathsApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String ANAYA = "13000000-0000-4000-8000-000000000020";
    static final String VIVAAN = "13000000-0000-4000-8000-000000000021";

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

    private void ok(String url, String who) throws Exception {
        mvc.perform(get(url).header("Authorization", dev(who))).andExpect(status().isOk());
    }

    @Test
    void readEndpointsAnswerForThosePeopleWhoMayRead() throws Exception {
        String admin = "dev-asha";
        String yearId = "15000000-0000-4000-8000-000000000001";
        String section = ownerString("select md5('section-CBSE-K12-5-A')::uuid");
        ok("/api/v1/campuses/" + CAMPUS + "/houses", admin);
        ok("/api/v1/campuses/" + CAMPUS + "/rooms", admin);
        ok("/api/v1/campuses/" + CAMPUS + "/teachers", admin);
        ok("/api/v1/campuses/" + CAMPUS + "/fee-heads", admin);
        ok("/api/v1/campuses/" + CAMPUS + "/chart-of-accounts", admin);
        ok("/api/v1/campuses/" + CAMPUS + "/hostel/rooms", admin);
        ok("/api/v1/academic-years/" + yearId + "/imports", admin);
        ok("/api/v1/custom-roles", admin);
        ok("/api/v1/config/flag.ai.enabled/versions", admin);
        ok("/api/v1/sections/" + section + "/assessments", admin);
    }
}
