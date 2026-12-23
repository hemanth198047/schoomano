package com.schoomano;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B167: payroll records. */
class PayrollApiIT extends ApiITSupport {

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
    void payrollIsKeptByHrAndFinalOncePaid() throws Exception {
        staff("5b1", "dev-pr-5b1", "campus_admin");
        staff("5b2", "dev-pr-5b2", "teacher");
        String person = "13000000-0000-4000-8000-0000000005b2";
        ownerUpdate("""
            insert into staff_profile (tenant_id, person_id, campus_id, employee_no, designation, employment_type, joined_on)
              values ('%s', '%s', '%s', 'ZZ-PR-5B2', 'Teacher', 'FULL_TIME', '2020-04-01') on conflict do nothing
            """.formatted(TENANT, person, CAMPUS));
        String put = "/api/v1/campuses/" + CAMPUS + "/staff/" + person + "/payroll/2026-10";
        String run = "/api/v1/campuses/" + CAMPUS + "/payroll?month=2026-10";
        String pay = "{\"basicPaise\":4000000,\"allowancesPaise\":500000,\"deductionsPaise\":200000,\"note\":\"October\"}";
        try {
            mvc.perform(json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(put), "dev-ravi", pay)).andExpect(status().isNotFound());
            mvc.perform(json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(put), "dev-meera", pay)).andExpect(status().isNotFound());
            mvc.perform(get(run).header("Authorization", dev("dev-pr-5b2"))).andExpect(status().isNotFound());
            mvc.perform(json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(put.replace("2026-10", "soon")), "dev-pr-5b1", pay)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_month"));
            mvc.perform(json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(put.replace("2026-10", "2019-01")), "dev-pr-5b1", pay)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("not_in_service"));
            mvc.perform(json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(put), "dev-pr-5b1", "{\"basicPaise\":100,\"deductionsPaise\":5000}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_pay"));
            String id = JsonPath.read(mvc.perform(json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(put), "dev-pr-5b1", pay)).andExpect(status().isOk())
                .andExpect(jsonPath("$.netPaise").value(4300000)).andReturn().getResponse().getContentAsString(), "$.id");
            mvc.perform(json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(put), "dev-pr-5b1", pay.replace("200000", "300000"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id)).andExpect(jsonPath("$.netPaise").value(4200000));
            mvc.perform(get(run).header("Authorization", dev("dev-pr-5b1"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.entries[?(@.id=='" + id + "')]").exists());
            mvc.perform(post("/api/v1/payroll/" + id + "/paid").header("Authorization", dev("dev-ravi"))).andExpect(status().isNotFound());
            mvc.perform(json(post("/api/v1/payroll/" + id + "/paid"), "dev-pr-5b1", "{\"paidOn\":\"2999-01-01\"}")).andExpect(status().isBadRequest());
            mvc.perform(post("/api/v1/payroll/" + id + "/paid").header("Authorization", dev("dev-pr-5b1"))).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
            mvc.perform(post("/api/v1/payroll/" + id + "/paid").header("Authorization", dev("dev-pr-5b1"))).andExpect(status().isConflict());
            mvc.perform(json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(put), "dev-pr-5b1", pay)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("already_paid"));
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/v1/payroll/" + id).header("Authorization", dev("dev-pr-5b1"))).andExpect(status().isConflict());
        } finally {
            ownerUpdate("""
                alter table payroll_entry disable trigger payroll_entry_guard;
                alter table staff_profile disable trigger staff_profile_check;
                delete from payroll_entry where person_id = '%1$s';
                delete from staff_profile where person_id = '%1$s';
                alter table staff_profile enable trigger staff_profile_check;
                alter table payroll_entry enable trigger payroll_entry_guard;
                """.formatted(person));
        }
    }
}
