package com.schoomano;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** B5: bell schedule, lessons, clash listing, publishing, substitutions and the teacher's day. North campus, grade 8. */
class TimetableApiIT extends ApiITSupport {

    static final String NORTH = "12000000-0000-4000-8000-000000000001";
    static final String NORTH_YEAR = "15000000-0000-4000-8000-000000000001";
    static final String CBSE = "14000000-0000-4000-8000-000000000001";
    static final String RAVI = "13000000-0000-4000-8000-000000000002";
    static final String SUNITA = "13000000-0000-4000-8000-000000000004";
    static final String MONDAY = "2027-01-11";

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, String who) {
        return b.header("Authorization", dev(who));
    }

    /** Leave rows are permanent and final; the test bends them as the table owner with the guard off, then switches it back on. */
    private static void leaveUpdate(String sql) throws Exception {
        ownerUpdate("alter table leave_request disable trigger leave_request_check; " + sql + "; alter table leave_request enable trigger leave_request_check");
    }

    private String lesson(String section, int day, String period, String subject, String teacher, int expected) throws Exception {
        var res = mvc.perform(json(post("/api/v1/academic-years/" + NORTH_YEAR + "/timetable/entries"), "dev-asha", """
                {"sectionId":"%s","day":%d,"periodId":"%s","subjectId":"%s","teacherId":"%s"}"""
            .formatted(section, day, period, subject, teacher))).andExpect(status().is(expected)).andReturn();
        return expected == 201 ? JsonPath.read(res.getResponse().getContentAsString(), "$.id") : null;
    }

    @Test
    void aPeriodCanBeMarkedAsNotHeldOnSaturdayAndRestored() throws Exception {
        String url = "/api/v1/campuses/" + NORTH + "/periods";
        String current = mvc.perform(as(get(url), "dev-asha")).andExpect(status().isOk())
            .andExpect(jsonPath("$[3].onSaturday").value(true))
            .andReturn().getResponse().getContentAsString();
        java.util.function.Function<Boolean, String> body = held -> {
            StringBuilder b = new StringBuilder("{\"periods\":[");
            for (int i = 0; i < 8; i++) {
                if (i > 0) b.append(',');
                String kind = JsonPath.read(current, "$[" + i + "].kind");
                b.append("{\"ordinal\":").append(JsonPath.<Integer>read(current, "$[" + i + "].ordinal"))
                    .append(",\"label\":\"").append(JsonPath.<String>read(current, "$[" + i + "].label"))
                    .append("\",\"startsAt\":\"").append(JsonPath.<String>read(current, "$[" + i + "].startsAt"))
                    .append("\",\"endsAt\":\"").append(JsonPath.<String>read(current, "$[" + i + "].endsAt"))
                    .append("\",\"kind\":\"").append(kind).append("\",\"onSaturday\":")
                    .append(i == 3 ? held : true).append('}');
            }
            return b.append("]}").toString();
        };
        try {
            mvc.perform(json(put(url), "dev-asha", body.apply(false))).andExpect(status().isOk());
            mvc.perform(as(get(url), "dev-asha"))
                .andExpect(jsonPath("$[3].onSaturday").value(false))
                .andExpect(jsonPath("$[0].onSaturday").value(true));
        } finally {
            mvc.perform(json(put(url), "dev-asha", body.apply(true))).andExpect(status().isOk());
        }
        mvc.perform(as(get(url), "dev-asha")).andExpect(jsonPath("$[3].onSaturday").value(true));
    }

    @Test
    void theBellScheduleIsReadableChangeableByManagersAndMustBeSensible() throws Exception {
        mvc.perform(as(get("/api/v1/campuses/" + NORTH + "/periods"), "dev-ravi"))
            .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(8)))
            .andExpect(jsonPath("$[0].label").value("Period 1"));
        mvc.perform(json(put("/api/v1/campuses/" + NORTH + "/periods"), "dev-ravi", """
                {"periods":[{"ordinal":1,"label":"P1","startsAt":"08:00","endsAt":"08:45","kind":"LESSON"}]}"""))
            .andExpect(status().isForbidden());
        mvc.perform(json(put("/api/v1/campuses/" + NORTH + "/periods"), "dev-asha", """
                {"periods":[{"ordinal":1,"label":"P1","startsAt":"08:00","endsAt":"09:00","kind":"LESSON"},
                            {"ordinal":2,"label":"P2","startsAt":"08:45","endsAt":"09:30","kind":"LESSON"}]}"""))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("invalid_schedule"))
            .andExpect(jsonPath("$.problems").isNotEmpty());
        // Nothing was changed by the refused request.
        mvc.perform(as(get("/api/v1/campuses/" + NORTH + "/periods"), "dev-ravi"))
            .andExpect(jsonPath("$", hasSize(8)));
    }

    @Test
    void roomsAreCreatedAndRetiredNotDeleted() throws Exception {
        mvc.perform(json(post("/api/v1/campuses/" + NORTH + "/rooms"), "dev-ravi", """
                {"code":"R201","name":"Room 201","capacity":35}"""))
            .andExpect(status().isForbidden());
        String id = JsonPath.read(mvc.perform(json(post("/api/v1/campuses/" + NORTH + "/rooms"), "dev-asha", """
                {"code":"R201","name":"Room 201","capacity":35}""")).andExpect(status().isCreated()).andReturn()
            .getResponse().getContentAsString(), "$.id");
        mvc.perform(json(post("/api/v1/campuses/" + NORTH + "/rooms"), "dev-asha", """
                {"code":"R201","name":"Duplicate","capacity":35}"""))
            .andExpect(status().isConflict());
        mvc.perform(as(post("/api/v1/rooms/" + id + "/retire"), "dev-asha"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RETIRED"));
    }

    @Test
    void clashesBlockPublishingThenTheDatabaseKeepsThePublishedTimetableClean() throws Exception {
        String g8a = ownerString("select md5('section-CBSE-K12-8-A')::uuid::text");
        String g8b = ownerString("select md5('section-CBSE-K12-8-B')::uuid::text");
        String g7a = ownerString("select md5('section-CBSE-K12-7-A')::uuid::text");
        String maths = ownerString("select id::text from subject where programme_id = '" + CBSE + "' and code = 'MATH'");
        String sci = ownerString("select id::text from subject where programme_id = '" + CBSE + "' and code = 'SCI'");
        String p1 = ownerString("select md5('period-north-1')::uuid::text");
        String p2 = ownerString("select md5('period-north-2')::uuid::text");

        // A draft may hold a clash: Ravi in two sections at once.
        lesson(g8a, 1, p1, maths, RAVI, 201);
        String eightB = lesson(g8b, 1, p1, sci, RAVI, 201);
        mvc.perform(as(get("/api/v1/academic-years/" + NORTH_YEAR + "/timetable/status"), "dev-ravi"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("DRAFT"))
            .andExpect(jsonPath("$.clashes", hasSize(1)))
            .andExpect(jsonPath("$.clashes[0].kind").value("TEACHER"))
            .andExpect(jsonPath("$.clashes[0].text").value(containsString("Period 1")));
        mvc.perform(as(post("/api/v1/academic-years/" + NORTH_YEAR + "/timetable/publish"), "dev-asha"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("publish_rejected"))
            .andExpect(jsonPath("$.problems", hasSize(1)));

        // The same class cannot have two lessons in one period.
        lesson(g8a, 1, p1, sci, SUNITA, 409);

        // Fix the clash, then only a manager may publish.
        mvc.perform(json(patch("/api/v1/timetable/entries/" + eightB), "dev-asha", "{\"teacherId\":\"" + SUNITA + "\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.teacherId").value(SUNITA));
        mvc.perform(as(post("/api/v1/academic-years/" + NORTH_YEAR + "/timetable/publish"), "dev-ravi"))
            .andExpect(status().isForbidden());
        mvc.perform(as(post("/api/v1/academic-years/" + NORTH_YEAR + "/timetable/publish"), "dev-asha"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("PUBLISHED"))
            .andExpect(jsonPath("$.version").value(1))
            .andExpect(jsonPath("$.clashes", hasSize(0)));

        // Once published, a clashing edit is refused with a plain reason and nothing is written.
        mvc.perform(json(post("/api/v1/academic-years/" + NORTH_YEAR + "/timetable/entries"), "dev-asha", """
                {"sectionId":"%s","day":1,"periodId":"%s","subjectId":"%s","teacherId":"%s"}"""
            .formatted(g7a, p1, maths, RAVI)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("timetable_rejected"))
            .andExpect(jsonPath("$.detail").value(containsString("already teaching")));

        // Substitutions: Ravi's second lesson, covered by Sunita who is free in Period 2.
        String ravisSecond = lesson(g8a, 1, p2, maths, RAVI, 201);
        mvc.perform(as(get("/api/v1/academic-years/" + NORTH_YEAR + "/substitutions/available?entryId=" + ravisSecond
                + "&date=" + MONDAY), "dev-asha"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id=='" + SUNITA + "')]").isNotEmpty())
            .andExpect(jsonPath("$[?(@.id=='" + RAVI + "')]").isEmpty());
        mvc.perform(json(post("/api/v1/academic-years/" + NORTH_YEAR + "/substitutions"), "dev-asha", """
                {"entryId":"%s","onDate":"2027-01-12","substituteId":"%s","reason":"Ravi on training"}"""
            .formatted(ravisSecond, SUNITA)))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("wrong_day"));
        mvc.perform(json(post("/api/v1/academic-years/" + NORTH_YEAR + "/substitutions"), "dev-ravi", """
                {"entryId":"%s","onDate":"%s","substituteId":"%s","reason":"Ravi on training"}"""
            .formatted(ravisSecond, MONDAY, SUNITA)))
            .andExpect(status().isForbidden());
        String sub = JsonPath.read(mvc.perform(json(post("/api/v1/academic-years/" + NORTH_YEAR + "/substitutions"), "dev-asha", """
                {"entryId":"%s","onDate":"%s","substituteId":"%s","reason":"Ravi on training"}"""
            .formatted(ravisSecond, MONDAY, SUNITA))).andExpect(status().isCreated())
            .andExpect(jsonPath("$.substituteName").isNotEmpty()).andReturn().getResponse().getContentAsString(), "$.id");
        // Lessons needing cover (B148): Ravi's approved leave on Monday leaves his first lesson without a substitute.
        String needed = "/api/v1/academic-years/" + NORTH_YEAR + "/substitutions/needed?from=" + MONDAY + "&to=2027-01-12";
        ownerUpdate("""
            insert into staff_profile (tenant_id, person_id, campus_id, employee_no, designation, employment_type, joined_on)
              select tenant_id, '%1$s', '%2$s', 'E-IT-COVER', 'Teacher', 'FULL_TIME', '2020-04-01' from campus where id = '%2$s'
              on conflict do nothing;
            insert into leave_request (id, tenant_id, person_id, campus_id, academic_year_id, leave_type, from_date, to_date, days, status, decided_by, decided_at)
              select '1b000000-0000-4000-8000-0000000b1148', tenant_id, '%1$s', '%2$s', '%3$s', 'CASUAL', '2027-01-11', '2027-01-12', 2, 'APPROVED', '%1$s', now()
                from campus where id = '%2$s';
            """.formatted(RAVI, NORTH, NORTH_YEAR));
        try {
            mvc.perform(as(get(needed), "dev-ravi")).andExpect(status().isForbidden());
            mvc.perform(as(get(needed + "9"), "dev-asha")).andExpect(status().isBadRequest());
            mvc.perform(as(get(needed), "dev-asha")).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].teacherId").value(RAVI)).andExpect(jsonPath("$[0].periodOrdinal").value(1))
                .andExpect(jsonPath("$[0].onDate").value(MONDAY)).andExpect(jsonPath("$[0].leaveRequestId").value("1b000000-0000-4000-8000-0000000b1148"));
            // A half day in the second half leaves the early lessons alone; the first half needs cover again.
            leaveUpdate("update leave_request set to_date = '2027-01-11', days = 0.5, half_day = 'SECOND' where id = '1b000000-0000-4000-8000-0000000b1148'");
            mvc.perform(as(get(needed), "dev-asha")).andExpect(jsonPath("$", hasSize(0)));
            leaveUpdate("update leave_request set half_day = 'FIRST' where id = '1b000000-0000-4000-8000-0000000b1148'");
            mvc.perform(as(get(needed), "dev-asha")).andExpect(jsonPath("$", hasSize(1)));
            // Leave that is not approved asks for nothing.
            leaveUpdate("update leave_request set half_day = null, days = 1, status = 'CANCELLED' where id = '1b000000-0000-4000-8000-0000000b1148'");
            mvc.perform(as(get(needed), "dev-asha")).andExpect(jsonPath("$", hasSize(0)));
        } finally {
            ownerUpdate("""
                alter table leave_request disable trigger leave_request_check;
                alter table staff_profile disable trigger staff_profile_check;
                delete from leave_request where id = '1b000000-0000-4000-8000-0000000b1148';
                delete from staff_profile where employee_no = 'E-IT-COVER';
                alter table leave_request enable trigger leave_request_check;
                alter table staff_profile enable trigger staff_profile_check;
                """);
        }
        // The teachers' own days.
        mvc.perform(as(get("/api/v1/timetable/me?date=" + MONDAY), "dev-sunita"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(2)))
            .andExpect(jsonPath("$[1].coverFor").isNotEmpty());
        mvc.perform(as(get("/api/v1/timetable/me?date=" + MONDAY), "dev-ravi"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(1)))
            .andExpect(jsonPath("$[0].periodOrdinal").value(1));

        mvc.perform(as(get("/api/v1/academic-years/" + NORTH_YEAR + "/substitutions?from=" + MONDAY), "dev-ravi"))
            .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)));
        mvc.perform(as(delete("/api/v1/substitutions/" + sub), "dev-ravi")).andExpect(status().is4xxClientError());
        mvc.perform(as(delete("/api/v1/substitutions/" + sub), "dev-meera")).andExpect(status().is4xxClientError());
        mvc.perform(as(delete("/api/v1/substitutions/" + sub), "dev-asha")).andExpect(status().isNoContent());
        mvc.perform(as(get("/api/v1/timetable/me?date=" + MONDAY), "dev-ravi"))
            .andExpect(jsonPath("$", hasSize(2)));

        // Unpublishing needs a real reason, is audited, and returns the year to draft.
        mvc.perform(json(post("/api/v1/academic-years/" + NORTH_YEAR + "/timetable/unpublish"), "dev-asha", "{\"reason\":\"short\"}"))
            .andExpect(status().isBadRequest());
        mvc.perform(json(post("/api/v1/academic-years/" + NORTH_YEAR + "/timetable/unpublish"), "dev-asha",
                "{\"reason\":\"Rework after the new staff joined\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DRAFT"));
        org.junit.jupiter.api.Assertions.assertEquals(1L, ownerCount(
            "select count(*) from audit_event where action = 'timetable.unpublished'"));
        org.junit.jupiter.api.Assertions.assertTrue(ownerCount(
            "select count(*) from outbox_event where event_type = 'timetable.substitution_created'") >= 1);
    }

    @Test
    void peopleWithoutARoleSeeNothingOfTheTimetable() throws Exception {
        mvc.perform(as(get("/api/v1/academic-years/" + NORTH_YEAR + "/timetable"), "dev-meera"))
            .andExpect(status().isNotFound());
        mvc.perform(as(get("/api/v1/academic-years/" + NORTH_YEAR + "/timetable"), "dev-other"))
            .andExpect(status().isNotFound());
    }
}
