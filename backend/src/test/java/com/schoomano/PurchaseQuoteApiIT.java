package com.schoomano;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B173: quotes on a purchase request, choosing one, and the purchase order document. */
class PurchaseQuoteApiIT extends ApiITSupport {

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
    void quotesAreComparedOneIsChosenAndTheOrderIsPrinted() throws Exception {
        staff("4a1", "dev-pq-4a1", "campus_admin");
        staff("4a2", "dev-pq-4a2", "finance_officer");
        String budget = id(mvc.perform(json(put("/api/v1/academic-years/" + YEAR + "/budgets"), "dev-pq-4a2", "{\"category\":\"ZZ Quotes\",\"amountPaise\":9000000}"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        String vendors = "/api/v1/campuses/" + CAMPUS + "/vendors";
        String a = id(mvc.perform(json(post(vendors), "dev-pq-4a2", "{\"name\":\"ZZ Quote Vendor A\"}")).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        String b = id(mvc.perform(json(post(vendors), "dev-pq-4a2", "{\"name\":\"ZZ Quote Vendor B\",\"contact\":\"9800000001\"}")).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        String req = id(mvc.perform(json(post("/api/v1/academic-years/" + YEAR + "/purchase-requests"), "dev-ravi",
            "{\"budgetId\":\"" + budget + "\",\"title\":\"ZZ quoted projector\",\"amountPaise\":500000}")).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        String url = "/api/v1/purchase-requests/" + req + "/quotes";

        mvc.perform(json(post(url), "dev-meera", "{\"vendorId\":\"" + a + "\",\"amountPaise\":520000}")).andExpect(status().isNotFound());
        mvc.perform(json(post(url), "dev-ravi", "{\"vendorId\":\"" + a + "\",\"amountPaise\":0}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(url), "dev-ravi", "{\"vendorId\":\"" + budget + "\",\"amountPaise\":520000}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("unknown_vendor"));
        mvc.perform(json(post(url), "dev-ravi", "{\"vendorId\":\"" + a + "\",\"amountPaise\":520000,\"deliveryDays\":5}")).andExpect(status().isCreated());
        mvc.perform(json(post(url), "dev-ravi", "{\"vendorId\":\"" + a + "\",\"amountPaise\":510000}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("vendor_quoted"));
        mvc.perform(json(post(url), "dev-ravi", "{\"vendorId\":\"" + b + "\",\"amountPaise\":480000,\"note\":\"No installation\"}")).andExpect(status().isCreated())
            .andExpect(jsonPath("$", hasSize(2))).andExpect(jsonPath("$[0].vendor").value("ZZ Quote Vendor B")).andExpect(jsonPath("$[0].cheapest").value(true))
            .andExpect(jsonPath("$[1].cheapest").value(false));
        mvc.perform(get(url).header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
        mvc.perform(get(url).header("Authorization", dev("dev-pq-4a1"))).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(2)));
        String dear = JsonPath.read(mvc.perform(get(url).header("Authorization", dev("dev-pq-4a1"))).andReturn().getResponse().getContentAsString(), "$[1].id");
        String cheap = JsonPath.read(mvc.perform(get(url).header("Authorization", dev("dev-pq-4a1"))).andReturn().getResponse().getContentAsString(), "$[0].id");

        // No order before approval; only an approver chooses; the dearer quote needs a reason.
        mvc.perform(get("/api/v1/purchase-requests/" + req + "/order").header("Authorization", dev("dev-ravi"))).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("not_approved"));
        mvc.perform(json(post("/api/v1/quotes/" + dear + "/choose"), "dev-ravi", "{\"reason\":\"Installation included\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post("/api/v1/quotes/" + dear + "/choose"), "dev-pq-4a1", "{}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("reason_needed"));
        mvc.perform(json(post("/api/v1/quotes/" + dear + "/choose"), "dev-pq-4a1", "{\"reason\":\"Installation included\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id=='" + dear + "')].chosen").value(org.hamcrest.Matchers.hasItem(true)));
        mvc.perform(json(post("/api/v1/quotes/" + cheap + "/choose"), "dev-pq-4a1", "{}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("already_chosen"));
        mvc.perform(delete("/api/v1/quotes/" + dear).header("Authorization", dev("dev-ravi"))).andExpect(status().isConflict());
        mvc.perform(delete("/api/v1/quotes/" + cheap).header("Authorization", dev("dev-ravi"))).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)));

        // Approved: the order names the chosen vendor and the approver.
        mvc.perform(json(post("/api/v1/purchase-requests/" + req + "/decision"), "dev-pq-4a1", "{\"decision\":\"APPROVE\"}")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/purchase-requests/" + req + "/order").header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/purchase-requests/" + req + "/order").header("Authorization", dev("dev-ravi"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.number").value(org.hamcrest.Matchers.startsWith("PO-"))).andExpect(jsonPath("$.vendor").value("ZZ Quote Vendor A"))
            .andExpect(jsonPath("$.category").value("ZZ Quotes")).andExpect(jsonPath("$.deliveryDays").value(5)).andExpect(jsonPath("$.campus").value("North Campus"));
        mvc.perform(json(post(url), "dev-ravi", "{\"vendorId\":\"" + b + "\",\"amountPaise\":470000}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("quotes_closed"));
    }
}
