package com.schoomano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B21: trips planned by the campus, consent given by guardians, headcount taken on the day. */
class TripApiIT extends ApiITSupport {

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
    void theOfficeWritesTheSafetyPlanRemindsGuardiansAndPrintsTheDaySheet() throws Exception {
        staff("f01", "dev-tp-f01", "campus_admin");
        staff("f02", "dev-tp-f02", "teacher");
        ownerUpdate("""
            insert into staff_profile (tenant_id, person_id, campus_id, employee_no, designation, employment_type, joined_on)
              values ('%1$s', '13000000-0000-4000-8000-000000000f01', '%2$s', 'ZZ-TP-F01', 'Admin', 'FULL_TIME', '2020-01-01'),
                     ('%1$s', '13000000-0000-4000-8000-000000000f02', '%2$s', 'ZZ-TP-F02', 'Teacher', 'FULL_TIME', '2020-01-01') on conflict do nothing
            """.formatted(TENANT, CAMPUS));
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        String body = "{\"name\":\"ZZ Safety walk\",\"destination\":\"Lalbagh\",\"tripDate\":\"" + today + "\",\"costPaise\":0,\"consentDeadline\":\"" + today + "\"}";
        String trip = JsonPath.read(create("/api/v1/academic-years/" + YEAR + "/trips", "dev-tp-f01", body), "$.id");
        String base = "/api/v1/trips/" + trip;
        mvc.perform(json(post(base + "/participants"), "dev-tp-f01", "{\"studentIds\":[\"" + ANAYA + "\"]}")).andExpect(status().isOk());

        // Not ready until the plan, a lead and the answers are in; only the office writes it.
        mvc.perform(as(get(base + "/readiness"), "dev-tp-f02")).andExpect(status().isOk()).andExpect(jsonPath("$.ready").value(false))
            .andExpect(jsonPath("$.awaitingAnswer").value(1));
        String plan = "{\"riskAssessment\":\"Roads crossed in a line, water carried, first aid kit with the lead.\",\"maxStudentsPerStaff\":10,\"emergencyLine\":\"+91 80 5550 1000\"}";
        mvc.perform(json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(base + "/plan"), "dev-tp-f02", plan)).andExpect(status().isNotFound());
        mvc.perform(json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(base + "/plan"), "dev-tp-f01", plan.replace("Roads crossed in a line, water carried, first aid kit with the lead.", "short")))
            .andExpect(status().isBadRequest());
        mvc.perform(json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(base + "/plan"), "dev-tp-f01", plan)).andExpect(status().isOk())
            .andExpect(jsonPath("$.plan.maxStudentsPerStaff").value(10));
        String lead = "{\"staffId\":\"13000000-0000-4000-8000-000000000f02\",\"role\":\"LEAD\"}";
        mvc.perform(json(post(base + "/staff"), "dev-tp-f01", "{\"staffId\":\"" + ANAYA + "\",\"role\":\"LEAD\"}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("not_staff"));
        mvc.perform(json(post(base + "/staff"), "dev-tp-f01", lead)).andExpect(status().isCreated()).andExpect(jsonPath("$.staff[0].role").value("LEAD"));
        mvc.perform(json(post(base + "/staff"), "dev-tp-f01", "{\"staffId\":\"13000000-0000-4000-8000-000000000f01\",\"role\":\"LEAD\"}")).andExpect(status().isConflict());

        // The guardians who have not answered are reminded, once a day.
        mvc.perform(json(post(base + "/remind-consent"), "dev-tp-f02", "{}")).andExpect(status().isNotFound());
        mvc.perform(json(post(base + "/remind-consent"), "dev-tp-f01", "{}")).andExpect(status().isOk()).andExpect(jsonPath("$.guardians").value(org.hamcrest.Matchers.greaterThan(0)));
        mvc.perform(json(post(base + "/remind-consent"), "dev-tp-f01", "{}")).andExpect(status().isOk()).andExpect(jsonPath("$.guardians").value(0));

        // Once consent is given the child is on the day sheet with a guardian to ring, and the trip is ready.
        mvc.perform(json(post(base + "/consent"), "dev-meera", "{\"studentId\":\"" + ANAYA + "\",\"decision\":\"GIVEN\"}")).andExpect(status().isOk());
        mvc.perform(as(get(base + "/readiness"), "dev-tp-f01")).andExpect(status().isOk()).andExpect(jsonPath("$.ready").value(true))
            .andExpect(jsonPath("$.staffNeeded").value(1));
        mvc.perform(as(get(base + "/day-sheet"), "dev-tp-f02")).andExpect(status().isOk()).andExpect(jsonPath("$.emergencyLine").value("+91 80 5550 1000"))
            .andExpect(jsonPath("$.children[0].guardians.length()").value(org.hamcrest.Matchers.greaterThan(0)));
        mvc.perform(as(get(base + "/day-sheet"), "dev-meera")).andExpect(status().isNotFound());

        // A cancelled trip takes no more changes (and drops out of the child's list for the other tests).
        mvc.perform(json(post(base + "/cancel"), "dev-tp-f01", "{}")).andExpect(status().isOk());
        mvc.perform(json(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(base + "/plan"), "dev-tp-f01", plan)).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("trip_closed"));
    }

    @Test
    void campusPlansGuardianConsentsStaffCountHeads() throws Exception {
        staff("f01", "dev-tp-f01", "campus_admin");
        staff("f02", "dev-tp-f02", "teacher");
        String list = "/api/v1/academic-years/" + YEAR + "/trips";
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        String body = "{\"name\":\"IT Museum\",\"destination\":\"Science Museum\",\"tripDate\":\"" + today + "\",\"costPaise\":50000,\"consentDeadline\":\"" + today + "\",\"capacity\":5}";

        // Planning is for the campus office.
        mvc.perform(json(post(list), "dev-tp-f02", body)).andExpect(status().isNotFound());
        mvc.perform(json(post(list), "dev-meera", body)).andExpect(status().isNotFound());
        mvc.perform(json(post(list), "dev-tp-f01", body.replace("\"consentDeadline\":\"" + today + "\"", "\"consentDeadline\":\"" + today.plusDays(1) + "\"")))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("deadline_after_trip"));
        mvc.perform(json(post(list), "dev-tp-f01", body.replace("\"tripDate\":\"" + today + "\"", "\"tripDate\":\"" + today.minusDays(2) + "\"")
                .replace("\"consentDeadline\":\"" + today + "\"", "\"consentDeadline\":\"" + today.minusDays(3) + "\"")))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("trip_in_past"));
        String trip = JsonPath.read(create(list, "dev-tp-f01", body), "$.id");
        mvc.perform(as(get(list), "dev-tp-f02")).andExpect(status().isOk());
        // B177: the year's trip report has a line for it (nobody invited yet, so no consent percentage); parents cannot read it.
        String report = "/api/v1/academic-years/" + YEAR + "/trips/report";
        mvc.perform(as(get(report), "dev-meera")).andExpect(status().isNotFound());
        mvc.perform(as(get(report), "dev-tp-f02")).andExpect(status().isOk())
            .andExpect(jsonPath("$.trips[?(@.tripId=='" + trip + "')].invited").value(0))
            .andExpect(jsonPath("$.totals.trips").isNumber());

        // Only students enrolled this year are invited; the teacher cannot invite.
        String invite = "/api/v1/trips/" + trip + "/participants";
        mvc.perform(json(post(invite), "dev-tp-f02", "{\"studentIds\":[\"" + ANAYA + "\"]}")).andExpect(status().isNotFound());
        mvc.perform(json(post(invite), "dev-tp-f01", "{\"studentIds\":[\"" + YEAR2_ONLY + "\"]}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_student"));

        // Counting heads needs consent first; nothing is recorded for a child nobody consented for.
        String heads = "/api/v1/trips/" + trip + "/headcount";
        String depart = "{\"studentId\":\"" + ANAYA + "\",\"checkpoint\":\"DEPARTED\"}";
        mvc.perform(json(post(invite), "dev-tp-f01", "{\"studentIds\":[\"" + ANAYA + "\"]}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.added").value(1));
        mvc.perform(json(post(invite), "dev-tp-f01", "{\"studentIds\":[\"" + ANAYA + "\"]}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.added").value(0)).andExpect(jsonPath("$.alreadyOnList").value(1));
        mvc.perform(json(post(heads), "dev-tp-f02", depart)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("no_consent"));

        // The guardian decides for their own child; the restricted guardian and other schools cannot.
        String consent = "/api/v1/trips/" + trip + "/consent";
        mvc.perform(json(post(consent), "dev-karan", "{\"studentId\":\"" + ANAYA + "\",\"decision\":\"GIVEN\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(consent), "dev-other", "{\"studentId\":\"" + ANAYA + "\",\"decision\":\"GIVEN\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(consent), "dev-tp-f01", "{\"studentId\":\"" + ANAYA + "\",\"decision\":\"GIVEN\"}")).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/v1/students/" + ANAYA + "/trips"), "dev-karan")).andExpect(status().isNotFound());
        mvc.perform(json(post(consent), "dev-meera", "{\"studentId\":\"" + ANAYA + "\",\"decision\":\"MAYBE\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(consent), "dev-meera", "{\"studentId\":\"" + ANAYA + "\",\"decision\":\"DECLINED\",\"note\":\"Unwell\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.replacedEarlier").value(false));
        mvc.perform(as(get("/api/v1/students/" + ANAYA + "/trips"), "dev-meera")).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].name").value("IT Museum")).andExpect(jsonPath("$[0].consent").value("DECLINED"))
            .andExpect(jsonPath("$[0].canDecide").value(true)).andExpect(jsonPath("$[0].costPaise").value(50000));
        mvc.perform(json(post(heads), "dev-tp-f02", depart)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("no_consent"));
        mvc.perform(json(post(consent), "dev-meera", "{\"studentId\":\"" + ANAYA + "\",\"decision\":\"GIVEN\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.replacedEarlier").value(true));
        mvc.perform(as(get(invite), "dev-tp-f02")).andExpect(status().isOk()).andExpect(jsonPath("$[0].consent").value("GIVEN"));
        assertEquals(2, ownerCount("select count(*) from trip_consent where trip_id = '" + trip + "'"));

        // The day: leave, then return; retries are harmless; strangers are refused.
        mvc.perform(json(post(heads), "dev-meera", depart)).andExpect(status().isNotFound());
        mvc.perform(json(post(heads), "dev-tp-f02", depart.replace("DEPARTED", "RETURNED"))).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("not_departed"));
        mvc.perform(json(post(heads), "dev-tp-f02", depart)).andExpect(status().isOk()).andExpect(jsonPath("$.replayed").value(false));
        mvc.perform(json(post(heads), "dev-tp-f02", depart)).andExpect(status().isOk()).andExpect(jsonPath("$.replayed").value(true));
        mvc.perform(json(post(heads), "dev-tp-f02", depart.replace("DEPARTED", "RETURNED"))).andExpect(status().isOk());
        mvc.perform(as(get(list), "dev-tp-f02")).andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id=='" + trip + "')].given").value(1))
            .andExpect(jsonPath("$[?(@.id=='" + trip + "')].departed").value(1)).andExpect(jsonPath("$[?(@.id=='" + trip + "')].returned").value(1));

        // Closing the trip: teachers cannot; the office can, once.
        mvc.perform(post("/api/v1/trips/" + trip + "/complete").header("Authorization", dev("dev-tp-f02"))).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/trips/" + trip + "/complete").header("Authorization", dev("dev-tp-f01"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("COMPLETED"));
        mvc.perform(post("/api/v1/trips/" + trip + "/complete").header("Authorization", dev("dev-tp-f01"))).andExpect(status().isConflict());

        // A trip whose deadline has gone cannot take new decisions; a cancelled trip leaves the parent's list.
        String late = JsonPath.read(create(list, "dev-tp-f01", body.replace("IT Museum", "IT Fort").replace("\"tripDate\":\"" + today + "\"", "\"tripDate\":\"" + today.plusDays(10) + "\"")
            .replace("\"consentDeadline\":\"" + today + "\"", "\"consentDeadline\":\"" + today.minusDays(1) + "\"")), "$.id");
        mvc.perform(json(post("/api/v1/trips/" + late + "/participants"), "dev-tp-f01", "{\"studentIds\":[\"" + ANAYA + "\"]}")).andExpect(status().isOk());
        mvc.perform(json(post("/api/v1/trips/" + late + "/consent"), "dev-meera", "{\"studentId\":\"" + ANAYA + "\",\"decision\":\"GIVEN\"}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("deadline_passed"));
        mvc.perform(post("/api/v1/trips/" + late + "/cancel").header("Authorization", dev("dev-tp-f01"))).andExpect(status().isOk());

        // The office can take a student or a staff member back off an open trip; others cannot.
        String third = JsonPath.read(create(list, "dev-tp-f01", body.replace("IT Museum", "IT Dam").replace("\"tripDate\":\"" + today + "\"", "\"tripDate\":\"" + today.plusDays(12) + "\"")
            .replace("\"consentDeadline\":\"" + today + "\"", "\"consentDeadline\":\"" + today.plusDays(5) + "\"")), "$.id");
        mvc.perform(json(post("/api/v1/trips/" + third + "/participants"), "dev-tp-f01", "{\"studentIds\":[\"" + ANAYA + "\"]}")).andExpect(status().isOk());
        String part = ownerString("select id from trip_participant where trip_id = '" + third + "'");
        mvc.perform(post("/api/v1/trip-participants/" + part + "/remove").header("Authorization", dev("dev-tp-f02"))).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/trip-participants/" + part + "/remove").header("Authorization", dev("dev-tp-f01"))).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REMOVED"));
        mvc.perform(post("/api/v1/trip-participants/" + part + "/remove").header("Authorization", dev("dev-tp-f01"))).andExpect(status().isConflict());
        mvc.perform(json(post("/api/v1/trips/" + third + "/staff"), "dev-tp-f01", "{\"staffId\":\"13000000-0000-4000-8000-000000000f02\",\"role\":\"ATTENDANT\"}")).andExpect(status().isCreated());
        String gone = "/api/v1/trips/" + third + "/staff/13000000-0000-4000-8000-000000000f02";
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(gone).header("Authorization", dev("dev-tp-f02"))).andExpect(status().isNotFound());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(gone).header("Authorization", dev("dev-tp-f01"))).andExpect(status().isOk());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(gone).header("Authorization", dev("dev-tp-f01"))).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/v1/students/" + ANAYA + "/trips"), "dev-meera")).andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void theTripFeeIsInvoicedOncePerChildWithConsent() throws Exception {
        staff("f01", "dev-tp-f01", "campus_admin");
        staff("f02", "dev-tp-f02", "teacher");
        staff("f03", "dev-tp-f03", "finance_officer");
        String list = "/api/v1/academic-years/" + YEAR + "/trips";
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        String body = "{\"name\":\"IT Fee Trip\",\"destination\":\"Fort\",\"tripDate\":\"" + today + "\",\"costPaise\":75000,\"consentDeadline\":\"" + today + "\"}";
        String trip = JsonPath.read(create(list, "dev-tp-f01", body), "$.id");
        String free = JsonPath.read(create(list, "dev-tp-f01", body.replace("IT Fee Trip", "IT Free Trip").replace("75000", "0")), "$.id");
        String cancelled = JsonPath.read(create(list, "dev-tp-f01", body.replace("IT Fee Trip", "IT Cancelled Trip")), "$.id");
        mvc.perform(json(post("/api/v1/trips/" + cancelled + "/cancel"), "dev-tp-f01", "{}")).andExpect(status().isOk());
        String invite = "{\"studentIds\":[\"" + ANAYA + "\"]}";
        mvc.perform(json(post("/api/v1/trips/" + trip + "/participants"), "dev-tp-f01", invite)).andExpect(status().isOk());
        String url = "/api/v1/trips/" + trip + "/invoices";
        String due = "{\"dueOn\":\"" + today + "\"}";

        // Only those with fee rights may; a teacher, the campus office without fee rights and a guardian are told nothing.
        mvc.perform(json(post(url), "dev-tp-f02", due)).andExpect(status().isNotFound());
        mvc.perform(json(post(url), "dev-tp-f01", due)).andExpect(status().isNotFound());
        mvc.perform(json(post(url), "dev-meera", due)).andExpect(status().isNotFound());
        mvc.perform(json(post(url), "dev-other", due)).andExpect(status().isNotFound());
        mvc.perform(json(post(url), "dev-tp-f03", "{\"dueOn\":\"" + today.plusDays(1) + "\"}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("due_after_trip"));
        mvc.perform(json(post("/api/v1/trips/" + free + "/invoices"), "dev-tp-f03", due)).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("no_fee"));
        mvc.perform(json(post("/api/v1/trips/" + cancelled + "/invoices"), "dev-tp-f03", due)).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("trip_cancelled"));

        try {
            // Without consent nobody is billed.
            mvc.perform(json(post(url), "dev-tp-f03", due)).andExpect(status().isOk())
                .andExpect(jsonPath("$.invoiced").value(0)).andExpect(jsonPath("$.withoutConsent").value(1));
            assertEquals(0, ownerCount("select count(*) from invoice where batch_key = 'trip-" + trip + "'"));

            // With consent the child is billed the trip fee, once.
            mvc.perform(json(post("/api/v1/trips/" + trip + "/consent"), "dev-meera", "{\"studentId\":\"" + ANAYA + "\",\"decision\":\"GIVEN\"}")).andExpect(status().isOk());
            mvc.perform(json(post(url), "dev-tp-f03", due)).andExpect(status().isOk())
                .andExpect(jsonPath("$.invoiced").value(1)).andExpect(jsonPath("$.withoutConsent").value(0)).andExpect(jsonPath("$.totalPaise").value(75000));
            mvc.perform(json(post(url), "dev-tp-f03", due)).andExpect(status().isOk())
                .andExpect(jsonPath("$.invoiced").value(0)).andExpect(jsonPath("$.alreadyInvoiced").value(1));
            assertEquals(1, ownerCount("select count(*) from invoice where batch_key = 'trip-" + trip + "' and total_paise = 75000"));
            assertEquals(1, ownerCount("select count(*) from invoice_line l join invoice i on i.id = l.invoice_id where i.batch_key = 'trip-" + trip + "' and l.description = 'Trip: IT Fee Trip'"));
            mvc.perform(as(get("/api/v1/students/" + ANAYA + "/invoices"), "dev-meera")).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.totalPaise==75000)]").isNotEmpty());
            assertEquals(3, ownerCount("select count(*) from audit_event where action = 'trip.fee_invoiced' and resource_id = '" + trip + "'"));
        } finally {
            ownerUpdate("""
                alter table invoice_line disable trigger invoice_line_immutable;
                delete from invoice_line where invoice_id in (select id from invoice where batch_key = 'trip-%1$s');
                delete from invoice where batch_key = 'trip-%1$s';
                alter table invoice_line enable trigger invoice_line_immutable;
                """.formatted(trip));
        }
    }
}
