package com.schoomano;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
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

/** B141: the teacher taking a lesson records who is in the room; a guardian sees their own child's lessons beside the day's mark. */
class PeriodAttendanceApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String YEAR = "15000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String PROGRAMME = "14000000-0000-4000-8000-000000000001";
    static final String CBSE = PROGRAMME;
    static final String RAVI = "13000000-0000-4000-8000-000000000002";
    static final String MEERA = "13000000-0000-4000-8000-000000000010";
    static final String KID = "13000000-0000-4000-8000-0000000007b1";
    static final String KID2 = "13000000-0000-4000-8000-0000000007b2";

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String who, String body) {
        return b.header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, String who) {
        return b.header("Authorization", dev(who));
    }

    @Test
    void aLessonIsMarkedByItsTeacherAndSeenByTheParent() throws Exception {
        String section = ownerString("select md5('section-CBSE-K12-8-B')::uuid::text");
        String period = ownerString("select md5('period-north-7')::uuid::text");
        String maths = ownerString("select id::text from subject where programme_id = '" + CBSE + "' and code = 'MATH'");
        LocalDate yesterday = LocalDate.now(ZoneId.of("Asia/Kolkata")).minusDays(1);
        ownerUpdate("""
            insert into person (id, tenant_id, school_ref, given_name, family_name) values
              ('%2$s', '%1$s', 'STU-PA-1', 'Lesson', 'Kid'), ('%3$s', '%1$s', 'STU-PA-2', 'Other', 'Kid')
              on conflict (id) do nothing;
            insert into student_enrollment (tenant_id, student_person_id, campus_id, academic_year_id, programme_id, class_section_id)
              select '%1$s', s, '%4$s', '%5$s', '%6$s', '%7$s'::uuid from unnest(array['%2$s', '%3$s']::uuid[]) s
               where not exists (select 1 from student_enrollment where student_person_id = s);
            insert into guardian_relationship (tenant_id, guardian_person_id, student_person_id, relationship_type)
              select '%1$s', '%8$s', '%2$s', 'GUARDIAN'
               where not exists (select 1 from guardian_relationship where student_person_id = '%2$s' and guardian_person_id = '%8$s');
            """.formatted(TENANT, KID, KID2, CAMPUS, YEAR, PROGRAMME, section, MEERA));
        var made = mvc.perform(json(post("/api/v1/academic-years/" + YEAR + "/timetable/entries"), "dev-asha", """
                {"sectionId":"%s","day":%d,"periodId":"%s","subjectId":"%s","teacherId":"%s"}"""
            .formatted(section, yesterday.getDayOfWeek().getValue(), period, maths, RAVI))).andExpect(status().isCreated()).andReturn();
        String entry = JsonPath.read(made.getResponse().getContentAsString(), "$.id");
        try {
            String url = "/api/v1/sections/" + section + "/period-attendance";
            String body = "{\"date\":\"" + yesterday + "\",\"periodId\":\"" + period + "\",\"marks\":[{\"studentId\":\"" + KID + "\",\"status\":\"ABSENT\"},{\"studentId\":\"" + KID2 + "\",\"status\":\"PRESENT\"}]}";

            // The teacher of the lesson sees it as theirs; another teacher sees it but may not mark it; a parent sees nothing of the class.
            mvc.perform(as(get(url).param("date", yesterday.toString()), "dev-ravi")).andExpect(status().isOk())
                .andExpect(jsonPath("$.lessons[?(@.periodId=='" + period + "')].mayMark").value(true))
                .andExpect(jsonPath("$.lessons[?(@.periodId=='" + period + "')].taken").value(false));
            mvc.perform(as(get(url).param("date", yesterday.toString()), "dev-meera")).andExpect(status().isNotFound());
            mvc.perform(json(post(url), "dev-sunita", body)).andExpect(status().isForbidden());
            mvc.perform(json(post(url), "dev-meera", body)).andExpect(status().is4xxClientError());
            mvc.perform(json(post(url), "dev-ravi", body.replace("PRESENT", "LEAVE"))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_status"));
            String noLesson = body.replace(period, ownerString("select md5('period-north-8')::uuid::text"));
            mvc.perform(json(post(url), "dev-ravi", noLesson)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("no_lesson"));
            String future = body.replace(yesterday.toString(), LocalDate.now(ZoneId.of("Asia/Kolkata")).plusDays(2).toString());
            mvc.perform(json(post(url), "dev-asha", future)).andExpect(status().is4xxClientError());
            String stranger = body.replace(KID2, "13000000-0000-4000-8000-000000000020");
            mvc.perform(json(post(url), "dev-ravi", stranger)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("attendance_rejected"));

            mvc.perform(json(post(url), "dev-ravi", body)).andExpect(status().isOk())
                .andExpect(jsonPath("$.lessons[?(@.periodId=='" + period + "')].taken").value(true))
                .andExpect(jsonPath("$.marks.length()").value(2));
            // Marking again changes the status and keeps the history.
            mvc.perform(json(post(url), "dev-ravi", body.replace("ABSENT", "LATE"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.marks[?(@.studentId=='" + KID + "')].status").value("LATE"));
            mvc.perform(json(post(url), "dev-asha", body)).andExpect(status().isOk())
                .andExpect(jsonPath("$.marks[?(@.studentId=='" + KID + "')].status").value("ABSENT"));
            if (ownerCount("select count(*) from period_attendance_history h join period_attendance a on a.id = h.mark_id where a.student_person_id = '" + KID + "'") != 3) {
                throw new AssertionError("every change must leave a history row");
            }

            // The parent sees their own child's lessons, never the classmate's.
            String range = "?from=" + yesterday.minusDays(2) + "&to=" + yesterday;
            mvc.perform(as(get("/api/v1/students/" + KID + "/period-attendance" + range), "dev-meera")).andExpect(status().isOk())
                .andExpect(jsonPath("$.lessons.length()").value(1)).andExpect(jsonPath("$.lessons[0].status").value("ABSENT"))
                .andExpect(jsonPath("$.lessons[0].subject").value("Mathematics")).andExpect(jsonPath("$.missed").value(1));
            mvc.perform(as(get("/api/v1/students/" + KID2 + "/period-attendance" + range), "dev-meera")).andExpect(status().isNotFound());
            mvc.perform(as(get("/api/v1/students/" + KID + "/period-attendance?from=" + yesterday + "&to=" + yesterday.minusDays(1)), "dev-meera")).andExpect(status().isBadRequest());
        } finally {
            mvc.perform(as(delete("/api/v1/timetable/entries/" + entry), "dev-asha")).andExpect(status().isNoContent());
            ownerUpdate("delete from guardian_relationship where student_person_id = '" + KID + "'");
        }
    }
}
