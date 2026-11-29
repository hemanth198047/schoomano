package com.schoomano;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Bulk timetable upload: preview saves nothing, the import is all or nothing, and only managers may use it. Grade 6, North campus. */
class TimetableImportApiIT extends ApiITSupport {

    static final String YEAR = "15000000-0000-4000-8000-000000000001";
    static final String BASE = "/api/v1/academic-years/" + YEAR + "/timetable/import";
    static final String CLEAN = """
        delete from timetable_entry where class_section_id in (
          select s.id from class_section s join grade_level g on g.id = s.grade_level_id where g.name = 'Grade 6')""";

    static final String GOOD = """
        Class,Day,Period,Subject,Teacher,Room
        CBSE-K12 Grade 6 A,Thursday,1,Mathematics,Ravi Teacher (synthetic),R101
        CBSE-K12 Grade 6 A,Thu,Period 2,Science,Sunita Teacher (synthetic),
        CBSE-K12 Grade 6 B,4,1,Mathematics,Sunita Teacher (synthetic),R102
        """;

    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    @AfterEach
    void clean() throws Exception {
        ownerUpdate(CLEAN);
    }

    private MockHttpServletRequestBuilder send(String path, String who, String csv) throws Exception {
        return post(path).header("Authorization", dev(who)).contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(Map.of("csv", csv)));
    }

    private static long lessons() throws Exception {
        return ownerCount("select count(*) from timetable_entry where class_section_id in ("
            + "select s.id from class_section s join grade_level g on g.id = s.grade_level_id where g.name = 'Grade 6')");
    }

    @Test
    void thePreviewSavesNothingAndExplainsEveryRow() throws Exception {
        mvc.perform(send(BASE + "/preview", "dev-asha", GOOD))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.toAdd").value(3))
            .andExpect(jsonPath("$.problems").value(0))
            .andExpect(jsonPath("$.canImport").value(true))
            .andExpect(jsonPath("$.rows", hasSize(3)))
            .andExpect(jsonPath("$.rows[0].status").value("NEW"))
            .andExpect(jsonPath("$.rows[0].line").value(2));
        assertEquals(0, lessons());

        String bad = """
            class,day,period,subject,teacher
            CBSE-K12 Grade 6 A,Thursday,1,Mathematics,Ravi Teacher (synthetic)
            Grade 6 A,Thursday,2,Mathematics,Ravi Teacher (synthetic)
            CBSE-K12 Grade 6 A,Thursday,Lunch,Mathematics,Ravi Teacher (synthetic)
            CBSE-K12 Grade 6 A,Thursday,4,Mathematics,Nobody
            """;
        mvc.perform(send(BASE + "/preview", "dev-asha", bad))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.problems").value(3))
            .andExpect(jsonPath("$.canImport").value(false))
            .andExpect(jsonPath("$.rows[0].status").value("NEW"))
            .andExpect(jsonPath("$.rows[1].message").value(containsString("programme code")))
            .andExpect(jsonPath("$.rows[2].message").value(containsString("not a lesson period")))
            .andExpect(jsonPath("$.rows[3].message").value(containsString("No teacher called")));

        mvc.perform(send(BASE + "/preview", "dev-asha", "class,day\nx,y\n"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.canImport").value(false))
            .andExpect(jsonPath("$.fileProblem").value(containsString("teacher")));
    }

    @Test
    void theImportSavesTheWholeFileOrNothing() throws Exception {
        String withOneBad = GOOD + "CBSE-K12 Grade 6 B,Thursday,2,Dance,Ravi Teacher (synthetic),\n";
        mvc.perform(send(BASE, "dev-asha", withOneBad))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("import_rejected"))
            .andExpect(jsonPath("$.problems", hasSize(1)))
            .andExpect(jsonPath("$.problems[0]").value(containsString("Line 5")));
        assertEquals(0, lessons(), "one bad row saves nothing");

        mvc.perform(send(BASE, "dev-asha", GOOD))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.added").value(3))
            .andExpect(jsonPath("$.unchanged").value(0));
        assertEquals(3, lessons());
        mvc.perform(get("/api/v1/academic-years/" + YEAR + "/timetable").header("Authorization", dev("dev-ravi")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.sectionLabel=='Grade 6 A' && @.day==4)]", hasSize(2)));
        assertEquals(1, ownerCount("select count(*) from audit_event where action = 'timetable.imported' and resource_id = '" + YEAR + "'"));

        // The same file again adds nothing and says so; a file with one more lesson adds only that lesson.
        mvc.perform(send(BASE, "dev-asha", GOOD))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.detail").value(containsString("already in the timetable")));
        mvc.perform(send(BASE, "dev-asha", GOOD + "CBSE-K12 Grade 6 B,Thursday,2,Science,Ravi Teacher (synthetic),\n"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.added").value(1))
            .andExpect(jsonPath("$.unchanged").value(3));
        assertEquals(4, lessons());

        // A different lesson already in that slot is a problem, never a silent overwrite.
        mvc.perform(send(BASE, "dev-asha", "class,day,period,subject,teacher\nCBSE-K12 Grade 6 A,Thursday,1,Science,Ravi Teacher (synthetic)\n"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.problems[0]").value(containsString("different lesson")));
        assertEquals(4, lessons());
    }

    @Test
    void onlyTimetableManagersMayPreviewOrImport() throws Exception {
        mvc.perform(send(BASE + "/preview", "dev-ravi", GOOD)).andExpect(status().isForbidden());
        mvc.perform(send(BASE, "dev-ravi", GOOD)).andExpect(status().isForbidden());
        mvc.perform(send(BASE + "/preview", "dev-meera", GOOD)).andExpect(status().isNotFound());
        mvc.perform(send(BASE, "dev-other", GOOD)).andExpect(status().isNotFound());
        assertEquals(0, lessons());
        mvc.perform(send(BASE + "/preview", "dev-asha", "")).andExpect(status().isBadRequest());
    }
}
