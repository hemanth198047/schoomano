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

/** B209: menus with allergens, dietary needs seen only by the kitchen, and no allergen served. */
class FoodApiIT extends ApiITSupport {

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
    void kitchenKeepsMenuAndNeedsAndNeverServesAnAllergen() throws Exception {
        staff("4f3", "dev-food-4f3", "kitchen_manager");
        staff("4f4", "dev-food-4f4", "teacher");
        String menu = "/api/v1/campuses/" + CAMPUS + "/food/menu";
        String date = java.time.LocalDate.now().plusDays(1).toString();
        String lunch = "{\"date\":\"" + date + "\",\"meal\":\"LUNCH\",\"dishes\":\"Rice and chutney\",\"allergens\":[\"PEANUT\"]}";

        mvc.perform(json(put(menu), "dev-food-4f4", lunch)).andExpect(status().isNotFound());
        mvc.perform(json(put(menu), "dev-meera", lunch)).andExpect(status().isNotFound());
        mvc.perform(json(put(menu), "dev-food-4f3", lunch.replace("PEANUT", "LEAD"))).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("unknown_allergen"));
        String id = JsonPath.read(mvc.perform(json(put(menu), "dev-food-4f3", lunch)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(get(menu + "?from=" + date + "&days=2").header("Authorization", dev("dev-food-4f4"))).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].dishes").value("Rice and chutney")).andExpect(jsonPath("$[0].allergens[0]").value("PEANUT"));

        // Needs are for the kitchen only.
        String need = "/api/v1/students/" + ANAYA + "/meal-needs";
        mvc.perform(json(put(need), "dev-food-4f4", "{\"avoid\":[\"PEANUT\"],\"diet\":\"NONE\"}")).andExpect(status().isNotFound());
        mvc.perform(json(put(need), "dev-meera", "{\"avoid\":[\"PEANUT\"],\"diet\":\"NONE\"}")).andExpect(status().isNotFound());
        mvc.perform(json(put(need), "dev-food-4f3", "{\"avoid\":[\"PEANUT\"],\"diet\":\"VEG\",\"note\":\"Carries an auto-injector\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.avoid[0]").value("PEANUT"));
        mvc.perform(get("/api/v1/campuses/" + CAMPUS + "/food/needs").header("Authorization", dev("dev-food-4f4"))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/campuses/" + CAMPUS + "/food/needs").header("Authorization", dev("dev-food-4f3"))).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.studentId=='" + ANAYA + "')].diet").value("VEG"));
        mvc.perform(get("/api/v1/food/menu/" + id + "/clashes").header("Authorization", dev("dev-food-4f3"))).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.studentId=='" + ANAYA + "')]").isNotEmpty());

        // The refused serving is recorded; a safe meal is served; another campus's child is refused.
        String serve = "/api/v1/food/menu/" + id + "/servings";
        mvc.perform(json(post(serve), "dev-food-4f3", "{\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("allergen_clash"));
        mvc.perform(json(post(serve), "dev-food-4f3", "{\"studentId\":\"" + VIVAAN + "\"}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("not_enrolled"));
        String snack = "{\"date\":\"" + date + "\",\"meal\":\"SNACK\",\"dishes\":\"Fruit\",\"allergens\":[]}";
        String sid = JsonPath.read(mvc.perform(json(put(menu), "dev-food-4f3", snack)).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(json(post("/api/v1/food/menu/" + sid + "/servings"), "dev-food-4f3", "{\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isCreated());
        mvc.perform(json(post("/api/v1/food/menu/" + sid + "/servings"), "dev-food-4f3", "{\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("already_served"));
        mvc.perform(json(put(menu), "dev-food-4f3", snack.replace("[]", "[\"EGG\"]"))).andExpect(status().isOk());
        mvc.perform(json(put(menu), "dev-food-4f3", snack)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("allergen_locked"));
    }
}
