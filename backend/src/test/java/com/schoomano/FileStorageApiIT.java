package com.schoomano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B205: a school can keep new files on a mounted volume; old files stay where they were, and a changed file is refused. */
@TestPropertySource(properties = "schoomano.files.root=${java.io.tmpdir}/schoomano-files-it")
class FileStorageApiIT extends ApiITSupport {

    static {
        new java.io.File(System.getProperty("java.io.tmpdir"), "schoomano-files-it").mkdirs();
    }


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
    void filesGoWhereTheSchoolChoseAndAreCheckedWhenReadBack() throws Exception {
        staff("4e1", "dev-fs-4e1", "teacher");
        staff("4e2", "dev-fs-4e2", "principal");
        String chainId = JsonPath.read(create("/api/v1/campuses/" + CAMPUS + "/workflow-chains", "dev-asha",
            "{\"chainKey\":\"it-fs-files\",\"name\":\"IT Storage\",\"steps\":[{\"roleKey\":\"principal\",\"label\":\"Principal\"}]}"), "$.id");
        mvc.perform(json(post("/api/v1/workflow-chains/" + chainId + "/publish"), "dev-asha", "{}")).andExpect(status().isOk());
        String id = JsonPath.read(create("/api/v1/campuses/" + CAMPUS + "/workflow-requests", "dev-fs-4e1",
            "{\"chainId\":\"" + chainId + "\",\"subject\":\"IT Storage request\",\"details\":\"Files\"}"), "$.id");
        String url = "/api/v1/workflow-requests/" + id + "/files";
        String storage = "/api/v1/files/storage";

        mvc.perform(as(get(storage), "dev-fs-4e1")).andExpect(status().isNotFound());
        mvc.perform(json(put(storage), "dev-fs-4e1", "{\"backend\":\"FILESYSTEM\"}")).andExpect(status().isNotFound());
        mvc.perform(as(get(storage), "dev-asha")).andExpect(status().isOk()).andExpect(jsonPath("$.backend").value("DATABASE")).andExpect(jsonPath("$.filesystemAvailable").value(true));
        String inDb = JsonPath.read(upload(url, "dev-fs-4e1", "first.pdf", PDF).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$[0].id");

        mvc.perform(json(put(storage), "dev-asha", "{\"backend\":\"FILESYSTEM\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.backend").value("FILESYSTEM"));
        byte[] second = (new String(PDF, java.nio.charset.StandardCharsets.ISO_8859_1) + "2").getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        String onDisk = JsonPath.read(upload(url, "dev-fs-4e1", "second.pdf", second).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$[1].id");
        assertEquals(1, ownerCount("select count(*) from attachment where id = '" + onDisk + "' and content is null and storage_key is not null"));
        assertEquals(1, ownerCount("select count(*) from attachment where id = '" + inDb + "' and content is not null"));
        byte[] got = mvc.perform(as(get(url + "/" + onDisk), "dev-fs-4e2")).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        org.junit.jupiter.api.Assertions.assertArrayEquals(second, got);
        mvc.perform(as(get(url + "/" + inDb), "dev-fs-4e2")).andExpect(status().isOk());
        mvc.perform(as(get(url + "/" + onDisk), "dev-meera")).andExpect(status().isNotFound());

        // A file changed on the volume is refused, not served.
        String key = ownerString("select storage_key from attachment where id = '" + onDisk + "'");
        java.nio.file.Path p = java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "schoomano-files-it", key);
        java.nio.file.Files.write(p, "tampered".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        mvc.perform(as(get(url + "/" + onDisk), "dev-fs-4e2")).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("file_unavailable"));

        // An older module (student documents) follows the same choice; removing the document removes its file from the volume.
        String docs = "/api/v1/students/" + ANAYA + "/documents";
        String doc = JsonPath.read(mvc.perform(multipart(docs).file(new MockMultipartFile("file", "cert.pdf", "application/pdf", PDF)).param("kind", "OTHER")
            .header("Authorization", dev("dev-asha"))).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        String docKey = ownerString("select storage_key from student_document_content where document_id = '" + doc + "'");
        java.nio.file.Path docPath = java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "schoomano-files-it", docKey);
        assertEquals(true, java.nio.file.Files.exists(docPath));
        org.junit.jupiter.api.Assertions.assertArrayEquals(PDF, mvc.perform(as(get(docs + "/" + doc + "/content"), "dev-asha")).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        mvc.perform(post(docs + "/" + doc + "/remove").header("Authorization", dev("dev-asha")).contentType(MediaType.APPLICATION_JSON)
            .content("{\"reason\":\"Uploaded for the wrong child\"}")).andExpect(status().isOk());
        assertEquals(false, java.nio.file.Files.exists(docPath));

        // Switching back leaves the files where they are.
        mvc.perform(json(put(storage), "dev-asha", "{\"backend\":\"DATABASE\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.backend").value("DATABASE"))
            .andExpect(jsonPath("$.filesystemFiles").value(1));
        mvc.perform(as(get(url + "/" + inDb), "dev-fs-4e2")).andExpect(status().isOk());
    }
}
