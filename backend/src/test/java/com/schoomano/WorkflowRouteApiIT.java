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

/** B186: routing by amount: a request of a given size goes down a different chain than the one asked for. */
class WorkflowRouteApiIT extends ApiITSupport {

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
    void aBigRequestIsRoutedDownTheStricterChain() throws Exception {
        staff("3c1", "dev-rt-3c1", "campus_admin");
        staff("3c2", "dev-rt-3c2", "teacher");
        String chains = "/api/v1/campuses/" + CAMPUS + "/workflow-chains";
        String requests = "/api/v1/campuses/" + CAMPUS + "/workflow-requests";
        String routes = "/api/v1/campuses/" + CAMPUS + "/workflow-routes";
        String small = JsonPath.read(create(chains, "dev-rt-3c1", "{\"chainKey\":\"it-rt-small\",\"name\":\"IT Small spend\",\"steps\":[{\"roleKey\":\"campus_admin\",\"label\":\"Office\"}]}"), "$.id");
        String big = JsonPath.read(create(chains, "dev-rt-3c1", "{\"chainKey\":\"it-rt-big\",\"name\":\"IT Big spend\",\"steps\":[{\"roleKey\":\"campus_admin\",\"label\":\"Office\"},{\"roleKey\":\"principal\",\"label\":\"Principal\"}]}"), "$.id");
        for (String c : new String[] {small, big}) {
            mvc.perform(json(post("/api/v1/workflow-chains/" + c + "/publish"), "dev-rt-3c1", "{}")).andExpect(status().isOk());
        }
        String rule = "{\"fromChainKey\":\"it-rt-small\",\"toChainKey\":\"it-rt-big\",\"minAmountPaise\":5000000}";

        // Only those who design chains set rules; both chains must exist; no rule to itself; one rule per amount.
        mvc.perform(json(post(routes), "dev-rt-3c2", rule)).andExpect(status().isNotFound());
        mvc.perform(json(post(routes), "dev-rt-3c1", rule.replace("it-rt-big", "it-rt-small"))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("same_chain"));
        mvc.perform(json(post(routes), "dev-rt-3c1", rule.replace("it-rt-big", "it-rt-nope"))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("unknown_chain"));
        mvc.perform(json(post(routes), "dev-rt-3c1", rule.replace("5000000", "0"))).andExpect(status().isBadRequest());
        String id = JsonPath.read(create(routes, "dev-rt-3c1", rule), "$.id");
        mvc.perform(json(post(routes), "dev-rt-3c1", rule)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("duplicate_threshold"));
        mvc.perform(as(get(routes), "dev-rt-3c1")).andExpect(jsonPath("$[?(@.id=='" + id + "')].minAmountPaise").value(5000000));
        mvc.perform(as(get(routes), "dev-rt-3c2")).andExpect(status().isNotFound());

        // A small request keeps its chain; a request at the threshold is routed (two steps); no amount means no routing.
        String body = "{\"chainId\":\"" + small + "\",\"subject\":\"IT Spend\",\"amountPaise\":4999999}";
        mvc.perform(json(post(requests), "dev-rt-3c2", body)).andExpect(status().isCreated()).andExpect(jsonPath("$.chainName").value("IT Small spend"));
        mvc.perform(json(post(requests), "dev-rt-3c2", body.replace("4999999", "5000000"))).andExpect(status().isCreated())
            .andExpect(jsonPath("$.chainName").value("IT Big spend")).andExpect(jsonPath("$.steps.length()").value(2));
        mvc.perform(json(post(requests), "dev-rt-3c2", body.replace(",\"amountPaise\":4999999", ""))).andExpect(status().isCreated()).andExpect(jsonPath("$.chainName").value("IT Small spend"));

        // Retiring the rule ends routing; it can be retired once.
        mvc.perform(json(post("/api/v1/workflow-routes/" + id + "/retire"), "dev-rt-3c2", "{}")).andExpect(status().isNotFound());
        mvc.perform(json(post("/api/v1/workflow-routes/" + id + "/retire"), "dev-rt-3c1", "{}")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RETIRED"));
        mvc.perform(json(post("/api/v1/workflow-routes/" + id + "/retire"), "dev-rt-3c1", "{}")).andExpect(status().isConflict());
        mvc.perform(json(post(requests), "dev-rt-3c2", body.replace("4999999", "99999999"))).andExpect(status().isCreated()).andExpect(jsonPath("$.chainName").value("IT Small spend"));

        // A rule for a role applies only to people who hold it (B193); the same amount can have a general rule as well.
        String roleRule = "{\"fromChainKey\":\"it-rt-small\",\"toChainKey\":\"it-rt-big\",\"minAmountPaise\":1000000,\"requesterRoleKey\":\"teacher\"}";
        mvc.perform(json(post(routes), "dev-rt-3c1", roleRule.replace("teacher", "Bad Role"))).andExpect(status().isBadRequest());
        String roleId = JsonPath.read(create(routes, "dev-rt-3c1", roleRule), "$.id");
        mvc.perform(json(post(routes), "dev-rt-3c1", roleRule)).andExpect(status().isConflict());
        mvc.perform(as(get(routes), "dev-rt-3c1")).andExpect(jsonPath("$[?(@.id=='" + roleId + "')].requesterRoleKey").value("teacher"));
        String mid = body.replace("4999999", "2000000");
        mvc.perform(json(post(requests), "dev-rt-3c2", mid)).andExpect(status().isCreated()).andExpect(jsonPath("$.chainName").value("IT Big spend"));
        mvc.perform(json(post(requests), "dev-rt-3c1", mid)).andExpect(status().isCreated()).andExpect(jsonPath("$.chainName").value("IT Small spend"));
        mvc.perform(json(post("/api/v1/workflow-routes/" + roleId + "/retire"), "dev-rt-3c1", "{}")).andExpect(status().isOk());
        mvc.perform(json(post(requests), "dev-rt-3c2", mid)).andExpect(status().isCreated()).andExpect(jsonPath("$.chainName").value("IT Small spend"));
    }
}
