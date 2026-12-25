package com.schoomano;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B163: files kept with an admission application and with homework, by the people who may and for the people who may see them. */
class AttachmentApiIT extends ApiITSupport {

    static final String YEAR = "15000000-0000-4000-8000-000000000001";
    static final byte[] PDF = "%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF".getBytes(StandardCharsets.ISO_8859_1);

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private ResultActions upload(String url, String who, String name, byte[] bytes) throws Exception {
        return mvc.perform(multipart(url).file(new MockMultipartFile("file", name, "application/pdf", bytes)).header("Authorization", dev(who)));
    }

    @Test
    void admissionDocumentsAreKeptForTheOffice() throws Exception {
        String grade = ownerString("select g.id from grade_level g join programme p on p.id = g.programme_id where p.code = 'CBSE-K12' and g.code = 'G10'");
        String app = JsonPath.read(mvc.perform(json(post("/api/v1/academic-years/" + YEAR + "/admissions"), "dev-asha", """
            {"gradeLevelId":"%s","childGivenName":"Attach","childFamilyName":"Child","guardianGivenName":"Parent","guardianMobile":"9845077792","source":"WALK_IN"}"""
            .formatted(grade))).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        String url = "/api/v1/admissions/" + app + "/files";
        try {
            upload(url, "dev-ravi", "birth.pdf", PDF).andExpect(status().isNotFound());
            upload(url, "dev-meera", "birth.pdf", PDF).andExpect(status().isNotFound());
            upload(url, "dev-asha", "notes.txt", "plain text".getBytes(StandardCharsets.UTF_8)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("unsupported_file"));
            String id = JsonPath.read(upload(url, "dev-asha", "birth certificate.pdf", PDF).andExpect(status().isCreated())
                .andExpect(jsonPath("$", hasSize(1))).andReturn().getResponse().getContentAsString(), "$[0].id");
            mvc.perform(get(url).header("Authorization", dev("dev-ravi"))).andExpect(status().isNotFound());
            mvc.perform(get(url + "/" + id).header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
            mvc.perform(get(url).header("Authorization", dev("dev-asha"))).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)));
            mvc.perform(get(url + "/" + id).header("Authorization", dev("dev-asha"))).andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment")))
                .andExpect(content().bytes(PDF));
            for (int i = 2; i <= 5; i++) {
                upload(url, "dev-asha", "page" + i + ".pdf", (new String(PDF, StandardCharsets.ISO_8859_1) + i).getBytes(StandardCharsets.ISO_8859_1)).andExpect(status().isCreated());
            }
            upload(url, "dev-asha", "page6.pdf", (new String(PDF, StandardCharsets.ISO_8859_1) + 6).getBytes(StandardCharsets.ISO_8859_1))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("too_many_files"));
        } finally {
            ownerUpdate("""
                alter table attachment disable trigger attachment_check;
                alter table admission_event disable trigger admission_event_no_change;
                alter table admission_application disable trigger admission_guard_check;
                delete from attachment where owner_id = '%1$s';
                delete from admission_event where application_id = '%1$s';
                delete from admission_application where id = '%1$s';
                alter table admission_application enable trigger admission_guard_check;
                alter table admission_event enable trigger admission_event_no_change;
                alter table attachment enable trigger attachment_check;
                """.formatted(app));
        }
    }

    @Test
    void homeworkWorksheetsReachTheClassAndItsGuardians() throws Exception {
        String sec = ownerString("select md5('section-CBSE-K12-5-A')::uuid");
        String sci = ownerString("select s.id from subject s join programme p on p.id = s.programme_id where p.code = 'CBSE-K12' and s.code = 'SCI'");
        String due = ownerString("select (current_date + 3)::text");
        String hw = JsonPath.read(mvc.perform(json(post("/api/v1/sections/" + sec + "/homework"), "dev-ravi",
            "{\"subjectId\":\"" + sci + "\",\"title\":\"ZZ worksheet homework\",\"dueOn\":\"" + due + "\"}")).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString(), "$.id");
        String url = "/api/v1/homework/" + hw + "/files";
        try {
            upload(url, "dev-meera", "sheet.pdf", PDF).andExpect(status().isNotFound());
            String id = JsonPath.read(upload(url, "dev-ravi", "sheet.pdf", PDF).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$[0].id");
            mvc.perform(get(url + "/" + id).header("Authorization", dev("dev-ravi"))).andExpect(status().isOk());
            mvc.perform(get(url).header("Authorization", dev("dev-ravi"))).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)));
            mvc.perform(get(url + "/" + id).header("Authorization", dev("dev-meera"))).andExpect(status().isOk()).andExpect(content().bytes(PDF));
            mvc.perform(get(url).header("Authorization", dev("dev-other"))).andExpect(status().isNotFound());
        } finally {
            ownerUpdate("""
                alter table attachment disable trigger attachment_check;
                delete from attachment where owner_id = '%1$s';
                alter table attachment enable trigger attachment_check;
                update homework set status = 'CANCELLED' where id = '%1$s';
                """.formatted(hw));
        }
    }

    @Test
    void aChildsWorkIsAddedByTheGuardianOrTeacherAndSeenOnlyByThoseWhoReadTheChild() throws Exception {
        String sec = ownerString("select md5('section-CBSE-K12-5-A')::uuid");
        String sci = ownerString("select s.id from subject s join programme p on p.id = s.programme_id where p.code = 'CBSE-K12' and s.code = 'SCI'");
        String due = ownerString("select (current_date + 3)::text");
        String anaya = "13000000-0000-4000-8000-000000000020";
        String hw = JsonPath.read(mvc.perform(json(post("/api/v1/sections/" + sec + "/homework"), "dev-ravi",
            "{\"subjectId\":\"" + sci + "\",\"title\":\"ZZ child work homework\",\"dueOn\":\"" + due + "\"}")).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString(), "$.id");
        String url = "/api/v1/students/" + anaya + "/homework/" + hw + "/work";
        try {
            upload(url, "dev-other", "page.pdf", PDF).andExpect(status().isNotFound());
            upload(url, "dev-karan", "page.pdf", PDF).andExpect(status().isNotFound());
            String id = JsonPath.read(upload(url, "dev-meera", "page.pdf", PDF).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$[0].id");
            mvc.perform(get(url + "/" + id).header("Authorization", dev("dev-meera"))).andExpect(status().isOk()).andExpect(content().bytes(PDF));
            mvc.perform(get(url + "/" + id).header("Authorization", dev("dev-ravi"))).andExpect(status().isOk());
            mvc.perform(get(url).header("Authorization", dev("dev-other"))).andExpect(status().isNotFound());
            mvc.perform(get(url + "/" + id).header("Authorization", dev("dev-other"))).andExpect(status().isNotFound());
            // A guardian whose link gives notices only cannot list or fetch the child's work, even with its address.
            mvc.perform(get(url).header("Authorization", dev("dev-karan"))).andExpect(status().isNotFound());
            mvc.perform(get(url + "/" + id).header("Authorization", dev("dev-karan"))).andExpect(status().isNotFound());
            upload(url, "dev-ravi", "page2.pdf", (new String(PDF, java.nio.charset.StandardCharsets.ISO_8859_1) + "2").getBytes(java.nio.charset.StandardCharsets.ISO_8859_1))
                .andExpect(status().isCreated());
            mvc.perform(get(url).header("Authorization", dev("dev-meera"))).andExpect(jsonPath("$.length()").value(2));
            // A child who is not in the class has no work to add.
            upload("/api/v1/students/13000000-0000-4000-8000-000000000021/homework/" + hw + "/work", "dev-ravi", "x.pdf", PDF).andExpect(status().is4xxClientError());
        } finally {
            ownerUpdate("""
                alter table attachment disable trigger attachment_check;
                delete from attachment where kind = 'STUDENT_WORK' and owner_id in (select id from student_work where homework_id = '%1$s');
                alter table attachment enable trigger attachment_check;
                update homework set status = 'CANCELLED' where id = '%1$s';
                """.formatted(hw));
        }
    }

    @Test
    void noticeFilesReachTheSenderAndThoseItWasSentTo() throws Exception {
        String campus = "12000000-0000-4000-8000-000000000001";
        String notice = JsonPath.read(mvc.perform(json(post("/api/v1/campuses/" + campus + "/notices"), "dev-asha",
            "{\"title\":\"ZZ file notice\",\"body\":\"Circular attached\",\"familyOfStudentId\":\"13000000-0000-4000-8000-000000000020\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        String url = "/api/v1/notices/" + notice + "/files";
        upload(url, "dev-ravi", "circular.pdf", PDF).andExpect(status().isNotFound());
        upload(url, "dev-meera", "circular.pdf", PDF).andExpect(status().isNotFound());
        String id = JsonPath.read(upload(url, "dev-asha", "circular.pdf", PDF).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$[0].id");
        mvc.perform(get(url + "/" + id).header("Authorization", dev("dev-meera"))).andExpect(status().isOk()).andExpect(content().bytes(PDF));
        mvc.perform(get(url + "/" + id).header("Authorization", dev("dev-asha"))).andExpect(status().isOk());
        mvc.perform(get(url).header("Authorization", dev("dev-asha"))).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)));
        mvc.perform(get(url).header("Authorization", dev("dev-other"))).andExpect(status().isNotFound());
        mvc.perform(get(url).header("Authorization", dev("dev-farah"))).andExpect(status().isNotFound());
        mvc.perform(get(url + "/" + id).header("Authorization", dev("dev-farah"))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/notices/mine").header("Authorization", dev("dev-meera")))
            .andExpect(jsonPath("$[?(@.title=='ZZ file notice')].fileCount").value(org.hamcrest.Matchers.hasItem(1)));
    }

    @Test
    void filesWaitWithAScheduledNoticeAndGoOutWithIt() throws Exception {
        String campus = "12000000-0000-4000-8000-000000000001";
        String when = java.time.OffsetDateTime.now().plusHours(3).toString();
        String sched = JsonPath.read(mvc.perform(json(post("/api/v1/campuses/" + campus + "/notices"), "dev-asha",
            "{\"title\":\"ZZ timed notice\",\"body\":\"Form attached\",\"familyOfStudentId\":\"13000000-0000-4000-8000-000000000020\",\"sendAt\":\"" + when + "\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        String url = "/api/v1/notices/scheduled/" + sched + "/files";
        try {
            upload(url, "dev-meera", "form.pdf", PDF).andExpect(status().isNotFound());
            String sfile = JsonPath.read(upload(url, "dev-asha", "form.pdf", PDF).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$[0].id");
            mvc.perform(get(url).header("Authorization", dev("dev-asha"))).andExpect(status().isOk()).andExpect(jsonPath("$", org.hamcrest.Matchers.hasSize(1)));
            mvc.perform(get(url + "/" + sfile).header("Authorization", dev("dev-asha"))).andExpect(status().isOk()).andExpect(content().bytes(PDF));
            mvc.perform(get(url + "/" + sfile).header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
            mvc.perform(get(url).header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
            ownerUpdate("alter table notice_scheduled disable trigger notice_scheduled_check; "
                + "update notice_scheduled set send_at = now() - interval '1 minute' where id = '" + sched + "'; "
                + "alter table notice_scheduled enable trigger notice_scheduled_check; select notice_release_due(10)");
            mvc.perform(get("/api/v1/notices/mine").header("Authorization", dev("dev-meera")))
                .andExpect(jsonPath("$[?(@.title=='ZZ timed notice')].fileCount").value(org.hamcrest.Matchers.hasItem(1)));
            upload(url, "dev-asha", "late.pdf", PDF).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("already_settled"));
        } finally {
            ownerUpdate("alter table notice_scheduled disable trigger notice_scheduled_check; "
                + "delete from attachment where kind = 'NOTICE_SCHEDULED' and owner_id = '" + sched + "'; "
                + "delete from notice_scheduled where id = '" + sched + "'; "
                + "alter table notice_scheduled enable trigger notice_scheduled_check");
        }
    }
}
