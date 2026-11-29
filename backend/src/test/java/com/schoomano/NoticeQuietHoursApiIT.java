package com.schoomano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** B69: the school group's quiet hours: default, change, and who may. */
class NoticeQuietHoursApiIT extends ApiITSupport {

    private static final String URL = "/api/v1/notices/quiet-hours";

    @Test
    void groupAdministratorsSetTheQuietHoursAndOthersCannot() throws Exception {
        try {
            mvc.perform(get(URL).header("Authorization", dev("dev-asha"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.from").value("21:00")).andExpect(jsonPath("$.to").value("07:00")).andExpect(jsonPath("$.custom").value(false));

            String body = "{\"from\":\"22:00\",\"to\":\"06:30\"}";
            // A teacher is not allowed to see or change school-wide settings.
            mvc.perform(put(URL).header("Authorization", dev("dev-ravi")).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is4xxClientError());
            // Bad times and an empty window are refused.
            mvc.perform(put(URL).header("Authorization", dev("dev-asha")).contentType(MediaType.APPLICATION_JSON).content("{\"from\":\"25:00\",\"to\":\"06:30\"}"))
                .andExpect(status().isBadRequest());
            mvc.perform(put(URL).header("Authorization", dev("dev-asha")).contentType(MediaType.APPLICATION_JSON).content("{\"from\":\"22:00\",\"to\":\"22:00\"}"))
                .andExpect(status().isBadRequest());
            assertEquals(0, ownerCount("select count(*) from notice_quiet_hours"));

            mvc.perform(put(URL).header("Authorization", dev("dev-asha")).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.from").value("22:00")).andExpect(jsonPath("$.custom").value(true));
            mvc.perform(get(URL).header("Authorization", dev("dev-asha"))).andExpect(jsonPath("$.to").value("06:30"));
            assertEquals(1, ownerCount("select count(*) from audit_event where action = 'notice.quiet_hours_set'"));
        } finally {
            ownerUpdate("delete from notice_quiet_hours");
        }
    }
}
