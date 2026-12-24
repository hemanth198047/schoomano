package com.schoomano;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B13: syllabus, coverage and homework. Works on Grade 5 A (CBSE) with Anaya's guardian (Meera) as the reader. */
class LearningApiIT extends ApiITSupport {

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    /** Passes when the path finds nothing, or only nulls (the server may leave a missing value out or send null). */
    private static org.springframework.test.web.servlet.ResultMatcher noValue(String path) {
        return result -> {
            Object found = JsonPath.read(result.getResponse().getContentAsString(), path);
            org.junit.jupiter.api.Assertions.assertTrue(found instanceof java.util.List<?> l && l.stream().allMatch(java.util.Objects::isNull), path + " had " + found);
        };
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, String who) {
        return b.header("Authorization", dev(who));
    }

    @Test
    void syllabusCoverageAndHomework() throws Exception {
        String grade = ownerString("select g.id from grade_level g join programme p on p.id = g.programme_id where p.code = 'CBSE-K12' and g.code = 'G5'");
        String sec = ownerString("select md5('section-CBSE-K12-5-A')::uuid");
        String sci = ownerString("select s.id from subject s join programme p on p.id = s.programme_id where p.code = 'CBSE-K12' and s.code = 'SCI'");
        String stateEng = ownerString("select s.id from subject s join programme p on p.id = s.programme_id where p.code = 'STATE-K10' and s.code = 'ENG'");
        String syllabus = "/api/v1/grade-levels/" + grade + "/curriculum";

        // Syllabus: administrators write it, teachers can read it, a subject of another programme is refused.
        String unit1 = JsonPath.read(mvc.perform(json(post(syllabus), "dev-asha", "{\"subjectId\":\"" + sci + "\",\"title\":\"Plants and seeds\",\"outcomes\":\"Name the parts of a plant\"}"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.ordinal").value(1)).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(json(post(syllabus), "dev-asha", "{\"subjectId\":\"" + sci + "\",\"title\":\"Water cycle\"}"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.ordinal").value(2));
        mvc.perform(json(post(syllabus), "dev-asha", "{\"subjectId\":\"" + stateEng + "\",\"title\":\"Wrong programme\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(syllabus), "dev-ravi", "{\"subjectId\":\"" + sci + "\",\"title\":\"Teacher edit\"}")).andExpect(status().isForbidden());
        mvc.perform(as(get(syllabus + "?subjectId=" + sci), "dev-ravi")).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(2)));
        mvc.perform(as(get(syllabus), "dev-meera")).andExpect(status().isNotFound());

        // Coverage: a teacher marks a unit once; the percentage follows.
        String cov = "/api/v1/sections/" + sec + "/coverage";
        mvc.perform(as(get(cov + "?subjectId=" + sci), "dev-ravi")).andExpect(jsonPath("$.total").value(2)).andExpect(jsonPath("$.covered").value(0));
        mvc.perform(json(post(cov), "dev-ravi", "{\"unitId\":\"" + unit1 + "\"}")).andExpect(status().isCreated());
        mvc.perform(json(post(cov), "dev-ravi", "{\"unitId\":\"" + unit1 + "\"}")).andExpect(status().isConflict());
        mvc.perform(json(post(cov), "dev-asha", "{\"unitId\":\"" + unit1 + "\",\"coveredOn\":\"2999-01-01\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(cov), "dev-meera", "{\"unitId\":\"" + unit1 + "\"}")).andExpect(status().isNotFound());
        mvc.perform(as(get(cov + "?subjectId=" + sci), "dev-ravi")).andExpect(jsonPath("$.covered").value(1))
            .andExpect(jsonPath("$.units[0].coveredOn").isNotEmpty()).andExpect(jsonPath("$.units[1].coveredOn").doesNotExist());

        // Homework: set by a teacher, seen by the guardian who may view academics, not by one who may not.
        String hw = "/api/v1/sections/" + sec + "/homework";
        String due = ownerString("select (current_date + 3)::text");
        mvc.perform(json(post(hw), "dev-ravi", "{\"subjectId\":\"" + stateEng + "\",\"title\":\"Wrong subject\",\"dueOn\":\"" + due + "\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(hw), "dev-ravi", "{\"subjectId\":\"" + sci + "\",\"title\":\"Late\",\"dueOn\":\"2020-01-01\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(hw), "dev-meera", "{\"subjectId\":\"" + sci + "\",\"title\":\"Nope\",\"dueOn\":\"" + due + "\"}")).andExpect(status().isNotFound());
        String h1 = JsonPath.read(mvc.perform(json(post(hw), "dev-ravi", "{\"subjectId\":\"" + sci + "\",\"title\":\"Draw a plant\",\"instructions\":\"Label five parts\",\"dueOn\":\"" + due + "\"}"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("ACTIVE")).andReturn().getResponse().getContentAsString(), "$.id");
        String anaya = "/api/v1/students/13000000-0000-4000-8000-000000000020/homework";
        mvc.perform(as(get(anaya), "dev-meera")).andExpect(status().isOk()).andExpect(jsonPath("$[?(@.title=='Draw a plant')]", hasSize(1)));
        mvc.perform(as(get(anaya), "dev-karan")).andExpect(status().isNotFound());
        mvc.perform(as(get(hw), "dev-ravi")).andExpect(status().isOk()).andExpect(jsonPath("$[?(@.title=='Draw a plant')]", hasSize(1)));

        // Cancelling hides it from parents and is recorded; a guardian cannot cancel it.
        mvc.perform(as(post("/api/v1/homework/" + h1 + "/cancel"), "dev-meera")).andExpect(status().isNotFound());
        mvc.perform(as(post("/api/v1/homework/" + h1 + "/cancel"), "dev-ravi")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        mvc.perform(as(get(anaya), "dev-meera")).andExpect(jsonPath("$[?(@.title=='Draw a plant')]", hasSize(0)));
        org.junit.jupiter.api.Assertions.assertEquals(1, ownerCount("select count(*) from audit_event where action = 'homework.cancelled' and resource_id = '" + h1 + "'"));
    }

    @Test
    void unitsAreEditedMovedAndRemovedUnlessCovered() throws Exception {
        String grade = ownerString("select g.id from grade_level g join programme p on p.id = g.programme_id where p.code = 'CBSE-K12' and g.code = 'G6'");
        String eng = ownerString("select s.id from subject s join programme p on p.id = s.programme_id where p.code = 'CBSE-K12' and s.code = 'ENG'");
        String sec = ownerString("select md5('section-CBSE-K12-6-A')::uuid");
        String syllabus = "/api/v1/grade-levels/" + grade + "/curriculum";
        String a = null;
        String b = null;
        String c = null;
        try {
            a = unit(syllabus, eng, "IT Edit A");
            b = unit(syllabus, eng, "IT Edit B");
            c = unit(syllabus, eng, "IT Edit C");

            // Edit: curriculum managers only; a teacher is refused, a guardian is told nothing, a blank title is invalid.
            String change = "{\"title\":\"IT Edit A renamed\",\"outcomes\":\"Read aloud\"}";
            mvc.perform(json(patch("/api/v1/curriculum-units/" + a), "dev-ravi", change)).andExpect(status().isForbidden());
            mvc.perform(json(patch("/api/v1/curriculum-units/" + a), "dev-meera", change)).andExpect(status().isNotFound());
            mvc.perform(json(patch("/api/v1/curriculum-units/" + a), "dev-asha", "{\"title\":\" \"}")).andExpect(status().isBadRequest());
            mvc.perform(json(patch("/api/v1/curriculum-units/" + a), "dev-asha", change)).andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("IT Edit A renamed")).andExpect(jsonPath("$.outcomes").value("Read aloud"));

            // Move: B goes above A; moving the top unit up again changes nothing; a bad direction is refused.
            mvc.perform(json(post("/api/v1/curriculum-units/" + b + "/move"), "dev-ravi", "{\"direction\":\"UP\"}")).andExpect(status().isForbidden());
            mvc.perform(json(post("/api/v1/curriculum-units/" + b + "/move"), "dev-asha", "{\"direction\":\"SIDEWAYS\"}")).andExpect(status().isBadRequest());
            mvc.perform(json(post("/api/v1/curriculum-units/" + b + "/move"), "dev-asha", "{\"direction\":\"UP\"}")).andExpect(status().isOk());
            org.junit.jupiter.api.Assertions.assertEquals(1, ownerCount("select count(*) from curriculum_unit where id = '" + b + "' and ordinal < (select ordinal from curriculum_unit where id = '" + a + "')"));
            mvc.perform(json(post("/api/v1/curriculum-units/" + b + "/move"), "dev-asha", "{\"direction\":\"UP\"}")).andExpect(status().isOk());
            org.junit.jupiter.api.Assertions.assertEquals(1, ownerCount("select count(*) from curriculum_unit where id = '" + b + "' and ordinal < (select ordinal from curriculum_unit where id = '" + a + "')"));
            mvc.perform(json(post("/api/v1/curriculum-units/" + b + "/move"), "dev-asha", "{\"direction\":\"DOWN\"}")).andExpect(status().isOk());
            org.junit.jupiter.api.Assertions.assertEquals(1, ownerCount("select count(*) from curriculum_unit where id = '" + a + "' and ordinal < (select ordinal from curriculum_unit where id = '" + b + "')"));

            // Remove: a covered unit stays; an uncovered one goes, once.
            mvc.perform(json(post("/api/v1/sections/" + sec + "/coverage"), "dev-asha", "{\"unitId\":\"" + c + "\"}")).andExpect(status().isCreated());
            mvc.perform(as(delete("/api/v1/curriculum-units/" + c), "dev-ravi")).andExpect(status().isForbidden());
            mvc.perform(as(delete("/api/v1/curriculum-units/" + c), "dev-asha")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("unit_covered"));
            mvc.perform(as(delete("/api/v1/curriculum-units/" + b), "dev-asha")).andExpect(status().isOk());
            mvc.perform(as(delete("/api/v1/curriculum-units/" + b), "dev-asha")).andExpect(status().isNotFound());
            org.junit.jupiter.api.Assertions.assertEquals(1, ownerCount("select count(*) from audit_event where action = 'curriculum.unit_removed' and resource_id = '" + b + "'"));
            org.junit.jupiter.api.Assertions.assertEquals(1, ownerCount("select count(*) from audit_event where action = 'curriculum.unit_changed' and resource_id = '" + a + "'"));
        } finally {
            ownerUpdate("alter table unit_coverage disable trigger unit_coverage_no_change;"
                + "delete from unit_coverage where unit_id in (select id from curriculum_unit where title like 'IT Edit %');"
                + "alter table unit_coverage enable trigger unit_coverage_no_change;"
                + "delete from curriculum_unit where title like 'IT Edit %';");
        }
    }

    private String unit(String syllabus, String subject, String title) throws Exception {
        return JsonPath.read(mvc.perform(json(post(syllabus), "dev-asha", "{\"subjectId\":\"" + subject + "\",\"title\":\"" + title + "\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
    }

    @Test
    void teachersRecordWhatEachChildDidAndParentsAcknowledge() throws Exception {
        String sec = ownerString("select md5('section-CBSE-K12-5-A')::uuid");
        String sci = ownerString("select s.id from subject s join programme p on p.id = s.programme_id where p.code = 'CBSE-K12' and s.code = 'SCI'");
        String due = ownerString("select (current_date + 3)::text");
        String anaya = "13000000-0000-4000-8000-000000000020";
        String hw = JsonPath.read(mvc.perform(json(post("/api/v1/sections/" + sec + "/homework"), "dev-ravi",
            "{\"subjectId\":\"" + sci + "\",\"title\":\"IT Progress homework\",\"dueOn\":\"" + due + "\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        String subs = "/api/v1/homework/" + hw + "/submissions";

        // The class roster starts empty of marks; guardians cannot see or write it.
        mvc.perform(as(get(subs), "dev-ravi")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.studentId=='" + anaya + "')]", hasSize(1))).andExpect(noValue("$[?(@.studentId=='" + anaya + "')].status"));
        mvc.perform(as(get(subs), "dev-meera")).andExpect(status().isNotFound());
        mvc.perform(json(put(subs + "/" + anaya), "dev-meera", "{\"status\":\"SUBMITTED\"}")).andExpect(status().isNotFound());

        // A teacher records, changes and comments; bad statuses and children from other classes are refused.
        mvc.perform(json(put(subs + "/" + anaya), "dev-ravi", "{\"status\":\"DONE\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(put(subs + "/13000000-0000-4000-8000-000000000002"), "dev-ravi", "{\"status\":\"SUBMITTED\"}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("not_in_class"));
        mvc.perform(json(put(subs + "/" + anaya), "dev-ravi", "{\"status\":\"MISSING\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("MISSING"));
        mvc.perform(json(put(subs + "/" + anaya), "dev-ravi", "{\"status\":\"LATE\",\"feedback\":\"Good work, hand in on time\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("LATE")).andExpect(jsonPath("$.feedback").value("Good work, hand in on time"));
        org.junit.jupiter.api.Assertions.assertEquals(1, ownerCount("select count(*) from homework_submission where homework_id = '" + hw + "'"));

        // The guardian sees the result and acknowledges once; another guardian without academic rights sees nothing.
        String progress = "/api/v1/students/" + anaya + "/homework-progress";
        mvc.perform(as(get(progress), "dev-meera")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.homeworkId=='" + hw + "')].status").value("LATE"))
            .andExpect(noValue("$[?(@.homeworkId=='" + hw + "')].acknowledgedAt"));
        mvc.perform(as(get(progress), "dev-karan")).andExpect(status().isNotFound());
        String ack = "/api/v1/students/" + anaya + "/homework/" + hw + "/acknowledge";
        mvc.perform(as(post(ack), "dev-karan")).andExpect(status().isNotFound());
        // Staff who can read the child's work cannot say a parent has seen it.
        mvc.perform(as(post(ack), "dev-ravi")).andExpect(status().isNotFound());
        mvc.perform(as(post(ack), "dev-asha")).andExpect(status().isNotFound());
        mvc.perform(as(post(ack), "dev-meera")).andExpect(status().isOk()).andExpect(jsonPath("$.acknowledgedAt").isNotEmpty());
        mvc.perform(as(post(ack), "dev-meera")).andExpect(status().isOk()).andExpect(jsonPath("$.acknowledgedAt").isNotEmpty());
        org.junit.jupiter.api.Assertions.assertEquals(1, ownerCount("select count(*) from audit_event where action = 'homework.acknowledged' and resource_id = '" + hw + "'"));
        mvc.perform(as(get(subs), "dev-ravi")).andExpect(jsonPath("$[?(@.studentId=='" + anaya + "')].acknowledgedAt").isNotEmpty());

        // Cancelled homework takes no more marks.
        mvc.perform(as(post("/api/v1/homework/" + hw + "/cancel"), "dev-ravi")).andExpect(status().isOk());
        mvc.perform(json(put(subs + "/" + anaya), "dev-ravi", "{\"status\":\"SUBMITTED\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("homework_cancelled"));
    }

    @Test
    void teachersWriteAndReviseLessonPlansForAUnitAndColleaguesCanRead() throws Exception {
        String grade = ownerString("select g.id from grade_level g join programme p on p.id = g.programme_id where p.code = 'CBSE-K12' and g.code = 'G6'");
        String eng = ownerString("select s.id from subject s join programme p on p.id = s.programme_id where p.code = 'CBSE-K12' and s.code = 'ENG'");
        String unitId = null;
        try {
            unitId = unit("/api/v1/grade-levels/" + grade + "/curriculum", eng, "IT Plan unit");
            String plans = "/api/v1/curriculum-units/" + unitId + "/lesson-plans";
            String body = "{\"title\":\"Reading aloud\",\"objectives\":\"Read a paragraph with expression\",\"activities\":\"Pair reading\",\"resources\":\"Class reader p.12\",\"periods\":2}";

            // Teachers write plans; guardians see nothing; the input is checked.
            mvc.perform(json(post(plans), "dev-meera", body)).andExpect(status().isNotFound());
            mvc.perform(json(post(plans), "dev-ravi", body.replace("\"periods\":2", "\"periods\":0"))).andExpect(status().isBadRequest());
            mvc.perform(json(post(plans), "dev-ravi", body.replace("Read a paragraph with expression", "no"))).andExpect(status().isBadRequest());
            String id = JsonPath.read(mvc.perform(json(post(plans), "dev-ravi", body)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.periods").value(2)).andReturn().getResponse().getContentAsString(), "$.id");

            // A colleague reads it but cannot change it; the author can.
            mvc.perform(as(get(plans), "dev-sunita")).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].author").value("Ravi Teacher (synthetic)"));
            mvc.perform(as(get(plans), "dev-meera")).andExpect(status().isNotFound());
            mvc.perform(json(put("/api/v1/lesson-plans/" + id), "dev-sunita", body)).andExpect(status().isForbidden());
            mvc.perform(json(put("/api/v1/lesson-plans/" + id), "dev-ravi", body.replace("Reading aloud", "Reading aloud, revised").replace("\"periods\":2", "\"periods\":3")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.title").value("Reading aloud, revised")).andExpect(jsonPath("$.periods").value(3));

            // A colleague cannot remove it; the author can, once.
            mvc.perform(as(delete("/api/v1/lesson-plans/" + id), "dev-sunita")).andExpect(status().isForbidden());
            mvc.perform(as(delete("/api/v1/lesson-plans/" + id), "dev-ravi")).andExpect(status().isNoContent());
            mvc.perform(as(delete("/api/v1/lesson-plans/" + id), "dev-ravi")).andExpect(status().isNotFound());
            org.junit.jupiter.api.Assertions.assertEquals(1, ownerCount("select count(*) from audit_event where action = 'lesson_plan.changed' and resource_id = '" + id + "'"));
        } finally {
            ownerUpdate("delete from lesson_plan where unit_id in (select id from curriculum_unit where title = 'IT Plan unit');"
                + "delete from curriculum_unit where title = 'IT Plan unit';");
        }
    }

    @Test
    void teachersAddTeachingResourcesToAUnitAndTakeThemDown() throws Exception {
        String grade = ownerString("select g.id from grade_level g join programme p on p.id = g.programme_id where p.code = 'CBSE-K12' and g.code = 'G6'");
        String eng = ownerString("select s.id from subject s join programme p on p.id = s.programme_id where p.code = 'CBSE-K12' and s.code = 'ENG'");
        try {
            String unitId = unit("/api/v1/grade-levels/" + grade + "/curriculum", eng, "IT Resource unit");
            String res = "/api/v1/curriculum-units/" + unitId + "/resources";
            String link = "{\"kind\":\"LINK\",\"title\":\"Grammar guide\",\"url\":\"https://example.org/grammar\",\"note\":\"Chapter 2\"}";
            // Teachers add; guardians see nothing; a link needs an https address.
            mvc.perform(json(post(res), "dev-meera", link)).andExpect(status().isNotFound());
            mvc.perform(json(post(res), "dev-ravi", link.replace("https://", "http://"))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_resource"));
            mvc.perform(json(post(res), "dev-ravi", link.replace("LINK", "VIDEO").replace("\"url\":\"https://example.org/grammar\",", ""))).andExpect(status().isBadRequest());
            String id = JsonPath.read(mvc.perform(json(post(res), "dev-ravi", link)).andExpect(status().isCreated()).andExpect(jsonPath("$.mine").value(true))
                .andReturn().getResponse().getContentAsString(), "$.id");
            mvc.perform(json(post(res), "dev-ravi", "{\"kind\":\"BOOK\",\"title\":\"Class reader\"}")).andExpect(status().isCreated());
            mvc.perform(as(get(res), "dev-sunita")).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(2))).andExpect(jsonPath("$[0].mine").value(false));
            mvc.perform(as(get(res), "dev-meera")).andExpect(status().isNotFound());

            // A colleague cannot take it down; the person who added it can, once.
            String one = "/api/v1/curriculum-unit-resources/" + id;
            mvc.perform(as(delete(one), "dev-sunita")).andExpect(status().isForbidden());
            mvc.perform(as(delete(one), "dev-meera")).andExpect(status().isNotFound());
            mvc.perform(as(delete(one), "dev-ravi")).andExpect(status().isOk());
            mvc.perform(as(delete(one), "dev-ravi")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("already_removed"));
            mvc.perform(as(get(res), "dev-sunita")).andExpect(jsonPath("$", hasSize(1)));
            org.junit.jupiter.api.Assertions.assertEquals(1, ownerCount("select count(*) from audit_event where action = 'curriculum.resource_removed' and resource_id = '" + unitId + "'"));
        } finally {
            ownerUpdate("alter table curriculum_resource disable trigger user;"
                + "delete from curriculum_resource where unit_id in (select id from curriculum_unit where title = 'IT Resource unit');"
                + "alter table curriculum_resource enable trigger user;"
                + "delete from curriculum_unit where title = 'IT Resource unit';");
        }
    }

    @Test
    void authorsAttachFilesToLessonPlansAndColleaguesDownloadThem() throws Exception {
        String grade = ownerString("select g.id from grade_level g join programme p on p.id = g.programme_id where p.code = 'CBSE-K12' and g.code = 'G6'");
        String eng = ownerString("select s.id from subject s join programme p on p.id = s.programme_id where p.code = 'CBSE-K12' and s.code = 'ENG'");
        try {
            String unitId = unit("/api/v1/grade-levels/" + grade + "/curriculum", eng, "IT Plan file unit");
            String id = JsonPath.read(mvc.perform(json(post("/api/v1/curriculum-units/" + unitId + "/lesson-plans"), "dev-ravi",
                "{\"title\":\"Reading aloud\",\"objectives\":\"Read a paragraph with expression\",\"periods\":2}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.files", hasSize(0))).andReturn().getResponse().getContentAsString(), "$.id");
            String files = "/api/v1/lesson-plans/" + id + "/files";
            byte[] pdf = "%PDF-1.4 worksheet".getBytes(java.nio.charset.StandardCharsets.UTF_8);

            // Only the author attaches; guardians see nothing; the file must be a real PDF, PNG or JPEG.
            mvc.perform(multipart(files).file(new MockMultipartFile("file", "sheet.pdf", "application/pdf", pdf)).header("Authorization", dev("dev-sunita")))
                .andExpect(status().isForbidden());
            mvc.perform(multipart(files).file(new MockMultipartFile("file", "sheet.pdf", "application/pdf", pdf)).header("Authorization", dev("dev-meera")))
                .andExpect(status().isNotFound());
            mvc.perform(multipart(files).file(new MockMultipartFile("file", "sheet.pdf", "application/pdf", "<html>x</html>".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .header("Authorization", dev("dev-ravi"))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("unsupported_file"));
            mvc.perform(multipart(files).file(new MockMultipartFile("file", "empty.pdf", "application/pdf", new byte[0])).header("Authorization", dev("dev-ravi")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("empty_file"));
            String fileId = JsonPath.read(mvc.perform(multipart(files).file(new MockMultipartFile("file", "../sheet", "application/pdf", pdf)).header("Authorization", dev("dev-ravi")))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.files", hasSize(1))).andExpect(jsonPath("$.files[0].fileName").value("sheet.pdf"))
                .andExpect(jsonPath("$.files[0].contentType").value("application/pdf")).andReturn().getResponse().getContentAsString(), "$.files[0].id");

            // A colleague sees the file in the list and downloads it as an attachment; a guardian cannot.
            mvc.perform(as(get("/api/v1/curriculum-units/" + unitId + "/lesson-plans"), "dev-sunita")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].files", hasSize(1)));
            byte[] got = mvc.perform(as(get(files + "/" + fileId), "dev-sunita")).andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("X-Content-Type-Options", "nosniff"))
                .andReturn().getResponse().getContentAsByteArray();
            org.junit.jupiter.api.Assertions.assertArrayEquals(pdf, got);
            mvc.perform(as(get(files + "/" + fileId), "dev-meera")).andExpect(status().isNotFound());
            mvc.perform(as(get(files + "/" + UUID_NONE), "dev-sunita")).andExpect(status().isNotFound());
            org.junit.jupiter.api.Assertions.assertEquals(1, ownerCount("select count(*) from audit_event where action = 'lesson_plan.file_read' and resource_id = '" + id + "'"));

            // At most five files a plan.
            for (int i = 2; i <= 5; i++) {
                mvc.perform(multipart(files).file(new MockMultipartFile("file", "sheet" + i + ".pdf", "application/pdf", pdf)).header("Authorization", dev("dev-ravi")))
                    .andExpect(status().isCreated());
            }
            mvc.perform(multipart(files).file(new MockMultipartFile("file", "sheet6.pdf", "application/pdf", pdf)).header("Authorization", dev("dev-ravi")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("too_many_files"));

            // A colleague cannot take a file off; the author can, once.
            mvc.perform(as(delete(files + "/" + fileId), "dev-sunita")).andExpect(status().isForbidden());
            mvc.perform(as(delete(files + "/" + fileId), "dev-ravi")).andExpect(status().isOk()).andExpect(jsonPath("$.files", hasSize(4)));
            mvc.perform(as(delete(files + "/" + fileId), "dev-ravi")).andExpect(status().isNotFound());

            // Removing the plan removes what was attached to it.
            mvc.perform(as(delete("/api/v1/lesson-plans/" + id), "dev-ravi")).andExpect(status().isNoContent());
            org.junit.jupiter.api.Assertions.assertEquals(0, ownerCount("select count(*) from lesson_plan_file where plan_id = '" + id + "'"));
        } finally {
            ownerUpdate("delete from lesson_plan where unit_id in (select id from curriculum_unit where title = 'IT Plan file unit');"
                + "delete from curriculum_unit where title = 'IT Plan file unit';");
        }
    }

    private static final String UUID_NONE = "00000000-0000-4000-8000-000000000999";

    @Test
    void teachersLogWhatWasTaughtAgainstTheTimetable() throws Exception {
        String sec = ownerString("select md5('section-CBSE-K12-5-A')::uuid");
        String year = "15000000-0000-4000-8000-000000000001";
        String tenant = "10000000-0000-4000-8000-000000000001";
        String sci = ownerString("select s.id from subject s join programme p on p.id = s.programme_id where p.code = 'CBSE-K12' and s.code = 'SCI'");
        String period = ownerString("select p.id from period p where p.campus_id = '12000000-0000-4000-8000-000000000001' and not p.is_break"
            + " and not exists (select 1 from timetable_entry e where e.period_id = p.id and e.day_of_week = extract(isodow from current_date)::int"
            + " and (e.teacher_person_id = '13000000-0000-4000-8000-000000000002' or e.class_section_id = md5('section-CBSE-K12-5-A')::uuid))"
            + " order by p.ordinal limit 1");
        String periodLabel = ownerString("select label from period where id = '" + period + "'");
        String today = ownerString("select current_date::text");
        String prior = ownerString("select coalesce((select status from timetable_publication where academic_year_id = '" + year + "'), 'NONE')");
        try {
            if ("NONE".equals(prior)) {
                ownerUpdate("insert into timetable_publication (tenant_id, academic_year_id, status, version, published_at) values ('" + tenant + "', '" + year + "', 'PUBLISHED', 1, now())");
            } else if (!"PUBLISHED".equals(prior)) {
                ownerUpdate("update timetable_publication set status = 'PUBLISHED' where academic_year_id = '" + year + "'");
            }
            ownerUpdate("insert into timetable_entry (tenant_id, academic_year_id, class_section_id, day_of_week, period_id, subject_id, teacher_person_id) values ('"
                + tenant + "', '" + year + "', '" + sec + "', extract(isodow from current_date)::int, '" + period + "', '" + sci + "', '13000000-0000-4000-8000-000000000002')");
            String base = "/api/v1/sections/" + sec + "/lesson-log";

            // Today's timetable shows the period, nothing logged yet.
            mvc.perform(as(get(base + "/slots?date=" + today), "dev-ravi")).andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].subjectName").value("Science"))
                .andExpect(jsonPath("$[0].logged").doesNotExist());
            mvc.perform(as(get(base + "/slots?date=" + today), "dev-meera")).andExpect(status().isNotFound());

            // Logging: guardians cannot; a teacher can; saving again corrects the same entry.
            String body = "{\"subjectId\":\"" + sci + "\",\"taughtOn\":\"" + today + "\",\"periodId\":\"" + period + "\",\"summary\":\"Parts of a seed\"}";
            mvc.perform(json(put(base), "dev-meera", body)).andExpect(status().isNotFound());
            mvc.perform(json(put(base), "dev-ravi", body.replace("Parts of a seed", "no"))).andExpect(status().isBadRequest());
            String id = JsonPath.read(mvc.perform(json(put(base), "dev-ravi", body)).andExpect(status().isOk())
                .andExpect(jsonPath("$.periodLabel").value(periodLabel)).andReturn().getResponse().getContentAsString(), "$.id");
            mvc.perform(json(put(base), "dev-ravi", body.replace("Parts of a seed", "Parts of a seed and germination"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id)).andExpect(jsonPath("$.summary").value("Parts of a seed and germination"));
            // A teacher who is not on this class's timetable for the subject is held back; the office is not.
            mvc.perform(json(put(base), "dev-sunita", body)).andExpect(status().isForbidden());
            String same = body.replace("Parts of a seed", "Parts of a seed and germination");
            mvc.perform(json(put(base), "dev-asha", same)).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));

            // The same rule holds for homework: the timetabled teacher sets it, another teacher cannot set, mark or cancel it.
            String hwBody = "{\"subjectId\":\"" + sci + "\",\"title\":\"IT Rule homework\",\"dueOn\":\"" + ownerString("select (current_date + 2)::text") + "\"}";
            String hwUrl = "/api/v1/sections/" + sec + "/homework";
            mvc.perform(json(post(hwUrl), "dev-sunita", hwBody)).andExpect(status().isForbidden());
            String hwId = JsonPath.read(mvc.perform(json(post(hwUrl), "dev-ravi", hwBody)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(), "$.id");
            String anaya = "13000000-0000-4000-8000-000000000020";
            mvc.perform(json(put("/api/v1/homework/" + hwId + "/submissions/" + anaya), "dev-sunita", "{\"status\":\"SUBMITTED\"}")).andExpect(status().isForbidden());
            mvc.perform(json(put("/api/v1/homework/" + hwId + "/submissions/" + anaya), "dev-ravi", "{\"status\":\"SUBMITTED\"}")).andExpect(status().isOk());
            mvc.perform(as(post("/api/v1/homework/" + hwId + "/cancel"), "dev-sunita")).andExpect(status().isForbidden());
            mvc.perform(as(post("/api/v1/homework/" + hwId + "/cancel"), "dev-asha")).andExpect(status().isOk());

            // The plan picker lists plans for this grade and subject, and a chosen plan is shown on the entry.
            String grade = ownerString("select grade_level_id from class_section where id = '" + sec + "'");
            String unitId = unit("/api/v1/grade-levels/" + grade + "/curriculum", sci, "IT Log unit");
            String planId = JsonPath.read(mvc.perform(json(post("/api/v1/curriculum-units/" + unitId + "/lesson-plans"), "dev-ravi",
                "{\"title\":\"Seed plan\",\"objectives\":\"Name the parts of a seed\",\"periods\":1}")).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(), "$.id");
            mvc.perform(as(get(base + "/plans?subjectId=" + sci), "dev-ravi")).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id=='" + planId + "')].title").value("Seed plan"));
            mvc.perform(as(get(base + "/plans?subjectId=" + sci), "dev-meera")).andExpect(status().isNotFound());
            mvc.perform(json(put(base), "dev-ravi", same.replace("\"summary\"", "\"lessonPlanId\":\"" + planId + "\",\"summary\"")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.planTitle").value("Seed plan"));
            String tomorrow = ownerString("select (current_date + 1)::text");
            mvc.perform(json(put(base), "dev-ravi", body.replace(today, tomorrow))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_log"));

            mvc.perform(as(get(base), "dev-ravi")).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].summary").value("Parts of a seed and germination"));
            mvc.perform(as(get(base + "/slots?date=" + today), "dev-ravi")).andExpect(jsonPath("$[0].logged.id").value(id));
            org.junit.jupiter.api.Assertions.assertEquals(4, ownerCount("select count(*) from audit_event where action = 'lesson_log.saved' and resource_id = '" + id + "'"));
        } finally {
            ownerUpdate("alter table lesson_log disable trigger lesson_log_check;"
                + "delete from lesson_log where class_section_id = '" + sec + "';"
                + "alter table lesson_log enable trigger lesson_log_check;"
                + "delete from lesson_plan where unit_id in (select id from curriculum_unit where title = 'IT Log unit');"
                + "delete from curriculum_unit where title = 'IT Log unit';"
                + "delete from timetable_entry where class_section_id = '" + sec + "' and period_id = '" + period + "' and subject_id = '" + sci + "' and day_of_week = extract(isodow from current_date)::int;");
            if ("NONE".equals(prior)) {
                ownerUpdate("delete from timetable_publication where academic_year_id = '" + year + "'");
            } else if (!"PUBLISHED".equals(prior)) {
                ownerUpdate("update timetable_publication set status = '" + prior + "' where academic_year_id = '" + year + "'");
            }
        }
    }

    @Test
    void curriculumManagersScheduleUnitsIntoTermsAndSeeTheSchemeOfWork() throws Exception {
        String grade = ownerString("select g.id from grade_level g join programme p on p.id = g.programme_id where p.code = 'CBSE-K12' and g.code = 'G6'");
        String eng = ownerString("select s.id from subject s join programme p on p.id = s.programme_id where p.code = 'CBSE-K12' and s.code = 'ENG'");
        String term1 = ownerString("select t.id from academic_term t join programme p on p.id = t.programme_id where p.code = 'CBSE-K12' and t.label = 'Term 1' limit 1");
        String foreign = ownerString("select t.id from academic_term t join programme p on p.id = t.programme_id where p.code = 'STATE-K10' limit 1");
        String syllabus = "/api/v1/grade-levels/" + grade + "/curriculum";
        String scheme = "/api/v1/grade-levels/" + grade + "/scheme?subjectId=" + eng;
        try {
            String a = unit(syllabus, eng, "IT Scheme A");
            String b = unit(syllabus, eng, "IT Scheme B");
            String sched = "{\"termId\":\"" + term1 + "\",\"plannedPeriods\":8,\"boardRef\":\"NCERT Science 6, Ch 7\"}";

            // Only curriculum managers schedule; a term from another programme and silly numbers are refused.
            mvc.perform(json(post("/api/v1/curriculum-units/" + a + "/schedule"), "dev-ravi", sched)).andExpect(status().isForbidden());
            mvc.perform(json(post("/api/v1/curriculum-units/" + a + "/schedule"), "dev-meera", sched)).andExpect(status().isNotFound());
            mvc.perform(json(post("/api/v1/curriculum-units/" + a + "/schedule"), "dev-asha", "{\"termId\":\"" + foreign + "\",\"plannedPeriods\":8}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_schedule"));
            mvc.perform(json(post("/api/v1/curriculum-units/" + a + "/schedule"), "dev-asha", "{\"plannedPeriods\":0}")).andExpect(status().isBadRequest());
            mvc.perform(json(post("/api/v1/curriculum-units/" + a + "/schedule"), "dev-asha", sched)).andExpect(status().isOk())
                .andExpect(jsonPath("$.plannedPeriods").value(8)).andExpect(jsonPath("$.boardRef").value("NCERT Science 6, Ch 7"));
            mvc.perform(json(post("/api/v1/curriculum-units/" + a + "/schedule"), "dev-asha", "{\"boardRef\":\"x\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_schedule"));
            mvc.perform(json(post("/api/v1/curriculum-units/" + a + "/schedule"), "dev-asha", "{\"boardRef\":\"" + "b".repeat(121) + "\"}"))
                .andExpect(status().isBadRequest());
            org.junit.jupiter.api.Assertions.assertEquals("NCERT Science 6, Ch 7", ownerString("select board_ref from curriculum_unit where id = '" + a + "'"));

            // A plan with 3 periods shows against the unit; teachers read the scheme, guardians cannot.
            mvc.perform(json(post("/api/v1/curriculum-units/" + a + "/lesson-plans"), "dev-ravi",
                "{\"title\":\"Scheme plan\",\"objectives\":\"Read short stories\",\"periods\":3}")).andExpect(status().isCreated());
            mvc.perform(as(get(scheme), "dev-meera")).andExpect(status().isNotFound());
            mvc.perform(as(get(scheme), "dev-ravi")).andExpect(status().isOk())
                .andExpect(jsonPath("$.terms[?(@.termId=='" + term1 + "')].plannedPeriods").value(8))
                .andExpect(jsonPath("$.terms[?(@.termId=='" + term1 + "')].units[?(@.id=='" + a + "')].planPeriods").value(3))
                .andExpect(jsonPath("$.unscheduled[?(@.id=='" + b + "')]").isNotEmpty())
                .andExpect(jsonPath("$.unscheduled[?(@.id=='" + a + "')]").isEmpty());

            // Clearing puts the unit back among the unscheduled.
            mvc.perform(json(post("/api/v1/curriculum-units/" + a + "/schedule"), "dev-asha", "{}")).andExpect(status().isOk());
            mvc.perform(as(get(scheme), "dev-ravi")).andExpect(jsonPath("$.unscheduled[?(@.id=='" + a + "')]").isNotEmpty());
            org.junit.jupiter.api.Assertions.assertEquals(2, ownerCount("select count(*) from audit_event where action = 'curriculum.unit_scheduled' and resource_id = '" + a + "'"));
        } finally {
            ownerUpdate("delete from lesson_plan where unit_id in (select id from curriculum_unit where title like 'IT Scheme %');"
                + "delete from curriculum_unit where title like 'IT Scheme %';");
        }
    }
}
