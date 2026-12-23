package com.schoomano;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B157: a trip can ask for a signed consent with a medical declaration. */
class TripDeclarationApiIT extends ApiITSupport {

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
    void aTripThatAsksNeedsASignedConsentAndTheStaffSeeItOnTheDay() throws Exception {
        staff("6c1", "dev-td-6c1", "campus_admin");
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        String body = "{\"name\":\"ZZZ Declared trip\",\"destination\":\"Hill camp\",\"tripDate\":\"" + today + "\",\"costPaise\":0,\"consentDeadline\":\""
            + today + "\",\"requiresDeclaration\":true}";
        String trip = JsonPath.read(mvc.perform(json(post("/api/v1/academic-years/" + YEAR + "/trips"), "dev-td-6c1", body)).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString(), "$.id");
        String base = "/api/v1/trips/" + trip;
        mvc.perform(json(post(base + "/participants"), "dev-td-6c1", "{\"studentIds\":[\"" + ANAYA + "\"]}")).andExpect(status().isOk());

        // The child's trip list says a declaration is asked for.
        mvc.perform(get("/api/v1/students/" + ANAYA + "/trips").header("Authorization", dev("dev-meera"))).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.tripId=='" + trip + "')].requiresDeclaration").value(org.hamcrest.Matchers.hasItem(true)));

        // A bare consent is refused; so is a refusal that carries a signature.
        mvc.perform(json(post(base + "/consent"), "dev-meera", "{\"studentId\":\"" + ANAYA + "\",\"decision\":\"GIVEN\"}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("declaration_needed"));
        mvc.perform(json(post(base + "/consent"), "dev-meera", "{\"studentId\":\"" + ANAYA + "\",\"decision\":\"GIVEN\",\"signedName\":\"Meera Rao\",\"medicalDeclaration\":\"none\",\"emergencyPhone\":\"abc\"}"))
            .andExpect(status().isBadRequest());
        mvc.perform(json(post(base + "/consent"), "dev-meera", "{\"studentId\":\"" + ANAYA + "\",\"decision\":\"DECLINED\",\"signedName\":\"Meera Rao\"}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("declaration_needed"));

        // A full declaration is accepted, and a guardian who may not give consent is told nothing.
        String signed = "{\"studentId\":\"" + ANAYA + "\",\"decision\":\"GIVEN\",\"signedName\":\"Meera Rao\",\"medicalDeclaration\":\"Asthma, inhaler in the bag\",\"emergencyPhone\":\"+919800000010\"}";
        mvc.perform(json(post(base + "/consent"), "dev-karan", signed)).andExpect(status().isNotFound());
        mvc.perform(json(post(base + "/consent"), "dev-meera", signed)).andExpect(status().isOk()).andExpect(jsonPath("$.decision").value("GIVEN"));

        // The day sheet gives the staff what the guardian declared; guardians never read it.
        mvc.perform(get(base + "/day-sheet").header("Authorization", dev("dev-td-6c1"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.children[0].medicalDeclaration").value("Asthma, inhaler in the bag"))
            .andExpect(jsonPath("$.children[0].emergencyPhone").value("+919800000010"));
        mvc.perform(get(base + "/day-sheet").header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());

        // Cancelled, so the other trip tests see only their own trips on the child's list.
        mvc.perform(post("/api/v1/trips/" + trip + "/cancel").header("Authorization", dev("dev-td-6c1"))).andExpect(status().isOk());
    }
}
