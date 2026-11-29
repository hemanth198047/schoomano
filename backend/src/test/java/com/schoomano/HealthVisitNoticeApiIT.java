package com.schoomano;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** B74: the nurse can tell the guardians about a visit; they learn the outcome, never the complaint. */
class HealthVisitNoticeApiIT extends ApiITSupport {

    static final String ANAYA = "13000000-0000-4000-8000-000000000020";

    @Test
    void guardiansHearOfAVisitWithoutAnyHealthDetail() throws Exception {
        String url = "/api/v1/students/" + ANAYA + "/health-visits";
        try {
            // A visit recorded without asking to notify reaches nobody.
            mvc.perform(post(url).header("Authorization", dev("dev-nisha")).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"complaint\":\"Scraped knee in the playground\",\"outcome\":\"RETURNED_TO_CLASS\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.guardiansNotified").value(0)).andExpect(jsonPath("$.guardianInformed").value(false));
            mvc.perform(get("/api/v1/notices/mine").header("Authorization", dev("dev-meera")))
                .andExpect(jsonPath("$[*].title", not(hasItem("Visit to the school nurse"))));

            // Teachers cannot record visits at all, so they cannot trigger notices either.
            mvc.perform(post(url).header("Authorization", dev("dev-ravi")).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"complaint\":\"Persistent cough with fever\",\"outcome\":\"SENT_HOME\",\"notifyGuardians\":true}"))
                .andExpect(status().isNotFound());

            mvc.perform(post(url).header("Authorization", dev("dev-nisha")).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"complaint\":\"Persistent cough with fever\",\"outcome\":\"SENT_HOME\",\"notifyGuardians\":true}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.guardianInformed").value(true))
                .andExpect(jsonPath("$.guardiansNotified").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)));

            String inbox = mvc.perform(get("/api/v1/notices/mine").header("Authorization", dev("dev-meera")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[*].title", hasItem("Visit to the school nurse")))
                .andReturn().getResponse().getContentAsString();
            if (inbox.toLowerCase().contains("cough") || inbox.toLowerCase().contains("fever")) {
                throw new AssertionError("the notice carries health detail");
            }
            assertEquals(1, ownerCount("select count(*) from audit_event where action = 'health.guardians_notified' and details->>'studentId' = '" + ANAYA + "'"));
        } finally {
            ownerUpdate("""
                delete from notice_delivery where notice_id in (select id from notice where kind = 'HEALTH');
                delete from notice where kind = 'HEALTH';
                alter table health_visit disable trigger health_visit_check;
                delete from health_visit where student_person_id = '%s' and complaint in ('Scraped knee in the playground', 'Persistent cough with fever');
                alter table health_visit enable trigger health_visit_check;
                """.formatted(ANAYA));
        }
    }
}
