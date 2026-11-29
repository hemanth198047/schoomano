package com.schoomano.domain.timetable;

import com.schoomano.domain.imports.Csv;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Plans a bulk timetable upload (CSV) against what the school already has, without touching the database.
 * Columns: class, day, period, subject, teacher, and optionally room. Names are matched without regard to case or
 * extra spaces. Every row gets one outcome: NEW (will be added), SAME (already there exactly, skipped) or PROBLEM
 * (with a plain reason). The caller saves only when no row is a PROBLEM, so a file is applied whole or not at all.
 */
public final class TimetableImport {

    public static final int MAX_ROWS = 2000;

    private TimetableImport() {
    }

    /** A class of the year. A label shared by two programmes maps to {@link #AMBIGUOUS} unless it has the programme code first. */
    public record Section(UUID id, UUID programmeId) { }

    public static final Section AMBIGUOUS = new Section(null, null);

    public record Existing(UUID subjectId, UUID teacherId, UUID roomId) { }

    /** Everything the file can refer to. Keys are normalised with {@link #key}. */
    public record Catalog(Map<String, Section> sections, Map<String, UUID> periods, Map<UUID, Map<String, UUID>> subjectsByProgramme,
                          Map<String, List<UUID>> teachers, Map<String, UUID> rooms, Map<String, Existing> existing) { }

    public record Row(int line, String status, String message, UUID sectionId, int day, UUID periodId, UUID subjectId,
                      UUID teacherId, UUID roomId, String classLabel, String dayName, String periodLabel,
                      String subjectName, String teacherName, String roomCode) { }

    public record Plan(List<Row> rows, int added, int unchanged, int problems, String fileProblem) {
        public boolean canApply() {
            return fileProblem == null && problems == 0 && added > 0;
        }
    }

    private static final List<String> REQUIRED = List.of("class", "day", "period", "subject", "teacher");

    public static String key(String s) {
        return s == null ? "" : s.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    /** Accepts Mon, Monday, 1 ... Sun, Sunday, 7. Returns 0 when it is not a day. */
    public static int day(String raw) {
        String k = key(raw);
        if (k.matches("[1-7]")) {
            return Integer.parseInt(k);
        }
        String[] names = {"monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"};
        for (int i = 0; i < names.length; i++) {
            if (k.equals(names[i]) || k.equals(names[i].substring(0, 3))) {
                return i + 1;
            }
        }
        return 0;
    }

    public static Plan plan(String csv, Catalog catalog) {
        List<List<String>> table;
        try {
            table = Csv.parse(csv);
        } catch (IllegalArgumentException e) {
            return fileProblem(e.getMessage());
        }
        if (table.isEmpty()) {
            return fileProblem("The file is empty.");
        }
        List<String> header = table.get(0).stream().map(TimetableImport::key).toList();
        for (String need : REQUIRED) {
            if (!header.contains(need)) {
                return fileProblem("The first row must name the columns: class, day, period, subject, teacher (and room if used). "
                    + "Missing: " + need + ".");
            }
        }
        if (table.size() == 1) {
            return fileProblem("The file has a header row but no lessons.");
        }
        if (table.size() - 1 > MAX_ROWS) {
            return fileProblem("The file has more than " + MAX_ROWS + " lessons. Split it into smaller files.");
        }
        int cClass = header.indexOf("class");
        int cDay = header.indexOf("day");
        int cPeriod = header.indexOf("period");
        int cSubject = header.indexOf("subject");
        int cTeacher = header.indexOf("teacher");
        int cRoom = header.indexOf("room");

        List<Row> rows = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int added = 0;
        int same = 0;
        int problems = 0;
        for (int i = 1; i < table.size(); i++) {
            List<String> cells = table.get(i);
            int line = i + 1;
            String cls = cell(cells, cClass);
            String dayText = cell(cells, cDay);
            String periodText = cell(cells, cPeriod);
            String subjectText = cell(cells, cSubject);
            String teacherText = cell(cells, cTeacher);
            String roomText = cRoom < 0 ? "" : cell(cells, cRoom);

            String problem = null;
            Section section = catalog.sections().get(key(cls));
            int day = day(dayText);
            UUID period = catalog.periods().get(key(periodText));
            UUID subject = null;
            UUID teacher = null;
            UUID room = null;
            if (cls.isBlank() || dayText.isBlank() || periodText.isBlank() || subjectText.isBlank() || teacherText.isBlank()) {
                problem = "Class, day, period, subject and teacher are all needed.";
            } else if (section == null) {
                problem = "No class called \"" + cls + "\" in this year.";
            } else if (section == AMBIGUOUS) {
                problem = "More than one class is called \"" + cls + "\". Put the programme code in front, for example CBSE-K12 " + cls + ".";
            } else if (day == 0) {
                problem = "\"" + dayText + "\" is not a day of the week.";
            } else if (period == null) {
                problem = "\"" + periodText + "\" is not a lesson period of this campus (breaks cannot have lessons).";
            } else {
                subject = catalog.subjectsByProgramme().getOrDefault(section.programmeId(), Map.of()).get(key(subjectText));
                List<UUID> matches = catalog.teachers().getOrDefault(key(teacherText), List.of());
                if (subject == null) {
                    problem = "\"" + subjectText + "\" is not an active subject of " + cls + "'s programme.";
                } else if (matches.isEmpty()) {
                    problem = "No teacher called \"" + teacherText + "\" at this campus.";
                } else if (matches.size() > 1) {
                    problem = "More than one teacher is called \"" + teacherText + "\". Use the full name.";
                } else {
                    teacher = matches.get(0);
                }
                if (problem == null && !roomText.isBlank()) {
                    room = catalog.rooms().get(key(roomText));
                    if (room == null) {
                        problem = "No active room with the code \"" + roomText.trim() + "\".";
                    }
                }
            }

            String slot = problem == null ? section.id() + "|" + day + "|" + period : null;
            Existing there = slot == null ? null : catalog.existing().get(slot);
            String status = "NEW";
            if (problem == null && !seen.add(slot)) {
                problem = "This class already has a lesson in this period earlier in the file.";
            }
            if (problem == null && there != null) {
                if (there.subjectId().equals(subject) && there.teacherId().equals(teacher)
                    && java.util.Objects.equals(there.roomId(), room)) {
                    status = "SAME";
                } else {
                    problem = "This class already has a different lesson in that period. Change or remove it first.";
                }
            }
            if (problem != null) {
                status = "PROBLEM";
                problems++;
            } else if (status.equals("SAME")) {
                same++;
            } else {
                added++;
            }
            rows.add(new Row(line, status, problem, section == null ? null : section.id(), day, period, subject, teacher, room,
                cls.trim(), dayText.trim(), periodText.trim(), subjectText.trim(), teacherText.trim(), roomText.trim()));
        }
        return new Plan(rows, added, same, problems, null);
    }

    private static Plan fileProblem(String text) {
        return new Plan(List.of(), 0, 0, 0, text);
    }

    private static String cell(List<String> cells, int index) {
        return index < cells.size() ? cells.get(index).trim() : "";
    }
}
