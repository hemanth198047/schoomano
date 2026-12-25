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

/** B169: the waitlist of a grade is ordered by priority and then by when applications joined; offers follow that order. */
class AdmissionWaitlistApiIT extends ApiITSupport {

    static final String YEAR = "15000000-0000-4000-8000-000000000001";

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private String applied(String grade, String name, String mobile) throws Exception {
        String id = JsonPath.read(mvc.perform(json(post("/api/v1/academic-years/" + YEAR + "/admissions"), "dev-asha", """
            {"gradeLevelId":"%s","childGivenName":"%s","childFamilyName":"Wait","guardianGivenName":"Parent","guardianMobile":"%s","source":"WALK_IN"}"""
            .formatted(grade, name, mobile))).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(json(post("/api/v1/admissions/" + id + "/transition"), "dev-asha", "{\"to\":\"APPLIED\"}")).andExpect(status().isOk());
        mvc.perform(post("/api/v1/admissions/" + id + "/waitlist").header("Authorization", dev("dev-asha"))).andExpect(status().isOk());
        return id;
    }

    @Test
    void siblingsGoFirstAndOffersFollowTheOrder() throws Exception {
        String grade = ownerString("select g.id from grade_level g join programme p on p.id = g.programme_id where p.code = 'CBSE-K12' and g.code = 'G10'");
        String first = applied(grade, "Aaa", "9845077794");
        String second = applied(grade, "Bbb", "9845077795");
        try {
            String list = "/api/v1/academic-years/" + YEAR + "/admissions/waitlist?gradeLevelId=" + grade;
            mvc.perform(get(list).header("Authorization", dev("dev-ravi"))).andExpect(status().isNotFound());
            mvc.perform(json(put("/api/v1/admissions/" + second + "/priority"), "dev-ravi", "{\"priority\":\"SIBLING\",\"note\":\"Sister in Grade 4\"}")).andExpect(status().isNotFound());
            mvc.perform(json(put("/api/v1/admissions/" + second + "/priority"), "dev-asha", "{\"priority\":\"SIBLING\"}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("note_needed"));
            mvc.perform(json(put("/api/v1/admissions/" + second + "/priority"), "dev-asha", "{\"priority\":\"SIBLING\",\"note\":\"Sister in Grade 4\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.priority").value("SIBLING"));
            String body = mvc.perform(get(list).header("Authorization", dev("dev-asha"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            int p1 = ((java.util.List<Integer>) JsonPath.read(body, "$[?(@.id=='" + first + "')].position")).get(0);
            int p2 = ((java.util.List<Integer>) JsonPath.read(body, "$[?(@.id=='" + second + "')].position")).get(0);
            org.junit.jupiter.api.Assertions.assertTrue(p2 < p1, "the sibling is ahead");
            mvc.perform(json(post("/api/v1/admissions/" + first + "/transition"), "dev-asha", "{\"to\":\"OFFERED\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("waitlist_order"));
            mvc.perform(post("/api/v1/admissions/" + first + "/waitlist/leave").header("Authorization", dev("dev-ravi"))).andExpect(status().is4xxClientError());
            mvc.perform(post("/api/v1/admissions/" + first + "/waitlist/leave").header("Authorization", dev("dev-meera"))).andExpect(status().is4xxClientError());
            mvc.perform(post("/api/v1/admissions/" + first + "/waitlist/leave").header("Authorization", dev("dev-asha"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.waitlistedAt").doesNotExist());
        } finally {
            for (String app : new String[] {first, second}) {
                ownerUpdate("""
                    alter table admission_event disable trigger admission_event_no_change;
                    alter table admission_application disable trigger admission_guard_check;
                    delete from admission_event where application_id = '%1$s';
                    delete from admission_application where id = '%1$s';
                    alter table admission_application enable trigger admission_guard_check;
                    alter table admission_event enable trigger admission_event_no_change;
                    """.formatted(app));
            }
        }
    }
}
