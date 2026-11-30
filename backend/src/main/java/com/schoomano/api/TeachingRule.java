package com.schoomano.api;

import com.schoomano.platform.ApiException;
import com.schoomano.platform.RequestContext;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Who may teach a subject in a class: where a class has class teachers, or the subject is on its timetable, a person who is
 * only a teacher must be a class teacher, be timetabled for that subject in the class, or be standing in on that date.
 * Principals and administrators are never held back; a class with neither keeps working as before. Whole-class work, the report
 * cards, goes to the class teachers when the class has any.
 */
final class TeachingRule {

    private TeachingRule() { }

    /** Report comments and publishing belong to the class's teachers; a class with none, and any administrator, is unchanged. */
    static void requireClassTeacher(JdbcTemplate jdbc, RequestContext ctx, UUID sectionId, String what) {
        UUID me = ctx.actor().personId();
        Boolean blocked = jdbc.queryForObject("""
            select exists (select 1 from class_teacher c where c.class_section_id = ? and c.ended_at is null)
               and not exists (select 1 from class_teacher c where c.class_section_id = ? and c.ended_at is null and c.teacher_person_id = ?)
               and not exists (select 1 from role_grant g where g.person_id = ? and g.role_key in ('group_admin', 'campus_admin', 'principal')
                                and g.valid_from <= now() and (g.valid_to is null or g.valid_to > now()))
            """, Boolean.class, sectionId, sectionId, me, me);
        if (Boolean.TRUE.equals(blocked)) {
            throw ApiException.forbidden("Only a class teacher of this class can " + what + ". Ask the office to add you to the class.");
        }
    }

    static void requireMayTeach(JdbcTemplate jdbc, RequestContext ctx, UUID sectionId, UUID subjectId, LocalDate on, String what) {
        UUID me = ctx.actor().personId();
        Boolean blocked = jdbc.queryForObject("""
            select (exists (select 1 from class_teacher c where c.class_section_id = ? and c.ended_at is null)
                    or exists (select 1 from timetable_entry e where e.class_section_id = ? and e.subject_id = ?))
               and not exists (select 1 from class_teacher c where c.class_section_id = ? and c.ended_at is null and c.teacher_person_id = ?)
               and not exists (select 1 from timetable_entry e where e.class_section_id = ? and e.subject_id = ? and e.teacher_person_id = ?)
               and not exists (select 1 from substitution s join timetable_entry e on e.id = s.timetable_entry_id
                                where e.class_section_id = ? and e.subject_id = ? and s.substitute_person_id = ? and s.on_date = ?)
               and not exists (select 1 from role_grant g where g.person_id = ? and g.role_key in ('group_admin', 'campus_admin', 'principal')
                                and g.valid_from <= now() and (g.valid_to is null or g.valid_to > now()))
            """, Boolean.class, sectionId, sectionId, subjectId, sectionId, me, sectionId, subjectId, me, sectionId, subjectId, me, on, me);
        if (Boolean.TRUE.equals(blocked)) {
            throw ApiException.forbidden("Only a teacher of this class and subject can " + what
                + ". Ask the office to add you to the class or the timetable.");
        }
    }
}
