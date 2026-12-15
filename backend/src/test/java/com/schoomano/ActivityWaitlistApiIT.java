package com.schoomano;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B134: a full activity keeps a waiting list; the first in line takes a seat when one opens. */
class ActivityWaitlistApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String YEAR = "15000000-0000-4000-8000-000000000001";
    static final String PROGRAMME = "14000000-0000-4000-8000-000000000001";
    static final String ANAYA = "13000000-0000-4000-8000-000000000020";
    static final String KID1 = "13000000-0000-4000-8000-0000000009c1";
    static final String KID2 = "13000000-0000-4000-8000-0000000009c2";

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, String who) {
        return b.header("Authorization", dev(who));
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

    private static void child(String id, String ref, String name) throws Exception {
        ownerUpdate("""
            insert into person (id, tenant_id, school_ref, given_name, family_name) values ('%1$s', '%2$s', '%3$s', '%4$s', 'Waiter') on conflict (id) do nothing;
            insert into student_enrollment (tenant_id, student_person_id, campus_id, academic_year_id, programme_id)
              select '%2$s', '%1$s', '%5$s', '%6$s', '%7$s' where not exists (select 1 from student_enrollment where student_person_id = '%1$s');
            """.formatted(id, TENANT, ref, name, CAMPUS, YEAR, PROGRAMME));
    }

    @Test
    void aFullActivityQueuesChildrenAndTheFirstInLineTakesTheFreedSeat() throws Exception {
        staff("9a1", "dev-wl-9a1", "campus_admin");
        staff("9a2", "dev-wl-9a2", "teacher");
        child(KID1, "STU-WL-IT1", "First");
        child(KID2, "STU-WL-IT2", "Second");
        try {
            String made = mvc.perform(json(post("/api/v1/academic-years/" + YEAR + "/activities"), "dev-wl-9a1",
                "{\"name\":\"IT Waitlist Club\",\"kind\":\"CLUB\",\"capacity\":1}")).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
            String act = JsonPath.read(made, "$.id");
            String members = "/api/v1/activities/" + act + "/members";
            String wait = "/api/v1/activities/" + act + "/waitlist";

            // With a seat free nobody needs to wait.
            mvc.perform(json(post(wait), "dev-wl-9a1", "{\"studentId\":\"" + KID1 + "\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("seats_available"));
            mvc.perform(json(post(members), "dev-wl-9a1", "{\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isCreated());

            // Only the activity office queues children; a teacher or a parent is told nothing exists.
            mvc.perform(json(post(wait), "dev-wl-9a2", "{\"studentId\":\"" + KID1 + "\"}")).andExpect(status().isNotFound());
            mvc.perform(json(post(wait), "dev-meera", "{\"studentId\":\"" + KID1 + "\"}")).andExpect(status().isNotFound());
            mvc.perform(json(post(wait), "dev-wl-9a1", "{\"studentId\":\"" + ANAYA + "\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("already_member"));
            String first = JsonPath.read(mvc.perform(json(post(wait), "dev-wl-9a1", "{\"studentId\":\"" + KID1 + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
            mvc.perform(json(post(wait), "dev-wl-9a1", "{\"studentId\":\"" + KID1 + "\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("already_waiting"));
            String second = JsonPath.read(mvc.perform(json(post(wait), "dev-wl-9a1", "{\"studentId\":\"" + KID2 + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");

            mvc.perform(as(get(wait), "dev-wl-9a2")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].position").value(1)).andExpect(jsonPath("$[1].position").value(2));

            // No seat has opened, so nobody can be promoted; once one does, only the first in line can take it.
            mvc.perform(as(post("/api/v1/activity-waitlist/" + first + "/promote"), "dev-wl-9a1")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("activity_full"));
            String anaya = JsonPath.read(mvc.perform(as(get(members), "dev-wl-9a1")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$[0].id");
            mvc.perform(as(post("/api/v1/activity-members/" + anaya + "/withdraw"), "dev-wl-9a1")).andExpect(status().isOk());
            mvc.perform(as(post("/api/v1/activity-waitlist/" + second + "/promote"), "dev-wl-9a1")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("not_first_in_line"));
            mvc.perform(as(post("/api/v1/activity-waitlist/" + first + "/promote"), "dev-wl-9a2")).andExpect(status().isNotFound());
            mvc.perform(as(post("/api/v1/activity-waitlist/" + first + "/promote"), "dev-wl-9a1")).andExpect(status().isOk());
            mvc.perform(as(post("/api/v1/activity-waitlist/" + first + "/promote"), "dev-wl-9a1")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("already_closed"));
            mvc.perform(as(get(members), "dev-wl-9a1")).andExpect(jsonPath("$[0].studentId").value(KID1));

            // The second child can leave the queue, once.
            mvc.perform(as(post("/api/v1/activity-waitlist/" + second + "/remove"), "dev-wl-9a1")).andExpect(status().isOk());
            mvc.perform(as(post("/api/v1/activity-waitlist/" + second + "/remove"), "dev-wl-9a1")).andExpect(status().isConflict());
            mvc.perform(as(get(wait), "dev-wl-9a1")).andExpect(jsonPath("$.length()").value(0));
        } finally {
            ownerUpdate("""
                alter table activity_waitlist disable trigger activity_waitlist_guard;
                delete from activity_waitlist where activity_id in (select id from activity where name = 'IT Waitlist Club');
                alter table activity_waitlist enable trigger activity_waitlist_guard;
                """);
            ownerUpdate("""
                alter table activity_member disable trigger user;
                delete from activity_member where student_person_id in ('%1$s', '%2$s');
                alter table activity_member enable trigger user;
                delete from student_enrollment where student_person_id in ('%1$s', '%2$s');
                delete from person where id in ('%1$s', '%2$s');
                update activity set status = 'CLOSED' where name = 'IT Waitlist Club';
                """.formatted(KID1, KID2));
        }
    }
}
