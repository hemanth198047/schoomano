package com.schoomano;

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

/** B144: an activity's matches are scheduled, then played with a score or cancelled with a reason, once. */
class ActivityFixtureApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String YEAR = "15000000-0000-4000-8000-000000000001";

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static void staff(String id, String subject, String role) throws Exception {
        ownerUpdate("""
            insert into person (id, tenant_id, school_ref, given_name, family_name) values ('13000000-0000-4000-8000-000000000%1$s', '%2$s', 'STF-IT-%1$s', '%3$s', 'Staff')
              on conflict (id) do nothing;
            insert into identity (tenant_id, person_id, issuer, subject, email)
              values ('%2$s', '13000000-0000-4000-8000-000000000%1$s', 'dev', '%3$s', '%3$s@example.invalid') on conflict do nothing;
            insert into role_grant (tenant_id, person_id, role_key, scope_level, scope_id, reason)
              select '%2$s', '13000000-0000-4000-8000-000000000%1$s', '%4$s', 'CAMPUS', '%5$s', 'it'
               where not exists (select 1 from role_grant where person_id = '13000000-0000-4000-8000-000000000%1$s');
            """.formatted(id, TENANT, subject, role, CAMPUS));
    }

    @Test
    void aFixtureIsScheduledThenPlayedOrCancelledOnce() throws Exception {
        staff("7c1", "dev-fx-7c1", "campus_admin");
        staff("7c2", "dev-fx-7c2", "teacher");
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        String act = null;
        try {
            String made = mvc.perform(json(post("/api/v1/academic-years/" + YEAR + "/activities"), "dev-fx-7c1", "{\"name\":\"IT Fixture Football\",\"kind\":\"SPORT\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
            act = JsonPath.read(made, "$.id");
            String url = "/api/v1/activities/" + act + "/fixtures";
            String body = "{\"fixtureOn\":\"%s\",\"opponent\":\"Hill School\",\"venue\":\"Hill ground\",\"homeAway\":\"AWAY\"}";

            mvc.perform(json(post(url), "dev-fx-7c2", body.formatted(today.minusDays(1)))).andExpect(status().isNotFound());
            mvc.perform(json(post(url), "dev-meera", body.formatted(today.minusDays(1)))).andExpect(status().isNotFound());
            mvc.perform(json(post(url), "dev-fx-7c1", body.formatted(today).replace("AWAY", "ELSEWHERE"))).andExpect(status().isBadRequest());
            String played = mvc.perform(json(post(url), "dev-fx-7c1", body.formatted(today.minusDays(1)))).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("SCHEDULED")).andReturn().getResponse().getContentAsString();
            String ahead = mvc.perform(json(post(url), "dev-fx-7c1", body.formatted(today.plusDays(7)))).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
            String playedId = JsonPath.read(played, "$.id");
            String aheadId = JsonPath.read(ahead, "$.id");

            // A teacher can look but not change; a result needs both scores and cannot come before the day.
            mvc.perform(get(url).header("Authorization", dev("dev-fx-7c2"))).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
            mvc.perform(json(post("/api/v1/activity-fixtures/" + playedId + "/result"), "dev-fx-7c2", "{\"ourScore\":2,\"theirScore\":1}")).andExpect(status().isNotFound());
            mvc.perform(json(post("/api/v1/activity-fixtures/" + playedId + "/result"), "dev-fx-7c1", "{\"ourScore\":2}")).andExpect(status().isBadRequest());
            mvc.perform(json(post("/api/v1/activity-fixtures/" + aheadId + "/result"), "dev-fx-7c1", "{\"ourScore\":2,\"theirScore\":1}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("fixture_rejected"));
            mvc.perform(json(post("/api/v1/activity-fixtures/" + playedId + "/result"), "dev-fx-7c1", "{\"ourScore\":2,\"theirScore\":1}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PLAYED")).andExpect(jsonPath("$.outcome").value("WON"));
            mvc.perform(json(post("/api/v1/activity-fixtures/" + playedId + "/result"), "dev-fx-7c1", "{\"ourScore\":0,\"theirScore\":5}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("already_closed"));
            mvc.perform(json(post("/api/v1/activity-fixtures/" + aheadId + "/cancel"), "dev-fx-7c1", "{\"reason\":\"no\"}")).andExpect(status().isBadRequest());
            mvc.perform(json(post("/api/v1/activity-fixtures/" + aheadId + "/cancel"), "dev-fx-7c1", "{\"reason\":\"Ground flooded\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED")).andExpect(jsonPath("$.cancelReason").value("Ground flooded"));
            mvc.perform(json(post("/api/v1/activity-fixtures/" + aheadId + "/cancel"), "dev-fx-7c1", "{\"reason\":\"Ground flooded again\"}")).andExpect(status().isConflict());
        } finally {
            if (act != null) {
                mvc.perform(json(post("/api/v1/activities/" + act + "/close"), "dev-fx-7c1", "{}"));
            }
        }
    }
}
