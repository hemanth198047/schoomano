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

/** B196: triggers open approval requests for overdue compliance items. */
class WorkflowTriggerApiIT extends ApiITSupport {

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


    @org.springframework.beans.factory.annotation.Autowired
    com.schoomano.api.WorkflowTriggerJob job;

    @Test
    void anOverdueComplianceItemOpensOneRequest() throws Exception {
        staff("3e1", "dev-wt-3e1", "campus_admin");
        staff("3e2", "dev-wt-3e2", "principal");
        staff("3e3", "dev-wt-3e3", "teacher");
        String chains = "/api/v1/campuses/" + CAMPUS + "/workflow-chains";
        String triggers = "/api/v1/campuses/" + CAMPUS + "/workflow-triggers";
        String requests = "/api/v1/campuses/" + CAMPUS + "/workflow-requests";
        String chain = JsonPath.read(mvc.perform(json(post(chains), "dev-wt-3e1", "{\"chainKey\":\"it-trig-chain\",\"name\":\"IT Trigger chain\",\"steps\":[{\"roleKey\":\"principal\",\"label\":\"Principal\"}]}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(json(post("/api/v1/workflow-chains/" + chain + "/publish"), "dev-wt-3e1", "{}")).andExpect(status().isOk());
        ownerUpdate("""
            insert into compliance_item (tenant_id, campus_id, title, category, owner_name, next_due_on, created_by)
            values ('%s', '%s', 'IT Trigger drill', 'FIRE_SAFETY', 'Asha', current_date - 2, '13000000-0000-4000-8000-0000000003e1')
            on conflict do nothing""".formatted(TENANT, CAMPUS));
        try {
            String body = "{\"event\":\"COMPLIANCE_OVERDUE\",\"chainKey\":\"it-trig-chain\"}";
            mvc.perform(json(post(triggers), "dev-wt-3e3", body)).andExpect(status().isNotFound());
            mvc.perform(json(post(triggers), "dev-wt-3e1", body.replace("it-trig-chain", "it-nope-chain"))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("unknown_chain"));
            mvc.perform(json(post(triggers), "dev-wt-3e1", body.replace("COMPLIANCE_OVERDUE", "SOMETHING"))).andExpect(status().isBadRequest());
            String id = JsonPath.read(mvc.perform(json(post(triggers), "dev-wt-3e1", body)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
            mvc.perform(json(post(triggers), "dev-wt-3e1", body)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("duplicate_trigger"));
            mvc.perform(as(get(triggers), "dev-wt-3e1")).andExpect(jsonPath("$[?(@.id=='" + id + "')].event").value("COMPLIANCE_OVERDUE"));
            mvc.perform(as(get(triggers), "dev-wt-3e3")).andExpect(status().isNotFound());

            org.junit.jupiter.api.Assertions.assertTrue(job.runOnce() >= 1);
            assertEquals(1, ownerCount("select count(*) from workflow_request where subject = 'Overdue: IT Trigger drill'"));
            job.runOnce();
            assertEquals(1, ownerCount("select count(*) from workflow_request where subject = 'Overdue: IT Trigger drill'"), "opened once, not every pass");
            mvc.perform(as(get(requests + "?view=inbox"), "dev-wt-3e2")).andExpect(jsonPath("$[?(@.subject=='Overdue: IT Trigger drill')].requester").isNotEmpty());

            mvc.perform(json(post("/api/v1/workflow-triggers/" + id + "/retire"), "dev-wt-3e3", "{}")).andExpect(status().isNotFound());
            mvc.perform(json(post("/api/v1/workflow-triggers/" + id + "/retire"), "dev-wt-3e1", "{}")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RETIRED"));
            mvc.perform(json(post("/api/v1/workflow-triggers/" + id + "/retire"), "dev-wt-3e1", "{}")).andExpect(status().isConflict());
        } finally {
            ownerUpdate("update compliance_item set next_due_on = '2099-01-01' where title = 'IT Trigger drill'");
        }
    }
}
