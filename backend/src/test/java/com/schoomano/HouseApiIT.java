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

/** B127: houses run by the campus office, points awarded by staff, the table of the year. */
class HouseApiIT extends ApiITSupport {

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
    void theOfficeRunsHousesStaffAwardPointsAndTheTableAdds() throws Exception {
        staff("f21", "dev-ho-f21", "campus_admin");
        staff("f22", "dev-ho-f22", "teacher");
        String houses = "/api/v1/campuses/" + CAMPUS + "/houses";

        mvc.perform(json(post(houses), "dev-ho-f22", "{\"name\":\"IT Ruby\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(houses), "dev-meera", "{\"name\":\"IT Ruby\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(houses), "dev-ho-f21", "{\"name\":\"IT Ruby\",\"colour\":\"red\"}")).andExpect(status().isBadRequest());
        String ruby = JsonPath.read(mvc.perform(json(post(houses), "dev-ho-f21", "{\"name\":\"IT Ruby\",\"colour\":\"#CC0000\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        String sapphire = JsonPath.read(mvc.perform(json(post(houses), "dev-ho-f21", "{\"name\":\"IT Sapphire\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(json(post(houses), "dev-ho-f21", "{\"name\":\"it ruby\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("duplicate_house"));

        // A child joins a house of their own campus; Vivaan is at the other campus.
        mvc.perform(json(put("/api/v1/houses/" + ruby + "/members"), "dev-ho-f22", "{\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isNotFound());
        mvc.perform(json(put("/api/v1/houses/" + ruby + "/members"), "dev-ho-f21", "{\"studentId\":\"" + VIVAAN + "\"}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_member"));
        mvc.perform(json(put("/api/v1/houses/" + ruby + "/members"), "dev-ho-f21", "{\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isOk());

        // Staff award points to the child's house; zero and out-of-range awards are refused; a stranger sees nothing.
        String points = "/api/v1/campuses/" + CAMPUS + "/house-points";
        mvc.perform(json(post(points), "dev-meera", "{\"academicYearId\":\"" + YEAR + "\",\"studentId\":\"" + ANAYA + "\",\"points\":5,\"reason\":\"Quiz win\"}"))
            .andExpect(status().isNotFound());
        mvc.perform(json(post(points), "dev-ho-f22", "{\"academicYearId\":\"" + YEAR + "\",\"studentId\":\"" + ANAYA + "\",\"points\":0,\"reason\":\"Nothing\"}"))
            .andExpect(status().isBadRequest());
        mvc.perform(json(post(points), "dev-ho-f22", "{\"academicYearId\":\"" + YEAR + "\",\"studentId\":\"" + ANAYA + "\",\"points\":500,\"reason\":\"Too many\"}"))
            .andExpect(status().isBadRequest());
        mvc.perform(json(post(points), "dev-ho-f22", "{\"academicYearId\":\"" + YEAR + "\",\"points\":5,\"reason\":\"No child\"}"))
            .andExpect(status().isBadRequest());
        mvc.perform(json(post(points), "dev-ho-f22", "{\"academicYearId\":\"" + YEAR + "\",\"studentId\":\"" + ANAYA + "\",\"points\":12,\"reason\":\"Quiz win\"}"))
            .andExpect(status().isCreated());
        mvc.perform(json(post(points), "dev-ho-f22", "{\"academicYearId\":\"" + YEAR + "\",\"studentId\":\"" + ANAYA + "\",\"points\":-2,\"reason\":\"Late to assembly\"}"))
            .andExpect(status().isCreated());

        // Anaya moves to Sapphire; later points go there; the table adds each house's own points.
        mvc.perform(json(put("/api/v1/houses/" + sapphire + "/members"), "dev-ho-f21", "{\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isOk());
        mvc.perform(json(post(points), "dev-ho-f22", "{\"academicYearId\":\"" + YEAR + "\",\"studentId\":\"" + ANAYA + "\",\"points\":3,\"reason\":\"Helped a friend\"}"))
            .andExpect(status().isCreated());
        String table = "/api/v1/campuses/" + CAMPUS + "/house-standings?yearId=" + YEAR;
        mvc.perform(as(get(table), "dev-ho-f22")).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.name=='IT Ruby')].points").value(10))
            .andExpect(jsonPath("$[?(@.name=='IT Sapphire')].points").value(3))
            .andExpect(jsonPath("$[?(@.name=='IT Ruby')].rank").value(1));
        mvc.perform(as(get(points + "?yearId=" + YEAR), "dev-ho-f22")).andExpect(status().isOk()).andExpect(jsonPath("$[0].reason").value("Helped a friend"));

        // A retired house takes no more points and leaves the table.
        mvc.perform(as(post("/api/v1/houses/" + sapphire + "/retire"), "dev-ho-f21")).andExpect(status().isOk());
        mvc.perform(as(post("/api/v1/houses/" + sapphire + "/retire"), "dev-ho-f21")).andExpect(status().isConflict());
        mvc.perform(json(post(points), "dev-ho-f22", "{\"academicYearId\":\"" + YEAR + "\",\"studentId\":\"" + ANAYA + "\",\"points\":1,\"reason\":\"After retiring\"}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("house_retired"));
        mvc.perform(as(get(table), "dev-ho-f22")).andExpect(jsonPath("$[?(@.name=='IT Sapphire')]").isEmpty());
    }
}
