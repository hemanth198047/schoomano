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

/** B213: a guardian reads a short health summary of their own child only when the school switches it on. */
class GuardianHealthApiIT extends ApiITSupport {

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
    void guardianSeesOnlyTheSummaryOfTheirOwnChildOnceTheSchoolSwitchesItOn() throws Exception {
        staff("4fa", "dev-gh-4fa", "nurse");
        String summary = "/api/v1/students/" + ANAYA + "/health-summary";
        mvc.perform(json(put("/api/v1/students/" + ANAYA + "/health-record"), "dev-gh-4fa",
            "{\"bloodGroup\":\"O+\",\"allergies\":\"Peanuts\",\"conditions\":\"Asthma\",\"medicines\":\"Inhaler\",\"emergencyFlag\":\"Carries EpiPen\"}"))
            .andExpect(status().isOk());
        // Off by default: the same answer a stranger gets.
        mvc.perform(get(summary).header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
        ownerUpdate("insert into config_version (tenant_id, config_key, scope_level, scope_id, version, value, effective_from, status, change_note, created_by, published_by, published_at) "
            + "values ('" + TENANT + "', 'flag.guardian.health_view', 'GROUP', '" + TENANT + "', 1, 'true'::jsonb, '2026-06-01T00:00:00Z', "
            + "'PUBLISHED', 'it', '13000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000001', now())");
        mvc.perform(get(summary).header("Authorization", dev("dev-meera"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.allergies").value("Peanuts")).andExpect(jsonPath("$.emergencyFlag").value("Carries EpiPen"))
            .andExpect(jsonPath("$.visits").doesNotExist());
        // Not a guardian of the child, a teacher, and a guardian of another child.
        mvc.perform(get(summary).header("Authorization", dev("dev-other"))).andExpect(status().isNotFound());
        mvc.perform(get(summary).header("Authorization", dev("dev-ravi"))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/students/" + VIVAAN + "/health-summary").header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
        // A restricted link sees nothing.
        ownerUpdate("update guardian_relationship set status = 'RESTRICTED' where student_person_id = '" + ANAYA + "' and guardian_person_id = '13000000-0000-4000-8000-000000000010'");
        try {
            mvc.perform(get(summary).header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
        } finally {
            ownerUpdate("update guardian_relationship set status = 'ACTIVE' where student_person_id = '" + ANAYA + "' and guardian_person_id = '13000000-0000-4000-8000-000000000010'");
        }
        mvc.perform(get(summary).header("Authorization", dev("dev-meera"))).andExpect(status().isOk());
    }
}
