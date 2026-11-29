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

/** B72: vaccination records belong to the nurse; a wrong entry is voided with a reason, never changed. */
class VaccinationApiIT extends ApiITSupport {

    static final String ANAYA = "13000000-0000-4000-8000-000000000020";

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void nurseRecordsAndVoidsAndEveryoneElseSeesNothing() throws Exception {
        String url = "/api/v1/students/" + ANAYA + "/vaccinations";
        String body = "{\"vaccine\":\"MMR\",\"dose\":\"Dose 1\",\"givenOn\":\"2026-01-10\",\"batchNumber\":\"B-4471\"}";
        try {
            for (String who : new String[] {"dev-ravi", "dev-asha", "dev-farah", "dev-meera", "dev-karan", "dev-other"}) {
                mvc.perform(json(post(url), who, body)).andExpect(status().isNotFound());
                mvc.perform(get(url).header("Authorization", dev(who))).andExpect(status().isNotFound());
            }
            mvc.perform(json(post(url), "dev-nisha", "{\"vaccine\":\"x\",\"givenOn\":\"2026-01-10\"}")).andExpect(status().isBadRequest());
            String tomorrow = LocalDate.now(ZoneId.of("Asia/Kolkata")).plusDays(3).toString();
            mvc.perform(json(post(url), "dev-nisha", "{\"vaccine\":\"MMR\",\"givenOn\":\"" + tomorrow + "\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_vaccination"));

            String created = mvc.perform(json(post(url), "dev-nisha", body)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.vaccine").value("MMR")).andExpect(jsonPath("$.recordedBy").value("Nisha Nurse (synthetic)"))
                .andExpect(jsonPath("$.voided").value(false)).andReturn().getResponse().getContentAsString();
            String id = JsonPath.read(created, "$.id");
            mvc.perform(get(url).header("Authorization", dev("dev-nisha"))).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)));

            String voidUrl = url + "/" + id + "/void";
            mvc.perform(json(post(voidUrl), "dev-ravi", "{\"reason\":\"Entered against the wrong child\"}")).andExpect(status().isNotFound());
            mvc.perform(json(post(voidUrl), "dev-nisha", "{\"reason\":\"short\"}")).andExpect(status().isBadRequest());
            mvc.perform(json(post(voidUrl), "dev-nisha", "{\"reason\":\"Entered against the wrong child\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.voided").value(true)).andExpect(jsonPath("$.voidReason").value("Entered against the wrong child"));
            mvc.perform(json(post(voidUrl), "dev-nisha", "{\"reason\":\"Voiding it a second time\"}")).andExpect(status().isNotFound());
            // A voided record stays in the list, marked.
            mvc.perform(get(url).header("Authorization", dev("dev-nisha"))).andExpect(jsonPath("$[0].voided").value(true));

            assertEquals(1, ownerCount("select count(*) from audit_event where action = 'health.vaccination_recorded' and details->>'studentId' = '" + ANAYA + "'"));
            assertEquals(1, ownerCount("select count(*) from audit_event where action = 'health.vaccination_voided' and details->>'studentId' = '" + ANAYA + "'"));
        } finally {
            ownerUpdate("alter table health_vaccination disable trigger health_vaccination_guard; delete from health_vaccination where student_person_id = '"
                + ANAYA + "'; alter table health_vaccination enable trigger health_vaccination_guard;");
        }
    }
}
