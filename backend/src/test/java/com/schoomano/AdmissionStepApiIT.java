package com.schoomano;

import static org.hamcrest.Matchers.hasSize;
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

/** B161: entrance tests and interviews are scheduled for an application, then recorded once. */
class AdmissionStepApiIT extends ApiITSupport {

    static final String YEAR = "15000000-0000-4000-8000-000000000001";

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void stepsAreScheduledThenRecordedOnce() throws Exception {
        String grade = ownerString("select g.id from grade_level g join programme p on p.id = g.programme_id where p.code = 'CBSE-K12' and g.code = 'G10'");
        String app = JsonPath.read(mvc.perform(json(post("/api/v1/academic-years/" + YEAR + "/admissions"), "dev-asha", """
            {"gradeLevelId":"%s","childGivenName":"Step","childFamilyName":"Child","guardianGivenName":"Parent","guardianMobile":"9845077791","source":"WALK_IN"}"""
            .formatted(grade))).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        String url = "/api/v1/admissions/" + app + "/steps";

        mvc.perform(json(post(url), "dev-ravi", "{\"kind\":\"INTERVIEW\",\"scheduledOn\":\"" + today + "\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(url), "dev-meera", "{\"kind\":\"INTERVIEW\",\"scheduledOn\":\"" + today + "\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post(url), "dev-asha", "{\"kind\":\"INTERVIEW\",\"scheduledOn\":\"" + today.minusDays(1) + "\"}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_date"));
        mvc.perform(json(post(url), "dev-asha", "{\"kind\":\"VIVA\",\"scheduledOn\":\"" + today + "\"}")).andExpect(status().isBadRequest());
        String now = JsonPath.read(mvc.perform(json(post(url), "dev-asha", "{\"kind\":\"ENTRANCE_TEST\",\"scheduledOn\":\"" + today + "\"}"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("SCHEDULED")).andReturn().getResponse().getContentAsString(), "$.id");
        String later = JsonPath.read(mvc.perform(json(post(url), "dev-asha", "{\"kind\":\"INTERVIEW\",\"scheduledOn\":\"" + today.plusDays(5) + "\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(get(url).header("Authorization", dev("dev-asha"))).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(2)));
        mvc.perform(get(url).header("Authorization", dev("dev-ravi"))).andExpect(status().isNotFound());

        mvc.perform(json(post("/api/v1/admission-steps/" + later + "/record"), "dev-asha", "{\"result\":\"PASS\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("too_early"));
        mvc.perform(json(post("/api/v1/admission-steps/" + now + "/record"), "dev-ravi", "{\"result\":\"PASS\"}")).andExpect(status().isNotFound());
        mvc.perform(json(post("/api/v1/admission-steps/" + now + "/record"), "dev-asha", "{\"result\":\"PASS\",\"score\":120}")).andExpect(status().isBadRequest());
        mvc.perform(json(post("/api/v1/admission-steps/" + now + "/record"), "dev-asha", "{\"result\":\"PASS\",\"score\":82,\"note\":\"Strong in maths\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DONE")).andExpect(jsonPath("$.score").value(82));
        mvc.perform(json(post("/api/v1/admission-steps/" + now + "/record"), "dev-asha", "{\"result\":\"FAIL\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("already_closed"));
        mvc.perform(post("/api/v1/admission-steps/" + later + "/cancel").header("Authorization", dev("dev-asha"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("CANCELLED"));
        mvc.perform(json(post("/api/v1/admissions/" + app + "/transition"), "dev-asha", "{\"to\":\"WITHDRAWN\",\"reason\":\"Test finished\"}")).andExpect(status().isOk());
        mvc.perform(json(post(url), "dev-asha", "{\"kind\":\"INTERVIEW\",\"scheduledOn\":\"" + today + "\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("application_closed"));
        cleanUp(app);
    }

    private void cleanUp(String app) throws Exception {
        ownerUpdate("""
            alter table admission_event disable trigger admission_event_no_change;
            alter table admission_step disable trigger admission_step_guard;
            alter table admission_application disable trigger admission_guard_check;
            delete from admission_step where application_id = '%1$s';
            delete from admission_event where application_id = '%1$s';
            delete from admission_application where id = '%1$s';
            alter table admission_application enable trigger admission_guard_check;
            alter table admission_step enable trigger admission_step_guard;
            alter table admission_event enable trigger admission_event_no_change;
            """.formatted(app));
    }
}
