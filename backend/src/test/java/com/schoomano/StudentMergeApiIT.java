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

/** B212: a duplicate student is merged into the record kept; links move, history stays, nothing is undone. */
class StudentMergeApiIT extends ApiITSupport {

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

    @Test
    void duplicateIsMergedIntoTheRecordKept() throws Exception {
        String dup = "13000000-0000-4000-8000-0000000a0002";
        String guardian = "13000000-0000-4000-8000-0000000a0003";
        String keep = "13000000-0000-4000-8000-0000000a0004";
        String other = "13000000-0000-4000-8000-0000000a0005";
        ownerUpdate("""
            insert into person (id, tenant_id, school_ref, given_name) values ('%1$s', '%2$s', 'DUP-IT-2', 'Anaya Dup') on conflict do nothing;
            insert into person (id, tenant_id, school_ref, given_name) values ('%3$s', '%2$s', 'DUP-IT-3', 'Dup Guardian') on conflict do nothing;
            insert into person (id, tenant_id, school_ref, given_name) values ('13000000-0000-4000-8000-0000000a0008', '%2$s', 'DUP-IT-8', 'Shared Guardian') on conflict do nothing;
            insert into person (id, tenant_id, school_ref, given_name) values ('%6$s', '%2$s', 'DUP-IT-4', 'Kept Student') on conflict do nothing;
            insert into person (id, tenant_id, school_ref, given_name) values ('%7$s', '%2$s', 'DUP-IT-5', 'Other Student') on conflict do nothing;
            insert into student_enrollment (tenant_id, student_person_id, campus_id, academic_year_id, status)
              values ('%2$s', '%6$s', '%4$s', '15000000-0000-4000-8000-000000000001', 'ENROLLED') on conflict do nothing;
            insert into student_enrollment (tenant_id, student_person_id, campus_id, academic_year_id, status)
              values ('%2$s', '%7$s', '%4$s', '15000000-0000-4000-8000-000000000001', 'ENROLLED') on conflict do nothing;
            insert into guardian_relationship (tenant_id, guardian_person_id, student_person_id, relationship_type)
              values ('%2$s', '13000000-0000-4000-8000-0000000a0008', '%6$s', 'MOTHER');
            insert into student_enrollment (tenant_id, student_person_id, campus_id, academic_year_id, status)
              values ('%2$s', '%1$s', '%4$s', '15000000-0000-4000-8000-000000000001', 'ENROLLED') on conflict do nothing;
            insert into guardian_relationship (tenant_id, guardian_person_id, student_person_id, relationship_type)
              values ('%2$s', '%3$s', '%1$s', 'GUARDIAN');
            insert into guardian_relationship (tenant_id, guardian_person_id, student_person_id, relationship_type)
              values ('%2$s', '13000000-0000-4000-8000-0000000a0008', '%1$s', 'MOTHER');
            """.formatted(dup, TENANT, guardian, CAMPUS, ANAYA, keep, other));
        String url = "/api/v1/students/" + dup + "/merge";
        String body = "{\"keepId\":\"" + keep + "\",\"reason\":\"Entered twice at admission\"}";

        mvc.perform(json(post(url), "dev-ravi", body)).andExpect(status().is4xxClientError());
        mvc.perform(json(post(url), "dev-meera", body)).andExpect(status().isNotFound());
        mvc.perform(json(post(url), "dev-asha", "{\"keepId\":\"" + dup + "\",\"reason\":\"Entered twice at admission\"}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("same_student"));
        mvc.perform(json(post(url), "dev-asha", body)).andExpect(status().isCreated())
            .andExpect(jsonPath("$.keptId").value(keep)).andExpect(jsonPath("$.linksMoved").value(1)).andExpect(jsonPath("$.linksEnded").value(1));
        mvc.perform(json(post(url), "dev-asha", body)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("already_merged"));
        mvc.perform(get(url).header("Authorization", dev("dev-asha"))).andExpect(status().isOk()).andExpect(jsonPath("$.reason").value("Entered twice at admission"));
        // Where a merged record went is shown only to people who may read that child.
        mvc.perform(get(url).header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
        mvc.perform(get(url).header("Authorization", dev("dev-other"))).andExpect(status().isNotFound());
        org.junit.jupiter.api.Assertions.assertEquals("MERGED", ownerString("select status from person where id = '" + dup + "'"));
        org.junit.jupiter.api.Assertions.assertEquals(1L, ownerCount("select count(*) from guardian_relationship where student_person_id = '" + keep + "' and guardian_person_id = '" + guardian + "' and status <> 'ENDED'"));
        org.junit.jupiter.api.Assertions.assertEquals(0L, ownerCount("select count(*) from guardian_relationship where student_person_id = '" + dup + "' and status <> 'ENDED'"));
        // The merged record cannot be kept by another merge.
        mvc.perform(json(post("/api/v1/students/" + other + "/merge"), "dev-asha", "{\"keepId\":\"" + dup + "\",\"reason\":\"Entered twice at admission\"}"))
            .andExpect(status().is4xxClientError());
    }
}
