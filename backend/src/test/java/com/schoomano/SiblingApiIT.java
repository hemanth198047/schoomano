package com.schoomano;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B139: brothers and sisters are found through households and shared guardians, and the office can link or unlink them. */
class SiblingApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String YEAR = "15000000-0000-4000-8000-000000000001";
    static final String PROGRAMME = "14000000-0000-4000-8000-000000000001";
    static final String A = "13000000-0000-4000-8000-0000000009d1";
    static final String B = "13000000-0000-4000-8000-0000000009d2";
    static final String PARENT = "13000000-0000-4000-8000-0000000009d3";
    static final String C = "13000000-0000-4000-8000-0000000009d4";

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, String who) {
        return b.header("Authorization", dev(who));
    }

    @Test
    void siblingsAreFoundAndLinkedIntoOneHousehold() throws Exception {
        ownerUpdate("""
            insert into person (id, tenant_id, school_ref, given_name, family_name) values
              ('%2$s', '%1$s', 'STU-SIB-A', 'Asha', 'Sibling'), ('%3$s', '%1$s', 'STU-SIB-B', 'Bhaskar', 'Sibling'),
              ('%4$s', '%1$s', 'GRD-SIB-P', 'Parent', 'Sibling'), ('%5$s', '%1$s', 'STU-SIB-C', 'Chitra', 'Cousin')
              on conflict (id) do nothing;
            insert into student_enrollment (tenant_id, student_person_id, campus_id, academic_year_id, programme_id)
              select '%1$s', s, '%6$s', '%7$s', '%8$s' from unnest(array['%2$s', '%3$s', '%5$s']::uuid[]) s
               where not exists (select 1 from student_enrollment where student_person_id = s);
            insert into guardian_relationship (tenant_id, guardian_person_id, student_person_id, relationship_type)
              select '%1$s', '%4$s', s, 'GUARDIAN' from unnest(array['%2$s', '%3$s']::uuid[]) s
               where not exists (select 1 from guardian_relationship where student_person_id = s and guardian_person_id = '%4$s');
            """.formatted(TENANT, A, B, PARENT, C, CAMPUS, YEAR, PROGRAMME));
        try {
            // A shared guardian makes brothers and sisters, even before any household exists.
            mvc.perform(as(get("/api/v1/students/" + A + "/siblings"), "dev-asha")).andExpect(status().isOk())
                .andExpect(jsonPath("$.siblings.length()").value(1)).andExpect(jsonPath("$.siblings[0].id").value(B))
                .andExpect(jsonPath("$.siblings[0].sharedGuardian").value(true)).andExpect(jsonPath("$.siblings[0].sameHousehold").value(false))
                .andExpect(jsonPath("$.siblings[0].guardians[0]").value("Parent Sibling"));
            mvc.perform(as(get("/api/v1/students/" + A + "/siblings"), "dev-meera")).andExpect(status().isNotFound());

            String link = "/api/v1/students/" + A + "/household";
            mvc.perform(json(post(link), "dev-meera", "{\"siblingId\":\"" + B + "\"}")).andExpect(status().is4xxClientError());
            mvc.perform(json(post(link), "dev-asha", "{\"siblingId\":\"" + A + "\"}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("same_child"));
            mvc.perform(json(post(link), "dev-asha", "{\"siblingId\":\"13000000-0000-4000-8000-000000000001\"}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("not_a_student"));
            mvc.perform(json(post(link), "dev-asha", "{\"siblingId\":\"" + B + "\"}")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.households[0]").value("Sibling household")).andExpect(jsonPath("$.siblings[0].sameHousehold").value(true));
            mvc.perform(json(post(link), "dev-asha", "{\"siblingId\":\"" + B + "\"}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("already_together"));

            // A cousin with no shared guardian joins the same household; leaving takes them out again, once.
            String linkC = "/api/v1/students/" + C + "/household";
            mvc.perform(json(post(linkC), "dev-asha", "{\"siblingId\":\"" + A + "\"}")).andExpect(status().isCreated());
            mvc.perform(as(get("/api/v1/students/" + B + "/siblings"), "dev-asha")).andExpect(jsonPath("$.siblings.length()").value(2))
                .andExpect(jsonPath("$.siblings[?(@.id=='" + C + "')].sameHousehold").value(true))
                .andExpect(jsonPath("$.siblings[?(@.id=='" + C + "')].sharedGuardian").value(false));
            mvc.perform(json(post("/api/v1/students/" + C + "/household"), "dev-asha", "{\"siblingId\":\"" + B + "\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("already_together"));
            mvc.perform(as(post(linkC + "/leave"), "dev-asha")).andExpect(status().isOk()).andExpect(jsonPath("$.households.length()").value(0));
            mvc.perform(as(post(linkC + "/leave"), "dev-asha")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("not_in_household"));
            mvc.perform(as(get("/api/v1/students/" + B + "/siblings"), "dev-asha")).andExpect(jsonPath("$.siblings.length()").value(1));
        } finally {
            ownerUpdate("""
                delete from household_member where person_id in ('%1$s', '%2$s', '%4$s');
                delete from household where name = 'Sibling household' and not exists (select 1 from household_member m where m.household_id = household.id);
                delete from guardian_relationship where student_person_id in ('%1$s', '%2$s');
                delete from student_enrollment where student_person_id in ('%1$s', '%2$s', '%4$s');
                delete from person where id in ('%1$s', '%2$s', '%3$s', '%4$s');
                """.formatted(A, B, PARENT, C));
        }
    }
}
