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

/** B156: house captains and vice-captains chosen from the house's own children. */
class HouseLeaderApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String YEAR = "15000000-0000-4000-8000-000000000001";
    static final String ANAYA = "13000000-0000-4000-8000-000000000020";
    static final String VIVAAN = "13000000-0000-4000-8000-000000000021";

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

    @Test
    void theOfficeAppointsCaptainsFromTheHouseItselfAndAMoveEndsThePost() throws Exception {
        staff("6b1", "dev-hl-6b1", "campus_admin");
        staff("6b2", "dev-hl-6b2", "teacher");
        String houses = "/api/v1/campuses/" + CAMPUS + "/houses";
        String red = JsonPath.read(mvc.perform(json(post(houses), "dev-hl-6b1", "{\"name\":\"IT Leader Red\"}")).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString(), "$.id");
        String blue = JsonPath.read(mvc.perform(json(post(houses), "dev-hl-6b1", "{\"name\":\"IT Leader Blue\"}")).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(json(put("/api/v1/houses/" + red + "/members"), "dev-hl-6b1", "{\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isOk());
        String captain = "{\"role\":\"CAPTAIN\",\"studentId\":\"" + ANAYA + "\"}";
        String leaders = "/api/v1/campuses/" + CAMPUS + "/house-leaders";

        // Office only; the child must be in that very house.
        mvc.perform(json(put("/api/v1/houses/" + red + "/leaders"), "dev-hl-6b2", captain)).andExpect(status().isNotFound());
        mvc.perform(json(put("/api/v1/houses/" + red + "/leaders"), "dev-meera", captain)).andExpect(status().isNotFound());
        mvc.perform(json(put("/api/v1/houses/" + blue + "/leaders"), "dev-hl-6b1", captain)).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("not_in_house"));
        mvc.perform(json(put("/api/v1/houses/" + red + "/leaders"), "dev-hl-6b1", "{\"role\":\"HEAD\",\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(put("/api/v1/houses/" + red + "/leaders"), "dev-hl-6b1", captain)).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.houseId=='" + red + "')].role").value(org.hamcrest.Matchers.hasItem("CAPTAIN")));

        // Teachers can read the list; guardians cannot.
        mvc.perform(as(get(leaders), "dev-hl-6b2")).andExpect(status().isOk()).andExpect(jsonPath("$[?(@.houseId=='" + red + "')].student").value(org.hamcrest.Matchers.hasItem(org.hamcrest.Matchers.containsString("Anaya"))));
        mvc.perform(as(get(leaders), "dev-meera")).andExpect(status().isNotFound());

        // The same child as vice-captain replaces the captain post, never both.
        mvc.perform(json(put("/api/v1/houses/" + red + "/leaders"), "dev-hl-6b1", "{\"role\":\"VICE_CAPTAIN\",\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.houseId=='" + red + "')].role", org.hamcrest.Matchers.hasSize(1)))
            .andExpect(jsonPath("$[?(@.houseId=='" + red + "')].role").value(org.hamcrest.Matchers.hasItem("VICE_CAPTAIN")));

        // Moving to another house ends the post.
        mvc.perform(json(put("/api/v1/houses/" + blue + "/members"), "dev-hl-6b1", "{\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isOk());
        mvc.perform(as(get(leaders), "dev-hl-6b1")).andExpect(jsonPath("$[?(@.houseId=='" + red + "')]").isEmpty());
        mvc.perform(post("/api/v1/houses/" + red + "/leaders/CAPTAIN/end").header("Authorization", dev("dev-hl-6b1"))).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("no_holder"));
        mvc.perform(json(put("/api/v1/houses/" + blue + "/leaders"), "dev-hl-6b1", captain)).andExpect(status().isOk());
        mvc.perform(post("/api/v1/houses/" + blue + "/leaders/CAPTAIN/end").header("Authorization", dev("dev-hl-6b1"))).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.houseId=='" + blue + "')]").isEmpty());
    }
}
