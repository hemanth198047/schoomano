package com.schoomano;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B153: the activity participation report. */
class ActivityReportApiIT extends ApiITSupport {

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
    void theReportShowsMembersAttendanceAndAchievementsPerActivity() throws Exception {
        staff("7f1", "dev-ar-7f1", "campus_admin");
        String activity = JsonPath.read(mvc.perform(json(post("/api/v1/academic-years/" + YEAR + "/activities"), "dev-ar-7f1",
            "{\"name\":\"IT Report Club\",\"kind\":\"CLUB\",\"capacity\":5}")).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(json(post("/api/v1/activities/" + activity + "/members"), "dev-ar-7f1", "{\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isCreated());
        // Joined a week ago, so earlier sessions count for this member.
        ownerUpdate("""
            alter table activity_member disable trigger activity_member_check;
            update activity_member set joined_on = current_date - 7 where activity_id = '%s';
            alter table activity_member enable trigger activity_member_check;
            """.formatted(activity));
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        for (int i = 0; i < 3; i++) {
            String session = JsonPath.read(mvc.perform(json(post("/api/v1/activities/" + activity + "/sessions"), "dev-ar-7f1",
                "{\"sessionDate\":\"" + today.minusDays(i) + "\",\"topic\":\"Meeting " + i + "\"}")).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(), "$.id");
            mvc.perform(json(post("/api/v1/activity-sessions/" + session + "/attendance"), "dev-ar-7f1",
                "{\"marks\":[{\"studentId\":\"" + ANAYA + "\",\"present\":" + (i == 0) + "}]}")).andExpect(status().isOk());
        }
        mvc.perform(json(post("/api/v1/activities/" + activity + "/achievements"), "dev-ar-7f1",
            "{\"studentId\":\"" + ANAYA + "\",\"title\":\"Quiz winner\",\"level\":\"SCHOOL\",\"achievedOn\":\"" + today + "\"}")).andExpect(status().isCreated());

        String path = "$[?(@.id=='" + activity + "')]";
        String report = "/api/v1/academic-years/" + YEAR + "/activities/report";
        mvc.perform(get(report).header("Authorization", dev("dev-ar-7f1"))).andExpect(status().isOk())
            .andExpect(jsonPath(path + ".members").value(org.hamcrest.Matchers.hasItem(1)))
            .andExpect(jsonPath(path + ".sessions").value(org.hamcrest.Matchers.hasItem(3)))
            .andExpect(jsonPath(path + ".attendancePercent").value(org.hamcrest.Matchers.hasItem(33)))
            .andExpect(jsonPath(path + ".achievements").value(org.hamcrest.Matchers.hasItem(1)))
            .andExpect(jsonPath(path + ".lowAttendance").value(org.hamcrest.Matchers.hasItem(1)));
        mvc.perform(get("/api/v1/activities/" + activity + "/participation").header("Authorization", dev("dev-ar-7f1"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].sessions").value(3))
            .andExpect(jsonPath("$[0].attended").value(1)).andExpect(jsonPath("$[0].percent").value(33));

        // A guardian never sees the school-wide report.
        mvc.perform(get(report).header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/activities/" + activity + "/participation").header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());

        // Leave no member behind for the other activity tests.
        String member = JsonPath.read(mvc.perform(get("/api/v1/activities/" + activity + "/members").header("Authorization", dev("dev-ar-7f1")))
            .andReturn().getResponse().getContentAsString(), "$[0].id");
        mvc.perform(post("/api/v1/activity-members/" + member + "/withdraw").header("Authorization", dev("dev-ar-7f1"))).andExpect(status().isOk());
    }
}
