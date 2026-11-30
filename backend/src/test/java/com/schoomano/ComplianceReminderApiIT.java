package com.schoomano;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.schoomano.api.ComplianceReminder;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** B93: obligations are reminded once before they fall due, once when missed, and escalated once to the group's leadership. */
class ComplianceReminderApiIT extends ApiITSupport {

    static final String TENANT = "10000000-0000-4000-8000-000000000001";
    static final String CAMPUS = "12000000-0000-4000-8000-000000000001";
    static final String ASHA = "13000000-0000-4000-8000-000000000001";

    @Autowired
    ComplianceReminder reminder;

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

    private static void item(String title, int dueInDays) throws Exception {
        ownerUpdate("insert into compliance_item (tenant_id, campus_id, title, category, owner_name, next_due_on, created_by) values ('"
            + TENANT + "', '" + CAMPUS + "', '" + title + "', 'OTHER', 'Office', current_date + (" + dueInDays + "), '" + ASHA + "')");
    }

    private static long told(String person, String title) throws Exception {
        return ownerCount("select count(*) from notice_delivery d join notice n on n.id = d.notice_id where n.kind = 'OPERATIONS' and d.channel = 'IN_APP' and n.title = '"
            + title + "' and d.recipient_person_id = '" + person + "'");
    }

    @Test
    void remindsBeforeAndAfterTheDueDateAndEscalatesOnce() throws Exception {
        staff("d91", "dev-cr-d91", "principal");
        staff("d92", "dev-cr-d92", "campus_admin");
        staff("d93", "dev-cr-d93", "teacher");
        String principal = "13000000-0000-4000-8000-000000000d91";
        String admin = "13000000-0000-4000-8000-000000000d92";
        String owner = "13000000-0000-4000-8000-000000000d93";
        try {
            item("IT Rem Soon", 10);
            item("IT Rem Late", -3);
            item("IT Rem Long", -20);
            item("IT Rem Far", 90);
            item("IT Rem Owned", 5);
            ownerUpdate("update compliance_item set owner_person_id = '" + owner + "' where title = 'IT Rem Owned'");

            reminder.runOnce(30, 14);
            reminder.runOnce(30, 14);

            // Due soon: the campus's principal and administrator are told, once; the group's administrator is not.
            assertEquals(1, told(principal, "Compliance due soon: IT Rem Soon"));
            assertEquals(1, told(admin, "Compliance due soon: IT Rem Soon"));
            assertEquals(0, told(ASHA, "Compliance due soon: IT Rem Soon"));
            // Missed: told once as overdue, and the group is not yet involved.
            assertEquals(1, told(principal, "Compliance overdue: IT Rem Late"));
            assertEquals(0, told(ASHA, "Compliance overdue: IT Rem Late"));
            // Missed for more than two weeks: the group's administrator is told as well, once.
            assertEquals(1, told(principal, "Compliance overdue for over 14 days: IT Rem Long"));
            assertEquals(1, told(ASHA, "Compliance overdue for over 14 days: IT Rem Long"));
            // A linked owner is reminded as well as the campus leaders, and a teacher not linked is not.
            assertEquals(1, told(owner, "Compliance due soon: IT Rem Owned"));
            assertEquals(1, told(principal, "Compliance due soon: IT Rem Owned"));
            assertEquals(0, told(owner, "Compliance due soon: IT Rem Soon"));
            // Far off: nobody is told.
            assertEquals(0, ownerCount("select count(*) from notice where title like '%IT Rem Far'"));

            // Recording evidence gives a new due date, so the next stage is claimed afresh.
            ownerUpdate("update compliance_item set next_due_on = current_date + 12 where title = 'IT Rem Soon'");
            reminder.runOnce(30, 14);
            assertEquals(2, told(principal, "Compliance due soon: IT Rem Soon"));
        } finally {
            ownerUpdate("update compliance_item set status = 'RETIRED' where title like 'IT Rem %'");
        }
    }
}
