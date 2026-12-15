package com.schoomano;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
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

/** B129: health screenings belong to the nurse; a wrong entry is voided with a reason, never changed. */
class ScreeningApiIT extends ApiITSupport {

    static final String ANAYA = "13000000-0000-4000-8000-000000000020";

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void nurseRecordsAndVoidsAndEveryoneElseSeesNothing() throws Exception {
        String url = "/api/v1/students/" + ANAYA + "/screenings";
        String body = "{\"kind\":\"VISION\",\"result\":\"FOLLOW_UP\",\"findings\":\"Left eye 6/12, see an optometrist\",\"screenedOn\":\"2026-01-10\"}";
        try {
            for (String who : new String[] {"dev-ravi", "dev-asha", "dev-farah", "dev-meera", "dev-karan", "dev-other"}) {
                mvc.perform(json(post(url), who, body)).andExpect(status().isNotFound());
                mvc.perform(get(url).header("Authorization", dev(who))).andExpect(status().isNotFound());
            }
            mvc.perform(json(post(url), "dev-nisha", "{\"kind\":\"XRAY\",\"result\":\"NORMAL\",\"screenedOn\":\"2026-01-10\"}")).andExpect(status().isBadRequest());
            mvc.perform(json(post(url), "dev-nisha", "{\"kind\":\"VISION\",\"result\":\"FOLLOW_UP\",\"screenedOn\":\"2026-01-10\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_screening"));
            String later = LocalDate.now(ZoneId.of("Asia/Kolkata")).plusDays(3).toString();
            mvc.perform(json(post(url), "dev-nisha", "{\"kind\":\"VISION\",\"result\":\"NORMAL\",\"screenedOn\":\"" + later + "\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_screening"));

            String created = mvc.perform(json(post(url), "dev-nisha", body)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.kind").value("VISION")).andExpect(jsonPath("$.result").value("FOLLOW_UP"))
                .andExpect(jsonPath("$.voided").value(false)).andReturn().getResponse().getContentAsString();
            String id = JsonPath.read(created, "$.id");
            mvc.perform(get(url).header("Authorization", dev("dev-nisha"))).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)));

            String voidUrl = url + "/" + id + "/void";
            mvc.perform(json(post(voidUrl), "dev-ravi", "{\"reason\":\"Entered against the wrong child\"}")).andExpect(status().isNotFound());
            mvc.perform(json(post(voidUrl), "dev-nisha", "{\"reason\":\"short\"}")).andExpect(status().isBadRequest());
            mvc.perform(json(post(voidUrl), "dev-nisha", "{\"reason\":\"Entered against the wrong child\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.voided").value(true));
            mvc.perform(json(post(voidUrl), "dev-nisha", "{\"reason\":\"Voiding it a second time\"}")).andExpect(status().isNotFound());
            mvc.perform(get(url).header("Authorization", dev("dev-nisha"))).andExpect(jsonPath("$[0].voided").value(true));

            assertEquals(1, ownerCount("select count(*) from audit_event where action = 'health.screening_recorded' and details->>'studentId' = '" + ANAYA + "'"));
            assertEquals(1, ownerCount("select count(*) from audit_event where action = 'health.screening_voided' and details->>'studentId' = '" + ANAYA + "'"));
        } finally {
            ownerUpdate("alter table health_screening disable trigger health_screening_guard; delete from health_screening where student_person_id = '"
                + ANAYA + "'; alter table health_screening enable trigger health_screening_guard;");
        }
    }
}
