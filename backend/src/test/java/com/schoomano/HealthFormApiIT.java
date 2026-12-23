package com.schoomano;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B147: a guardian sends a health form for their child; the nurse accepts it into the record or declines it. */
class HealthFormApiIT extends ApiITSupport {

    static final String YEAR = "15000000-0000-4000-8000-000000000001";
    static final String ANAYA = "13000000-0000-4000-8000-000000000020";
    static final String FORMS = "/api/v1/students/" + ANAYA + "/health-forms";

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, String who) {
        return b.header("Authorization", dev(who));
    }

    @Test
    void guardiansSendFormsAndTheNurseReviewsThem() throws Exception {
        boolean hadRecord = ownerCount("select count(*) from health_record where student_person_id = '" + ANAYA + "'") == 1;
        ownerUpdate("drop table if exists zz_health_backup; create table zz_health_backup as select * from health_record where student_person_id = '"
            + ANAYA + "'");
        try {
            String body = "{\"allergies\":\"Dust mites\",\"medicines\":\"Cetirizine at night\"}";
            // Only a guardian of the child can send; staff and strangers get nothing.
            for (String who : new String[] {"dev-ravi", "dev-nisha", "dev-asha", "dev-other"}) {
                mvc.perform(json(post(FORMS), who, body)).andExpect(status().isNotFound());
            }
            mvc.perform(json(post(FORMS), "dev-meera", "{}")).andExpect(status().isBadRequest());
            mvc.perform(json(post(FORMS), "dev-meera", "{\"bloodGroup\":\"Z+\"}")).andExpect(status().isBadRequest());
            String first = JsonPath.read(mvc.perform(json(post(FORMS), "dev-meera", body)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING")).andExpect(jsonPath("$.studentName").exists())
                .andReturn().getResponse().getContentAsString(), "$.id");
            mvc.perform(json(post(FORMS), "dev-meera", "{\"conditions\":\"Eczema\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("form_rejected"));

            // The guardian sees it; Karan, whose link is restricted (no consent), and the teacher do not.
            mvc.perform(as(get(FORMS), "dev-meera")).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)));
            mvc.perform(as(get(FORMS), "dev-karan")).andExpect(status().isNotFound());
            mvc.perform(json(post(FORMS), "dev-karan", "{\"conditions\":\"Eczema\"}")).andExpect(status().isNotFound());
            mvc.perform(as(get(FORMS), "dev-ravi")).andExpect(status().isNotFound());
            mvc.perform(as(get("/api/v1/academic-years/" + YEAR + "/health-forms"), "dev-ravi")).andExpect(status().isNotFound());
            mvc.perform(as(get("/api/v1/academic-years/" + YEAR + "/health-forms"), "dev-nisha")).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id=='" + first + "')].allergies").value("Dust mites"));

            // A guardian cannot review their own form.
            mvc.perform(post("/api/v1/health-forms/" + first + "/accept").header("Authorization", dev("dev-meera"))).andExpect(status().isNotFound());
            mvc.perform(post("/api/v1/health-forms/" + first + "/accept").header("Authorization", dev("dev-ravi"))).andExpect(status().isNotFound());

            mvc.perform(post("/api/v1/health-forms/" + first + "/accept").header("Authorization", dev("dev-nisha")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACCEPTED")).andExpect(jsonPath("$.reviewedBy").exists());
            assertEquals("Dust mites", ownerString("select allergies from health_record where student_person_id = '" + ANAYA + "'"));
            assertEquals("Cetirizine at night", ownerString("select medicines from health_record where student_person_id = '" + ANAYA + "'"));
            mvc.perform(post("/api/v1/health-forms/" + first + "/accept").header("Authorization", dev("dev-nisha")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("already_reviewed"));

            // A second form can be declined, with a reason, and leaves the record alone.
            String second = JsonPath.read(mvc.perform(json(post(FORMS), "dev-meera", "{\"conditions\":\"Eczema\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
            mvc.perform(json(post("/api/v1/health-forms/" + second + "/decline"), "dev-nisha", "{\"reason\":\"x\"}")).andExpect(status().isBadRequest());
            mvc.perform(json(post("/api/v1/health-forms/" + second + "/decline"), "dev-nisha", "{\"reason\":\"Please bring the doctor's note\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DECLINED"))
                .andExpect(jsonPath("$.reviewNote").value("Please bring the doctor's note"));
            assertEquals(0, ownerCount("select count(*) from health_record where student_person_id = '" + ANAYA + "' and conditions = 'Eczema'"));
            mvc.perform(as(get(FORMS), "dev-meera")).andExpect(jsonPath("$", hasSize(2)));
            mvc.perform(as(get("/api/v1/academic-years/" + YEAR + "/health-forms"), "dev-nisha")).andExpect(jsonPath("$", hasSize(0)));
        } finally {
            ownerUpdate("""
                alter table health_form disable trigger health_form_guard;
                delete from health_form where student_person_id = '%s';
                alter table health_form enable trigger health_form_guard;
                """.formatted(ANAYA));
            if (hadRecord) {
                ownerUpdate("""
                    update health_record h set blood_group = b.blood_group, allergies = b.allergies, conditions = b.conditions,
                           medicines = b.medicines, updated_by = b.updated_by, updated_at = b.updated_at
                      from zz_health_backup b where h.student_person_id = b.student_person_id;
                    """);
            } else {
                ownerUpdate("alter table health_record disable trigger health_record_check; delete from health_record where student_person_id = '"
                    + ANAYA + "'; alter table health_record enable trigger health_record_check;");
            }
            ownerUpdate("drop table if exists zz_health_backup");
        }
    }
}
