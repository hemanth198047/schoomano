package com.schoomano;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.schoomano.platform.PaymentGateway;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B8: invoices, offline payments, online payment through the sandbox gateway, the signed webhook and reconciliation. */
class FeeApiIT extends ApiITSupport {

    static final String NORTH = "12000000-0000-4000-8000-000000000001";
    static final String NORTH_YEAR = "15000000-0000-4000-8000-000000000001";
    static final String CBSE = "14000000-0000-4000-8000-000000000001";
    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String FIONA = "13000000-0000-4000-8000-000000000801";

    @Autowired
    PaymentGateway gateway;

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, String who) {
        return b.header("Authorization", dev(who));
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return as(b, who).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static String key() {
        return "key-" + UUID.randomUUID();
    }

    /** Fiona in Grade 7 A, a finance officer, a guardian who may pay and a guardian who may not. */
    private static void fixture() throws Exception {
        ownerUpdate("""
            insert into person (id, tenant_id, school_ref, given_name, family_name) values
              ('13000000-0000-4000-8000-000000000801', '%1$s', 'STU-IT-801', 'Fiona', 'Synthetic') on conflict (id) do nothing;
            insert into student_enrollment (tenant_id, student_person_id, campus_id, academic_year_id, programme_id, class_section_id)
              select '%1$s', '13000000-0000-4000-8000-000000000801', '12000000-0000-4000-8000-000000000001',
                     '15000000-0000-4000-8000-000000000001', '14000000-0000-4000-8000-000000000001', md5('section-CBSE-K12-7-A')::uuid
               where not exists (select 1 from student_enrollment where student_person_id = '13000000-0000-4000-8000-000000000801');
            insert into person (id, tenant_id, school_ref, given_name, family_name) values
              ('13000000-0000-4000-8000-000000000802', '%1$s', 'STF-IT-802', 'Finn', 'Finance') on conflict (id) do nothing;
            insert into identity (tenant_id, person_id, issuer, subject, email)
              values ('%1$s', '13000000-0000-4000-8000-000000000802', 'dev', 'dev-fin802', 'fin802@example.invalid') on conflict do nothing;
            insert into role_grant (tenant_id, person_id, role_key, scope_level, scope_id, reason)
              select '%1$s', '13000000-0000-4000-8000-000000000802', 'finance_officer', 'CAMPUS', '12000000-0000-4000-8000-000000000001', 'it'
               where not exists (select 1 from role_grant where person_id = '13000000-0000-4000-8000-000000000802');
            """.formatted(TENANT));
        String[][] guardians = {{"811", "true"}, {"812", "false"}};
        for (String[] g : guardians) {
            String id = "13000000-0000-4000-8000-000000000" + g[0];
            ownerUpdate("""
                insert into person (id, tenant_id, school_ref, given_name, family_name, mobile_e164)
                  values ('%1$s', '%2$s', 'GRD-IT-%3$s', 'Parent%3$s', 'Synthetic', '+919830000%3$s') on conflict (id) do nothing;
                insert into identity (tenant_id, person_id, issuer, subject, email)
                  values ('%2$s', '%1$s', 'dev', 'dev-g%3$s', 'g%3$s@example.invalid') on conflict do nothing;
                insert into guardian_relationship (tenant_id, guardian_person_id, student_person_id, relationship_type, status,
                                                   can_view_attendance, can_view_academic, can_pay_fees, can_give_consent, can_receive_notices)
                  select '%2$s', '%1$s', '%4$s', 'GUARDIAN', 'ACTIVE', true, true, %5$s, true, true
                   where not exists (select 1 from guardian_relationship where guardian_person_id = '%1$s');
                """.formatted(id, TENANT, g[0], FIONA, g[1]));
        }
    }

    private String issue(String lines) throws Exception {
        String body = "{\"studentId\":\"" + FIONA + "\",\"dueOn\":\"2099-04-30\",\"lines\":" + lines + "}";
        return JsonPath.read(mvc.perform(json(post("/api/v1/academic-years/" + NORTH_YEAR + "/invoices"), "dev-fin802", body))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.invoice.id");
    }

    private void signedEvent(String id, String order, long amount, String outcome, String expected) throws Exception {
        String body = "{\"eventId\":\"" + id + "\",\"orderId\":\"" + order + "\",\"paymentId\":\"pay_" + id + "\",\"amountPaise\":" + amount
            + ",\"status\":\"" + outcome + "\"}";
        mvc.perform(post("/api/v1/payments/webhook").contentType(MediaType.APPLICATION_JSON).header("X-Signature", gateway.sign(body)).content(body))
            .andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value(expected));
    }

    @Test
    void financeIssuesAndOnlyFinanceCan() throws Exception {
        fixture();
        String url = "/api/v1/academic-years/" + NORTH_YEAR + "/invoices";
        String body = "{\"studentId\":\"" + FIONA + "\",\"dueOn\":\"2099-04-30\",\"lines\":[{\"description\":\"Tuition\",\"amountPaise\":2500000},"
            + "{\"description\":\"Bus\",\"amountPaise\":500000}]}";
        mvc.perform(json(post(url), "dev-g811", body)).andExpect(status().isNotFound());
        mvc.perform(json(post(url), "dev-fin802", body)).andExpect(status().isCreated())
            .andExpect(jsonPath("$.invoice.totalPaise").value(3000000)).andExpect(jsonPath("$.invoice.status").value("ISSUED"))
            .andExpect(jsonPath("$.lines", hasSize(2)));
        mvc.perform(json(post(url), "dev-fin802", "{\"studentId\":\"" + FIONA + "\",\"dueOn\":\"2099-04-30\",\"lines\":[]}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(url), "dev-fin802", "{\"studentId\":\"" + FIONA + "\",\"dueOn\":\"2099-04-30\",\"lines\":[{\"description\":\"Odd\",\"amountPaise\":0}]}"))
            .andExpect(status().isBadRequest());
        mvc.perform(as(get(url), "dev-g811")).andExpect(status().isNotFound());
        mvc.perform(as(get(url + "?studentId=" + FIONA), "dev-fin802")).andExpect(status().isOk());
    }

    @Test
    void bulkIssuingTwiceDoesNotDuplicate() throws Exception {
        fixture();
        String section = ownerString("select md5('section-CBSE-K12-7-A')::uuid::text");
        String url = "/api/v1/academic-years/" + NORTH_YEAR + "/invoices/bulk";
        String body = "{\"sectionId\":\"" + section + "\",\"dueOn\":\"2099-06-30\",\"batchKey\":\"term-1-" + UUID.randomUUID().toString().substring(0, 8)
            + "\",\"lines\":[{\"description\":\"Term 1\",\"amountPaise\":1000000}]}";
        String first = mvc.perform(json(post(url), "dev-fin802", body)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        int created = JsonPath.read(first, "$.created");
        mvc.perform(json(post(url), "dev-fin802", body)).andExpect(status().isCreated())
            .andExpect(jsonPath("$.created").value(0)).andExpect(jsonPath("$.skipped").value(created));
    }

    @Test
    void aClassCanBeIssuedInInstalmentsADoubleRequestDoesNotRepeatThem() throws Exception {
        fixture();
        String section = ownerString("select md5('section-CBSE-K12-7-A')::uuid::text");
        String url = "/api/v1/academic-years/" + NORTH_YEAR + "/invoices/bulk";
        String key = "inst-" + UUID.randomUUID().toString().substring(0, 8);
        String body = "{\"sectionId\":\"" + section + "\",\"dueOn\":\"2099-06-30\",\"batchKey\":\"" + key
            + "\",\"instalments\":%d,\"lines\":[{\"description\":\"Term fee\",\"amountPaise\":1000001}]}";
        mvc.perform(json(post(url), "dev-fin802", body.formatted(13))).andExpect(status().isBadRequest());
        mvc.perform(json(post(url), "dev-g811", body.formatted(3))).andExpect(status().is4xxClientError());
        String first = mvc.perform(json(post(url), "dev-fin802", body.formatted(3))).andExpect(status().isCreated())
            .andExpect(jsonPath("$.instalments").value(3)).andReturn().getResponse().getContentAsString();
        int created = JsonPath.read(first, "$.created");
        org.junit.jupiter.api.Assertions.assertTrue(created >= 1);

        // Fiona has three invoices a month apart that add back to what was asked, the extra paisa in the earliest.
        String where = "from invoice where student_person_id = '" + FIONA + "' and batch_key like '" + key + "/%'";
        assertEquals("333334,333334,333333", ownerString("select string_agg(total_paise::text, ',' order by batch_key) " + where));
        assertEquals("2099-06-30,2099-07-30,2099-08-30", ownerString("select string_agg(due_on::text, ',' order by batch_key) " + where));
        assertEquals("Term fee (instalment 1 of 3)", ownerString("select l.description from invoice i join invoice_line l on l.invoice_id = i.id where i.batch_key = '" + key + "/1' and i.student_person_id = '" + FIONA + "'"));

        // Asking again changes nothing.
        mvc.perform(json(post(url), "dev-fin802", body.formatted(3))).andExpect(status().isCreated())
            .andExpect(jsonPath("$.created").value(0)).andExpect(jsonPath("$.skipped").value(created));
        assertEquals("3", ownerString("select count(*) " + where));
    }

    @Test
    void aGradeHasAFeePlanThatTheOfficeSetsAndReplaces() throws Exception {
        fixture();
        String grade = ownerString("select grade_level_id::text from class_section where id = md5('section-CBSE-K12-7-A')::uuid");
        String heads = "/api/v1/campuses/" + NORTH + "/fee-heads";
        String tuition = JsonPath.read(mvc.perform(json(post(heads), "dev-fin802", "{\"code\":\"PLAN-T\",\"name\":\"Plan tuition\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        String bus = JsonPath.read(mvc.perform(json(post(heads), "dev-fin802", "{\"code\":\"PLAN-B\",\"name\":\"Plan bus\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        String put = "/api/v1/academic-years/" + NORTH_YEAR + "/grades/" + grade + "/fee-plan";
        String plans = "/api/v1/academic-years/" + NORTH_YEAR + "/fee-plans";
        mvc.perform(json(put(put), "dev-fin802", "{\"lines\":[{\"feeHeadId\":\"" + tuition + "\",\"amountPaise\":4500000},{\"feeHeadId\":\"" + bus + "\",\"amountPaise\":600000}]}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.lines.length()").value(2));
        mvc.perform(as(get(plans), "dev-fin802")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.gradeLevelId=='" + grade + "')].lines.length()").value(org.hamcrest.Matchers.hasItem(2)));
        // Replacing, not adding to; a head only once; guardians can neither read nor change it.
        mvc.perform(json(put(put), "dev-fin802", "{\"lines\":[{\"feeHeadId\":\"" + tuition + "\",\"amountPaise\":5000000}]}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.lines.length()").value(1)).andExpect(jsonPath("$.lines[0].amountPaise").value(5000000));
        mvc.perform(json(put(put), "dev-fin802", "{\"lines\":[{\"feeHeadId\":\"" + tuition + "\",\"amountPaise\":1},{\"feeHeadId\":\"" + tuition + "\",\"amountPaise\":2}]}"))
            .andExpect(status().isBadRequest());
        mvc.perform(json(put(put), "dev-fin802", "{\"lines\":[{\"feeHeadId\":\"" + UUID.randomUUID() + "\",\"amountPaise\":100}]}"))
            .andExpect(status().is4xxClientError());
        mvc.perform(json(put(put), "dev-g811", "{\"lines\":[]}")).andExpect(status().is4xxClientError());
        mvc.perform(as(get(plans), "dev-g811")).andExpect(status().is4xxClientError());
        mvc.perform(json(put("/api/v1/academic-years/" + NORTH_YEAR + "/grades/" + UUID.randomUUID() + "/fee-plan"), "dev-fin802", "{\"lines\":[]}"))
            .andExpect(status().isNotFound());
        mvc.perform(json(put(put), "dev-fin802", "{\"lines\":[]}")).andExpect(status().isOk()).andExpect(jsonPath("$.lines.length()").value(0));
        mvc.perform(as(get(plans), "dev-fin802")).andExpect(jsonPath("$[?(@.gradeLevelId=='" + grade + "')]", org.hamcrest.Matchers.hasSize(0)));
    }

    @Test
    void aConcessionLowersTheNextInvoiceAndEndingItStopsThat() throws Exception {
        fixture();
        String base = "/api/v1/academic-years/" + NORTH_YEAR + "/students/" + FIONA + "/fee-concessions";
        String heads = "/api/v1/campuses/" + NORTH + "/fee-heads";
        String head = JsonPath.read(mvc.perform(json(post(heads), "dev-fin802", "{\"code\":\"CON-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase() + "\",\"name\":\"Concession tuition\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        // Only fee staff; the value must fit the kind.
        mvc.perform(as(get(base), "dev-g811")).andExpect(status().is4xxClientError());
        mvc.perform(json(post(base), "dev-fin802", "{\"kind\":\"PERCENT\",\"amountPaise\":100,\"reason\":\"Staff child\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(base), "dev-fin802", "{\"kind\":\"PERCENT\",\"percent\":25,\"reason\":\"abc\"}")).andExpect(status().isBadRequest());
        String concession = JsonPath.read(mvc.perform(json(post(base), "dev-fin802", "{\"kind\":\"PERCENT\",\"percent\":25,\"reason\":\"Staff child\"}"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.percent").value(25)).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(json(post(base), "dev-fin802", "{\"kind\":\"PERCENT\",\"percent\":10,\"reason\":\"Second one\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("concession_running"));
        // The next invoice for Fiona is lower by a quarter, and says so on the line.
        String invoice = issue("[{\"feeHeadId\":\"" + head + "\",\"description\":\"Term fee\",\"amountPaise\":4000000}]");
        mvc.perform(as(get("/api/v1/invoices/" + invoice), "dev-fin802")).andExpect(status().isOk())
            .andExpect(jsonPath("$.invoice.totalPaise").value(3000000)).andExpect(jsonPath("$.lines[0].description").value("Term fee (concession applied)"));
        // Ending it stops it applying to the next one, and it can only end once.
        mvc.perform(as(post("/api/v1/fee-concessions/" + concession + "/end"), "dev-fin802")).andExpect(status().isOk());
        mvc.perform(as(post("/api/v1/fee-concessions/" + concession + "/end"), "dev-fin802")).andExpect(status().is4xxClientError());
        String later = issue("[{\"description\":\"Term fee\",\"amountPaise\":4000000}]");
        mvc.perform(as(get("/api/v1/invoices/" + later), "dev-fin802")).andExpect(jsonPath("$.invoice.totalPaise").value(4000000));
        mvc.perform(as(get("/api/v1/invoices/" + invoice), "dev-fin802")).andExpect(jsonPath("$.invoice.totalPaise").value(3000000));
        mvc.perform(as(get(base), "dev-fin802")).andExpect(jsonPath("$[0].endedAt").exists());
        // A full waiver issues nothing.
        mvc.perform(json(post(base), "dev-fin802", "{\"kind\":\"PERCENT\",\"percent\":100,\"reason\":\"Full scholarship\"}")).andExpect(status().isCreated());
        mvc.perform(json(post("/api/v1/academic-years/" + NORTH_YEAR + "/invoices"), "dev-fin802",
            "{\"studentId\":\"" + FIONA + "\",\"dueOn\":\"2099-06-30\",\"lines\":[{\"description\":\"Term fee\",\"amountPaise\":4000000}]}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("fully_waived"));
        mvc.perform(as(get(base), "dev-fin802")).andExpect(status().isOk());
        ownerUpdate("update fee_concession set revoked_at = now(), revoked_by = '" + FIONA + "' where student_person_id = '" + FIONA + "' and revoked_at is null");
    }

    @Test
    void anOverdueInvoiceCanBeChargedALateFeeOnceAndNeverOnTheLateFee() throws Exception {
        fixture();
        String rule = "/api/v1/campuses/" + NORTH + "/fee-late-rule";
        String due = "/api/v1/academic-years/" + NORTH_YEAR + "/late-fees";
        String head = JsonPath.read(mvc.perform(json(post("/api/v1/campuses/" + NORTH + "/fee-heads"), "dev-fin802",
            "{\"code\":\"LF-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase() + "\",\"name\":\"Late fee\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");

        // Nothing can be charged until the campus has a rule; only fee staff set it, with real money and grace.
        mvc.perform(as(get(due), "dev-fin802")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("no_late_rule"));
        mvc.perform(json(put(rule), "dev-g811", "{\"feeHeadId\":\"" + head + "\",\"graceDays\":5,\"amountPaise\":50000}")).andExpect(status().is4xxClientError());
        mvc.perform(json(put(rule), "dev-fin802", "{\"feeHeadId\":\"" + head + "\",\"graceDays\":5,\"amountPaise\":0}")).andExpect(status().isBadRequest());
        mvc.perform(json(put(rule), "dev-fin802", "{\"feeHeadId\":\"" + head + "\",\"graceDays\":99,\"amountPaise\":50000}")).andExpect(status().isBadRequest());
        mvc.perform(json(put(rule), "dev-fin802", "{\"feeHeadId\":\"" + head + "\",\"graceDays\":5,\"amountPaise\":50000}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.rule.amountPaise").value(50000)).andExpect(jsonPath("$.rule.graceDays").value(5));
        mvc.perform(json(put(rule), "dev-fin802", "{\"feeHeadId\":\"" + head + "\",\"graceDays\":7,\"amountPaise\":50000}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.rule.graceDays").value(7));
        mvc.perform(as(get(rule), "dev-fin802")).andExpect(status().isOk()).andExpect(jsonPath("$.rule.graceDays").value(7))
            .andExpect(jsonPath("$.rule.amountPaise").value(50000));

        // One long overdue invoice, one still inside the grace.
        String late = JsonPath.read(mvc.perform(json(post("/api/v1/academic-years/" + NORTH_YEAR + "/invoices"), "dev-fin802",
            "{\"studentId\":\"" + FIONA + "\",\"dueOn\":\"2020-01-31\",\"lines\":[{\"description\":\"Old term fee\",\"amountPaise\":1000000}]}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.invoice.id");
        String recent = JsonPath.read(mvc.perform(json(post("/api/v1/academic-years/" + NORTH_YEAR + "/invoices"), "dev-fin802",
            "{\"studentId\":\"" + FIONA + "\",\"dueOn\":\"" + java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).minusDays(2)
            + "\",\"lines\":[{\"description\":\"Recent term fee\",\"amountPaise\":1000000}]}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.invoice.id");
        mvc.perform(as(get(due), "dev-fin802")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.invoiceId=='" + late + "')]", hasSize(1)))
            .andExpect(jsonPath("$[?(@.invoiceId=='" + recent + "')]", hasSize(0)));

        // A running concession does not reduce the late fee. Charging is for fee staff and happens once per invoice.
        mvc.perform(json(post("/api/v1/academic-years/" + NORTH_YEAR + "/students/" + FIONA + "/fee-concessions"), "dev-fin802",
            "{\"kind\":\"PERCENT\",\"percent\":25,\"reason\":\"Staff child\"}")).andExpect(status().isCreated());
        mvc.perform(as(post(due), "dev-g811")).andExpect(status().is4xxClientError());
        mvc.perform(as(post(due), "dev-fin802")).andExpect(status().isCreated()).andExpect(jsonPath("$.charged").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)));
        assertEquals("50000", ownerString("select total_paise from invoice where batch_key = 'late:" + late + "'"));
        assertEquals("1", ownerString("select count(*) from invoice where batch_key = 'late:" + late + "'"));
        mvc.perform(as(post(due), "dev-fin802")).andExpect(status().isCreated()).andExpect(jsonPath("$.charged").value(0));
        mvc.perform(as(get(due), "dev-fin802")).andExpect(jsonPath("$[?(@.invoiceId=='" + late + "')]", hasSize(0)));
        ownerUpdate("update fee_concession set revoked_at = now(), revoked_by = '" + FIONA + "' where student_person_id = '" + FIONA + "' and revoked_at is null");

        // Removing the rule stops further charges.
        mvc.perform(as(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(rule), "dev-fin802")).andExpect(status().isNoContent());
        mvc.perform(as(get(rule), "dev-fin802")).andExpect(jsonPath("$.rule").doesNotExist());
        mvc.perform(as(post(due), "dev-fin802")).andExpect(status().isConflict());
    }

    @Test
    void theLedgerListsPaymentsInARangeAsASafeSpreadsheet() throws Exception {
        fixture();
        String inv = issue("[{\"description\":\"Ledger tuition\",\"amountPaise\":100000}]");
        String number = JsonPath.read(mvc.perform(as(get("/api/v1/invoices/" + inv), "dev-fin802")).andReturn().getResponse().getContentAsString(), "$.invoice.number");
        mvc.perform(json(post("/api/v1/invoices/" + inv + "/payments/offline"), "dev-fin802",
            "{\"amountPaise\":12345,\"method\":\"UPI_OFFICE\",\"reference\":\"=HYPERLINK(1)\"}").header("Idempotency-Key", key())).andExpect(status().isCreated());
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        String url = "/api/v1/campuses/" + NORTH + "/fees/ledger?from=" + today.minusDays(1) + "&to=" + today.plusDays(1);

        String csv = mvc.perform(as(get(url), "dev-fin802")).andExpect(status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment")))
            .andReturn().getResponse().getContentAsString();
        org.junit.jupiter.api.Assertions.assertTrue(csv.startsWith("date,time,payment_id,invoice,student,student_ref,method,reference,amount_inr,status"));
        String line = java.util.Arrays.stream(csv.split("\r\n")).filter(l -> l.contains(number)).findFirst().orElseThrow();
        org.junit.jupiter.api.Assertions.assertTrue(line.contains(",123.45,RECEIVED"), line);
        org.junit.jupiter.api.Assertions.assertTrue(line.contains(",'=HYPERLINK(1),"), "a reference that looks like a formula is neutralised: " + line);
        org.junit.jupiter.api.Assertions.assertTrue(line.contains("Fiona Synthetic"));

        // A day with no payments is empty; others cannot download; the range must make sense.
        String quiet = mvc.perform(as(get("/api/v1/campuses/" + NORTH + "/fees/ledger?from=2020-01-01&to=2020-01-31"), "dev-fin802")).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        assertEquals(1, quiet.split("\r\n").length);
        mvc.perform(as(get(url), "dev-g811")).andExpect(status().is4xxClientError());
        mvc.perform(as(get("/api/v1/campuses/" + NORTH + "/fees/ledger?from=2026-02-01&to=2026-01-01"), "dev-fin802")).andExpect(status().isBadRequest());
        mvc.perform(as(get("/api/v1/campuses/" + NORTH + "/fees/ledger?from=2024-01-01&to=2026-01-01"), "dev-fin802")).andExpect(status().isBadRequest());
    }

    @Test
    void moneyCanBeHandedBackAgainstAPaymentAndTheInvoiceAndLedgerFollow() throws Exception {
        fixture();
        String inv = issue("[{\"description\":\"Refund tuition\",\"amountPaise\":100000}]");
        String number = JsonPath.read(mvc.perform(as(get("/api/v1/invoices/" + inv), "dev-fin802")).andReturn().getResponse().getContentAsString(), "$.invoice.number");
        String paid = mvc.perform(json(post("/api/v1/invoices/" + inv + "/payments/offline"), "dev-fin802",
            "{\"amountPaise\":100000,\"method\":\"CASH\"}").header("Idempotency-Key", key())).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String pay = JsonPath.read(paid, "$.payments[0].id");
        String refund = "/api/v1/payments/" + pay + "/refunds";

        // Fee staff only; a cheque needs its number; the reason is required.
        mvc.perform(json(post(refund), "dev-g811", "{\"amountPaise\":1000,\"method\":\"CASH\",\"reason\":\"Left school\"}")).andExpect(status().is4xxClientError());
        mvc.perform(json(post(refund), "dev-fin802", "{\"amountPaise\":1000,\"method\":\"CHEQUE\",\"reason\":\"Left school\"}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("reference_required"));
        mvc.perform(json(post(refund), "dev-fin802", "{\"amountPaise\":1000,\"method\":\"CASH\",\"reason\":\"x\"}")).andExpect(status().isBadRequest());

        // Part of it goes back: the invoice shows less paid, and the payment shows what was refunded.
        mvc.perform(json(post(refund), "dev-fin802", "{\"amountPaise\":30000,\"method\":\"BANK_TRANSFER\",\"reference\":\"UTR123456\",\"reason\":\"Left school\"}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.invoice.status").value("PARTIALLY_PAID")).andExpect(jsonPath("$.invoice.paidPaise").value(70000))
            .andExpect(jsonPath("$.payments[0].refundedPaise").value(30000))
            .andExpect(jsonPath("$.refunds[0].reason").value("Left school"));

        // No more than the payment can go back.
        mvc.perform(json(post(refund), "dev-fin802", "{\"amountPaise\":70001,\"method\":\"CASH\",\"reason\":\"Too much\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("refund_rejected"));
        mvc.perform(json(post("/api/v1/payments/1f000000-0000-4000-8000-0000000000ff/refunds"), "dev-fin802",
            "{\"amountPaise\":1,\"method\":\"CASH\",\"reason\":\"Nothing there\"}")).andExpect(status().isNotFound());

        // The ledger shows the money going back as a negative line.
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        String csv = mvc.perform(as(get("/api/v1/campuses/" + NORTH + "/fees/ledger?from=" + today.minusDays(1) + "&to=" + today.plusDays(1)), "dev-fin802"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        org.junit.jupiter.api.Assertions.assertTrue(java.util.Arrays.stream(csv.split("\r\n")).anyMatch(l -> l.contains(number) && l.contains(",-300.00,REFUNDED")), csv);

        // A receipt is a PDF for fee staff; it shows the refund; an unknown payment has none.
        byte[] pdf = mvc.perform(as(get("/api/v1/payments/" + pay + "/receipt.pdf"), "dev-fin802")).andExpect(status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment")))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Cache-Control", "no-store"))
            .andReturn().getResponse().getContentAsByteArray();
        String text = new String(pdf, java.nio.charset.StandardCharsets.ISO_8859_1);
        org.junit.jupiter.api.Assertions.assertTrue(text.startsWith("%PDF-1.4"));
        org.junit.jupiter.api.Assertions.assertTrue(text.contains(number) && text.contains("Rs. 1000.00") && text.contains("Refunded since: Rs. 300.00"), text);
        mvc.perform(as(get("/api/v1/payments/1f000000-0000-4000-8000-0000000000ff/receipt.pdf"), "dev-fin802")).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/v1/payments/" + pay + "/receipt.pdf"), "dev-g811")).andExpect(status().isOk()); // the child's own guardian

        // Refund the rest: the invoice is unpaid again and, being unpaid, can now be cancelled.
        mvc.perform(json(post(refund), "dev-fin802", "{\"amountPaise\":70000,\"method\":\"CASH\",\"reason\":\"Rest of it\"}")).andExpect(status().isCreated())
            .andExpect(jsonPath("$.invoice.status").value("ISSUED")).andExpect(jsonPath("$.invoice.paidPaise").value(0));
        mvc.perform(json(post("/api/v1/invoices/" + inv + "/cancel"), "dev-fin802", "{\"reason\":\"Child left\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.invoice.status").value("CANCELLED"));
    }

    @Test
    void counterPaymentsAreIdempotentAndNeverOverpay() throws Exception {
        fixture();
        String inv = issue("[{\"description\":\"Tuition\",\"amountPaise\":100000}]");
        String url = "/api/v1/invoices/" + inv + "/payments/offline";
        mvc.perform(json(post(url), "dev-fin802", "{\"amountPaise\":40000,\"method\":\"CASH\"}")).andExpect(status().isBadRequest());
        // A paying guardian can see the invoice but may not record counter payments.
        mvc.perform(json(post(url), "dev-g811", "{\"amountPaise\":40000,\"method\":\"CASH\"}").header("Idempotency-Key", key())).andExpect(status().isForbidden());
        mvc.perform(json(post(url), "dev-fin802", "{\"amountPaise\":40000,\"method\":\"CHEQUE\"}").header("Idempotency-Key", key())).andExpect(status().isBadRequest());

        String k = key();
        mvc.perform(json(post(url), "dev-fin802", "{\"amountPaise\":40000,\"method\":\"CASH\"}").header("Idempotency-Key", k))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.invoice.status").value("PARTIALLY_PAID")).andExpect(jsonPath("$.invoice.paidPaise").value(40000));
        // The same request again changes nothing.
        mvc.perform(json(post(url), "dev-fin802", "{\"amountPaise\":40000,\"method\":\"CASH\"}").header("Idempotency-Key", k))
            .andExpect(jsonPath("$.invoice.paidPaise").value(40000)).andExpect(jsonPath("$.payments", hasSize(1)));
        // The same key for a different amount is refused.
        mvc.perform(json(post(url), "dev-fin802", "{\"amountPaise\":50000,\"method\":\"CASH\"}").header("Idempotency-Key", k)).andExpect(status().isConflict());
        // More than is due is refused.
        mvc.perform(json(post(url), "dev-fin802", "{\"amountPaise\":60001,\"method\":\"CASH\"}").header("Idempotency-Key", key())).andExpect(status().isConflict());
        mvc.perform(json(post(url), "dev-fin802", "{\"amountPaise\":60000,\"method\":\"UPI_OFFICE\",\"reference\":\"UTR1\"}").header("Idempotency-Key", key()))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.invoice.status").value("PAID"));

        // Paid invoices cannot be cancelled.
        mvc.perform(json(post("/api/v1/invoices/" + inv + "/cancel"), "dev-fin802", "{\"reason\":\"Entered by mistake\"}")).andExpect(status().isConflict());
    }

    @Test
    void unpaidInvoiceCanBeCancelledWithAReason() throws Exception {
        fixture();
        String inv = issue("[{\"description\":\"Trip\",\"amountPaise\":50000}]");
        mvc.perform(json(post("/api/v1/invoices/" + inv + "/cancel"), "dev-fin802", "{\"reason\":\"x\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(post("/api/v1/invoices/" + inv + "/cancel"), "dev-fin802", "{\"reason\":\"Trip called off\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.invoice.status").value("CANCELLED"));
        mvc.perform(json(post("/api/v1/invoices/" + inv + "/payments/offline"), "dev-fin802", "{\"amountPaise\":100,\"method\":\"CASH\"}")
            .header("Idempotency-Key", key())).andExpect(status().isConflict());
    }

    @Test
    void guardianPaysOnlineAndTheSignedWebhookSettlesItOnce() throws Exception {
        fixture();
        String inv = issue("[{\"description\":\"Tuition\",\"amountPaise\":200000}]");
        String pay = "/api/v1/invoices/" + inv + "/pay";

        // A guardian without the pay-fees capability, and strangers, cannot even see the invoice.
        mvc.perform(as(get("/api/v1/invoices/" + inv), "dev-g812")).andExpect(status().isNotFound());
        mvc.perform(json(post(pay), "dev-g812", "{}").header("Idempotency-Key", key())).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/v1/students/" + FIONA + "/invoices"), "dev-g811")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id=='" + inv + "')]", hasSize(1)));
        mvc.perform(json(post(pay), "dev-g811", "{}")).andExpect(status().isBadRequest());

        String k = key();
        String order = JsonPath.read(mvc.perform(json(post(pay), "dev-g811", "{\"amountPaise\":150000}").header("Idempotency-Key", k))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.sandbox").value(true)).andReturn().getResponse().getContentAsString(), "$.orderId");
        // Retrying with the same key gives the same order, not a second one.
        mvc.perform(json(post(pay), "dev-g811", "{\"amountPaise\":150000}").header("Idempotency-Key", k)).andExpect(jsonPath("$.orderId").value(order));
        mvc.perform(json(post(pay), "dev-g811", "{\"amountPaise\":999999999}").header("Idempotency-Key", key())).andExpect(status().isConflict());

        // Nothing is paid until the provider says so.
        mvc.perform(as(get("/api/v1/invoices/" + inv), "dev-g811")).andExpect(jsonPath("$.invoice.paidPaise").value(0));

        // A forged or unsigned webhook is refused.
        String body = "{\"eventId\":\"evt-forged\",\"orderId\":\"" + order + "\",\"amountPaise\":150000,\"status\":\"SUCCEEDED\"}";
        mvc.perform(post("/api/v1/payments/webhook").contentType(MediaType.APPLICATION_JSON).header("X-Signature", "deadbeef").content(body))
            .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/payments/webhook").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());

        // The wrong amount is recorded and not applied; the right one settles; a repeat is recognised.
        signedEvent("evt-" + order + "-a", order, 100, "SUCCEEDED", "AMOUNT_MISMATCH");
        mvc.perform(as(get("/api/v1/invoices/" + inv), "dev-g811")).andExpect(jsonPath("$.invoice.paidPaise").value(0));
        String good = "evt-" + order + "-b";
        signedEvent(good, order, 150000, "SUCCEEDED", "APPLIED");
        signedEvent(good, order, 150000, "SUCCEEDED", "DUPLICATE");
        mvc.perform(as(get("/api/v1/invoices/" + inv), "dev-g811")).andExpect(jsonPath("$.invoice.paidPaise").value(150000))
            .andExpect(jsonPath("$.invoice.status").value("PARTIALLY_PAID"));
        signedEvent("evt-unknown-" + UUID.randomUUID(), "order_nobody", 5, "SUCCEEDED", "UNKNOWN_ORDER");
    }

    @Test
    void sandboxCheckoutGoesThroughTheSameWebhookPathAndReconciliationSeesIt() throws Exception {
        fixture();
        String inv = issue("[{\"description\":\"Lab\",\"amountPaise\":70000}]");
        String order = JsonPath.read(mvc.perform(json(post("/api/v1/invoices/" + inv + "/pay"), "dev-g811", "{}").header("Idempotency-Key", key()))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.amountPaise").value(70000)).andReturn().getResponse().getContentAsString(), "$.orderId");
        // Somebody else cannot complete this payment.
        mvc.perform(json(post("/api/v1/payments/sandbox/complete"), "dev-g812", "{\"orderId\":\"" + order + "\",\"outcome\":\"SUCCEEDED\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post("/api/v1/payments/sandbox/complete"), "dev-g811", "{\"orderId\":\"" + order + "\",\"outcome\":\"SUCCEEDED\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("APPLIED"));
        mvc.perform(as(get("/api/v1/invoices/" + inv), "dev-fin802")).andExpect(jsonPath("$.invoice.status").value("PAID"))
            .andExpect(jsonPath("$.payments[0].method").value("GATEWAY"));

        var res = mvc.perform(as(get("/api/v1/campuses/" + NORTH + "/fees/reconciliation?from=2000-01-01&to=2100-01-01"), "dev-fin802"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        long collected = ((Number) JsonPath.read(res, "$.collectedPaise")).longValue();
        assertEquals(true, collected >= 70000, "collected includes the gateway payment");
        mvc.perform(as(get("/api/v1/campuses/" + NORTH + "/fees/reconciliation?from=2000-01-01&to=2100-01-01"), "dev-g811")).andExpect(status().isNotFound());
    }

    @Test
    void failedPaymentLeavesTheInvoiceOpenAndPayableAgain() throws Exception {
        fixture();
        String inv = issue("[{\"description\":\"Fee\",\"amountPaise\":30000}]");
        String order = JsonPath.read(mvc.perform(json(post("/api/v1/invoices/" + inv + "/pay"), "dev-g811", "{}").header("Idempotency-Key", key()))
            .andReturn().getResponse().getContentAsString(), "$.orderId");
        mvc.perform(json(post("/api/v1/payments/sandbox/complete"), "dev-g811", "{\"orderId\":\"" + order + "\",\"outcome\":\"FAILED\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value(is("FAILED_RECORDED")));
        mvc.perform(as(get("/api/v1/invoices/" + inv), "dev-g811")).andExpect(jsonPath("$.invoice.paidPaise").value(0))
            .andExpect(jsonPath("$.invoice.status").value("ISSUED"));
        mvc.perform(json(post("/api/v1/invoices/" + inv + "/pay"), "dev-g811", "{}").header("Idempotency-Key", key())).andExpect(status().isCreated());
    }

    @Test
    void aCreditNoteLowersWhatIsOwedAndSettlesAnInvoiceWhenItMeetsWhatWasPaid() throws Exception {
        fixture();
        String inv = issue("[{\"description\":\"Credit tuition\",\"amountPaise\":100000}]");
        String url = "/api/v1/invoices/" + inv + "/credit-notes";
        mvc.perform(json(post(url), "dev-g811", "{\"amountPaise\":1000,\"reason\":\"Parent asks for a waiver\"}")).andExpect(status().is4xxClientError());
        mvc.perform(json(post(url), "dev-ravi", "{\"amountPaise\":1000,\"reason\":\"Parent asks for a waiver\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(url), "dev-fin802", "{\"amountPaise\":1000,\"reason\":\"no\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(url), "dev-fin802", "{\"amountPaise\":100000,\"reason\":\"Waive everything\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("credit_rejected"));
        mvc.perform(json(post(url), "dev-fin802", "{\"amountPaise\":25000,\"reason\":\"Sibling waiver agreed\"}")).andExpect(status().isCreated())
            .andExpect(jsonPath("$.invoice.totalPaise").value(75000)).andExpect(jsonPath("$.credits.length()").value(1))
            .andExpect(jsonPath("$.credits[0].amountPaise").value(25000)).andExpect(jsonPath("$.credits[0].number").value(org.hamcrest.Matchers.endsWith("/C1")));
        mvc.perform(json(post("/api/v1/invoices/" + inv + "/payments/offline"), "dev-fin802", "{\"amountPaise\":30000,\"method\":\"CASH\"}")
            .header("Idempotency-Key", key())).andExpect(status().isCreated());
        // More than is still unpaid (45000) is refused; exactly that settles the invoice.
        mvc.perform(json(post(url), "dev-fin802", "{\"amountPaise\":50000,\"reason\":\"Too much credit\"}")).andExpect(status().isConflict());
        mvc.perform(json(post(url), "dev-fin802", "{\"amountPaise\":45000,\"reason\":\"Balance waived by the principal\"}")).andExpect(status().isCreated())
            .andExpect(jsonPath("$.invoice.status").value("PAID")).andExpect(jsonPath("$.invoice.totalPaise").value(30000)).andExpect(jsonPath("$.credits.length()").value(2));
        mvc.perform(json(post(url), "dev-fin802", "{\"amountPaise\":1000,\"reason\":\"After it was settled\"}")).andExpect(status().isConflict());
        if (ownerCount("select count(*) from audit_event where action = 'fee.credit_note_raised' and resource_id = '" + inv + "'") != 2) {
            throw new AssertionError("each credit note must be audited");
        }
    }
}
