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

/** B168: an application fee is set, then paid or waived once. */
class AdmissionFeeApiIT extends ApiITSupport {

    static final String YEAR = "15000000-0000-4000-8000-000000000001";

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void feeIsSetThenSettledOnce() throws Exception {
        String grade = ownerString("select g.id from grade_level g join programme p on p.id = g.programme_id where p.code = 'CBSE-K12' and g.code = 'G10'");
        String app = JsonPath.read(mvc.perform(json(post("/api/v1/academic-years/" + YEAR + "/admissions"), "dev-asha", """
            {"gradeLevelId":"%s","childGivenName":"Fee","childFamilyName":"Child","guardianGivenName":"Parent","guardianMobile":"9845077793","source":"WALK_IN"}"""
            .formatted(grade))).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        String url = "/api/v1/admissions/" + app + "/fee";
        String app2 = "00000000-0000-4000-8000-000000000000";
        try {
            String steps = "/api/v1/admissions/" + app + "/steps";
            mvc.perform(json(post(steps), "dev-ravi", "{\"kind\":\"INTERVIEW\",\"scheduledOn\":\"2027-01-10\"}")).andExpect(status().isNotFound());
            mvc.perform(json(post(steps), "dev-meera", "{\"kind\":\"INTERVIEW\",\"scheduledOn\":\"2027-01-10\"}")).andExpect(status().isNotFound());
            mvc.perform(json(put(url), "dev-ravi", "{\"amountPaise\":50000}")).andExpect(status().isNotFound());
            mvc.perform(json(put(url), "dev-meera", "{\"amountPaise\":50000}")).andExpect(status().isNotFound());
            mvc.perform(json(put(url), "dev-asha", "{\"amountPaise\":5}")).andExpect(status().isBadRequest());
            mvc.perform(get(url).header("Authorization", dev("dev-asha"))).andExpect(status().isNotFound());
            mvc.perform(json(put(url), "dev-asha", "{\"amountPaise\":50000}")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DUE"));
            mvc.perform(json(put(url), "dev-asha", "{\"amountPaise\":75000}")).andExpect(status().isOk()).andExpect(jsonPath("$.amountPaise").value(75000));
            mvc.perform(get(url).header("Authorization", dev("dev-ravi"))).andExpect(status().isNotFound());
            mvc.perform(get(url).header("Authorization", dev("dev-asha"))).andExpect(status().isOk()).andExpect(jsonPath("$.amountPaise").value(75000));
            mvc.perform(json(post(url + "/paid"), "dev-ravi", "{\"method\":\"CASH\"}")).andExpect(status().isNotFound());
            mvc.perform(json(post(url + "/paid"), "dev-asha", "{\"method\":\"BARTER\"}")).andExpect(status().isBadRequest());
            mvc.perform(json(post(url + "/paid"), "dev-asha", "{\"method\":\"UPI\",\"reference\":\"UPI-1\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAID")).andExpect(jsonPath("$.method").value("UPI"));
            mvc.perform(json(post(url + "/waive"), "dev-asha", "{\"reason\":\"Staff child, fee waived\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("fee_settled"));
            mvc.perform(json(put(url), "dev-asha", "{\"amountPaise\":1000}")).andExpect(status().isConflict());

            // A fee that is still due can be waived, with a reason, by the office only.
            app2 = JsonPath.read(mvc.perform(json(post("/api/v1/academic-years/" + YEAR + "/admissions"), "dev-asha", """
                {"gradeLevelId":"%s","childGivenName":"Waive","childFamilyName":"Child","guardianGivenName":"Parent","guardianMobile":"9845077794","source":"WALK_IN"}"""
                .formatted(grade))).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
            String url2 = "/api/v1/admissions/" + app2 + "/fee";
            mvc.perform(json(put(url2), "dev-asha", "{\"amountPaise\":50000}")).andExpect(status().isOk());
            mvc.perform(json(post(url2 + "/waive"), "dev-ravi", "{\"reason\":\"Staff child, fee waived\"}")).andExpect(status().isNotFound());
            mvc.perform(json(post(url2 + "/waive"), "dev-asha", "{\"reason\":\"no\"}")).andExpect(status().isBadRequest());
            mvc.perform(json(post(url2 + "/waive"), "dev-asha", "{\"reason\":\"Staff child, fee waived\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WAIVED"));
        } finally {
            ownerUpdate("""
                alter table admission_fee disable trigger admission_fee_guard;
                alter table admission_event disable trigger admission_event_no_change;
                alter table admission_application disable trigger admission_guard_check;
                delete from admission_fee where application_id = '%1$s';
                delete from admission_event where application_id = '%1$s';
                delete from admission_application where id = '%1$s';
                alter table admission_application enable trigger admission_guard_check;
                alter table admission_event enable trigger admission_event_no_change;
                alter table admission_fee enable trigger admission_fee_guard;
                """.formatted(app) + """
                alter table admission_fee disable trigger admission_fee_guard;
                alter table admission_event disable trigger admission_event_no_change;
                alter table admission_application disable trigger admission_guard_check;
                delete from admission_fee where application_id = '%1$s';
                delete from admission_event where application_id = '%1$s';
                delete from admission_application where id = '%1$s';
                alter table admission_application enable trigger admission_guard_check;
                alter table admission_event enable trigger admission_event_no_change;
                alter table admission_fee enable trigger admission_fee_guard;
                """.formatted(app2));
        }
    }
}
