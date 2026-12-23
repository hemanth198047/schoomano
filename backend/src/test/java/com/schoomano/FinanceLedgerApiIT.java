package com.schoomano;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B174: the ledger, the consolidated totals and matching bank lines to recorded money. */
class FinanceLedgerApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String YEAR = "15000000-0000-4000-8000-000000000001";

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

    private String id(String body) {
        return JsonPath.read(body, "$.id");
    }

    @Test
    void theLedgerShowsPaymentsAndBankLinesAreMatchedToThem() throws Exception {
        staff("4b1", "dev-fl-4b1", "campus_admin");
        staff("4b2", "dev-fl-4b2", "finance_officer");
        String budget = id(mvc.perform(json(put("/api/v1/academic-years/" + YEAR + "/budgets"), "dev-fl-4b2", "{\"category\":\"ZZ Ledger\",\"amountPaise\":9000000}"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        String req = id(mvc.perform(json(post("/api/v1/academic-years/" + YEAR + "/purchase-requests"), "dev-ravi",
            "{\"budgetId\":\"" + budget + "\",\"title\":\"ZZ ledger chairs\",\"amountPaise\":777700}")).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        mvc.perform(json(post("/api/v1/purchase-requests/" + req + "/decision"), "dev-fl-4b1", "{\"decision\":\"APPROVE\"}")).andExpect(status().isOk());
        mvc.perform(json(post("/api/v1/purchase-requests/" + req + "/payment"), "dev-fl-4b2", "{\"amountPaise\":777700,\"paidOn\":\"2026-11-20\",\"reference\":\"NEFT-LEDGER-1\"}"))
            .andExpect(status().isOk());

        String ledger = "/api/v1/campuses/" + CAMPUS + "/ledger?from=2026-11-01&to=2026-11-30";
        mvc.perform(get(ledger).header("Authorization", dev("dev-ravi"))).andExpect(status().isNotFound());
        mvc.perform(get(ledger).header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/campuses/" + CAMPUS + "/ledger?from=2026-01-01&to=2027-12-31").header("Authorization", dev("dev-fl-4b2"))).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_range"));
        mvc.perform(get(ledger).header("Authorization", dev("dev-fl-4b2"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.entries[?(@.reference=='NEFT-LEDGER-1')].account").value(org.hamcrest.Matchers.hasItem("Purchases: ZZ Ledger")))
            .andExpect(jsonPath("$.entries[?(@.reference=='NEFT-LEDGER-1')].direction").value(org.hamcrest.Matchers.hasItem("OUT")))
            .andExpect(jsonPath("$.outPaise").value(org.hamcrest.Matchers.greaterThanOrEqualTo(777700)));
        mvc.perform(get("/api/v1/finance/consolidated?from=2026-11-01&to=2026-11-30").header("Authorization", dev("dev-ravi"))).andExpect(status().isOk()).andExpect(jsonPath("$.campuses", hasSize(0)));
        mvc.perform(get("/api/v1/finance/consolidated?from=2026-11-01&to=2026-11-30").header("Authorization", dev("dev-fl-4b2"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.campuses[0].campus").value("North Campus"));

        // Bank lines: finance only; the same line twice is skipped; the match must agree on direction and amount.
        String lines = "/api/v1/campuses/" + CAMPUS + "/bank-lines";
        String body = "{\"lines\":[{\"onDate\":\"2026-11-21\",\"description\":\"NEFT chairs vendor\",\"amountPaise\":-777700,\"reference\":\"NEFT-LEDGER-1\"},"
            + "{\"onDate\":\"2026-11-22\",\"description\":\"Odd credit\",\"amountPaise\":123400}]}";
        mvc.perform(json(post(lines), "dev-ravi", body)).andExpect(status().isNotFound());
        mvc.perform(json(post(lines), "dev-fl-4b2", "{\"lines\":[]}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(lines), "dev-fl-4b2", "{\"lines\":[{\"onDate\":\"2026-11-21\",\"description\":\"x\",\"amountPaise\":0}]}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(lines), "dev-fl-4b2", body)).andExpect(status().isCreated()).andExpect(jsonPath("$.added").value(2));
        mvc.perform(json(post(lines), "dev-fl-4b2", body)).andExpect(status().isCreated()).andExpect(jsonPath("$.added").value(0)).andExpect(jsonPath("$.skipped").value(2));

        String rec = "/api/v1/campuses/" + CAMPUS + "/bank-reconciliation?from=2026-11-01&to=2026-11-30";
        String json = mvc.perform(get(rec).header("Authorization", dev("dev-fl-4b2"))).andExpect(status().isOk()).andExpect(jsonPath("$.unmatchedLines").value(2))
            .andExpect(jsonPath("$.lines[0].suggestions[0].kind").value("VENDOR_PAYMENT")).andReturn().getResponse().getContentAsString();
        String line = JsonPath.read(json, "$.lines[0].id");
        String odd = JsonPath.read(json, "$.lines[1].id");
        String vendorPayment = JsonPath.read(json, "$.lines[0].suggestions[0].id");
        mvc.perform(json(post("/api/v1/bank-lines/" + line + "/match"), "dev-ravi", "{\"kind\":\"VENDOR_PAYMENT\",\"id\":\"" + vendorPayment + "\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post("/api/v1/bank-lines/" + odd + "/match"), "dev-fl-4b2", "{\"kind\":\"VENDOR_PAYMENT\",\"id\":\"" + vendorPayment + "\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("match_rejected"));
        mvc.perform(json(post("/api/v1/bank-lines/" + line + "/match"), "dev-fl-4b2", "{\"kind\":\"VENDOR_PAYMENT\",\"id\":\"" + vendorPayment + "\"}")).andExpect(status().isOk());
        mvc.perform(get(rec).header("Authorization", dev("dev-fl-4b2"))).andExpect(jsonPath("$.unmatchedLines").value(1))
            .andExpect(jsonPath("$.lines[0].matchedKind").value("VENDOR_PAYMENT")).andExpect(jsonPath("$.lines[0].matchedText").value("ZZ ledger chairs"));
        mvc.perform(get(ledger).header("Authorization", dev("dev-fl-4b2"))).andExpect(jsonPath("$.entries[?(@.reference=='NEFT-LEDGER-1')].matched").value(org.hamcrest.Matchers.hasItem(true)));
        mvc.perform(post("/api/v1/bank-lines/" + line + "/unmatch").header("Authorization", dev("dev-fl-4b2"))).andExpect(status().isOk());
        mvc.perform(get(rec).header("Authorization", dev("dev-fl-4b2"))).andExpect(jsonPath("$.unmatchedLines").value(2));
    }
}
