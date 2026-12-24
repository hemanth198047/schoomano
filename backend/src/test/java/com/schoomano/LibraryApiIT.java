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

/** B208: a campus library with copies, loans, renewals and returns. */
class LibraryApiIT extends ApiITSupport {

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
    void librarianLendsRenewsAndTakesBackWithinTheCopiesHeld() throws Exception {
        staff("4f1", "dev-lib-4f1", "librarian");
        staff("4f2", "dev-lib-4f2", "teacher");
        String items = "/api/v1/campuses/" + CAMPUS + "/library/items";

        mvc.perform(json(post(items), "dev-lib-4f2", "{\"title\":\"No\",\"copies\":1}")).andExpect(status().isNotFound());
        mvc.perform(json(post(items), "dev-meera", "{\"title\":\"No\",\"copies\":1}")).andExpect(status().isNotFound());
        String item = JsonPath.read(mvc.perform(json(post(items), "dev-lib-4f1",
            "{\"title\":\"IT Atlas of Birds\",\"author\":\"A. Writer\",\"category\":\"Science\",\"copies\":1}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(get(items + "?q=atlas").header("Authorization", dev("dev-lib-4f2"))).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].available").value(1));
        mvc.perform(get(items).header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());

        String loans = "/api/v1/library/items/" + item + "/loans";
        mvc.perform(json(post(loans), "dev-lib-4f2", "{\"borrowerId\":\"" + ANAYA + "\",\"days\":14}")).andExpect(status().isNotFound());
        String loan = JsonPath.read(mvc.perform(json(post(loans), "dev-lib-4f1", "{\"borrowerId\":\"" + ANAYA + "\",\"days\":14}"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.overdue").value(false)).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(json(post(loans), "dev-lib-4f1", "{\"borrowerId\":\"" + ANAYA + "\",\"days\":14}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("no_copy"));
        mvc.perform(json(post(loans), "dev-lib-4f1", "{\"borrowerId\":\"" + VIVAAN + "\",\"days\":14}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("not_a_member"));
        mvc.perform(get("/api/v1/campuses/" + CAMPUS + "/library/loans").header("Authorization", dev("dev-lib-4f2"))).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id=='" + loan + "')].renewals").value(0));

        mvc.perform(post("/api/v1/library/loans/" + loan + "/renew").header("Authorization", dev("dev-lib-4f2"))).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/library/loans/" + loan + "/renew").header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/library/loans/" + loan + "/renew").header("Authorization", dev("dev-lib-4f1"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.renewals").value(1));
        mvc.perform(post("/api/v1/library/loans/" + loan + "/renew").header("Authorization", dev("dev-lib-4f1"))).andExpect(status().isOk());
        mvc.perform(post("/api/v1/library/loans/" + loan + "/renew").header("Authorization", dev("dev-lib-4f1"))).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("cannot_renew"));
        mvc.perform(json(put("/api/v1/library/items/" + item), "dev-lib-4f1",
            "{\"title\":\"IT Atlas of Birds\",\"copies\":1,\"active\":false}")).andExpect(status().isOk());
        mvc.perform(post("/api/v1/library/loans/" + loan + "/return").header("Authorization", dev("dev-lib-4f1"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.returnedOn").isNotEmpty());
        mvc.perform(post("/api/v1/library/loans/" + loan + "/return").header("Authorization", dev("dev-lib-4f1"))).andExpect(status().isConflict());
        mvc.perform(json(post(loans), "dev-lib-4f1", "{\"borrowerId\":\"" + ANAYA + "\",\"days\":14}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("withdrawn"));
        mvc.perform(get("/api/v1/campuses/" + CAMPUS + "/library/borrowers/" + ANAYA + "/loans").header("Authorization", dev("dev-lib-4f1")))
            .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id=='" + loan + "')].title").value("IT Atlas of Birds"));
    }
}
