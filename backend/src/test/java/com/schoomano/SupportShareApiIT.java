package com.schoomano;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B165: the school can tell a child's guardians something about a support case without showing them the case. */
class SupportShareApiIT extends ApiITSupport {

    static final String VIVAAN = "13000000-0000-4000-8000-000000000021";

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, String who) {
        return b.header("Authorization", dev(who));
    }

    @Test
    void messagesReachGuardiansButTheCaseDoesNot() throws Exception {
        String caseId = JsonPath.read(mvc.perform(json(post("/api/v1/students/" + VIVAAN + "/support-cases"), "dev-asha",
            "{\"category\":\"LEARNING\",\"title\":\"ZZ share case\",\"firstNote\":\"Needs reading help\"}")).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString(), "$.id");
        try {
            String url = "/api/v1/support-cases/" + caseId + "/shares";
            String msg = "{\"summary\":\"We have started extra reading help on Tuesdays.\"}";
            mvc.perform(json(post(url), "dev-ravi", msg)).andExpect(status().isNotFound());
            mvc.perform(json(post(url), "dev-meera", msg)).andExpect(status().isNotFound());
            mvc.perform(json(post(url), "dev-asha", "{\"summary\":\"no\"}")).andExpect(status().isBadRequest());
            String id = JsonPath.read(mvc.perform(json(post(url), "dev-asha", msg)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(), "$.id");
            String mine = "/api/v1/students/" + VIVAAN + "/support-messages";
            mvc.perform(as(get(mine), "dev-meera")).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].summary").value("We have started extra reading help on Tuesdays."));
            mvc.perform(as(get(mine), "dev-other")).andExpect(status().isNotFound());
            // The case itself stays closed to the guardian.
            mvc.perform(as(get("/api/v1/support-cases/" + caseId), "dev-meera")).andExpect(status().isNotFound());
            mvc.perform(as(get(url), "dev-meera")).andExpect(status().isNotFound());
            mvc.perform(as(post("/api/v1/support-shares/" + id + "/withdraw"), "dev-meera")).andExpect(status().isNotFound());
            mvc.perform(as(post("/api/v1/support-shares/" + id + "/withdraw"), "dev-asha")).andExpect(status().isOk()).andExpect(jsonPath("$.withdrawn").value(true));
            mvc.perform(as(post("/api/v1/support-shares/" + id + "/withdraw"), "dev-asha")).andExpect(status().isConflict());
            mvc.perform(as(get(mine), "dev-meera")).andExpect(jsonPath("$", hasSize(0)));
        } finally {
            ownerUpdate("""
                alter table support_share disable trigger support_share_guard;
                alter table support_case_note disable trigger support_note_check;
                alter table student_support_case disable trigger support_case_check;
                delete from support_share where case_id = '%1$s';
                delete from support_case_note where case_id = '%1$s';
                delete from student_support_case where id = '%1$s';
                alter table student_support_case enable trigger support_case_check;
                alter table support_case_note enable trigger support_note_check;
                alter table support_share enable trigger support_share_guard;
                """.formatted(caseId));
        }
    }
}
