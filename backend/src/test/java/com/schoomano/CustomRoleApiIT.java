package com.schoomano;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B140: a school makes its own role from everyday permissions, gives it for one campus, and cannot put money or roles in it. */
class CustomRoleApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String PERSON = "13000000-0000-4000-8000-0000000007a1";

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, String who) {
        return b.header("Authorization", dev(who));
    }

    @Test
    void aCustomRoleGivesExactlyWhatItNamesAndNothingMore() throws Exception {
        ownerUpdate("""
            insert into person (id, tenant_id, school_ref, given_name, family_name, provenance)
              values ('%2$s', '%1$s', 'STF-IT-7a1', 'Lata', 'Librarian', '{"kind":"STAFF"}') on conflict (id) do nothing;
            insert into identity (tenant_id, person_id, issuer, subject, email)
              values ('%1$s', '%2$s', 'dev', 'dev-lata', 'lata@example.invalid') on conflict do nothing;
            """.formatted(TENANT, PERSON));
        String papers = "/api/v1/campuses/" + CAMPUS + "/transport-documents";
        // Only the group's administrators see or change roles.
        mvc.perform(as(get("/api/v1/custom-roles"), "dev-ravi")).andExpect(status().isNotFound());
        mvc.perform(json(post("/api/v1/custom-roles"), "dev-ravi", "{\"name\":\"Sneaky\",\"permissions\":[\"TRANSPORT_READ\"]}")).andExpect(status().isNotFound());

        // Money, roles and restricted records are never on offer.
        for (String bad : new String[] {"ROLE_GRANT_MANAGE", "FEE_COLLECT", "NOT_A_PERMISSION"}) {
            mvc.perform(json(post("/api/v1/custom-roles"), "dev-asha", "{\"name\":\"Too much\",\"permissions\":[\"" + bad + "\"]}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("permission_not_allowed"));
        }
        mvc.perform(json(post("/api/v1/custom-roles"), "dev-asha", "{\"name\":\"Nothing\",\"permissions\":[]}")).andExpect(status().isBadRequest());

        String made = mvc.perform(json(post("/api/v1/custom-roles"), "dev-asha",
                "{\"name\":\"Transport desk\",\"description\":\"Reads vehicle papers\",\"permissions\":[\"TRANSPORT_READ\",\"CAMPUS_READ\"]}"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.roles[?(@.name=='Transport desk')].holders").value(0)).andReturn().getResponse().getContentAsString();
        String id = JsonPath.<java.util.List<String>>read(made, "$.roles[?(@.name=='Transport desk')].id").get(0);
        String key = JsonPath.<java.util.List<String>>read(made, "$.roles[?(@.name=='Transport desk')].roleKey").get(0);
        mvc.perform(json(post("/api/v1/custom-roles"), "dev-asha", "{\"name\":\"transport DESK\",\"permissions\":[\"CAMPUS_READ\"]}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("name_in_use"));

        // Before the role is given, the person sees nothing; given for the campus, exactly what the role names.
        mvc.perform(as(get(papers), "dev-lata")).andExpect(status().isNotFound());
        String roles = "/api/v1/staff/" + PERSON + "/roles";
        mvc.perform(json(post(roles), "dev-asha", "{\"roleKey\":\"" + key + "\",\"scopeLevel\":\"GROUP\",\"reason\":\"For the whole group\"}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("campus_role"));
        mvc.perform(json(post(roles), "dev-asha", "{\"roleKey\":\"custom_nothing_here\",\"scopeLevel\":\"CAMPUS\",\"scopeId\":\"" + CAMPUS + "\",\"reason\":\"No such role\"}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("unknown_role"));
        String given = mvc.perform(json(post(roles), "dev-asha", "{\"roleKey\":\"" + key + "\",\"scopeLevel\":\"CAMPUS\",\"scopeId\":\"" + CAMPUS + "\",\"reason\":\"Looks after the vehicle papers\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String grantId = JsonPath.read(given, "$.roles[0].grantId");
        mvc.perform(as(get(papers), "dev-lata")).andExpect(status().isOk());
        mvc.perform(as(get("/api/v1/staff"), "dev-lata")).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/v1/custom-roles"), "dev-lata")).andExpect(status().isNotFound());

        // Taking the permission out of the role takes the access away at once.
        mvc.perform(json(post("/api/v1/custom-roles/" + id), "dev-ravi", "{\"name\":\"Transport desk\",\"permissions\":[\"CAMPUS_READ\"]}")).andExpect(status().isNotFound());
        mvc.perform(json(post("/api/v1/custom-roles/" + id), "dev-asha", "{\"name\":\"Transport desk\",\"permissions\":[\"CAMPUS_READ\"]}")).andExpect(status().isOk());
        mvc.perform(as(get(papers), "dev-lata")).andExpect(status().isNotFound());
        mvc.perform(json(post("/api/v1/custom-roles/" + id), "dev-asha", "{\"name\":\"Transport desk\",\"permissions\":[\"TRANSPORT_READ\"]}")).andExpect(status().isOk());
        mvc.perform(as(get(papers), "dev-lata")).andExpect(status().isOk());

        // A role someone holds cannot be retired; once they no longer hold it, it can be, and then it cannot be given.
        mvc.perform(as(post("/api/v1/custom-roles/" + id + "/retire"), "dev-asha")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("role_in_use"));
        mvc.perform(json(post(roles + "/" + grantId + "/end"), "dev-asha", "{\"reason\":\"No longer on the desk\"}")).andExpect(status().isOk());
        Thread.sleep(1200); // an ended role stays live for up to a second after it was given
        mvc.perform(as(get(papers), "dev-lata")).andExpect(status().isNotFound());
        mvc.perform(as(post("/api/v1/custom-roles/" + id + "/retire"), "dev-asha")).andExpect(status().isOk()).andExpect(jsonPath("$.roles[?(@.id=='" + id + "')]").isEmpty());
        mvc.perform(json(post(roles), "dev-asha", "{\"roleKey\":\"" + key + "\",\"scopeLevel\":\"CAMPUS\",\"scopeId\":\"" + CAMPUS + "\",\"reason\":\"After it was retired\"}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("unknown_role"));
    }
}
