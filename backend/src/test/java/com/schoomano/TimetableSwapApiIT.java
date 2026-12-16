package com.schoomano;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B137: two lessons of a class trade places in the week. */
class TimetableSwapApiIT extends ApiITSupport {

    static final String YEAR = "15000000-0000-4000-8000-000000000001";
    static final String CBSE = "14000000-0000-4000-8000-000000000001";
    static final String RAVI = "13000000-0000-4000-8000-000000000002";
    static final String SUNITA = "13000000-0000-4000-8000-000000000004";

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, String who) {
        return b.header("Authorization", dev(who));
    }

    private String lesson(String section, int day, String period, String subject, String teacher) throws Exception {
        var res = mvc.perform(json(post("/api/v1/academic-years/" + YEAR + "/timetable/entries"), "dev-asha", """
                {"sectionId":"%s","day":%d,"periodId":"%s","subjectId":"%s","teacherId":"%s"}"""
            .formatted(section, day, period, subject, teacher))).andExpect(status().isCreated()).andReturn();
        return JsonPath.read(res.getResponse().getContentAsString(), "$.id");
    }

    @Test
    void twoLessonsOfOneClassTradePlaces() throws Exception {
        String g7b = ownerString("select md5('section-CBSE-K12-7-B')::uuid::text");
        String g7c = ownerString("select md5('section-CBSE-K12-7-A')::uuid::text");
        String maths = ownerString("select id::text from subject where programme_id = '" + CBSE + "' and code = 'MATH'");
        String sci = ownerString("select id::text from subject where programme_id = '" + CBSE + "' and code = 'SCI'");
        String p3 = ownerString("select md5('period-north-4')::uuid::text");
        String p4 = ownerString("select md5('period-north-5')::uuid::text");
        String first = lesson(g7b, 3, p3, maths, RAVI);
        String second = lesson(g7b, 3, p4, sci, SUNITA);
        String other = lesson(g7c, 4, p3, maths, RAVI);
        try {
            String swap = "/api/v1/timetable/entries/" + first + "/swap";
            String with = "{\"withEntryId\":\"" + second + "\"}";
            mvc.perform(json(post(swap), "dev-ravi", with)).andExpect(status().isForbidden());
            mvc.perform(json(post(swap), "dev-meera", with)).andExpect(status().isNotFound());
            mvc.perform(json(post(swap), "dev-asha", "{\"withEntryId\":\"" + first + "\"}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("same_lesson"));
            mvc.perform(json(post(swap), "dev-asha", "{\"withEntryId\":\"" + other + "\"}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("different_class"));
            mvc.perform(json(post(swap), "dev-asha", "{\"withEntryId\":\"13000000-0000-4000-8000-0000000000ff\"}")).andExpect(status().isNotFound());

            mvc.perform(json(post(swap), "dev-asha", with)).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id=='" + first + "')].teacherId").value(SUNITA))
                .andExpect(jsonPath("$[?(@.id=='" + first + "')].subjectId").value(sci))
                .andExpect(jsonPath("$[?(@.id=='" + second + "')].teacherId").value(RAVI))
                .andExpect(jsonPath("$[?(@.id=='" + second + "')].subjectId").value(maths));
            // Swapping back restores the original week.
            mvc.perform(json(post(swap), "dev-asha", with)).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id=='" + first + "')].teacherId").value(RAVI));
            if (ownerCount("select count(*) from audit_event where action = 'timetable.lessons_swapped' and resource_id = '" + first + "'") != 2) {
                throw new AssertionError("each swap must be audited");
            }
        } finally {
            for (String id : new String[] {first, second, other}) {
                mvc.perform(as(delete("/api/v1/timetable/entries/" + id), "dev-asha")).andExpect(status().isNoContent());
            }
        }
    }
}
