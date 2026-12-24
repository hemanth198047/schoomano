package com.schoomano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B201: a trip sent through an approval chain takes no consent until approved, and a rejection cancels it. */
class TripApprovalApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String YEAR = "15000000-0000-4000-8000-000000000001";
    static final String ANAYA = "13000000-0000-4000-8000-000000000020";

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

    private String create(String url, String who, String body) throws Exception {
        return mvc.perform(json(post(url), who, body)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    }

    @Test
    void anUnapprovedTripTakesNoConsentAndARejectionCancelsIt() throws Exception {
        staff("3f1", "dev-ta-3f1", "campus_admin");
        staff("3f2", "dev-ta-3f2", "principal");
        String chainId = JsonPath.read(create("/api/v1/campuses/" + CAMPUS + "/workflow-chains", "dev-asha",
            "{\"chainKey\":\"it-trip-approval\",\"name\":\"IT Trip approval\",\"steps\":[{\"roleKey\":\"principal\",\"label\":\"Principal\"}]}"), "$.id");
        mvc.perform(json(post("/api/v1/workflow-chains/" + chainId + "/publish"), "dev-asha", "{}")).andExpect(status().isOk());
        java.time.LocalDate day = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).plusDays(10);
        String trips = "/api/v1/academic-years/" + YEAR + "/trips";
        String body = "{\"name\":\"IT Approved trip\",\"destination\":\"Fort\",\"tripDate\":\"" + day + "\",\"costPaise\":10000,\"consentDeadline\":\"" + day + "\",\"chainId\":\"" + chainId + "\"}";

        mvc.perform(json(post(trips), "dev-ta-3f1", body.replace(chainId, "13000000-0000-4000-8000-0000000003f1"))).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("unknown_chain"));
        String first = create(trips, "dev-ta-3f1", body);
        String trip = JsonPath.read(first, "$.id");
        assertEquals("PENDING", JsonPath.read(first, "$.approval"));
        String wf = ownerString("select workflow_request_id from trip where id = '" + trip + "'");
        mvc.perform(json(post("/api/v1/trips/" + trip + "/participants"), "dev-ta-3f1", "{\"studentIds\":[\"" + ANAYA + "\"]}")).andExpect(status().isOk());

        // While the request is open: no consent, no fee, no completing, and guardians do not see it.
        mvc.perform(json(post("/api/v1/trips/" + trip + "/consent"), "dev-meera", "{\"studentId\":\"" + ANAYA + "\",\"decision\":\"GIVEN\"}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("not_approved"));
        mvc.perform(json(post("/api/v1/trips/" + trip + "/invoices"), "dev-asha", "{\"dueOn\":\"" + day + "\"}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("not_approved"));
        mvc.perform(as(get("/api/v1/students/" + ANAYA + "/trips"), "dev-meera")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.tripId=='" + trip + "')]").isEmpty());

        // Approval opens it to families.
        mvc.perform(json(post("/api/v1/workflow-requests/" + wf + "/decision"), "dev-ta-3f2", "{\"decision\":\"APPROVED\"}")).andExpect(status().isOk());
        mvc.perform(json(post("/api/v1/trips/" + trip + "/consent"), "dev-meera", "{\"studentId\":\"" + ANAYA + "\",\"decision\":\"GIVEN\"}")).andExpect(status().isOk());
        mvc.perform(as(get("/api/v1/students/" + ANAYA + "/trips"), "dev-meera")).andExpect(jsonPath("$[?(@.tripId=='" + trip + "')]").isNotEmpty());

        mvc.perform(post("/api/v1/trips/" + trip + "/cancel").header("Authorization", dev("dev-ta-3f1"))).andExpect(status().isOk());

        // A rejection cancels the trip.
        String second = create(trips, "dev-ta-3f1", body.replace("IT Approved trip", "IT Refused trip"));
        String trip2 = JsonPath.read(second, "$.id");
        String wf2 = ownerString("select workflow_request_id from trip where id = '" + trip2 + "'");
        mvc.perform(json(post("/api/v1/workflow-requests/" + wf2 + "/decision"), "dev-ta-3f2", "{\"decision\":\"REJECTED\",\"note\":\"No budget\"}")).andExpect(status().isOk());
        assertEquals("CANCELLED", ownerString("select status from trip where id = '" + trip2 + "'"));
    }
}
