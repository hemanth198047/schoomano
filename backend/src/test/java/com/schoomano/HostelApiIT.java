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

/** B210: hostel rooms, boarders, sign-out and sign-in, and the night roll call. */
class HostelApiIT extends ApiITSupport {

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

    @Test
    void wardenPlacesBoardersSignsThemOutAndTakesTheRollCall() throws Exception {
        staff("4f5", "dev-host-4f5", "warden");
        staff("4f6", "dev-host-4f6", "teacher");
        String rooms = "/api/v1/campuses/" + CAMPUS + "/hostel/rooms";
        mvc.perform(json(post(rooms), "dev-host-4f6", "{\"name\":\"IT Room\",\"capacity\":1}")).andExpect(status().isNotFound());
        mvc.perform(get(rooms).header("Authorization", dev("dev-host-4f6"))).andExpect(status().isNotFound());
        mvc.perform(get(rooms).header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
        String room = JsonPath.read(mvc.perform(json(post(rooms), "dev-host-4f5", "{\"name\":\"IT Room\",\"capacity\":1}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(json(post(rooms), "dev-host-4f5", "{\"name\":\"IT Room\",\"capacity\":1}")).andExpect(status().isConflict());

        String place = "/api/v1/hostel/rooms/" + room + "/allotments";
        mvc.perform(json(post(place), "dev-host-4f5", "{\"studentId\":\"" + VIVAAN + "\"}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("not_enrolled"));
        String allot = JsonPath.read(mvc.perform(json(post(place), "dev-host-4f5", "{\"studentId\":\"" + ANAYA + "\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.allotmentId");
        mvc.perform(json(post(place), "dev-host-4f5", "{\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isConflict());
        mvc.perform(json(put("/api/v1/hostel/rooms/" + room), "dev-host-4f5", "{\"name\":\"IT Room\",\"capacity\":1,\"active\":false}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("room_occupied"));
        mvc.perform(json(put("/api/v1/hostel/rooms/" + room), "dev-host-4f6", "{\"name\":\"IT Room\",\"capacity\":1,\"active\":true}")).andExpect(status().isNotFound());
        mvc.perform(json(put("/api/v1/hostel/rooms/" + room), "dev-host-4f5", "{\"name\":\"IT Room\",\"capacity\":1,\"active\":true}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.occupied").value(1));
        mvc.perform(get("/api/v1/campuses/" + CAMPUS + "/hostel/residents").header("Authorization", dev("dev-host-4f6"))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/campuses/" + CAMPUS + "/hostel/residents").header("Authorization", dev("dev-host-4f5"))).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.studentId=='" + ANAYA + "')].room").value("IT Room"));

        String out = "/api/v1/students/" + ANAYA + "/hostel/outings";
        String later = java.time.OffsetDateTime.now().plusDays(1).toString();
        mvc.perform(json(post(out), "dev-host-4f6", "{\"expectedBack\":\"" + later + "\",\"reason\":\"Home\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post("/api/v1/students/" + VIVAAN + "/hostel/outings"), "dev-host-4f5", "{\"expectedBack\":\"" + later + "\",\"reason\":\"Home\"}"))
            .andExpect(status().isNotFound());
        mvc.perform(json(post(out), "dev-host-4f5", "{\"expectedBack\":\"2020-01-01T00:00:00Z\",\"reason\":\"Home\"}")).andExpect(status().isBadRequest());
        String outing = JsonPath.read(mvc.perform(json(post(out), "dev-host-4f5", "{\"expectedBack\":\"" + later + "\",\"reason\":\"Weekend at home\"}"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.late").value(false)).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(json(post(out), "dev-host-4f5", "{\"expectedBack\":\"" + later + "\",\"reason\":\"Again\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("already_out"));
        mvc.perform(post("/api/v1/hostel/allotments/" + allot + "/end").header("Authorization", dev("dev-host-4f5"))).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("still_out"));
        mvc.perform(get("/api/v1/campuses/" + CAMPUS + "/hostel/outings").header("Authorization", dev("dev-host-4f5"))).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id=='" + outing + "')]").isNotEmpty());

        String roll = "/api/v1/campuses/" + CAMPUS + "/hostel/roll-call";
        String today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).toString();
        mvc.perform(get(roll).header("Authorization", dev("dev-host-4f5"))).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.studentId=='" + ANAYA + "')].outNow").value(true));
        mvc.perform(json(put(roll), "dev-host-4f5", "{\"date\":\"" + today + "\",\"marks\":[{\"studentId\":\"" + VIVAAN + "\",\"status\":\"PRESENT\"}]}"))
            .andExpect(status().isBadRequest());
        for (String outsider : new String[] {"dev-ravi", "dev-meera"}) {
            mvc.perform(json(put(roll), outsider, "{\"date\":\"" + today + "\",\"marks\":[{\"studentId\":\"" + ANAYA + "\",\"status\":\"OUT\"}]}"))
                .andExpect(status().is4xxClientError());
        }
        mvc.perform(json(put(roll), "dev-host-4f5", "{\"date\":\"" + today + "\",\"marks\":[{\"studentId\":\"" + ANAYA + "\",\"status\":\"OUT\"}]}"))
            .andExpect(status().isOk());
        // Only hostel staff take a boarder back in: not a teacher, not a guardian.
        mvc.perform(post("/api/v1/hostel/outings/" + outing + "/back").header("Authorization", dev("dev-host-4f6"))).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/hostel/outings/" + outing + "/back").header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/hostel/outings/" + outing + "/back").header("Authorization", dev("dev-host-4f5"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.inAt").isNotEmpty());
        mvc.perform(post("/api/v1/hostel/outings/" + outing + "/back").header("Authorization", dev("dev-host-4f5"))).andExpect(status().isConflict());
        mvc.perform(json(put(roll), "dev-host-4f5", "{\"date\":\"" + today + "\",\"marks\":[{\"studentId\":\"" + ANAYA + "\",\"status\":\"PRESENT\"}]}"))
            .andExpect(status().isOk());
        mvc.perform(get(roll + "?date=" + today).header("Authorization", dev("dev-host-4f5"))).andExpect(jsonPath("$[?(@.studentId=='" + ANAYA + "')].status").value("PRESENT"));
        mvc.perform(post("/api/v1/hostel/allotments/" + allot + "/end").header("Authorization", dev("dev-host-4f5"))).andExpect(status().isOk());
    }
}
