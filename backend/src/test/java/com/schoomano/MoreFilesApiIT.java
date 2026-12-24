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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B204: files on safeguarding reports and leave requests are seen only by those who may already read the record. */
class MoreFilesApiIT extends ApiITSupport {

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
    void safeguardingFilesFollowTheReportAndLeavePapersFollowTheRequest() throws Exception {
        // Safeguarding: whoever may not read the report may not see, add or fetch its files.
        String url = "/api/v1/students/" + ANAYA + "/safeguarding-reports";
        String report = JsonPath.read(create(url, "dev-ravi", "{\"category\":\"PHYSICAL\",\"severity\":\"LOW\",\"description\":\"Seems tired and quiet this week\"}"), "$.id");
        String files = "/api/v1/safeguarding-reports/" + report + "/files";
        for (String who : new String[] {"dev-ravi", "dev-asha", "dev-meera", "dev-other"}) {
            upload(files, who, "scan.pdf", PDF).andExpect(status().isNotFound());
            mvc.perform(as(get(files), who)).andExpect(status().isNotFound());
        }
        String file = JsonPath.read(upload(files, "dev-farah", "scan.pdf", PDF).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$[0].id");
        mvc.perform(as(get(files + "/" + file), "dev-farah")).andExpect(status().isOk());
        mvc.perform(as(get(files), "dev-farah")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        for (String who : new String[] {"dev-ravi", "dev-asha", "dev-meera"}) {
            mvc.perform(as(get(files + "/" + file), who)).andExpect(status().isNotFound());
        }
        mvc.perform(json(post("/api/v1/safeguarding-reports/" + report + "/actions"), "dev-farah", "{\"toStatus\":\"TRIAGED\",\"note\":\"Spoke with the class teacher\"}")).andExpect(status().isOk());
        mvc.perform(json(post("/api/v1/safeguarding-reports/" + report + "/actions"), "dev-farah", "{\"toStatus\":\"UNDER_REVIEW\"}")).andExpect(status().isOk());
        mvc.perform(json(post("/api/v1/safeguarding-reports/" + report + "/actions"), "dev-farah", "{\"toStatus\":\"CLOSED\",\"note\":\"Nothing further to do here\"}")).andExpect(status().isOk());
        upload(files, "dev-farah", "later.pdf", (new String(PDF, java.nio.charset.StandardCharsets.ISO_8859_1) + "2").getBytes(java.nio.charset.StandardCharsets.ISO_8859_1))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("report_closed"));

        // Leave: the person, HR and approvers read; colleagues do not; only the person adds, and only while waiting.
        staff("4d3", "dev-mf-4d3", "campus_admin");
        staff("4d4", "dev-mf-4d4", "teacher");
        staff("4d5", "dev-mf-4d5", "teacher");
        mvc.perform(json(put("/api/v1/campuses/" + CAMPUS + "/staff/13000000-0000-4000-8000-0000000004d4"), "dev-mf-4d3",
            "{\"employeeNo\":\"E-IT-4D4\",\"designation\":\"Teacher\",\"employmentType\":\"FULL_TIME\",\"joinedOn\":\"2020-04-01\"}")).andExpect(status().isOk());
        mvc.perform(json(put("/api/v1/academic-years/" + YEAR + "/leave-allowances"), "dev-mf-4d3", "{\"leaveType\":\"CASUAL\",\"days\":4}")).andExpect(status().isOk());
        String leave = JsonPath.read(create("/api/v1/academic-years/" + YEAR + "/leave-requests", "dev-mf-4d4",
            "{\"leaveType\":\"CASUAL\",\"fromDate\":\"2027-02-15\",\"toDate\":\"2027-02-15\"}"), "$.id");
        String papers = "/api/v1/leave-requests/" + leave + "/files";
        upload(papers, "dev-mf-4d5", "note.pdf", PDF).andExpect(status().isNotFound());
        upload(papers, "dev-mf-4d3", "note.pdf", PDF).andExpect(status().isNotFound());
        String paper = JsonPath.read(upload(papers, "dev-mf-4d4", "note.pdf", PDF).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$[0].id");
        mvc.perform(as(get(papers), "dev-mf-4d3")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(as(get(papers + "/" + paper), "dev-mf-4d3")).andExpect(status().isOk());
        mvc.perform(as(get(papers), "dev-mf-4d5")).andExpect(status().isNotFound());
        mvc.perform(as(get(papers + "/" + paper), "dev-meera")).andExpect(status().isNotFound());
        mvc.perform(json(post("/api/v1/leave-requests/" + leave + "/decision"), "dev-mf-4d4", "{\"decision\":\"CANCEL\"}")).andExpect(status().isOk());
        upload(papers, "dev-mf-4d4", "late.pdf", (new String(PDF, java.nio.charset.StandardCharsets.ISO_8859_1) + "3").getBytes(java.nio.charset.StandardCharsets.ISO_8859_1))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("not_pending"));
    }
}
