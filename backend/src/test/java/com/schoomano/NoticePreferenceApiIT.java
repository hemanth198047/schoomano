package com.schoomano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** B154: a parent chooses whether announcements also arrive as text messages. */
class NoticePreferenceApiIT extends ApiITSupport {

    private static final String PREFERENCES = "/api/v1/notices/preferences";
    private static final String KARAN = "13000000-0000-4000-8000-000000000011";

    @Test
    void aPersonChoosesTextMessagesForTheirOwnAccountOnly() throws Exception {
        try {
            mvc.perform(get(PREFERENCES).header("Authorization", dev("dev-karan"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.smsAnnouncements").value(true));
            mvc.perform(put(PREFERENCES).header("Authorization", dev("dev-karan")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"smsAnnouncements\":false}")).andExpect(status().isOk()).andExpect(jsonPath("$.smsAnnouncements").value(false));
            mvc.perform(get(PREFERENCES).header("Authorization", dev("dev-karan"))).andExpect(jsonPath("$.smsAnnouncements").value(false));

            // Someone else's choice is untouched, and the change is audited.
            mvc.perform(get(PREFERENCES).header("Authorization", dev("dev-meera"))).andExpect(jsonPath("$.smsAnnouncements").value(true));
            assertEquals(1, ownerCount("select count(*) from audit_event where action = 'notice.preference_changed' and resource_id = '" + KARAN + "'"));

            mvc.perform(put(PREFERENCES).header("Authorization", dev("dev-karan")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"smsAnnouncements\":true}")).andExpect(status().isOk());
            mvc.perform(get(PREFERENCES).header("Authorization", dev("dev-karan"))).andExpect(jsonPath("$.smsAnnouncements").value(true));
        } finally {
            ownerUpdate("delete from notice_preference where person_id = '" + KARAN + "'");
        }
    }
}
