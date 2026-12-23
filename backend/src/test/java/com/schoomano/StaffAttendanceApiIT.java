package com.schoomano;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B151: HR keeps the daily register of staff and reads a monthly summary. */
class StaffAttendanceApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String YEAR = "15000000-0000-4000-8000-000000000001";
    static final String TEACHER = "13000000-0000-4000-8000-0000000007e2";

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
    void hrMarksTheStaffRegisterAndReadsTheMonth() throws Exception {
        staff("7e1", "dev-sa-7e1", "campus_admin");
        staff("7e2", "dev-sa-7e2", "teacher");
        ownerUpdate("""
            insert into staff_profile (tenant_id, person_id, campus_id, employee_no, designation, employment_type, joined_on)
              values ('%s', '%s', '%s', 'E-IT-7E2', 'Teacher', 'FULL_TIME', '2020-04-01') on conflict do nothing;
            """.formatted(TENANT, TEACHER, CAMPUS));
        java.time.LocalDate yesterday = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).minusDays(1);
        String url = "/api/v1/campuses/" + CAMPUS + "/staff-attendance";
        String mark = "{\"date\":\"" + yesterday + "\",\"marks\":[{\"personId\":\"" + TEACHER + "\",\"status\":\"LATE\",\"note\":\"Bus delay\"}]}";
        try {
            // The teacher and a guardian cannot read or mark; the campus office can.
            mvc.perform(json(put(url), "dev-sa-7e2", mark)).andExpect(status().isNotFound());
            mvc.perform(json(put(url), "dev-meera", mark)).andExpect(status().isNotFound());
            mvc.perform(get(url + "?date=" + yesterday).header("Authorization", dev("dev-sa-7e2"))).andExpect(status().isNotFound());
            mvc.perform(json(put(url), "dev-sa-7e1", mark)).andExpect(status().isOk()).andExpect(jsonPath("$.saved").value(1));
            mvc.perform(get(url + "?date=" + yesterday).header("Authorization", dev("dev-sa-7e1"))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.personId=='" + TEACHER + "')].status").value(org.hamcrest.Matchers.hasItem("LATE")))
                .andExpect(jsonPath("$[?(@.personId=='" + TEACHER + "')].note").value(org.hamcrest.Matchers.hasItem("Bus delay")));

            // A mark can be corrected; a future day and a made-up leave are refused with a reason.
            mvc.perform(json(put(url), "dev-sa-7e1", mark.replace("LATE", "PRESENT"))).andExpect(status().isOk());
            mvc.perform(json(put(url), "dev-sa-7e1", mark.replace(yesterday.toString(), yesterday.plusDays(5).toString())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("attendance_rejected"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("future")));
            mvc.perform(json(put(url), "dev-sa-7e1", mark.replace("LATE", "ON_LEAVE"))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("approved leave")));
            mvc.perform(json(put(url), "dev-sa-7e1", mark.replace("LATE", "NAPPING"))).andExpect(status().isBadRequest());

            // The month summary counts the corrected mark.
            mvc.perform(get(url + "/summary?month=" + java.time.YearMonth.from(yesterday)).header("Authorization", dev("dev-sa-7e1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.personId=='" + TEACHER + "')].present").value(org.hamcrest.Matchers.hasItem(1)))
                .andExpect(jsonPath("$[?(@.personId=='" + TEACHER + "')].late").value(org.hamcrest.Matchers.hasItem(0)));
            mvc.perform(get(url + "/summary?month=soon").header("Authorization", dev("dev-sa-7e1"))).andExpect(status().isBadRequest());
        } finally {
            ownerUpdate("""
                alter table staff_attendance disable trigger staff_attendance_guard;
                delete from staff_attendance where person_id = '%1$s';
                alter table staff_attendance enable trigger staff_attendance_guard;
                alter table staff_profile disable trigger staff_profile_check;
                delete from staff_profile where person_id = '%1$s';
                alter table staff_profile enable trigger staff_profile_check;
                """.formatted(TEACHER));
        }
    }
}
