package com.schoomano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B178: an approver hands the role to a colleague for a while; the colleague decides, the record says for whom, and it stops when ended. */
class WorkflowDelegationApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";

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
    void aDelegateDecidesInPlaceOfTheApproverUntilItIsEnded() throws Exception {
        staff("3b1", "dev-dl-3b1", "principal");
        staff("3b2", "dev-dl-3b2", "teacher");
        staff("3b3", "dev-dl-3b3", "teacher");
        staff("3b4", "dev-dl-3b4", "campus_admin");
        for (String p : new String[] {"3b2"}) {
            mvc.perform(json(put("/api/v1/campuses/" + CAMPUS + "/staff/13000000-0000-4000-8000-000000000" + p), "dev-dl-3b4",
                "{\"employeeNo\":\"E-IT-" + p + "\",\"designation\":\"Teacher\",\"employmentType\":\"FULL_TIME\",\"joinedOn\":\"2020-04-01\"}")).andExpect(status().isOk());
        }
        String delegate = "13000000-0000-4000-8000-0000000003b2";
        String chains = "/api/v1/campuses/" + CAMPUS + "/workflow-chains";
        String requests = "/api/v1/campuses/" + CAMPUS + "/workflow-requests";
        String chainId = JsonPath.read(create(chains, "dev-dl-3b4", "{\"chainKey\":\"it-deleg\",\"name\":\"IT Delegation\",\"steps\":[{\"roleKey\":\"principal\",\"label\":\"Principal\"}]}"), "$.id");
        mvc.perform(json(post("/api/v1/workflow-chains/" + chainId + "/publish"), "dev-dl-3b4", "{}")).andExpect(status().isOk());
        String reqBody = "{\"chainId\":\"" + chainId + "\",\"subject\":\"IT Delegated purchase\"}";
        String reqId = JsonPath.read(create(requests, "dev-dl-3b3", reqBody), "$.id");
        String decide = "/api/v1/workflow-requests/" + reqId + "/decision";
        String delegations = "/api/v1/campuses/" + CAMPUS + "/workflow-delegations";
        String soon = java.time.OffsetDateTime.now().plusDays(2).toString();

        // Without a delegation the teacher sees nothing of it; only a holder of the role can hand it over; the end must be near.
        mvc.perform(json(post(decide), "dev-dl-3b2", "{\"decision\":\"APPROVED\"}")).andExpect(status().isNotFound());
        mvc.perform(as(get(requests + "?view=inbox"), "dev-dl-3b2")).andExpect(status().isNotFound());
        String give = "{\"delegateId\":\"" + delegate + "\",\"roleKey\":\"principal\",\"endsAt\":\"" + soon + "\",\"reason\":\"On leave\"}";
        mvc.perform(json(post(delegations), "dev-dl-3b3", give)).andExpect(status().isNotFound());
        mvc.perform(json(post(delegations), "dev-dl-3b4", give)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("role_not_held"));
        mvc.perform(json(post(delegations), "dev-dl-3b1", give.replace(soon, java.time.OffsetDateTime.now().plusDays(90).toString()))).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_delegation"));
        mvc.perform(json(post(delegations), "dev-dl-3b1", give.replace(delegate, "13000000-0000-4000-8000-000000000999"))).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("unknown_delegate"));

        // With one, the delegate is told, sees it in the inbox, decides, and the step names who was stood in for.
        String id = JsonPath.read(mvc.perform(json(post(delegations), "dev-dl-3b1", give)).andExpect(status().isCreated())
            .andExpect(jsonPath("$.active").value(true)).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(as(get(delegations), "dev-dl-3b2")).andExpect(jsonPath("$[?(@.id=='" + id + "')].forMe").value(true));
        mvc.perform(as(get(requests + "?view=inbox"), "dev-dl-3b2")).andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id=='" + reqId + "')].subject").value("IT Delegated purchase"));
        mvc.perform(json(post(decide), "dev-dl-3b2", "{\"decision\":\"APPROVED\",\"note\":\"Covering\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"))
            .andExpect(jsonPath("$.steps[0].decidedBy").value(org.hamcrest.Matchers.containsString("standing in for")));
        assertEquals(1, ownerCount("select count(*) from workflow_decision where request_id = '" + reqId + "' and delegated_by = '13000000-0000-4000-8000-0000000003b1'"));

        // The delegator ends it (nobody else can, and only once); after that the delegate is out of the picture again.
        String second = JsonPath.read(create(requests, "dev-dl-3b3", reqBody.replace("purchase", "repairs")), "$.id");
        mvc.perform(json(post("/api/v1/workflow-delegations/" + id + "/end"), "dev-dl-3b2", "{}")).andExpect(status().isNotFound());
        mvc.perform(json(post("/api/v1/workflow-delegations/" + id + "/end"), "dev-dl-3b1", "{}")).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false));
        mvc.perform(json(post("/api/v1/workflow-delegations/" + id + "/end"), "dev-dl-3b1", "{}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("already_ended"));
        mvc.perform(json(post("/api/v1/workflow-requests/" + second + "/decision"), "dev-dl-3b2", "{\"decision\":\"APPROVED\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post("/api/v1/workflow-requests/" + second + "/decision"), "dev-dl-3b1", "{\"decision\":\"APPROVED\"}")).andExpect(status().isOk());
    }
}
