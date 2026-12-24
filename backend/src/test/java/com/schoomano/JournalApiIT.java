package com.schoomano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B203: a chart of accounts a campus edits and a double-entry journal whose trial balance always balances. */
class JournalApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String YEAR = "15000000-0000-4000-8000-000000000001";
    static final String ANAYA = "13000000-0000-4000-8000-000000000020";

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
    void theCampusKeepsABalancedJournalAndReversesMistakes() throws Exception {
        staff("4d1", "dev-jn-4d1", "finance_officer");
        staff("4d2", "dev-jn-4d2", "teacher");
        String chart = "/api/v1/campuses/" + CAMPUS + "/chart-of-accounts";
        String journal = "/api/v1/campuses/" + CAMPUS + "/journal";
        mvc.perform(as(get(chart), "dev-jn-4d2")).andExpect(status().isNotFound());
        mvc.perform(as(get(chart), "dev-meera")).andExpect(status().isNotFound());
        mvc.perform(json(post(chart + "/standard"), "dev-jn-4d1", "{}")).andExpect(status().isOk()).andExpect(jsonPath("$[?(@.code=='1000')].name").value("Bank"));
        mvc.perform(json(post(chart + "/standard"), "dev-jn-4d1", "{}")).andExpect(status().isOk());
        mvc.perform(json(post(chart), "dev-jn-4d1", "{\"code\":\"1000\",\"name\":\"Again\",\"type\":\"ASSET\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("code_taken"));
        mvc.perform(json(post(chart), "dev-jn-4d1", "{\"code\":\"bad code\",\"name\":\"Bad\",\"type\":\"ASSET\"}")).andExpect(status().isBadRequest());
        String grant = JsonPath.read(create(chart, "dev-jn-4d1", "{\"code\":\"4500\",\"name\":\"Grants\",\"type\":\"INCOME\"}"), "$.id");
        mvc.perform(json(put("/api/v1/chart-of-accounts/" + grant), "dev-jn-4d2", "{\"name\":\"Grants received\",\"active\":true}")).andExpect(status().isNotFound());
        mvc.perform(json(put("/api/v1/chart-of-accounts/" + grant), "dev-jn-4d1", "{\"name\":\"Grants received\",\"active\":true}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.name").value("Grants received"));
        String bank = ownerString("select id from gl_account where campus_id = '" + CAMPUS + "' and code = '1000'");

        // Entries balance and have two lines, each on one side.
        String line = "{\"accountId\":\"%s\",\"debitPaise\":%d,\"creditPaise\":%d}";
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        java.util.function.Function<String, String> entry = lines -> "{\"on\":\"" + today + "\",\"memo\":\"IT grant received\",\"lines\":[" + lines + "]}";
        mvc.perform(json(post(journal), "dev-jn-4d2", entry.apply(line.formatted(bank, 100, 0) + "," + line.formatted(grant, 0, 100)))).andExpect(status().isNotFound());
        mvc.perform(json(post(journal), "dev-jn-4d1", entry.apply(line.formatted(bank, 100, 0) + "," + line.formatted(grant, 0, 90)))).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("not_balanced"));
        mvc.perform(json(post(journal), "dev-jn-4d1", entry.apply(line.formatted(bank, 100, 100) + "," + line.formatted(grant, 0, 0)))).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("one_side"));
        mvc.perform(json(post(journal), "dev-jn-4d1", entry.apply(line.formatted(bank, 100, 0)))).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("two_lines"));
        mvc.perform(json(post(journal), "dev-jn-4d1", entry.apply(line.formatted(bank, 100, 0) + "," + line.formatted(grant, 0, 100)).replace(today.toString(), today.plusDays(2).toString())))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("future_entry"));
        mvc.perform(json(post(journal), "dev-jn-4d1", entry.apply(line.formatted(bank, 100, 0) + "," + line.formatted("13000000-0000-4000-8000-000000000020", 0, 100))))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("unknown_account"));
        String posted = create(journal, "dev-jn-4d1", entry.apply(line.formatted(bank, 250000, 0) + "," + line.formatted(grant, 0, 250000)));
        String id = JsonPath.read(posted, "$.id");
        assertEquals(2, ownerCount("select count(*) from journal_line where entry_id = '" + id + "'"));

        // The trial balance includes the entry and always balances.
        String trial = "/api/v1/campuses/" + CAMPUS + "/trial-balance?from=" + today.minusDays(1) + "&to=" + today;
        mvc.perform(as(get(trial), "dev-jn-4d2")).andExpect(status().isNotFound());
        mvc.perform(as(get(trial), "dev-jn-4d1")).andExpect(status().isOk()).andExpect(jsonPath("$.balanced").value(true))
            .andExpect(jsonPath("$.rows[?(@.code=='4500')].creditPaise").value(250000));

        // A mistake is reversed, once, and the reversal itself cannot be reversed; the books still balance.
        mvc.perform(post("/api/v1/journal-entries/" + id + "/reverse").header("Authorization", dev("dev-jn-4d2"))).andExpect(status().isNotFound());
        String reversal = mvc.perform(post("/api/v1/journal-entries/" + id + "/reverse").header("Authorization", dev("dev-jn-4d1"))).andExpect(status().isCreated())
            .andExpect(jsonPath("$.reverses").value(id)).andReturn().getResponse().getContentAsString();
        mvc.perform(post("/api/v1/journal-entries/" + id + "/reverse").header("Authorization", dev("dev-jn-4d1"))).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("already_reversed"));
        mvc.perform(post("/api/v1/journal-entries/" + JsonPath.read(reversal, "$.id") + "/reverse").header("Authorization", dev("dev-jn-4d1"))).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("is_reversal"));
        mvc.perform(as(get(trial), "dev-jn-4d1")).andExpect(jsonPath("$.balanced").value(true)).andExpect(jsonPath("$.rows[?(@.code=='4500')].debitPaise").value(250000));
        mvc.perform(as(get(journal + "?from=" + today.minusDays(1) + "&to=" + today), "dev-jn-4d1")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id=='" + id + "')].reversedBy").value(JsonPath.<String>read(reversal, "$.id")));

        // A switched-off account takes no new entries, and nothing is edited behind the API's back.
        mvc.perform(json(put("/api/v1/chart-of-accounts/" + grant), "dev-jn-4d1", "{\"name\":\"Grants received\",\"active\":false}")).andExpect(status().isOk());
        mvc.perform(json(post(journal), "dev-jn-4d1", entry.apply(line.formatted(bank, 5, 0) + "," + line.formatted(grant, 0, 5)))).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("account_off"));
        try {
            ownerUpdate("update journal_entry set memo = 'edited' where id = '" + id + "'");
            throw new AssertionError("an entry was edited");
        } catch (Exception expected) {
            // refused by the database
        }
    }
}
