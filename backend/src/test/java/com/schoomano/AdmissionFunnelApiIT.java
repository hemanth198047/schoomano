package com.schoomano;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B160: the admissions funnel counts enquiries and how far each source's applications got. */
class AdmissionFunnelApiIT extends ApiITSupport {

    static final String YEAR = "15000000-0000-4000-8000-000000000001";

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private int referral(String field) throws Exception {
        String body = mvc.perform(get("/api/v1/academic-years/" + YEAR + "/admission-funnel").header("Authorization", dev("dev-asha")))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        java.util.List<Integer> v = JsonPath.read(body, "$.bySource[?(@.key=='REFERRAL')]." + field);
        return v.isEmpty() ? 0 : v.get(0);
    }

    @Test
    void countsEachSourceThroughTheStages() throws Exception {
        mvc.perform(get("/api/v1/academic-years/" + YEAR + "/admission-funnel").header("Authorization", dev("dev-ravi"))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/academic-years/" + YEAR + "/admission-funnel").header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
        int enq = referral("enquiries");
        int applied = referral("applied");
        int lost = referral("lost");
        String grade = ownerString("select g.id from grade_level g join programme p on p.id = g.programme_id where p.code = 'CBSE-K12' and g.code = 'G10'");
        String app = JsonPath.read(mvc.perform(json(post("/api/v1/academic-years/" + YEAR + "/admissions"), "dev-asha", """
            {"gradeLevelId":"%s","childGivenName":"Funnel","childFamilyName":"Child","guardianGivenName":"Parent","guardianMobile":"9845077790","source":"REFERRAL"}"""
            .formatted(grade))).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        Assertions.assertEquals(enq + 1, referral("enquiries"));
        Assertions.assertEquals(applied, referral("applied"));
        mvc.perform(json(post("/api/v1/admissions/" + app + "/transition"), "dev-asha", "{\"to\":\"APPLIED\"}")).andExpect(status().isOk());
        Assertions.assertEquals(applied + 1, referral("applied"));
        mvc.perform(json(post("/api/v1/admissions/" + app + "/transition"), "dev-asha", "{\"to\":\"WITHDRAWN\",\"reason\":\"Family moved away\"}")).andExpect(status().isOk());
        Assertions.assertEquals(applied + 1, referral("applied"), "having applied still counts after withdrawing");
        Assertions.assertEquals(lost + 1, referral("lost"));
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
