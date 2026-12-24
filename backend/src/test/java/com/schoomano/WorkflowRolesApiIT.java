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

/** B195: a step for one of several roles, or for all of them. */
class WorkflowRolesApiIT extends ApiITSupport {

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

    private String publish(String chains, String key, String name, String steps) throws Exception {
        String id = JsonPath.read(create(chains, "dev-wr-3d1", "{\"chainKey\":\"" + key + "\",\"name\":\"" + name + "\",\"steps\":" + steps + "}"), "$.id");
        mvc.perform(json(post("/api/v1/workflow-chains/" + id + "/publish"), "dev-wr-3d1", "{}")).andExpect(status().isOk());
        return id;
    }

    private String ask(String requests, String chain, String subject) throws Exception {
        return JsonPath.read(create(requests, "dev-wr-3d4", "{\"chainId\":\"" + chain + "\",\"subject\":\"" + subject + "\"}"), "$.id");
    }

    private boolean inInbox(String requests, String who, String id) throws Exception {
        String body = mvc.perform(as(get(requests + "?view=inbox"), who)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return !((net.minidev.json.JSONArray) JsonPath.read(body, "$[?(@.id=='" + id + "')]")).isEmpty();
    }

    @Test
    void oneOfSeveralRolesOrAllOfThem() throws Exception {
        staff("3d1", "dev-wr-3d1", "campus_admin");
        staff("3d2", "dev-wr-3d2", "principal");
        staff("3d3", "dev-wr-3d3", "finance_officer");
        staff("3d4", "dev-wr-3d4", "teacher");
        String chains = "/api/v1/campuses/" + CAMPUS + "/workflow-chains";
        String requests = "/api/v1/campuses/" + CAMPUS + "/workflow-requests";

        // A several-role step needs another role; a single-role step takes none; a chain of designers only.
        mvc.perform(json(post(chains), "dev-wr-3d1", "{\"chainKey\":\"it-wr-bad\",\"name\":\"Bad one\",\"steps\":[{\"roleKey\":\"principal\",\"label\":\"One\",\"mode\":\"ANY_OF\"}]}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_roles"));
        mvc.perform(json(post(chains), "dev-wr-3d1", "{\"chainKey\":\"it-wr-bad\",\"name\":\"Bad one\",\"steps\":[{\"roleKey\":\"principal\",\"label\":\"One\",\"alsoRoleKeys\":[\"finance_officer\"]}]}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_roles"));

        // Either: the first of the two to approve finishes the request.
        String either = publish(chains, "it-wr-either", "IT Either",
            "[{\"roleKey\":\"principal\",\"label\":\"Principal or finance\",\"mode\":\"ANY_OF\",\"alsoRoleKeys\":[\"finance_officer\"]}]");
        String r1 = ask(requests, either, "IT Either spend");
        org.junit.jupiter.api.Assertions.assertTrue(inInbox(requests, "dev-wr-3d2", r1));
        org.junit.jupiter.api.Assertions.assertTrue(inInbox(requests, "dev-wr-3d3", r1));
        mvc.perform(json(post("/api/v1/workflow-requests/" + r1 + "/decision"), "dev-wr-3d3", "{\"decision\":\"APPROVED\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED")).andExpect(jsonPath("$.steps[0].mode").value("ANY_OF"));

        // Both: each role approves once; the request waits for the other and leaves the inbox of whoever has decided.
        String both = publish(chains, "it-wr-both", "IT Both",
            "[{\"roleKey\":\"principal\",\"label\":\"Principal and finance\",\"mode\":\"ALL_OF\",\"alsoRoleKeys\":[\"finance_officer\"]}]");
        String r2 = ask(requests, both, "IT Both spend");
        mvc.perform(json(post("/api/v1/workflow-requests/" + r2 + "/decision"), "dev-wr-3d2", "{\"decision\":\"APPROVED\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING")).andExpect(jsonPath("$.steps[0].decisions.length()").value(1));
        org.junit.jupiter.api.Assertions.assertFalse(inInbox(requests, "dev-wr-3d2", r2));
        org.junit.jupiter.api.Assertions.assertTrue(inInbox(requests, "dev-wr-3d3", r2));
        mvc.perform(json(post("/api/v1/workflow-requests/" + r2 + "/decision"), "dev-wr-3d2", "{\"decision\":\"APPROVED\"}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("already_decided"));
        mvc.perform(json(post("/api/v1/workflow-requests/" + r2 + "/decision"), "dev-wr-3d3", "{\"decision\":\"APPROVED\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED")).andExpect(jsonPath("$.steps[0].decisions.length()").value(2));

        // One rejection ends a parallel step.
        String r3 = ask(requests, both, "IT Both refused");
        mvc.perform(json(post("/api/v1/workflow-requests/" + r3 + "/decision"), "dev-wr-3d3", "{\"decision\":\"REJECTED\",\"note\":\"No money\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));
    }
}
