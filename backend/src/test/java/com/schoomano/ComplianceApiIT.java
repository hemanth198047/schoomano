package com.schoomano;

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

/** B23: the campus compliance register: obligations, owners, evidence that moves the due date. */
class ComplianceApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String YEAR = "15000000-0000-4000-8000-000000000001";
    static final String ANAYA = "13000000-0000-4000-8000-000000000020";
    static final String YEAR2_ONLY = "13000000-0000-4000-8000-000000000021";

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
    void campusKeepsObligationsAndEvidenceMovesTheDueDate() throws Exception {
        staff("e11", "dev-cp-c01", "campus_admin");
        staff("e12", "dev-cp-c02", "principal");
        staff("e13", "dev-cp-c03", "teacher");
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        String items = "/api/v1/campuses/" + CAMPUS + "/compliance-items";
        String fire = "{\"title\":\"IT Fire certificate\",\"category\":\"FIRE_SAFETY\",\"ownerName\":\"Estates head\",\"repeatMonths\":12,\"firstDueOn\":\"" + today.minusDays(5) + "\"}";

        // Only the office adds items; teachers and parents see nothing; the principal looks and records evidence.
        mvc.perform(json(post(items), "dev-cp-c03", fire)).andExpect(status().isNotFound());
        mvc.perform(json(post(items), "dev-meera", fire)).andExpect(status().isNotFound());
        mvc.perform(json(post(items), "dev-cp-c02", fire)).andExpect(status().isNotFound());
        mvc.perform(as(get(items), "dev-cp-c03")).andExpect(status().isNotFound());
        mvc.perform(json(post(items), "dev-cp-c01", fire.replace("FIRE_SAFETY", "MAGIC"))).andExpect(status().isBadRequest());
        String fireId = JsonPath.read(create(items, "dev-cp-c01", fire), "$.id");
        mvc.perform(json(post(items), "dev-cp-c01", fire)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("duplicate_item"));
        mvc.perform(as(get(items), "dev-cp-c02")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id=='" + fireId + "')].standing").value("OVERDUE"));

        // Evidence moves the due date by the repeat interval; the future and backwards expiry are refused.
        String evidence = "/api/v1/compliance-items/" + fireId + "/evidence";
        mvc.perform(json(post(evidence), "dev-cp-c03", "{\"doneOn\":\"" + today + "\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(evidence), "dev-cp-c02", "{\"doneOn\":\"" + today.plusDays(2) + "\"}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_evidence"));
        mvc.perform(json(post(evidence), "dev-cp-c02", "{\"doneOn\":\"" + today + "\",\"validUntil\":\"" + today.minusDays(1) + "\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(evidence), "dev-cp-c02", "{\"doneOn\":\"" + today + "\",\"reference\":\"FS-114\",\"note\":\"Inspected\"}")).andExpect(status().isCreated())
            .andExpect(jsonPath("$.standing").value("CURRENT")).andExpect(jsonPath("$.nextDueOn").value(today.plusMonths(12).toString()))
            .andExpect(jsonPath("$.lastReference").value("FS-114")).andExpect(jsonPath("$.evidenceCount").value(1));
        mvc.perform(as(get(evidence), "dev-cp-c02")).andExpect(status().isOk()).andExpect(jsonPath("$[0].reference").value("FS-114"));
        mvc.perform(as(get(evidence), "dev-cp-c03")).andExpect(status().isNotFound());

        // Earlier evidence never pulls the due date back.
        mvc.perform(json(post(evidence), "dev-cp-c02", "{\"doneOn\":\"" + today.minusMonths(6) + "\"}")).andExpect(status().isCreated())
            .andExpect(jsonPath("$.nextDueOn").value(today.plusMonths(12).toString()));

        // A one-off item is done once evidence is recorded; an expiry sets the next due date.
        String once = JsonPath.read(create(items, "dev-cp-c01", "{\"title\":\"IT Privacy review\",\"category\":\"PRIVACY\",\"ownerName\":\"DPO\",\"firstDueOn\":\""
            + today.plusDays(10) + "\"}"), "$.id");
        mvc.perform(as(get(items), "dev-cp-c01")).andExpect(jsonPath("$[?(@.id=='" + once + "')].standing").value("DUE_SOON"));
        mvc.perform(json(post("/api/v1/compliance-items/" + once + "/evidence"), "dev-cp-c02", "{\"doneOn\":\"" + today + "\"}")).andExpect(status().isCreated())
            .andExpect(jsonPath("$.standing").value("DONE")).andExpect(jsonPath("$.nextDueOn").doesNotExist());
        String licence = JsonPath.read(create(items, "dev-cp-c01", "{\"title\":\"IT Licence\",\"category\":\"STATUTORY\",\"ownerName\":\"Admin\",\"firstDueOn\":\""
            + today.plusDays(3) + "\"}"), "$.id");
        mvc.perform(json(post("/api/v1/compliance-items/" + licence + "/evidence"), "dev-cp-c02", "{\"doneOn\":\"" + today + "\",\"validUntil\":\"" + today.plusYears(3) + "\"}"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.nextDueOn").value(today.plusYears(3).toString())).andExpect(jsonPath("$.standing").value("CURRENT"));

        // Retiring: office only, once; no more evidence afterwards; other schools see nothing.
        mvc.perform(post("/api/v1/compliance-items/" + once + "/retire").header("Authorization", dev("dev-cp-c02"))).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/compliance-items/" + once + "/retire").header("Authorization", dev("dev-cp-c01"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.standing").value("RETIRED"));
        mvc.perform(post("/api/v1/compliance-items/" + once + "/retire").header("Authorization", dev("dev-cp-c01"))).andExpect(status().isConflict());
        mvc.perform(json(post("/api/v1/compliance-items/" + once + "/evidence"), "dev-cp-c02", "{\"doneOn\":\"" + today + "\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("item_retired"));
        mvc.perform(as(get(items), "dev-other")).andExpect(status().isNotFound());
    }

    @Test
    void theEvidencePackListsEveryItemAndTheOverviewCountsEachCampus() throws Exception {
        staff("f11", "dev-cp-g01", "campus_admin");
        staff("f12", "dev-cp-g02", "teacher");
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        String items = "/api/v1/campuses/" + CAMPUS + "/compliance-items";
        String doneItem = JsonPath.read(create(items, "dev-cp-g01", "{\"title\":\"IT Pack extinguishers\",\"category\":\"FIRE_SAFETY\",\"ownerName\":\"Estates\",\"repeatMonths\":6,\"firstDueOn\":\"" + today.minusDays(1) + "\"}"), "$.id");
        create(items, "dev-cp-g01", "{\"title\":\"IT Pack no evidence\",\"category\":\"STATUTORY\",\"ownerName\":\"Office\",\"firstDueOn\":\"" + today.plusDays(90) + "\"}");
        mvc.perform(json(post("/api/v1/compliance-items/" + doneItem + "/evidence"), "dev-cp-g01",
            "{\"doneOn\":\"" + today + "\",\"reference\":\"EXT-7\",\"note\":\"=SUM(1)\"}")).andExpect(status().isCreated());

        String pack = "/api/v1/campuses/" + CAMPUS + "/compliance-pack";
        mvc.perform(as(get(pack), "dev-cp-g02")).andExpect(status().isNotFound());
        mvc.perform(as(get(pack), "dev-meera")).andExpect(status().isNotFound());
        mvc.perform(as(get(pack), "dev-other")).andExpect(status().isNotFound());
        var res = mvc.perform(as(get(pack), "dev-cp-g01")).andExpect(status().isOk()).andReturn().getResponse();
        String csv = res.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        org.junit.jupiter.api.Assertions.assertTrue(res.getContentType().startsWith("text/csv"));
        org.junit.jupiter.api.Assertions.assertTrue(csv.startsWith("category,item,owner,"));
        org.junit.jupiter.api.Assertions.assertTrue(csv.contains("Fire safety,IT Pack extinguishers,Estates,6,"));
        org.junit.jupiter.api.Assertions.assertTrue(csv.contains("EXT-7,'=SUM(1),"), "a note that starts with = is neutralised");
        org.junit.jupiter.api.Assertions.assertTrue(csv.contains("Statutory,IT Pack no evidence,Office,,"), "an item without evidence still appears");
        assertEquals(1, ownerCount("select count(*) from audit_event where action = 'compliance.pack_exported' and resource_id = '" + CAMPUS + "'"));

        // The overview counts what each campus is looking at; people without the right see no campuses.
        mvc.perform(as(get("/api/v1/compliance/overview"), "dev-asha")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.campusId=='" + CAMPUS + "')].dueSoon").isNotEmpty());
        mvc.perform(as(get("/api/v1/compliance/overview"), "dev-cp-g01")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.campusId=='" + CAMPUS + "')]").isNotEmpty());
        mvc.perform(as(get("/api/v1/compliance/overview"), "dev-cp-g02")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(as(get("/api/v1/compliance/overview"), "dev-meera")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void evidenceKeepsCheckedFilesThatOnlyTheRightPeopleOpen() throws Exception {
        staff("f13", "dev-cp-g03", "campus_admin");
        staff("f14", "dev-cp-g04", "teacher");
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        String items = "/api/v1/campuses/" + CAMPUS + "/compliance-items";
        String item = JsonPath.read(create(items, "dev-cp-g03", "{\"title\":\"IT Files licence\",\"category\":\"STATUTORY\",\"ownerName\":\"Office\",\"firstDueOn\":\"" + today + "\"}"), "$.id");
        String evidenceUrl = "/api/v1/compliance-items/" + item + "/evidence";
        mvc.perform(json(post(evidenceUrl), "dev-cp-g03", "{\"doneOn\":\"" + today + "\",\"reference\":\"LIC-1\"}")).andExpect(status().isCreated());
        String evidence = JsonPath.read(mvc.perform(as(get(evidenceUrl), "dev-cp-g03")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$[0].id");
        String files = evidenceUrl + "/" + evidence + "/files";
        byte[] pdf = "%PDF-1.4 licence scan".getBytes(java.nio.charset.StandardCharsets.UTF_8);

        // Only those who may record evidence attach files; the type comes from the bytes, not the name.
        mvc.perform(multipart(files).file(new MockMultipartFile("file", "licence.pdf", "application/pdf", pdf)).header("Authorization", dev("dev-cp-g04"))).andExpect(status().isNotFound());
        mvc.perform(multipart(files).file(new MockMultipartFile("file", "licence.pdf", "application/pdf", pdf)).header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
        mvc.perform(multipart(files).file(new MockMultipartFile("file", "licence.pdf", "application/pdf", "<html>x</html>".getBytes(java.nio.charset.StandardCharsets.UTF_8))).header("Authorization", dev("dev-cp-g03")))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("unsupported_file"));
        mvc.perform(multipart(files).file(new MockMultipartFile("file", "empty.pdf", "application/pdf", new byte[0])).header("Authorization", dev("dev-cp-g03")))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("empty_file"));
        String fileId = JsonPath.read(mvc.perform(multipart(files).file(new MockMultipartFile("file", "../licence scan.pdf", "application/pdf", pdf)).header("Authorization", dev("dev-cp-g03")))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.fileName").value("licence scan.pdf")).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(as(get(evidenceUrl), "dev-cp-g03")).andExpect(jsonPath("$[0].files[0].fileName").value("licence scan.pdf"));

        // Downloads: the right people only, always an attachment, and recorded.
        mvc.perform(as(get(files + "/" + fileId), "dev-cp-g04")).andExpect(status().isNotFound());
        mvc.perform(as(get(files + "/" + fileId), "dev-meera")).andExpect(status().isNotFound());
        mvc.perform(as(get(files + "/13000000-0000-4000-8000-0000000000ff"), "dev-cp-g03")).andExpect(status().isNotFound());
        var res = mvc.perform(as(get(files + "/" + fileId), "dev-cp-g03")).andExpect(status().isOk()).andReturn().getResponse();
        org.junit.jupiter.api.Assertions.assertArrayEquals(pdf, res.getContentAsByteArray());
        org.junit.jupiter.api.Assertions.assertTrue(res.getHeader("Content-Disposition").startsWith("attachment"));
        assertEquals(1, ownerCount("select count(*) from audit_event where action = 'compliance.file_read' and resource_id = '" + item + "'"));

        // Five files at most per item of evidence.
        for (int n = 0; n < 4; n++) {
            mvc.perform(multipart(files).file(new MockMultipartFile("file", "more" + n + ".pdf", "application/pdf", pdf)).header("Authorization", dev("dev-cp-g03"))).andExpect(status().isCreated());
        }
        mvc.perform(multipart(files).file(new MockMultipartFile("file", "sixth.pdf", "application/pdf", pdf)).header("Authorization", dev("dev-cp-g03")))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("too_many_files"));
    }

    @Test
    void anItemCanBeOwnedByALinkedMemberOfStaffAndNobodyElse() throws Exception {
        staff("e15", "dev-cp-h15", "campus_admin");
        staff("e16", "dev-cp-h16", "teacher");
        String office = "13000000-0000-4000-8000-000000000e15";
        String teacher = "13000000-0000-4000-8000-000000000e16";
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        String items = "/api/v1/campuses/" + CAMPUS + "/compliance-items";
        String body = "{\"title\":\"IT Owned item\",\"category\":\"OTHER\",\"ownerName\":\"Estates head\",\"firstDueOn\":\"" + today.plusDays(60) + "\"";

        // A pupil cannot own an item; a member of staff can, and is named in the register.
        mvc.perform(json(post(items), "dev-cp-h15", body + ",\"ownerPersonId\":\"" + ANAYA + "\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("not_staff"));
        String id = JsonPath.read(create(items, "dev-cp-h15", body + ",\"ownerPersonId\":\"" + teacher + "\"}"), "$.id");
        mvc.perform(as(get(items), "dev-cp-h15")).andExpect(jsonPath("$[?(@.id=='" + id + "')].ownerLinkedName").value("dev-cp-h16 Staff"));

        // The pick-list is for managers only and holds staff, not pupils.
        mvc.perform(as(get("/api/v1/campuses/" + CAMPUS + "/compliance-owners"), "dev-cp-h16")).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/v1/campuses/" + CAMPUS + "/compliance-owners"), "dev-cp-h15")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.personId=='" + teacher + "')]").isNotEmpty())
            .andExpect(jsonPath("$[?(@.personId=='" + ANAYA + "')]").isEmpty());

        // Changing the owner: managers only, staff only, audited.
        String owner = "/api/v1/compliance-items/" + id + "/owner";
        mvc.perform(json(post(owner), "dev-cp-h16", "{\"personId\":\"" + office + "\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(owner), "dev-cp-h15", "{\"personId\":\"" + ANAYA + "\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("not_staff"));
        mvc.perform(json(post(owner), "dev-cp-h15", "{\"personId\":\"" + office + "\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.ownerPersonId").value(office));
        assertEquals(1, ownerCount("select count(*) from audit_event where action = 'compliance.owner_set' and resource_id = '" + id + "'"));
        ownerUpdate("update compliance_item set status = 'RETIRED' where id = '" + id + "'");
    }
}
