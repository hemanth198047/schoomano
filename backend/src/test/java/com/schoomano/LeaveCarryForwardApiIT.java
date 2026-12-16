package com.schoomano;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B132: HR carries last year's unused leave into this year, no more than was left, once, and the balance grows. */
class LeaveCarryForwardApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String YEAR = "15000000-0000-4000-8000-000000000001";
    static final String OWN_PREV = "15000000-0000-4000-8000-0000000000e1";
    static final String TEACHER = "13000000-0000-4000-8000-000000000e94";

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
    void hrCarriesUnusedLeaveOnceAndNoMoreThanWasLeft() throws Exception {
        staff("e93", "dev-cf-e93", "campus_admin");
        staff("e94", "dev-cf-e94", "teacher");
        try {
            mvc.perform(json(put("/api/v1/campuses/" + CAMPUS + "/staff/" + TEACHER), "dev-cf-e93",
                "{\"employeeNo\":\"E-IT-CF\",\"designation\":\"Teacher\",\"employmentType\":\"FULL_TIME\",\"joinedOn\":\"2020-04-01\"}")).andExpect(status().isOk());
            String carry = "/api/v1/academic-years/" + YEAR + "/leave-carry-forward";
            String body = "{\"personId\":\"" + TEACHER + "\",\"leaveType\":\"EARNED\",\"days\":2,\"reason\":\"Unused last year\"}";

            // Last year: 5 days allowed, 3 taken, so 2 were left unused.
            // Last year is whichever year already precedes this one (another test may have made it); else make our own.
            String existing = ownerString("select coalesce((select id::text from academic_year where campus_id = '" + CAMPUS + "' and ends_on < (select starts_on from academic_year where id = '"
                + YEAR + "') order by ends_on desc, starts_on desc limit 1), '')");
            String prev = existing == null || existing.isBlank() ? OWN_PREV : existing;
            if (prev.equals(OWN_PREV)) {
                ownerUpdate("""
                    insert into academic_year (id, tenant_id, campus_id, label, starts_on, ends_on, status)
                      values ('%1$s', '%2$s', '%3$s', 'IT 2025-26 b', '2025-04-02', '2026-03-31', 'CLOSED');
                    """.formatted(OWN_PREV, TENANT, CAMPUS));
            }
            ownerUpdate("""
                delete from leave_allowance where academic_year_id = '%1$s' and leave_type = 'EARNED';
                insert into leave_allowance (tenant_id, campus_id, academic_year_id, leave_type, days) values ('%2$s', '%3$s', '%1$s', 'EARNED', 5);
                insert into leave_request (id, tenant_id, person_id, campus_id, academic_year_id, leave_type, from_date, to_date, days)
                  select '1c000000-0000-4000-8000-0000000000e1', '%2$s', '%4$s', '%3$s', '%1$s', 'EARNED', ends_on - 100, ends_on - 98, 3 from academic_year where id = '%1$s';
                update leave_request set status = 'APPROVED', decided_by = '13000000-0000-4000-8000-000000000001' where id = '1c000000-0000-4000-8000-0000000000e1';
                """.formatted(prev, TENANT, CAMPUS, TEACHER));
            mvc.perform(json(put("/api/v1/academic-years/" + YEAR + "/leave-allowances"), "dev-cf-e93", "{\"leaveType\":\"EARNED\",\"days\":1}")).andExpect(status().isOk());

            mvc.perform(json(post(carry), "dev-cf-e94", body)).andExpect(status().isNotFound());
            mvc.perform(json(post(carry), "dev-cf-e93", body.replace("\"days\":2", "\"days\":3"))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("exceeds_unused"));
            mvc.perform(json(post(carry), "dev-cf-e93", body.replace("Unused last year", "no"))).andExpect(status().isBadRequest());
            mvc.perform(json(post(carry), "dev-cf-e93", body)).andExpect(status().isCreated());
            mvc.perform(json(post(carry), "dev-cf-e93", body)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("already_carried"));

            // The teacher's balance now has the allowance plus the carried days.
            mvc.perform(get("/api/v1/academic-years/" + YEAR + "/leave-balance").header("Authorization", dev("dev-cf-e94")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.leaveType=='EARNED')].carried").value(2.0))
                .andExpect(jsonPath("$[?(@.leaveType=='EARNED')].remaining").value(3.0));
        } finally {
            ownerUpdate("""
                alter table leave_request disable trigger user;
                delete from leave_request where person_id = '%2$s';
                alter table leave_request enable trigger user;
                alter table leave_carry_forward disable trigger leave_carry_guard;
                delete from leave_carry_forward where person_id = '%2$s';
                alter table leave_carry_forward enable trigger leave_carry_guard;
                delete from leave_allowance where academic_year_id = '%1$s' or (academic_year_id = '%3$s' and leave_type = 'EARNED' and campus_id = '%4$s');
                delete from academic_year where id = '%1$s';
                """.formatted(OWN_PREV, TEACHER, YEAR, CAMPUS));
        }
    }
}
