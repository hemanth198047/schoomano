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

/** B214: read endpoints that no other test reached answer 200 for the people who may read them. What they contain is asserted by the feature tests next to them. */
class SuccessPathsApiIT extends ApiITSupport {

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

    private void ok(String url, String who) throws Exception {
        mvc.perform(get(url).header("Authorization", dev(who))).andExpect(status().isOk());
    }

    @Test
    void readEndpointsAnswerForThosePeopleWhoMayRead() throws Exception {
        String admin = "dev-asha";
        String yearId = "15000000-0000-4000-8000-000000000001";
        String section = ownerString("select md5('section-CBSE-K12-5-A')::uuid");
        ok("/api/v1/campuses/" + CAMPUS + "/houses", admin);
        ok("/api/v1/campuses/" + CAMPUS + "/rooms", admin);
        ok("/api/v1/campuses/" + CAMPUS + "/teachers", admin);
        ok("/api/v1/campuses/" + CAMPUS + "/fee-heads", admin);
        ok("/api/v1/campuses/" + CAMPUS + "/chart-of-accounts", admin);
        ok("/api/v1/campuses/" + CAMPUS + "/hostel/rooms", admin);
        ok("/api/v1/academic-years/" + yearId + "/imports", admin);
        ok("/api/v1/custom-roles", admin);
        ok("/api/v1/config/flag.ai.enabled/versions", admin);
        ok("/api/v1/sections/" + section + "/assessments", admin);
    }

    private static org.springframework.test.web.servlet.ResultMatcher refused() {
        return result -> {
            int st = result.getResponse().getStatus();
            org.junit.jupiter.api.Assertions.assertTrue(st == 403 || st == 404, "expected the request to be refused, got " + st);
        };
    }

    @Test
    void peopleWhoHoldOtherRolesAreRefusedWhereThePermissionIsNotTheirs() throws Exception {
        staff("8c1", "dev-rg-lib", "librarian");
        String year = "15000000-0000-4000-8000-000000000001";
        // A librarian, a teacher and a guardian each see the school, but not what belongs to finance, the office or the health room.
        for (String who : new String[] {"dev-rg-lib", "dev-ravi", "dev-meera"}) {
            mvc.perform(get("/api/v1/academic-years/" + year + "/fee-plans").header("Authorization", dev(who))).andExpect(refused());
            mvc.perform(post("/api/v1/academic-years/" + year + "/late-fees").header("Authorization", dev(who))).andExpect(refused());
            mvc.perform(json(post("/api/v1/campuses/" + CAMPUS + "/chart-of-accounts"), who, "{\"code\":\"ZZ9\",\"name\":\"Nope account\",\"type\":\"ASSET\"}"))
                .andExpect(refused());
            mvc.perform(get("/api/v1/academic-years/" + year + "/imports").header("Authorization", dev(who))).andExpect(refused());
            mvc.perform(json(post("/api/v1/students/" + ANAYA + "/vaccinations"), who, "{\"vaccine\":\"MMR\",\"givenOn\":\"2026-01-10\"}")).andExpect(refused());
        }
        // The list of budgets is for people who raise or approve purchases.
        mvc.perform(get("/api/v1/academic-years/" + year + "/budgets").header("Authorization", dev("dev-rg-lib"))).andExpect(refused());
        mvc.perform(get("/api/v1/academic-years/" + year + "/budgets").header("Authorization", dev("dev-meera"))).andExpect(refused());
    }

    @Test
    void moreRolesAreRefusedOnRecordsThatAreNotTheirs() throws Exception {
        staff("8c1", "dev-rg-lib", "librarian");
        String year = "15000000-0000-4000-8000-000000000001";
        String ravi = "13000000-0000-4000-8000-000000000004";
        for (String who : new String[] {"dev-rg-lib", "dev-meera"}) {
            // Handing out roles, and ending them, is for the group administrator only.
            mvc.perform(json(post("/api/v1/staff/" + ravi + "/roles"), who,
                "{\"roleKey\":\"teacher\",\"scopeLevel\":\"CAMPUS\",\"scopeId\":\"" + CAMPUS + "\",\"reason\":\"Trying to give myself more\"}")).andExpect(refused());
            mvc.perform(json(post("/api/v1/staff/" + ravi + "/roles/" + java.util.UUID.randomUUID() + "/end"), who, "{\"reason\":\"Trying to remove a role\"}")).andExpect(refused());
            // Notice templates, the counsellor list, the timetable status, the household and the guardians of a child.
            mvc.perform(json(post("/api/v1/campuses/" + CAMPUS + "/notice-templates"), who, "{\"title\":\"A template\",\"body\":\"Some words\"}")).andExpect(refused());
            mvc.perform(get("/api/v1/academic-years/" + year + "/counsellors").header("Authorization", dev(who))).andExpect(refused());
            mvc.perform(get("/api/v1/academic-years/" + year + "/timetable/status").header("Authorization", dev(who))).andExpect(refused());
            mvc.perform(post("/api/v1/students/" + ANAYA + "/household/leave").header("Authorization", dev(who))).andExpect(refused());
            mvc.perform(json(post("/api/v1/students/" + ANAYA + "/guardians"), who,
                "{\"givenName\":\"Extra\",\"mobile\":\"9845011122\",\"relationshipType\":\"OTHER\",\"status\":\"ACTIVE\",\"capabilities\":[],\"pickupConfirmed\":false,\"reason\":\"Adding myself\"}"))
                .andExpect(refused());
            mvc.perform(get("/api/v1/campuses/" + CAMPUS + "/workflow-requests?view=inbox").header("Authorization", dev(who))).andExpect(refused());
            mvc.perform(get("/api/v1/campuses/" + CAMPUS + "/attendance/conflicts").header("Authorization", dev(who))).andExpect(status().isNotFound());
        }
    }

    @Test
    void aSafeguardingLeadCannotSendALeaveRequestThroughAWorkflowChain() throws Exception {
        staff("8c2", "dev-rg-sg", "safeguarding_lead");
        ownerUpdate("""
            insert into staff_profile (tenant_id, person_id, campus_id, employee_no, designation, employment_type, joined_on)
              values ('%s', '13000000-0000-4000-8000-0000000008c2', '%s', 'ZZ-RG-8C2', 'Counsellor', 'FULL_TIME', '2020-04-01') on conflict do nothing
            """.formatted(TENANT, CAMPUS));
        // The safeguarding lead may ask for leave, but does not take part in the school's approval chains.
        mvc.perform(json(post("/api/v1/academic-years/15000000-0000-4000-8000-000000000001/leave-requests"), "dev-rg-sg",
            "{\"leaveType\":\"CASUAL\",\"fromDate\":\"2026-12-28\",\"toDate\":\"2026-12-29\",\"reason\":\"Family event\",\"chainId\":\"" + java.util.UUID.randomUUID() + "\"}"))
            .andExpect(refused());
    }
}
