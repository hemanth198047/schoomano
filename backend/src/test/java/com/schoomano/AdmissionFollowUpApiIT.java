package com.schoomano;

import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B133: the admissions office schedules follow-ups, sees what is due, and records what came of each. */
class AdmissionFollowUpApiIT extends ApiITSupport {

    static final String YEAR = "15000000-0000-4000-8000-000000000001";

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, String who) {
        return b.header("Authorization", dev(who));
    }

    @Test
    void theOfficeSchedulesFollowUpsAndRecordsOutcomes() throws Exception {
        String grade = ownerString("select g.id from grade_level g join programme p on p.id = g.programme_id where p.code = 'CBSE-K12' and g.code = 'G10'");
        String app = JsonPath.read(mvc.perform(json(post("/api/v1/academic-years/" + YEAR + "/admissions"), "dev-asha", """
            {"gradeLevelId":"%s","childGivenName":"Followup","childFamilyName":"Child","guardianGivenName":"Parent","guardianMobile":"9845077701","source":"PHONE"}"""
            .formatted(grade))).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        String url = "/api/v1/admissions/" + app + "/follow-ups";

        mvc.perform(json(post(url), "dev-ravi", "{\"dueOn\":\"" + today + "\",\"action\":\"Call the family\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(url), "dev-meera", "{\"dueOn\":\"" + today + "\",\"action\":\"Call the family\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(url), "dev-asha", "{\"dueOn\":\"" + today.minusDays(1) + "\",\"action\":\"Call the family\"}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_due"));
        mvc.perform(json(post(url), "dev-asha", "{\"dueOn\":\"" + today + "\",\"action\":\"x\"}")).andExpect(status().isBadRequest());
        String today1 = JsonPath.read(mvc.perform(json(post(url), "dev-asha", "{\"dueOn\":\"" + today + "\",\"action\":\"Call the family\"}"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("OPEN")).andReturn().getResponse().getContentAsString(), "$.id");
        String later = JsonPath.read(mvc.perform(json(post(url), "dev-asha", "{\"dueOn\":\"" + today.plusDays(20) + "\",\"action\":\"Book a school visit\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");

        String list = "/api/v1/academic-years/" + YEAR + "/admission-follow-ups";
        mvc.perform(as(get(list), "dev-ravi")).andExpect(status().isNotFound());
        mvc.perform(as(get(list + "?scope=due"), "dev-asha")).andExpect(status().isOk())
            .andExpect(jsonPath("$[*].id").value(hasItem(today1)));
        mvc.perform(as(get(list + "?scope=due"), "dev-asha")).andExpect(jsonPath("$[?(@.id=='" + later + "')]").isEmpty());
        mvc.perform(as(get(list), "dev-asha")).andExpect(jsonPath("$[*].id").value(hasItem(later)));

        String done = "/api/v1/admission-follow-ups/" + today1 + "/done";
        mvc.perform(json(post(done), "dev-ravi", "{\"outcome\":\"Spoke to the mother\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(done), "dev-asha", "{\"outcome\":\"x\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(done), "dev-asha", "{\"outcome\":\"Spoke to the mother; visit booked\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("DONE"));
        mvc.perform(json(post(done), "dev-asha", "{\"outcome\":\"Spoke to the mother again\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("already_closed"));
        mvc.perform(as(post("/api/v1/admission-follow-ups/" + later + "/cancel"), "dev-asha")).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("CANCELLED"));
        mvc.perform(as(get(list), "dev-asha")).andExpect(jsonPath("$[?(@.id=='" + today1 + "')]").isEmpty());
    }
}
