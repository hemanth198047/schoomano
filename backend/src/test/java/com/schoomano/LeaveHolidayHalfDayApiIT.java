package com.schoomano;

import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B76: leave days skip Sundays and the school's holidays, and a half day counts as half. */
class LeaveHolidayHalfDayApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String YEAR = "15000000-0000-4000-8000-000000000001";
    static final String TEACHER = "13000000-0000-4000-8000-000000000d02";
    static final String REQUESTS = "/api/v1/academic-years/" + YEAR + "/leave-requests";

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

    private static String leave(String type, String from, String to, String half) {
        return "{\"leaveType\":\"" + type + "\",\"fromDate\":\"" + from + "\",\"toDate\":\"" + to + "\""
            + (half == null ? "" : ",\"halfDay\":\"" + half + "\"") + "}";
    }

    @Test
    void holidaysAreNotLeaveDaysAndHalfDaysCountAsHalf() throws Exception {
        staff("d01", "dev-hr-d01", "campus_admin");
        staff("d02", "dev-tina-d02", "teacher");
        mvc.perform(json(put("/api/v1/campuses/" + CAMPUS + "/staff/" + TEACHER), "dev-hr-d01",
            "{\"employeeNo\":\"E-IT-D02\",\"designation\":\"Teacher\",\"employmentType\":\"FULL_TIME\",\"joinedOn\":\"2020-04-01\"}"))
            .andExpect(status().isOk());
        mvc.perform(json(put("/api/v1/academic-years/" + YEAR + "/leave-allowances"), "dev-hr-d01", "{\"leaveType\":\"CASUAL\",\"days\":4}"))
            .andExpect(status().isOk());

        // Sunday 24 January, Monday 25, and Republic Day (Tuesday 26): only the Monday is a leave day.
        mvc.perform(json(post(REQUESTS), "dev-tina-d02", leave("CASUAL", "2027-01-24", "2027-01-26", null)))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.days").value(1.0)).andExpect(jsonPath("$.halfDay").doesNotExist());
        // A holiday on its own is no leave at all (and 26 January is now also taken by the request above, but the days check comes first).
        mvc.perform(json(post(REQUESTS), "dev-tina-d02", leave("CASUAL", "2027-01-26", "2027-01-26", null)))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("no_working_days"));
        mvc.perform(json(post(REQUESTS), "dev-tina-d02", leave("CASUAL", "2027-01-26", "2027-01-26", "FIRST")))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("no_working_days"));

        // A half day is for one date, and the two halves of a date can both be taken.
        mvc.perform(json(post(REQUESTS), "dev-tina-d02", leave("CASUAL", "2027-02-01", "2027-02-02", "FIRST")))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("half_day_range"));
        mvc.perform(json(post(REQUESTS), "dev-tina-d02", leave("CASUAL", "2027-02-01", "2027-02-01", "MIDDLE")))
            .andExpect(status().isBadRequest());
        mvc.perform(json(post(REQUESTS), "dev-tina-d02", leave("CASUAL", "2027-02-01", "2027-02-01", "FIRST")))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.days").value(0.5)).andExpect(jsonPath("$.halfDay").value("FIRST"));
        mvc.perform(json(post(REQUESTS), "dev-tina-d02", leave("CASUAL", "2027-02-01", "2027-02-01", "FIRST")))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("overlap"));
        mvc.perform(json(post(REQUESTS), "dev-tina-d02", leave("CASUAL", "2027-02-01", "2027-02-01", null)))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("overlap"));
        mvc.perform(json(post(REQUESTS), "dev-tina-d02", leave("CASUAL", "2027-02-01", "2027-02-01", "SECOND")))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.halfDay").value("SECOND"));

        // One day plus two halves is two days pending, and the list says which half.
        mvc.perform(as(get("/api/v1/academic-years/" + YEAR + "/leave-balance"), "dev-tina-d02"))
            .andExpect(jsonPath("$[?(@.leaveType=='CASUAL')].pending").value(hasItem(2.0)));
        mvc.perform(as(get(REQUESTS), "dev-tina-d02"))
            .andExpect(jsonPath("$[?(@.halfDay=='FIRST')]").isNotEmpty())
            .andExpect(jsonPath("$[?(@.halfDay=='SECOND')]").isNotEmpty());
    }
}
