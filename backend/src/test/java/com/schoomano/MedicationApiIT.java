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

/** B131: medication at school belongs to the nurse; doses are recorded, a medication is stopped, never edited. */
class MedicationApiIT extends ApiITSupport {

    static final String ANAYA = "13000000-0000-4000-8000-000000000020";

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void nurseRecordsMedicationAndDosesAndStopsItAndEveryoneElseSeesNothing() throws Exception {
        String url = "/api/v1/students/" + ANAYA + "/medications";
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        String body = "{\"medicine\":\"Salbutamol\",\"dose\":\"2 puffs\",\"schedule\":\"When wheezing\",\"startOn\":\"" + today
            + "\",\"consentNote\":\"Mother agreed by phone\"}";
        try {
            for (String who : new String[] {"dev-ravi", "dev-asha", "dev-farah", "dev-meera", "dev-karan", "dev-other"}) {
                mvc.perform(json(post(url), who, body)).andExpect(status().isNotFound());
                mvc.perform(get(url).header("Authorization", dev(who))).andExpect(status().isNotFound());
            }
            mvc.perform(json(post(url), "dev-nisha", body.replace("Mother agreed by phone", "ok"))).andExpect(status().isBadRequest());
            mvc.perform(json(post(url), "dev-nisha", body.replace("}", ",\"endOn\":\"" + today.minusDays(1) + "\"}")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_medication"));
            String id = JsonPath.read(mvc.perform(json(post(url), "dev-nisha", body)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACTIVE")).andReturn().getResponse().getContentAsString(), "$.id");

            String doses = "/api/v1/medications/" + id + "/doses";
            mvc.perform(json(post(doses), "dev-ravi", "{\"outcome\":\"GIVEN\"}")).andExpect(status().isNotFound());
            mvc.perform(json(post(doses), "dev-nisha", "{\"outcome\":\"LOST\"}")).andExpect(status().isBadRequest());
            mvc.perform(json(post(doses), "dev-nisha", "{\"outcome\":\"GIVEN\",\"note\":\"Wheezing after PE\"}")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.doses", hasSize(1))).andExpect(jsonPath("$.doses[0].outcome").value("GIVEN"));

            String stop = "/api/v1/medications/" + id + "/stop";
            mvc.perform(json(post(stop), "dev-ravi", "{\"reason\":\"Course finished\"}")).andExpect(status().isNotFound());
            mvc.perform(json(post(stop), "dev-nisha", "{\"reason\":\"no\"}")).andExpect(status().isBadRequest());
            mvc.perform(json(post(stop), "dev-nisha", "{\"reason\":\"Course finished\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("STOPPED"));
            mvc.perform(json(post(stop), "dev-nisha", "{\"reason\":\"Stopping again\"}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("already_stopped"));
            mvc.perform(json(post(doses), "dev-nisha", "{\"outcome\":\"GIVEN\"}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("not_due"));
            mvc.perform(get(url).header("Authorization", dev("dev-nisha"))).andExpect(status().isOk()).andExpect(jsonPath("$[0].doses", hasSize(1)));
        } finally {
            ownerUpdate("""
                alter table health_medication_dose disable trigger health_medication_dose_guard;
                alter table health_medication disable trigger health_medication_guard;
                delete from health_medication_dose where medication_id in (select id from health_medication where student_person_id = '%1$s');
                delete from health_medication where student_person_id = '%1$s';
                alter table health_medication_dose enable trigger health_medication_dose_guard;
                alter table health_medication enable trigger health_medication_guard;
                """.formatted(ANAYA));
        }
    }
}
