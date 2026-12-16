package com.schoomano.domain.access;

import static com.schoomano.domain.access.Permission.*;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The only permissions a school's own role may contain: everyday reading, recording and requesting. Nothing that moves money,
 * changes roles, configuration, people or imports, or opens restricted health, safeguarding or support records can be put
 * in a custom role, however the school asks. The loader intersects with this set again, so a bad row in the database gives nothing.
 */
public final class CustomRolePermissions {

    private static final Map<Permission, String> LABELS = new LinkedHashMap<>();

    static {
        LABELS.put(CAMPUS_READ, "See the campus and its structure");
        LABELS.put(STUDENT_READ_BASIC, "See a student's name, class and guardians");
        LABELS.put(STUDENT_READ_ACADEMIC, "See a student's marks and academic record");
        LABELS.put(ATTENDANCE_READ, "See attendance");
        LABELS.put(ATTENDANCE_MARK, "Mark attendance");
        LABELS.put(NOTICE_SEND, "Send notices to parents");
        LABELS.put(TIMETABLE_READ, "See timetables");
        LABELS.put(ASSESSMENT_READ, "See assessments and marks");
        LABELS.put(LEARNING_READ, "See homework and lesson records");
        LABELS.put(ADMISSION_READ, "See admissions");
        LABELS.put(ACTIVITY_READ, "See activities and houses");
        LABELS.put(ACTIVITY_ATTENDANCE, "Take activity attendance and award house points");
        LABELS.put(TRIP_READ, "See trips");
        LABELS.put(TRIP_HEADCOUNT, "Take trip headcounts");
        LABELS.put(TRANSPORT_READ, "See transport");
        LABELS.put(BOARDING_RECORD, "Record boarding and transport incidents");
        LABELS.put(FACILITY_READ, "See rooms, bookings and maintenance");
        LABELS.put(FACILITY_REQUEST, "Ask for a room or a repair");
        LABELS.put(VISITOR_READ, "See visitors and gate passes");
        LABELS.put(VISITOR_RECORD, "Sign visitors in and out");
        LABELS.put(VISITOR_EXPECT, "Expect a visitor");
        LABELS.put(LEAVE_REQUEST, "Ask for leave");
        LABELS.put(PROCUREMENT_READ, "See purchase requests");
        LABELS.put(PROCUREMENT_REQUEST, "Make a purchase request");
        LABELS.put(COMPLIANCE_READ, "See compliance items");
        LABELS.put(ANALYTICS_READ, "See reports and figures");
        LABELS.put(WORKFLOW_READ, "See approvals");
        LABELS.put(WORKFLOW_SUBMIT, "Submit requests for approval");
        LABELS.put(STUDENT_CONCERN_RAISE, "Raise a concern about a student");
        LABELS.put(HEALTH_OPERATIONAL_FLAG_READ, "See health flags needed for the day (not records)");
    }

    private CustomRolePermissions() {
    }

    public static Set<Permission> allowed() {
        return EnumSet.copyOf(LABELS.keySet());
    }

    public static Map<Permission, String> labels() {
        return Map.copyOf(LABELS);
    }

    /** The permissions named, ignoring any that are unknown or not allowed. */
    public static Set<Permission> parse(Iterable<String> names) {
        Set<Permission> out = EnumSet.noneOf(Permission.class);
        for (String n : names) {
            try {
                Permission p = Permission.valueOf(n);
                if (LABELS.containsKey(p)) {
                    out.add(p);
                }
            } catch (IllegalArgumentException ignored) {
                // an unknown name gives nothing
            }
        }
        return out;
    }
}
