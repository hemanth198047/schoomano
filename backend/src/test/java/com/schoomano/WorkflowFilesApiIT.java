package com.schoomano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B202: supporting documents on an approval request: added by the requester while it is open, read by those who may read it. */
class WorkflowFilesApiIT extends ApiITSupport {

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

    static final byte[] PDF = "%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);

    private ResultActions upload(String url, String who, String name, byte[] bytes) throws Exception {
        return mvc.perform(multipart(url).file(new MockMultipartFile("file", name, "application/pdf", bytes)).header("Authorization", dev(who)));
    }

    @Test
    void theRequesterAttachesFilesWhileOpenAndOnlyReadersSeeThem() throws Exception {
        staff("3f3", "dev-wf-3f3", "teacher");
        staff("3f4", "dev-wf-3f4", "principal");
        staff("3f5", "dev-wf-3f5", "teacher");
        String chainId = JsonPath.read(create("/api/v1/campuses/" + CAMPUS + "/workflow-chains", "dev-asha",
            "{\"chainKey\":\"it-wf-files\",\"name\":\"IT Files\",\"steps\":[{\"roleKey\":\"principal\",\"label\":\"Principal\"}]}"), "$.id");
        mvc.perform(json(post("/api/v1/workflow-chains/" + chainId + "/publish"), "dev-asha", "{}")).andExpect(status().isOk());
        String id = JsonPath.read(create("/api/v1/campuses/" + CAMPUS + "/workflow-requests", "dev-wf-3f3",
            "{\"chainId\":\"" + chainId + "\",\"subject\":\"IT Files request\",\"details\":\"With a quote\"}"), "$.id");
        String url = "/api/v1/workflow-requests/" + id + "/files";
        // Without a volume provided by the operator, the filesystem cannot be chosen.
        mvc.perform(json(put("/api/v1/files/storage"), "dev-asha", "{\"backend\":\"FILESYSTEM\"}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("no_volume"));

        // Strangers and other teachers are told nothing; the approver may read but not add; the requester adds.
        upload(url, "dev-wf-3f5", "quote.pdf", PDF).andExpect(status().isNotFound());
        upload(url, "dev-meera", "quote.pdf", PDF).andExpect(status().isNotFound());
        upload(url, "dev-wf-3f4", "quote.pdf", PDF).andExpect(status().isNotFound());
        upload(url, "dev-wf-3f3", "notes.txt", "plain text".getBytes(java.nio.charset.StandardCharsets.UTF_8)).andExpect(status().isBadRequest());
        String file = JsonPath.read(upload(url, "dev-wf-3f3", "quote.pdf", PDF).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$[0].id");
        mvc.perform(as(get(url), "dev-wf-3f4")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(as(get(url), "dev-wf-3f5")).andExpect(status().isNotFound());
        mvc.perform(as(get(url + "/" + file), "dev-wf-3f4")).andExpect(status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("X-Content-Type-Options", "nosniff"));
        mvc.perform(as(get(url + "/" + file), "dev-meera")).andExpect(status().isNotFound());

        // Once decided, no more files, but they stay readable.
        mvc.perform(json(post("/api/v1/workflow-requests/" + id + "/decision"), "dev-wf-3f4", "{\"decision\":\"APPROVED\"}")).andExpect(status().isOk());
        upload(url, "dev-wf-3f3", "late.pdf", (new String(PDF, java.nio.charset.StandardCharsets.ISO_8859_1) + "2").getBytes(java.nio.charset.StandardCharsets.ISO_8859_1))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("request_closed"));
        mvc.perform(as(get(url), "dev-wf-3f3")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
    }
}
