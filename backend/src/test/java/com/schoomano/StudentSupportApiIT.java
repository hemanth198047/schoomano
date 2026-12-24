package com.schoomano;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B14: confidential support cases. Teachers and guardians (even of the same child) never see them. */
class StudentSupportApiIT extends ApiITSupport {

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, String who) {
        return b.header("Authorization", dev(who));
    }

    @Test
    void confidentialCasesWithNotesReviewAndClosure() throws Exception {
        String anaya = "13000000-0000-4000-8000-000000000020";
        String base = "/api/v1/students/" + anaya + "/support-cases";
        String body = "{\"category\":\"WELLBEING\",\"title\":\"Settling in after the move\",\"firstNote\":\"Parent asked for a check-in\",\"reviewOn\":\"2020-01-01\"}";

        // Only the principal and administrators can open one; teachers and the child's own guardian see nothing.
        mvc.perform(json(post(base), "dev-ravi", body)).andExpect(status().isNotFound());
        mvc.perform(json(post(base), "dev-meera", body)).andExpect(status().isNotFound());
        mvc.perform(json(post("/api/v1/students/13000000-0000-4000-8000-000000000002/support-cases"), "dev-asha", body)).andExpect(status().isNotFound());
        String id = JsonPath.read(mvc.perform(json(post(base), "dev-asha", body)).andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("OPEN")).andExpect(jsonPath("$.reviewDue").value(true)).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(as(get(base), "dev-ravi")).andExpect(status().isNotFound());
        mvc.perform(as(get(base), "dev-meera")).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/v1/support-cases/" + id), "dev-ravi")).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/v1/support-cases/" + id), "dev-meera")).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/v1/support-cases/" + id), "dev-other")).andExpect(status().isNotFound());
        mvc.perform(as(get(base), "dev-asha")).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)));

        // Notes add up and are attributed; reading the case is audited.
        mvc.perform(json(post("/api/v1/support-cases/" + id + "/notes"), "dev-asha", "{\"body\":\"Spoke with the class teacher\"}")).andExpect(status().isCreated());
        mvc.perform(json(post("/api/v1/support-cases/" + id + "/notes"), "dev-ravi", "{\"body\":\"Teacher note\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post("/api/v1/support-cases/" + id + "/shares"), "dev-asha", "{\"summary\":\"Please keep an eye on attendance\"}")).andExpect(status().isCreated());
        mvc.perform(as(get("/api/v1/support-cases/" + id + "/shares"), "dev-asha")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(as(get("/api/v1/support-cases/" + id + "/shares"), "dev-meera")).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/v1/support-cases/" + id), "dev-asha")).andExpect(status().isOk())
            .andExpect(jsonPath("$.notes", hasSize(2))).andExpect(jsonPath("$.notes[1].author").value("Asha Admin (synthetic)"));
        assertEquals(1, ownerCount("select count(*) from audit_event where action = 'support_case.viewed' and resource_id = '" + id + "'"));

        // Monitoring with a later review date, then closing needs a reason and is final.
        mvc.perform(json(post("/api/v1/support-cases/" + id + "/status"), "dev-asha", "{\"status\":\"MONITORING\",\"reviewOn\":\"2999-01-01\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("MONITORING")).andExpect(jsonPath("$.reviewDue").value(false));
        mvc.perform(json(post("/api/v1/support-cases/" + id + "/status"), "dev-asha", "{\"status\":\"CLOSED\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(post("/api/v1/support-cases/" + id + "/status"), "dev-asha", "{\"status\":\"CLOSED\",\"reason\":\"Settled well, no further concerns\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSED"));
        mvc.perform(json(post("/api/v1/support-cases/" + id + "/notes"), "dev-asha", "{\"body\":\"Too late\"}")).andExpect(status().isConflict());
        mvc.perform(json(post("/api/v1/support-cases/" + id + "/status"), "dev-asha", "{\"status\":\"OPEN\"}")).andExpect(status().isConflict());
        mvc.perform(as(get("/api/v1/support-cases/" + id), "dev-asha")).andExpect(jsonPath("$.closedReason").value("Settled well, no further concerns"));

        // The year overview lists it, filtered by status.
        mvc.perform(as(get("/api/v1/academic-years/15000000-0000-4000-8000-000000000001/support-cases?status=CLOSED"), "dev-asha"))
            .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id=='" + id + "')]", hasSize(1)));
        mvc.perform(as(get("/api/v1/academic-years/15000000-0000-4000-8000-000000000001/support-cases"), "dev-ravi")).andExpect(status().isNotFound());
    }

    @Test
    void teachersRaiseConcernsAndThePrincipalTakesThemOnOrDeclines() throws Exception {
        ownerUpdate("""
            insert into person (id, tenant_id, school_ref, given_name, family_name) values ('13000000-0000-4000-8000-000000000f31', '10000000-0000-4000-8000-000000000001', 'STF-IT-f31', 'dev-sp-t1', 'Staff')
              on conflict (id) do nothing;
            insert into identity (tenant_id, person_id, issuer, subject, email)
              values ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000f31', 'dev', 'dev-sp-t1', 'dev-sp-t1@example.invalid') on conflict do nothing;
            insert into role_grant (tenant_id, person_id, role_key, scope_level, scope_id, reason)
              select '10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000f31', 'teacher', 'CAMPUS', '12000000-0000-4000-8000-000000000002', 'it'
               where not exists (select 1 from role_grant where person_id = '13000000-0000-4000-8000-000000000f31');
            """);
        String vivaan = "13000000-0000-4000-8000-000000000021";
        String year2 = "15000000-0000-4000-8000-000000000002";
        String raise = "/api/v1/students/" + vivaan + "/support-concerns";
        String body = "{\"category\":\"WELLBEING\",\"description\":\"Has eaten alone for two weeks and seems upset\"}";

        // Teachers raise and get a receipt only; guardians and other schools cannot; bad input is refused.
        mvc.perform(json(post(raise), "dev-meera", body)).andExpect(status().isNotFound());
        mvc.perform(json(post(raise), "dev-other", body)).andExpect(status().isNotFound());
        mvc.perform(json(post(raise), "dev-ravi", body)).andExpect(status().isNotFound());
        mvc.perform(json(post(raise), "dev-sp-t1", "{\"category\":\"WELLBEING\",\"description\":\"short\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(post("/api/v1/students/13000000-0000-4000-8000-000000000002/support-concerns"), "dev-sp-t1", body)).andExpect(status().isNotFound());
        String first = JsonPath.read(mvc.perform(json(post(raise), "dev-sp-t1", body)).andExpect(status().isCreated())
            .andExpect(jsonPath("$.message").isNotEmpty()).andReturn().getResponse().getContentAsString(), "$.id");
        String second = JsonPath.read(mvc.perform(json(post(raise), "dev-sp-t1", body.replace("eaten alone", "stopped talking"))).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString(), "$.id");

        // Only the principal and office read them; the raiser cannot read back.
        String list = "/api/v1/academic-years/" + year2 + "/support-concerns";
        mvc.perform(as(get(list), "dev-sp-t1")).andExpect(status().isNotFound());
        mvc.perform(as(get(list), "dev-meera")).andExpect(status().isNotFound());
        mvc.perform(as(get(list + "?status=BOGUS"), "dev-asha")).andExpect(status().isBadRequest());
        mvc.perform(as(get(list + "?status=OPEN"), "dev-asha")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id=='" + first + "')].raisedBy").value("dev-sp-t1 Staff"));

        // Taking one on opens a case with the concern as its first note; it cannot be handled twice.
        mvc.perform(json(post("/api/v1/support-concerns/" + first + "/take"), "dev-sp-t1", "{}")).andExpect(status().isNotFound());
        String caseId = JsonPath.read(mvc.perform(json(post("/api/v1/support-concerns/" + first + "/take"), "dev-asha", "{}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.category").value("WELLBEING")).andExpect(jsonPath("$.status").value("OPEN")).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(as(get("/api/v1/support-cases/" + caseId), "dev-asha")).andExpect(status().isOk())
            .andExpect(jsonPath("$.notes[0].body").value(org.hamcrest.Matchers.containsString("Has eaten alone for two weeks")));
        mvc.perform(json(post("/api/v1/support-concerns/" + first + "/take"), "dev-asha", "{}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("concern_handled"));

        // Declining needs a note and is final too.
        mvc.perform(json(post("/api/v1/support-concerns/" + second + "/decline"), "dev-asha", "{\"note\":\"no\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(post("/api/v1/support-concerns/" + second + "/decline"), "dev-asha", "{\"note\":\"The class teacher is already on it\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("DECLINED")).andExpect(jsonPath("$.handledNote").value("The class teacher is already on it"));
        mvc.perform(json(post("/api/v1/support-concerns/" + second + "/take"), "dev-asha", "{}")).andExpect(status().isConflict());
        assertEquals(1, ownerCount("select count(*) from audit_event where action = 'support_concern.taken' and resource_id = '" + first + "'"));
        assertEquals(1, ownerCount("select count(*) from audit_event where action = 'support_concern.declined' and resource_id = '" + second + "'"));
    }

    @Test
    void aSupportPlanHasGoalsThatEndOnceAndFreezeWhenTheCaseCloses() throws Exception {
        String vivaan = "13000000-0000-4000-8000-000000000021";
        String caseId = JsonPath.read(mvc.perform(json(post("/api/v1/students/" + vivaan + "/support-cases"), "dev-asha",
            "{\"category\":\"LEARNING\",\"title\":\"Reading catch-up plan\"}")).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString(), "$.id");
        String goals = "/api/v1/support-cases/" + caseId + "/goals";
        String goal = "{\"goal\":\"Read a short paragraph aloud unaided\",\"targetOn\":\"2999-01-01\"}";

        // Only those who may write cases add goals; the target must be sane.
        mvc.perform(json(post(goals), "dev-ravi", goal)).andExpect(status().isNotFound());
        mvc.perform(json(post(goals), "dev-asha", "{\"goal\":\"abc\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(goals), "dev-asha", goal)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_goal"));
        String id = JsonPath.read(mvc.perform(json(post(goals), "dev-asha", "{\"goal\":\"Read a short paragraph aloud unaided\"}"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.goals", hasSize(1))).andExpect(jsonPath("$.goals[0].status").value("OPEN"))
            .andReturn().getResponse().getContentAsString(), "$.goals[0].id");
        mvc.perform(as(get("/api/v1/support-cases/" + caseId), "dev-asha")).andExpect(jsonPath("$.goals", hasSize(1)));
        mvc.perform(as(get("/api/v1/support-cases/" + caseId), "dev-ravi")).andExpect(status().isNotFound());

        // A goal ends once; dropping needs a reason.
        String end = "/api/v1/support-goals/" + id + "/end";
        mvc.perform(json(post(end), "dev-ravi", "{\"status\":\"MET\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(end), "dev-asha", "{\"status\":\"DROPPED\"}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("note_required"));
        mvc.perform(json(post(end), "dev-asha", "{\"status\":\"MET\",\"note\":\"Read at assembly\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.goals[0].status").value("MET")).andExpect(jsonPath("$.goals[0].outcomeNote").value("Read at assembly"));
        mvc.perform(json(post(end), "dev-asha", "{\"status\":\"MET\"}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("goal_ended"));

        // Once the case is closed, no new goals.
        mvc.perform(json(post("/api/v1/support-cases/" + caseId + "/status"), "dev-asha", "{\"status\":\"CLOSED\",\"reason\":\"Caught up well\"}"))
            .andExpect(status().isOk());
        mvc.perform(json(post(goals), "dev-asha", "{\"goal\":\"Another aim for later\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("case_closed"));
        assertEquals(2, ownerCount("select count(*) from audit_event where action in ('support_goal.added','support_goal.ended') and resource_id = '" + caseId + "'"));
    }

    @Test
    void casesAreReferredToCounsellorsOrAgenciesAndEachReferralEndsOnce() throws Exception {
        ownerUpdate("""
            insert into person (id, tenant_id, school_ref, given_name, family_name) values ('13000000-0000-4000-8000-000000000f40', '10000000-0000-4000-8000-000000000001', 'STF-IT-f40', 'Chitra', 'Counsellor')
              on conflict (id) do nothing;
            insert into identity (tenant_id, person_id, issuer, subject, email)
              values ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000f40', 'dev', 'dev-sp-c1', 'dev-sp-c1@example.invalid') on conflict do nothing;
            insert into role_grant (tenant_id, person_id, role_key, scope_level, scope_id, reason)
              select '10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000f40', 'counsellor', 'CAMPUS', '12000000-0000-4000-8000-000000000002', 'it'
               where not exists (select 1 from role_grant where person_id = '13000000-0000-4000-8000-000000000f40');
            """);
        String counsellor = "13000000-0000-4000-8000-000000000f40";
        String year1 = "15000000-0000-4000-8000-000000000002"; // campus 2: Vivaan, so the counts on Anaya in the first test stay as they are
        String caseId = JsonPath.read(mvc.perform(json(post("/api/v1/students/13000000-0000-4000-8000-000000000021/support-cases"), "dev-asha",
            "{\"category\":\"WELLBEING\",\"title\":\"Withdrawn since the holidays\"}")).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        String refer = "/api/v1/support-cases/" + caseId + "/referrals";
        String toCounsellor = "{\"kind\":\"COUNSELLOR\",\"counsellorId\":\"" + counsellor + "\",\"reason\":\"Withdrawn and tearful in class\"}";

        // The picker lists this campus's counsellors, to those who can see cases. A teacher sees nothing of this.
        mvc.perform(as(get("/api/v1/academic-years/" + year1 + "/counsellors"), "dev-asha")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id=='" + counsellor + "')].name").value("Chitra Counsellor"));
        mvc.perform(as(get("/api/v1/academic-years/" + year1 + "/counsellors"), "dev-ravi")).andExpect(status().isNotFound());

        // Only those who may write cases refer; the shape must be right, and the person must be a counsellor.
        mvc.perform(json(post(refer), "dev-ravi", toCounsellor)).andExpect(status().isNotFound());
        mvc.perform(json(post(refer), "dev-asha", "{\"kind\":\"COUNSELLOR\",\"reason\":\"No counsellor was picked here\"}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_referral"));
        mvc.perform(json(post(refer), "dev-asha", "{\"kind\":\"EXTERNAL\",\"reason\":\"No agency was named here\"}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_referral"));
        mvc.perform(json(post(refer), "dev-asha", "{\"kind\":\"COUNSELLOR\",\"counsellorId\":\"13000000-0000-4000-8000-000000000002\",\"reason\":\"Ravi is a teacher, not a counsellor\"}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_referral"));
        mvc.perform(json(post(refer), "dev-asha", "{\"kind\":\"EXTERNAL\",\"agency\":\"Clinic\",\"reason\":\"Too short\"}")).andExpect(status().isBadRequest());

        // A counsellor referral and an agency referral sit on the case, with who made them.
        mvc.perform(json(post(refer), "dev-asha", toCounsellor)).andExpect(status().isCreated())
            .andExpect(jsonPath("$.referrals", hasSize(1))).andExpect(jsonPath("$.referrals[0].target").value("Chitra Counsellor"))
            .andExpect(jsonPath("$.referrals[0].status").value("OPEN")).andExpect(jsonPath("$.referrals[0].by").value("Asha Admin (synthetic)"));
        String agencyBody = "{\"kind\":\"EXTERNAL\",\"agency\":\"Child guidance clinic\",\"reason\":\"Needs an assessment we cannot give at school\"}";
        String agencyId = JsonPath.read(mvc.perform(json(post(refer), "dev-asha", agencyBody)).andExpect(status().isCreated())
            .andExpect(jsonPath("$.referrals", hasSize(2))).andReturn().getResponse().getContentAsString(), "$.referrals[1].id");
        String counsellorRef = JsonPath.read(mvc.perform(as(get("/api/v1/support-cases/" + caseId), "dev-asha")).andReturn().getResponse().getContentAsString(), "$.referrals[0].id");

        // The counsellor's own queue holds only what is addressed to them; other people get none of it.
        mvc.perform(as(get("/api/v1/academic-years/" + year1 + "/support-referrals?mine=true"), "dev-sp-c1")).andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].studentName").value("Vivaan Student (synthetic)"))
            .andExpect(jsonPath("$[0].caseId").value(caseId)).andExpect(jsonPath("$[0].kind").value("COUNSELLOR"));
        mvc.perform(as(get("/api/v1/academic-years/" + year1 + "/support-referrals?status=OPEN"), "dev-asha")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.caseId=='" + caseId + "')]", hasSize(2)));
        mvc.perform(as(get("/api/v1/academic-years/" + year1 + "/support-referrals?status=NOPE"), "dev-asha")).andExpect(status().isBadRequest());
        mvc.perform(as(get("/api/v1/academic-years/" + year1 + "/support-referrals"), "dev-ravi")).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/v1/academic-years/" + year1 + "/support-referrals"), "dev-meera")).andExpect(status().isNotFound());

        // The counsellor can read the case and finish their referral; ending happens once, and withdrawing needs a reason.
        mvc.perform(as(get("/api/v1/support-cases/" + caseId), "dev-sp-c1")).andExpect(status().isOk());
        String endCounsellor = "/api/v1/support-referrals/" + counsellorRef + "/end";
        mvc.perform(json(post(endCounsellor), "dev-ravi", "{\"status\":\"COMPLETED\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(endCounsellor), "dev-sp-c1", "{\"status\":\"WITHDRAWN\"}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("note_required"));
        mvc.perform(json(post(endCounsellor), "dev-sp-c1", "{\"status\":\"COMPLETED\",\"note\":\"Three sessions held\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.referrals[0].status").value("COMPLETED")).andExpect(jsonPath("$.referrals[0].outcomeNote").value("Three sessions held"));
        mvc.perform(json(post(endCounsellor), "dev-sp-c1", "{\"status\":\"COMPLETED\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("referral_ended"));
        mvc.perform(as(get("/api/v1/academic-years/" + year1 + "/support-referrals?mine=true&status=OPEN"), "dev-sp-c1")).andExpect(jsonPath("$", hasSize(0)));
        mvc.perform(as(get("/api/v1/academic-years/" + year1 + "/support-referrals?mine=true&status=COMPLETED"), "dev-sp-c1")).andExpect(jsonPath("$", hasSize(1)));

        // A closed case takes no new referrals, but an open one can still be ended when the outcome arrives.
        mvc.perform(json(post("/api/v1/support-cases/" + caseId + "/status"), "dev-asha", "{\"status\":\"CLOSED\",\"reason\":\"Settled well\"}")).andExpect(status().isOk());
        mvc.perform(json(post(refer), "dev-asha", agencyBody)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("case_closed"));
        mvc.perform(json(post("/api/v1/support-referrals/" + agencyId + "/end"), "dev-asha", "{\"status\":\"WITHDRAWN\",\"note\":\"No longer needed\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.referrals[1].status").value("WITHDRAWN"));
        assertEquals(2, ownerCount("select count(*) from audit_event where action = 'support_referral.raised' and resource_id = '" + caseId + "'"));
        assertEquals(2, ownerCount("select count(*) from audit_event where action = 'support_referral.ended' and resource_id = '" + caseId + "'"));
    }

    @Test
    void reportsAndLettersAreKeptWithACaseAndOnlyCaseStaffSeeThem() throws Exception {
        String vivaan = "13000000-0000-4000-8000-000000000021";
        String caseId = JsonPath.read(mvc.perform(json(post("/api/v1/students/" + vivaan + "/support-cases"), "dev-asha",
            "{\"category\":\"LEARNING\",\"title\":\"Assessment report on file\"}")).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        String files = "/api/v1/support-cases/" + caseId + "/files";
        byte[] pdf = "%PDF-1.4 report".getBytes(java.nio.charset.StandardCharsets.UTF_8);

        // Teachers and guardians see nothing; the file must be a real PDF, PNG or JPEG.
        mvc.perform(multipart(files).file(new MockMultipartFile("file", "r.pdf", "application/pdf", pdf)).header("Authorization", dev("dev-ravi"))).andExpect(status().isNotFound());
        mvc.perform(multipart(files).file(new MockMultipartFile("file", "r.pdf", "application/pdf", pdf)).header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
        mvc.perform(multipart(files).file(new MockMultipartFile("file", "r.pdf", "application/pdf", "<html>x</html>".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
            .header("Authorization", dev("dev-asha"))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("unsupported_file"));
        String fileId = JsonPath.read(mvc.perform(multipart(files).file(new MockMultipartFile("file", "../report", "application/pdf", pdf)).header("Authorization", dev("dev-asha")))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.files", hasSize(1))).andExpect(jsonPath("$.files[0].fileName").value("report.pdf"))
            .andReturn().getResponse().getContentAsString(), "$.files[0].id");

        // Case staff read it in the case and download it as an attachment, audited; others get "not found".
        mvc.perform(as(get("/api/v1/support-cases/" + caseId), "dev-asha")).andExpect(jsonPath("$.files", hasSize(1)));
        byte[] got = mvc.perform(as(get(files + "/" + fileId), "dev-asha")).andExpect(status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment")))
            .andReturn().getResponse().getContentAsByteArray();
        org.junit.jupiter.api.Assertions.assertArrayEquals(pdf, got);
        mvc.perform(as(get(files + "/" + fileId), "dev-ravi")).andExpect(status().isNotFound());
        mvc.perform(as(get(files + "/" + fileId), "dev-meera")).andExpect(status().isNotFound());
        mvc.perform(as(get(files + "/00000000-0000-4000-8000-000000000999"), "dev-asha")).andExpect(status().isNotFound());
        assertEquals(1, ownerCount("select count(*) from audit_event where action = 'support_case.file_read' and resource_id = '" + caseId + "'"));

        // At most ten files; a closed case takes none.
        for (int i = 2; i <= 10; i++) {
            mvc.perform(multipart(files).file(new MockMultipartFile("file", "r" + i + ".pdf", "application/pdf", pdf)).header("Authorization", dev("dev-asha"))).andExpect(status().isCreated());
        }
        mvc.perform(multipart(files).file(new MockMultipartFile("file", "r11.pdf", "application/pdf", pdf)).header("Authorization", dev("dev-asha")))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("too_many_files"));
        mvc.perform(json(post("/api/v1/support-cases/" + caseId + "/status"), "dev-asha", "{\"status\":\"CLOSED\",\"reason\":\"Settled well\"}")).andExpect(status().isOk());
        mvc.perform(multipart(files).file(new MockMultipartFile("file", "late.pdf", "application/pdf", pdf)).header("Authorization", dev("dev-asha")))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("case_closed"));
        mvc.perform(as(get(files + "/" + fileId), "dev-asha")).andExpect(status().isOk());
    }

    @Test
    void theCounsellorAcceptsOrDeclinesAReferralAndEveryoneConcernedIsTold() throws Exception {
        ownerUpdate("""
            insert into person (id, tenant_id, school_ref, given_name, family_name) values ('13000000-0000-4000-8000-000000000f41', '10000000-0000-4000-8000-000000000001', 'STF-IT-f41', 'Esha', 'Counsellor')
              on conflict (id) do nothing;
            insert into identity (tenant_id, person_id, issuer, subject, email)
              values ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000f41', 'dev', 'dev-sp-c2', 'dev-sp-c2@example.invalid') on conflict do nothing;
            insert into role_grant (tenant_id, person_id, role_key, scope_level, scope_id, reason)
              select '10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000f41', 'counsellor', 'CAMPUS', '12000000-0000-4000-8000-000000000002', 'it'
               where not exists (select 1 from role_grant where person_id = '13000000-0000-4000-8000-000000000f41');
            """);
        String c2 = "13000000-0000-4000-8000-000000000f41";
        String year2 = "15000000-0000-4000-8000-000000000002";
        String caseId = JsonPath.read(mvc.perform(json(post("/api/v1/students/13000000-0000-4000-8000-000000000021/support-cases"), "dev-asha",
            "{\"category\":\"WELLBEING\",\"title\":\"Counsellor answers\"}")).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        String refer = "/api/v1/support-cases/" + caseId + "/referrals";
        String body = "{\"kind\":\"COUNSELLOR\",\"counsellorId\":\"" + c2 + "\",\"reason\":\"Withdrawn and tearful in class\"}";

        // Referring tells the counsellor, without naming the child.
        String first = JsonPath.read(mvc.perform(json(post(refer), "dev-asha", body)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.referrals[0].id");
        assertEquals(1, ownerCount("select count(*) from notice n join notice_delivery d on d.notice_id = n.id where n.kind = 'SUPPORT' and n.title = 'A child has been referred to you' and d.recipient_person_id = '" + c2 + "' and d.channel = 'IN_APP'"));
        assertEquals(0, ownerCount("select count(*) from notice where kind = 'SUPPORT' and body like '%Vivaan%'"));

        // Only the counsellor named answers: not the person who referred, not a teacher.
        String accept = "/api/v1/support-referrals/" + first + "/accept";
        mvc.perform(as(post(accept), "dev-asha")).andExpect(status().isForbidden());
        mvc.perform(as(post(accept), "dev-ravi")).andExpect(status().isNotFound());
        mvc.perform(as(post(accept), "dev-sp-c2")).andExpect(status().isOk()).andExpect(jsonPath("$.referrals[0].status").value("ACCEPTED"))
            .andExpect(jsonPath("$.referrals[0].acceptedAt").isNotEmpty());
        assertEquals(1, ownerCount("select count(*) from notice n join notice_delivery d on d.notice_id = n.id where n.kind = 'SUPPORT' and n.title = 'A referral was accepted' and d.recipient_person_id = '13000000-0000-4000-8000-000000000001' and d.channel = 'IN_APP'"));
        mvc.perform(as(post(accept), "dev-sp-c2")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("referral_answered"));
        mvc.perform(json(post("/api/v1/support-referrals/" + first + "/decline"), "dev-sp-c2", "{\"note\":\"Changed my mind\"}")).andExpect(status().isConflict());

        // An accepted referral stays in the counsellor's queue until it is ended.
        mvc.perform(as(get("/api/v1/academic-years/" + year2 + "/support-referrals?mine=true&status=ACTIVE"), "dev-sp-c2")).andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].status").value("ACCEPTED"));

        // Declining needs a reason; the person who referred is told.
        String second = JsonPath.read(mvc.perform(json(post(refer), "dev-asha", body.replace("tearful", "very tearful"))).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString(), "$.referrals[1].id");
        String decline = "/api/v1/support-referrals/" + second + "/decline";
        mvc.perform(json(post(decline), "dev-sp-c2", "{\"note\":\"no\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(decline), "dev-asha", "{\"note\":\"Not my area\"}")).andExpect(status().isForbidden());
        mvc.perform(json(post(decline), "dev-sp-c2", "{\"note\":\"Not my area\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.referrals[1].status").value("DECLINED")).andExpect(jsonPath("$.referrals[1].outcomeNote").value("Not my area"));
        assertEquals(1, ownerCount("select count(*) from notice n join notice_delivery d on d.notice_id = n.id where n.kind = 'SUPPORT' and n.title = 'A referral was declined' and d.recipient_person_id = '13000000-0000-4000-8000-000000000001' and d.channel = 'IN_APP'"));
        mvc.perform(as(get("/api/v1/academic-years/" + year2 + "/support-referrals?mine=true&status=ACTIVE"), "dev-sp-c2")).andExpect(jsonPath("$", hasSize(1)));

        // The counsellor ends the accepted one; an agency referral has no counsellor to answer it.
        mvc.perform(json(post("/api/v1/support-referrals/" + first + "/end"), "dev-sp-c2", "{\"status\":\"COMPLETED\",\"note\":\"Four sessions held\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.referrals[0].status").value("COMPLETED"));
        String agency = JsonPath.read(mvc.perform(json(post(refer), "dev-asha", "{\"kind\":\"EXTERNAL\",\"agency\":\"Clinic\",\"reason\":\"Needs an assessment we cannot give\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.referrals[2].id");
        mvc.perform(as(post("/api/v1/support-referrals/" + agency + "/accept"), "dev-sp-c2")).andExpect(status().isForbidden());
    }
}
