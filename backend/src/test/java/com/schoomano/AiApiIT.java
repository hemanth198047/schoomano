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

/** B211: the AI assistant is off until the school turns it on, takes only typed text, and drafts are decided once. */
@org.springframework.context.annotation.Import(AiApiIT.Stub.class)
class AiApiIT extends ApiITSupport {

    @org.springframework.boot.test.context.TestConfiguration
    static class Stub {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        com.schoomano.platform.AiProvider stubAi() {
            return new com.schoomano.platform.AiProvider() {
                @Override
                public boolean configured() {
                    return true;
                }

                @Override
                public java.util.Optional<String> complete(String instruction, String text) {
                    return java.util.Optional.of("DRAFT: " + text);
                }
            };
        }
    }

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
    void assistantIsOffUntilSwitchedOnAndNeverActsOnItsOwn() throws Exception {
        staff("4f7", "dev-ai-4f7", "teacher");
        staff("4f8", "dev-ai-4f8", "front_desk");
        String ask = "{\"kind\":\"NOTICE_DRAFT\",\"text\":\"Sports day moved to Friday\"}";
        mvc.perform(json(post("/api/v1/ai/suggestions"), "dev-ai-4f8", ask)).andExpect(status().isNotFound());
        mvc.perform(json(post("/api/v1/ai/suggestions"), "dev-meera", ask)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/ai/status").header("Authorization", dev("dev-ai-4f7"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.enabled").value(false));
        mvc.perform(json(post("/api/v1/ai/suggestions"), "dev-ai-4f7", ask)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ai_off"));

        ownerUpdate("update config_version set effective_to = '2026-06-01T00:00:00Z' where config_key = 'flag.ai.enabled' and version = 1 and tenant_id = '" + TENANT + "'");
        ownerUpdate("insert into config_version (tenant_id, config_key, scope_level, scope_id, version, value, effective_from, status, change_note, created_by, published_by, published_at) "
            + "values ('" + TENANT + "', 'flag.ai.enabled', 'GROUP', '" + TENANT + "', 2, 'true'::jsonb, '2026-06-01T00:00:00Z', "
            + "'PUBLISHED', 'it', '13000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000001', now())");
        mvc.perform(get("/api/v1/ai/status").header("Authorization", dev("dev-ai-4f7"))).andExpect(jsonPath("$.enabled").value(true));
        mvc.perform(json(post("/api/v1/ai/suggestions"), "dev-ai-4f7", "{\"kind\":\"NOTICE_DRAFT\",\"text\":\"" + "x".repeat(4001) + "\"}"))
            .andExpect(status().isBadRequest());
        String id = JsonPath.read(mvc.perform(json(post("/api/v1/ai/suggestions"), "dev-ai-4f7", ask)).andExpect(status().isCreated())
            .andExpect(jsonPath("$.output").value("DRAFT: Sports day moved to Friday")).andExpect(jsonPath("$.status").value("SUGGESTED"))
            .andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(get("/api/v1/ai/suggestions").header("Authorization", dev("dev-ai-4f7"))).andExpect(jsonPath("$[0].id").value(id));
        mvc.perform(get("/api/v1/ai/suggestions").header("Authorization", dev("dev-ai-4f8"))).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/ai/suggestions/" + id + "/accept").header("Authorization", dev("dev-ai-4f7"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("ACCEPTED"));
        mvc.perform(post("/api/v1/ai/suggestions/" + id + "/discard").header("Authorization", dev("dev-ai-4f7"))).andExpect(status().isConflict());
        String second = JsonPath.read(mvc.perform(json(post("/api/v1/ai/suggestions"), "dev-ai-4f7", ask)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(post("/api/v1/ai/suggestions/" + second + "/discard").header("Authorization", dev("dev-ai-4f7"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("DISCARDED"));
        // Someone else's draft is not theirs to decide.
        staff("4f9", "dev-ai-4f9", "teacher");
        mvc.perform(post("/api/v1/ai/suggestions/" + id + "/discard").header("Authorization", dev("dev-ai-4f9"))).andExpect(status().isNotFound());
    }
}
