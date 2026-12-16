package com.schoomano;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B135: papers of vehicles and drivers, the current one per kind, and what is running out. */
class TransportDocumentApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String VEHICLE = "1d000000-0000-4000-8000-0000000009d1";
    static final String DRIVER = "13000000-0000-4000-8000-0000000009b2";
    static final String ANAYA = "13000000-0000-4000-8000-000000000020";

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

    @Test
    void papersAreKeptPerKindAndTheListShowsWhatIsRunningOut() throws Exception {
        staff("9b1", "dev-td-9b1", "campus_admin");
        staff("9b2", "dev-td-9b2", "teacher");
        ownerUpdate("insert into vehicle (id, tenant_id, campus_id, registration, capacity) values ('" + VEHICLE + "', '" + TENANT + "', '" + CAMPUS + "', 'KA99TD9001', 20) on conflict (id) do nothing");
        String today = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).toString();
        String soon = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).plusDays(10).toString();
        String later = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).plusDays(400).toString();
        String past = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).minusDays(5).toString();
        try {
            String vehicleDocs = "/api/v1/vehicles/" + VEHICLE + "/documents";
            String driverDocs = "/api/v1/campuses/" + CAMPUS + "/driver-documents";
            String list = "/api/v1/campuses/" + CAMPUS + "/transport-documents";
            String insurance = "{\"kind\":\"INSURANCE\",\"reference\":\"POL-9001\",\"validUntil\":\"" + soon + "\"}";

            mvc.perform(json(post(vehicleDocs), "dev-td-9b2", insurance)).andExpect(status().isNotFound());
            mvc.perform(json(post(vehicleDocs), "dev-meera", insurance)).andExpect(status().isNotFound());
            mvc.perform(json(post(vehicleDocs), "dev-td-9b1", insurance.replace("INSURANCE", "LICENCE"))).andExpect(status().isBadRequest());
            mvc.perform(json(post(vehicleDocs), "dev-td-9b1", "{\"kind\":\"FITNESS\",\"reference\":\"FC-1\",\"issuedOn\":\"" + soon + "\",\"validUntil\":\"" + today + "\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_document"));
            mvc.perform(json(post(vehicleDocs), "dev-td-9b1", insurance)).andExpect(status().isCreated());
            mvc.perform(json(post(vehicleDocs), "dev-td-9b1", "{\"kind\":\"PUC\",\"reference\":\"PUC-1\",\"validUntil\":\"" + past + "\"}")).andExpect(status().isCreated());
            mvc.perform(json(post(driverDocs), "dev-td-9b1", "{\"personId\":\"" + ANAYA + "\",\"kind\":\"LICENCE\",\"reference\":\"DL-X\",\"validUntil\":\"" + later + "\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("not_staff"));
            mvc.perform(json(post(driverDocs), "dev-td-9b1", "{\"personId\":\"" + DRIVER + "\",\"kind\":\"LICENCE\",\"reference\":\"DL-9001\",\"validUntil\":\"" + later + "\"}"))
                .andExpect(status().isCreated());

            // Expired first, then expiring, then valid; "attention" keeps the first two.
            mvc.perform(get(list).header("Authorization", dev("dev-td-9b1"))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.reference=='PUC-1')].state").value("EXPIRED"))
                .andExpect(jsonPath("$[?(@.reference=='POL-9001')].state").value("EXPIRING"))
                .andExpect(jsonPath("$[?(@.reference=='DL-9001')].state").value("VALID"))
                .andExpect(jsonPath("$[0].reference").value("PUC-1"));
            mvc.perform(get(list + "?scope=attention").header("Authorization", dev("dev-td-9b1")))
                .andExpect(jsonPath("$[?(@.reference=='DL-9001')]").isEmpty())
                .andExpect(jsonPath("$[?(@.reference=='POL-9001')]").isNotEmpty());
            mvc.perform(get(list).header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
            mvc.perform(get(list).header("Authorization", dev("dev-td-9b2"))).andExpect(status().isNotFound());

            // A renewal replaces the current insurance; the old one drops out of the list.
            mvc.perform(json(post(vehicleDocs), "dev-td-9b1", "{\"kind\":\"INSURANCE\",\"reference\":\"POL-9002\",\"validUntil\":\"" + later + "\"}")).andExpect(status().isCreated());
            mvc.perform(get(list).header("Authorization", dev("dev-td-9b1")))
                .andExpect(jsonPath("$[?(@.reference=='POL-9001')]").isEmpty())
                .andExpect(jsonPath("$[?(@.reference=='POL-9002')].state").value("VALID"));
            if (ownerCount("select count(*) from transport_document where vehicle_id = '" + VEHICLE + "' and kind = 'INSURANCE'") != 2) {
                throw new AssertionError("the old paper must stay on record");
            }
        } finally {
            ownerUpdate("""
                alter table transport_document disable trigger transport_document_guard;
                delete from transport_document where vehicle_id = '%1$s' or person_id = '%2$s';
                alter table transport_document enable trigger transport_document_guard;
                update vehicle set active = false where id = '%1$s';
                """.formatted(VEHICLE, DRIVER));
        }
    }
}
