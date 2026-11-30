package com.schoomano;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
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
}
