package com.schoomano.domain.timetable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.schoomano.domain.timetable.TimetableImport.Catalog;
import com.schoomano.domain.timetable.TimetableImport.Existing;
import com.schoomano.domain.timetable.TimetableImport.Plan;
import com.schoomano.domain.timetable.TimetableImport.Section;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TimetableImportTest {

    static final UUID PROGRAMME = UUID.randomUUID();
    static final UUID SECTION = UUID.randomUUID();
    static final UUID P1 = UUID.randomUUID();
    static final UUID MATHS = UUID.randomUUID();
    static final UUID RAVI = UUID.randomUUID();
    static final UUID SUNITA = UUID.randomUUID();
    static final UUID ROOM = UUID.randomUUID();

    private static Catalog catalog(Map<String, Existing> existing) {
        return new Catalog(
            Map.of("grade 6 a", new Section(SECTION, PROGRAMME)),
            Map.of("1", P1, "period 1", P1),
            Map.of(PROGRAMME, Map.of("mathematics", MATHS)),
            Map.of("ravi", List.of(RAVI), "ravi teacher", List.of(RAVI), "sunita", List.of(SUNITA, UUID.randomUUID())),
            Map.of("r101", ROOM), existing);
    }

    private static final String HEADER = "Class,Day,Period,Subject,Teacher,Room\n";

    @Test
    void aGoodRowIsNewAndNamesAreMatchedWithoutCaseOrSpacing() {
        Plan plan = TimetableImport.plan(HEADER + "  GRADE  6 a ,mon,Period 1,MATHEMATICS,Ravi,r101\n", catalog(Map.of()));
        assertTrue(plan.canApply());
        assertEquals(1, plan.added());
        var row = plan.rows().get(0);
        assertEquals("NEW", row.status());
        assertEquals(1, row.day());
        assertEquals(RAVI, row.teacherId());
        assertEquals(ROOM, row.roomId());
        assertEquals(2, row.line());
    }

    @Test
    void theRoomColumnIsOptional() {
        Plan plan = TimetableImport.plan("class,day,period,subject,teacher\nGrade 6 A,Tuesday,1,Mathematics,Ravi\n", catalog(Map.of()));
        assertTrue(plan.canApply());
        assertNull(plan.rows().get(0).roomId());
    }

    @Test
    void everyKindOfBadRowIsSaidInWords() {
        String csv = HEADER
            + "Grade 9 Z,Mon,1,Mathematics,Ravi,\n"
            + "Grade 6 A,Funday,1,Mathematics,Ravi,\n"
            + "Grade 6 A,Mon,Lunch,Mathematics,Ravi,\n"
            + "Grade 6 A,Mon,1,Dance,Ravi,\n"
            + "Grade 6 A,Mon,1,Mathematics,Nobody,\n"
            + "Grade 6 A,Mon,1,Mathematics,Sunita,\n"
            + "Grade 6 A,Mon,1,Mathematics,Ravi,R999\n"
            + "Grade 6 A,Mon,,Mathematics,Ravi,\n";
        Plan plan = TimetableImport.plan(csv, catalog(Map.of()));
        assertFalse(plan.canApply());
        assertEquals(8, plan.problems());
        assertTrue(plan.rows().get(0).message().contains("No class called"));
        assertTrue(plan.rows().get(1).message().contains("not a day"));
        assertTrue(plan.rows().get(2).message().contains("not a lesson period"));
        assertTrue(plan.rows().get(3).message().contains("not an active subject"));
        assertTrue(plan.rows().get(4).message().contains("No teacher called"));
        assertTrue(plan.rows().get(5).message().contains("More than one teacher"));
        assertTrue(plan.rows().get(6).message().contains("No active room"));
        assertTrue(plan.rows().get(7).message().contains("all needed"));
    }

    @Test
    void theSameClassAndPeriodTwiceInTheFileIsRefused() {
        Plan plan = TimetableImport.plan(HEADER + "Grade 6 A,Mon,1,Mathematics,Ravi,\nGrade 6 A,Mon,1,Mathematics,Ravi,\n", catalog(Map.of()));
        assertEquals("NEW", plan.rows().get(0).status());
        assertEquals("PROBLEM", plan.rows().get(1).status());
        assertTrue(plan.rows().get(1).message().contains("earlier in the file"));
    }

    @Test
    void aLessonThatAlreadyExistsIsSkippedButADifferentOneIsAProblem() {
        Map<String, Existing> existing = new HashMap<>();
        existing.put(SECTION + "|1|" + P1, new Existing(MATHS, RAVI, ROOM));
        Plan same = TimetableImport.plan(HEADER + "Grade 6 A,Mon,1,Mathematics,Ravi,R101\n", catalog(existing));
        assertEquals("SAME", same.rows().get(0).status());
        assertEquals(1, same.unchanged());
        assertEquals(0, same.problems());
        assertFalse(same.canApply(), "nothing to add");

        Plan different = TimetableImport.plan(HEADER + "Grade 6 A,Mon,1,Mathematics,Ravi,\n", catalog(existing));
        assertEquals("PROBLEM", different.rows().get(0).status());
        assertTrue(different.rows().get(0).message().contains("different lesson"));
    }

    @Test
    void fileLevelProblemsStopEverything() {
        assertNotNull(TimetableImport.plan("", catalog(Map.of())).fileProblem());
        assertTrue(TimetableImport.plan("class,day,period,subject\nx\n", catalog(Map.of())).fileProblem().contains("teacher"));
        assertTrue(TimetableImport.plan(HEADER, catalog(Map.of())).fileProblem().contains("no lessons"));
        assertTrue(TimetableImport.plan("class,day\n\"open", catalog(Map.of())).fileProblem().contains("not closed"));
        StringBuilder big = new StringBuilder(HEADER);
        for (int i = 0; i <= TimetableImport.MAX_ROWS; i++) {
            big.append("Grade 6 A,Mon,1,Mathematics,Ravi,\n");
        }
        assertTrue(TimetableImport.plan(big.toString(), catalog(Map.of())).fileProblem().contains("more than"));
    }

    @Test
    void daysAcceptNamesShortNamesAndNumbers() {
        assertEquals(1, TimetableImport.day("Monday"));
        assertEquals(6, TimetableImport.day(" sat "));
        assertEquals(7, TimetableImport.day("7"));
        assertEquals(0, TimetableImport.day("8"));
        assertEquals(0, TimetableImport.day("Mo"));
    }

    @Test
    void aLabelSharedByTwoProgrammesNeedsTheProgrammeCode() {
        Catalog shared = new Catalog(
            Map.of("grade 6 a", TimetableImport.AMBIGUOUS, "cbse-k12 grade 6 a", new Section(SECTION, PROGRAMME)),
            Map.of("1", P1), Map.of(PROGRAMME, Map.of("mathematics", MATHS)), Map.of("ravi", List.of(RAVI)), Map.of(), Map.of());
        Plan plan = TimetableImport.plan(HEADER + "Grade 6 A,Mon,1,Mathematics,Ravi,\nCBSE-K12 Grade 6 A,Mon,1,Mathematics,Ravi,\n", shared);
        assertEquals("PROBLEM", plan.rows().get(0).status());
        assertTrue(plan.rows().get(0).message().contains("programme code"));
        assertEquals("NEW", plan.rows().get(1).status());
    }
}
