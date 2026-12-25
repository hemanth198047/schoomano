package com.schoomano;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B159: staff contracts and the exit workflow. */
class StaffExitApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String YEAR = "15000000-0000-4000-8000-000000000001";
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
    void contractsAreKeptAndLeavingNeedsEveryClearance() throws Exception {
        staff("6e1", "dev-sx-6e1", "campus_admin");
        staff("6e2", "dev-sx-6e2", "teacher");
        String person = "13000000-0000-4000-8000-0000000006e2";
        ownerUpdate("""
            insert into staff_profile (tenant_id, person_id, campus_id, employee_no, designation, employment_type, joined_on)
              values ('%s', '%s', '%s', 'ZZ-SX-6E2', 'Teacher', 'FULL_TIME', '2020-04-01') on conflict do nothing
            """.formatted(TENANT, person, CAMPUS));
        String base = "/api/v1/campuses/" + CAMPUS + "/staff/" + person;
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        try {
            // Contracts: office writes, a teacher and a guardian cannot even see them.
            String probation = "{\"kind\":\"PROBATION\",\"startsOn\":\"2024-04-01\",\"endsOn\":\"2024-09-30\"}";
            mvc.perform(json(post(base + "/contracts"), "dev-ravi", probation)).andExpect(status().isNotFound());
            mvc.perform(json(post(base + "/contracts"), "dev-meera", probation)).andExpect(status().isNotFound());
            mvc.perform(json(post(base + "/contracts"), "dev-sx-6e1", "{\"kind\":\"FIXED_TERM\",\"startsOn\":\"2024-04-01\"}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("end_needed"));
            mvc.perform(json(post(base + "/contracts"), "dev-sx-6e1", probation)).andExpect(status().isCreated()).andExpect(jsonPath("$[0].status").value("RUNNING"));
            mvc.perform(json(post(base + "/contracts"), "dev-sx-6e1", "{\"kind\":\"PERMANENT\",\"startsOn\":\"2024-10-01\"}")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[1].status").value("ENDED")).andExpect(jsonPath("$[1].closedOn").value("2024-09-30"));
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(base + "/contracts").header("Authorization", dev("dev-sx-6e1"))).andExpect(status().isOk());
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(base + "/contracts").header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());

            // A contract takes documents, and can be closed on a day on or after it began.
            String contract = ownerString("select id from staff_contract where person_id = '" + person + "' and status = 'RUNNING'");
            byte[] pdf = "%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
            String cf = "/api/v1/contracts/" + contract + "/files";
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(cf).file(new org.springframework.mock.web.MockMultipartFile("file", "signed.pdf", "application/pdf", pdf))
                .header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
            String cfile = JsonPath.read(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(cf).file(new org.springframework.mock.web.MockMultipartFile("file", "signed.pdf", "application/pdf", pdf))
                .header("Authorization", dev("dev-sx-6e1"))).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$[0].id");
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(cf).header("Authorization", dev("dev-sx-6e1"))).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(cf).header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(cf + "/" + cfile).header("Authorization", dev("dev-sx-6e1"))).andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().bytes(pdf));
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(cf + "/" + cfile).header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
            mvc.perform(json(post("/api/v1/contracts/" + contract + "/close"), "dev-meera", "{\"closedOn\":\"2025-01-01\"}")).andExpect(status().isNotFound());
            mvc.perform(json(post("/api/v1/contracts/" + contract + "/close"), "dev-sx-6e1", "{\"closedOn\":\"2024-01-01\"}")).andExpect(status().isBadRequest());
            mvc.perform(json(post("/api/v1/contracts/" + contract + "/close"), "dev-sx-6e1", "{\"closedOn\":\"2025-01-01\"}")).andExpect(status().isOk());
            mvc.perform(json(post("/api/v1/contracts/" + contract + "/close"), "dev-sx-6e1", "{\"closedOn\":\"2025-01-01\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("already_closed"));

            // Leaving: start, clear each item, then complete; the profile is marked as left.
            String start = "{\"lastDay\":\"" + today + "\",\"reason\":\"Moving to another city\"}";
            mvc.perform(json(post(base + "/exit"), "dev-ravi", start)).andExpect(status().isNotFound());
            // A leaving process cannot be started for someone who is not on the staff.
            mvc.perform(json(post("/api/v1/campuses/" + CAMPUS + "/staff/13000000-0000-4000-8000-000000000020" + "/exit"), "dev-sx-6e1", start)).andExpect(status().isNotFound());
            mvc.perform(json(post(base + "/exit"), "dev-sx-6e1", start.replace(today.toString(), "2019-01-01"))).andExpect(status().isBadRequest());
            // A started exit can be withdrawn by the office, and then a new one can begin.
            String first = JsonPath.read(mvc.perform(json(post(base + "/exit"), "dev-sx-6e1", start)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
            mvc.perform(post("/api/v1/staff-exits/" + first + "/withdraw").header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
            mvc.perform(post("/api/v1/staff-exits/" + first + "/withdraw").header("Authorization", dev("dev-sx-6e1"))).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("WITHDRAWN"));
            mvc.perform(post("/api/v1/staff-exits/" + first + "/withdraw").header("Authorization", dev("dev-sx-6e1"))).andExpect(status().isConflict());
            String exit = JsonPath.read(mvc.perform(json(post(base + "/exit"), "dev-sx-6e1", start)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.remaining.length()").value(4)).andReturn().getResponse().getContentAsString(), "$.id");
            mvc.perform(json(post(base + "/exit"), "dev-sx-6e1", start)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("exit_open"));
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(base + "/exit").header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(base + "/exit").header("Authorization", dev("dev-sx-6e1"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(exit));
            String done = "/api/v1/staff-exits/" + exit;
            mvc.perform(post(done + "/complete").header("Authorization", dev("dev-sx-6e1"))).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("not_cleared"));
            for (String item : new String[] {"HAND_OVER", "ASSETS_RETURNED", "FINANCE_CLEARED"}) {
                mvc.perform(json(post(done + "/clear"), "dev-sx-6e1", "{\"item\":\"" + item + "\"}")).andExpect(status().isOk());
            }
            mvc.perform(json(post(done + "/clear"), "dev-sx-6e1", "{\"item\":\"HAND_OVER\"}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("already_cleared"));
            mvc.perform(json(post(done + "/clear"), "dev-sx-6e1", "{\"item\":\"ACCESS_REMOVED\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.remaining.length()").value(0));
            mvc.perform(post(done + "/complete").header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
            mvc.perform(post(done + "/complete").header("Authorization", dev("dev-sx-6e1"))).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
            org.junit.jupiter.api.Assertions.assertEquals("LEFT", ownerString("select status from staff_profile where person_id = '" + person + "'"));
            org.junit.jupiter.api.Assertions.assertEquals(0, ownerCount("select count(*) from staff_contract where person_id = '" + person + "' and status = 'RUNNING'"));
            mvc.perform(post(done + "/withdraw").header("Authorization", dev("dev-sx-6e1"))).andExpect(status().isConflict());
            mvc.perform(json(post(base + "/contracts"), "dev-sx-6e1", probation)).andExpect(status().isConflict());
        } finally {
            ownerUpdate("""
                alter table staff_exit_item disable trigger staff_exit_item_guard;
                alter table staff_exit disable trigger staff_exit_guard;
                alter table staff_contract disable trigger staff_contract_guard;
                alter table staff_profile disable trigger staff_profile_check;
                delete from staff_exit_item where exit_id in (select id from staff_exit where person_id = '%1$s');
                delete from staff_exit where person_id = '%1$s';
                delete from staff_contract where person_id = '%1$s';
                delete from staff_profile where person_id = '%1$s';
                alter table staff_profile enable trigger staff_profile_check;
                alter table staff_contract enable trigger staff_contract_guard;
                alter table staff_exit enable trigger staff_exit_guard;
                alter table staff_exit_item enable trigger staff_exit_item_guard;
                """.formatted(person));
        }
    }
}
