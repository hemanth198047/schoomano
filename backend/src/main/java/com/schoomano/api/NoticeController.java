package com.schoomano.api;

import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.http.ResponseEntity;
import com.schoomano.platform.UploadedFile;
import com.schoomano.platform.FileScanner;
import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.domain.notice.SmsText;
import com.schoomano.domain.tenancy.ScopePath;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * B7 notices (M13). Staff with NOTICE_SEND write announcements to one class, or (office roles only) a whole campus.
 * The database decides who is reached (see V10). Anyone signed in reads their own inbox; a person can only see and
 * mark their own deliveries.
 */
@RestController
@RequestMapping("/api/v1")
public class NoticeController {

    private static final Set<String> OFFICE_ROLES = Set.of("group_admin", "campus_admin", "principal");

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;
    private final AttachmentStore files;
    private final FileScanner scanner;

    public NoticeController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access, AttachmentStore files, FileScanner scanner) {
        this.files = files;
        this.scanner = scanner;
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record NoticeRequest(@NotBlank @Size(min = 3, max = 120) String title, @NotBlank @Size(max = 2000) String body,
                                UUID sectionId, UUID programmeId, UUID familyOfStudentId, OffsetDateTime sendAt) { }

    public record Reschedule(@jakarta.validation.constraints.NotNull OffsetDateTime sendAt) { }

    public record ScheduledNotice(UUID id, String title, String audience, OffsetDateTime sendAt, String status, String by, boolean mine,
                                  String error) { }

    public record SentNotice(UUID id, String title, String audience, OffsetDateTime createdAt, int people, int read, int smsSent,
                             int smsWaiting, int smsFailed, int smsSkipped) { }

    public record TemplateRequest(@NotBlank @Size(min = 3, max = 120) String title, @NotBlank @Size(max = 2000) String body) { }

    public record Template(UUID id, String title, String body, String by) { }

    public record Receipt(String name, OffsetDateTime readAt) { }

    public record InboxItem(UUID id, String kind, String title, String body, OffsetDateTime receivedAt, boolean read, UUID noticeId, int fileCount) { }

    public record QuietHours(String from, String to, boolean custom) { }

    public record QuietHoursRequest(@NotBlank @Pattern(regexp = "^([01]\\d|2[0-3]):[0-5]\\d$") String from,
                                    @NotBlank @Pattern(regexp = "^([01]\\d|2[0-3]):[0-5]\\d$") String to) { }

    /** The school group's quiet hours (no SMS inside them, India time). Reading needs CONFIG_READ, changing CONFIG_PUBLISH. */
    @GetMapping("/notices/quiet-hours")
    public QuietHours quietHours(RequestContext ctx) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath group = ScopePath.group(ctx.tenant());
            authz.requireOrNotFound(jdbc, ctx, Permission.CONFIG_READ, Resource.ordinary("notice_settings", null, group, null));
            return loadQuietHours(jdbc);
        });
    }

    @PutMapping("/notices/quiet-hours")
    public QuietHours setQuietHours(RequestContext ctx, @Valid @RequestBody QuietHoursRequest req) {
        if (req.from().equals(req.to())) {
            throw ApiException.badRequest("empty_window", "The start and the end of the quiet hours must differ.");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath group = ScopePath.group(ctx.tenant());
            authz.requireOrNotFound(jdbc, ctx, Permission.CONFIG_READ, Resource.ordinary("notice_settings", null, group, null));
            authz.requireOrForbidden(jdbc, ctx, Permission.CONFIG_PUBLISH, Resource.ordinary("notice_settings", null, group, null));
            jdbc.update("""
                insert into notice_quiet_hours (tenant_id, quiet_from, quiet_to, set_by) values (?, ?::time, ?::time, ?)
                on conflict (tenant_id) do update set quiet_from = excluded.quiet_from, quiet_to = excluded.quiet_to,
                                                      set_by = excluded.set_by, set_at = now()
                """, ctx.tenant().value(), req.from(), req.to(), ctx.actor().personId());
            audit.write(jdbc, ctx, "notice.quiet_hours_set", "tenant", ctx.tenant().value().toString(), "SUCCESS", null,
                Map.of("from", req.from(), "to", req.to()));
            return loadQuietHours(jdbc);
        });
    }

    private static QuietHours loadQuietHours(org.springframework.jdbc.core.JdbcTemplate jdbc) {
        return jdbc.query("select to_char(quiet_from, 'HH24:MI'), to_char(quiet_to, 'HH24:MI') from notice_quiet_hours",
            (rs, i) -> new QuietHours(rs.getString(1), rs.getString(2), true)).stream().findFirst()
            .orElse(new QuietHours("21:00", "07:00", false));
    }

    @PostMapping("/campuses/{campusId}/notices")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> send(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody NoticeRequest req) {
        String sms = SmsText.forAnnouncement(req.title());
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = access.campusPath(jdbc, ctx, campusId);
            authz.requireOrNotFound(jdbc, ctx, Permission.CAMPUS_READ, Resource.ordinary("notice", campusId, path, null));
            authz.requireOrForbidden(jdbc, ctx, Permission.NOTICE_SEND, Resource.ordinary("notice", campusId, path, null));
            if (req.familyOfStudentId() != null) {
                if (req.sectionId() != null || req.programmeId() != null) {
                    throw ApiException.badRequest("one_audience", "Choose a family, a class or a programme, not several.");
                }
                boolean officeSender = ctx.actor().grants().stream().anyMatch(g -> OFFICE_ROLES.contains(g.roleKey()));
                if (!officeSender) {
                    throw ApiException.forbidden("Only office staff may write to one family.");
                }
                Integer enrolled = jdbc.queryForObject(
                    "select count(*) from student_enrollment where student_person_id = ? and campus_id = ? and status = 'ENROLLED'",
                    Integer.class, req.familyOfStudentId(), campusId);
                if (enrolled == null || enrolled == 0) {
                    throw ApiException.notFound();
                }
            } else if (req.programmeId() != null) {
                if (req.sectionId() != null) {
                    throw ApiException.badRequest("one_audience", "Choose a class or a programme, not both.");
                }
                boolean officeSender = ctx.actor().grants().stream().anyMatch(g -> OFFICE_ROLES.contains(g.roleKey()));
                if (!officeSender) {
                    throw ApiException.forbidden("Only office staff may write to a whole programme.");
                }
                Integer match = jdbc.queryForObject("select count(*) from programme where id = ? and campus_id = ?", Integer.class, req.programmeId(), campusId);
                if (match == null || match == 0) {
                    throw ApiException.notFound();
                }
            } else if (req.sectionId() == null) {
                boolean office = ctx.actor().grants().stream().anyMatch(g -> OFFICE_ROLES.contains(g.roleKey()));
                if (!office) {
                    throw ApiException.forbidden("Choose a class. Only office staff may write to a whole campus.");
                }
            } else {
                Integer match = jdbc.queryForObject("""
                    select count(*) from class_section s join academic_year y on y.id = s.academic_year_id
                     where s.id = ? and y.campus_id = ?
                    """, Integer.class, req.sectionId(), campusId);
                if (match == null || match == 0) {
                    throw ApiException.notFound();
                }
            }
            if (req.sendAt() != null) {
                try {
                    UUID later = jdbc.queryForObject("""
                        insert into notice_scheduled (tenant_id, campus_id, class_section_id, programme_id, family_student_id, title, body, sms_text, send_at, created_by)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                        """, UUID.class, ctx.tenant().value(), campusId, req.sectionId(), req.programmeId(), req.familyOfStudentId(), req.title().trim(), req.body().trim(), sms,
                        req.sendAt(), ctx.actor().personId());
                    audit.write(jdbc, ctx, "notice.scheduled", "notice_scheduled", later.toString(), "SUCCESS", null,
                        Map.of("campusId", campusId.toString(), "sectionId", String.valueOf(req.sectionId()), "sendAt", req.sendAt().toString()));
                    return Map.<String, Object>of("id", later, "scheduled", true, "sendAt", req.sendAt().toString());
                } catch (DataIntegrityViolationException e) {
                    throw ApiException.badRequest("invalid_send_time", "Choose a time between 5 minutes and 90 days from now.");
                }
            }
            UUID id = jdbc.queryForObject("""
                insert into notice (tenant_id, campus_id, class_section_id, programme_id, family_student_id, kind, title, body, sms_text, created_by)
                values (?, ?, ?, ?, ?, 'ANNOUNCEMENT', ?, ?, ?, ?) returning id
                """, UUID.class, ctx.tenant().value(), campusId, req.sectionId(), req.programmeId(), req.familyOfStudentId(), req.title().trim(), req.body().trim(), sms,
                ctx.actor().personId());
            Integer people = jdbc.queryForObject("select notice_publish(?)", Integer.class, id);
            audit.write(jdbc, ctx, "notice.sent", "notice", id.toString(), "SUCCESS", null,
                Map.of("campusId", campusId.toString(), "sectionId", String.valueOf(req.sectionId()), "people", people));
            return Map.<String, Object>of("id", id, "people", people);
        });
    }

    @GetMapping("/campuses/{campusId}/notices")
    public List<SentNotice> sent(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = access.campusPath(jdbc, ctx, campusId);
            authz.requireOrNotFound(jdbc, ctx, Permission.CAMPUS_READ, Resource.ordinary("notice", campusId, path, null));
            authz.requireOrForbidden(jdbc, ctx, Permission.NOTICE_SEND, Resource.ordinary("notice", campusId, path, null));
            return jdbc.query("""
                select n.id, n.title, coalesce(g.name || ' ' || s.code, pr.name, 'Family of ' || fam.given_name, 'Whole campus'), n.created_at,
                       count(*) filter (where d.channel = 'IN_APP'),
                       count(*) filter (where d.channel = 'IN_APP' and d.read_at is not null),
                       count(*) filter (where d.channel = 'SMS' and d.status = 'SENT'),
                       count(*) filter (where d.channel = 'SMS' and d.status = 'PENDING'),
                       count(*) filter (where d.channel = 'SMS' and d.status = 'FAILED'),
                       count(*) filter (where d.channel = 'SMS' and d.status = 'SKIPPED')
                  from notice n
                  left join class_section s on s.id = n.class_section_id
                  left join grade_level g on g.id = s.grade_level_id
                  left join programme pr on pr.id = n.programme_id
                  left join person fam on fam.tenant_id = n.tenant_id and fam.id = n.family_student_id
                  left join notice_delivery d on d.notice_id = n.id
                 where n.campus_id = ? and n.kind = 'ANNOUNCEMENT'
                 group by n.id, g.name, s.code, pr.name, fam.given_name
                 order by n.created_at desc limit 50
                """, (rs, i) -> new SentNotice(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                    rs.getObject(4, OffsetDateTime.class), rs.getInt(5), rs.getInt(6), rs.getInt(7), rs.getInt(8), rs.getInt(9), rs.getInt(10)),
                campusId);
        });
    }

    /** Notices waiting to go out, or that failed to. Office staff see everyone's; others see their own. */
    @GetMapping("/campuses/{campusId}/notices/scheduled")
    public List<ScheduledNotice> scheduled(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireSender(jdbc, ctx, campusId);
            boolean office = ctx.actor().grants().stream().anyMatch(g -> OFFICE_ROLES.contains(g.roleKey()));
            UUID me = ctx.actor().personId();
            return jdbc.query("""
                select n.id, n.title, coalesce(g.name || ' ' || s.code, pr.name, 'Family of ' || fam.given_name, 'Whole campus'), n.send_at, n.status,
                       trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), n.created_by, n.last_error
                  from notice_scheduled n
                  left join class_section s on s.tenant_id = n.tenant_id and s.id = n.class_section_id
                  left join grade_level g on g.id = s.grade_level_id
                  left join programme pr on pr.tenant_id = n.tenant_id and pr.id = n.programme_id
                  left join person fam on fam.tenant_id = n.tenant_id and fam.id = n.family_student_id
                  join person p on p.tenant_id = n.tenant_id and p.id = n.created_by
                 where n.campus_id = ? and n.status in ('SCHEDULED', 'FAILED') and (? or n.created_by = ?)
                 order by n.send_at
                """, (rs, i) -> new ScheduledNotice(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                    rs.getObject(4, OffsetDateTime.class), rs.getString(5), rs.getString(6), me.equals(rs.getObject(7, UUID.class)), rs.getString(8)),
                campusId, office, me);
        });
    }

    /** Stops a scheduled notice before it goes out. The person who wrote it, or office staff, may do this. */
    @PostMapping("/notices/scheduled/{id}/cancel")
    public Map<String, Object> cancelScheduled(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Map<String, Object> row = jdbc.queryForList("select campus_id, created_by from notice_scheduled where id = ?", id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            UUID campusId = (UUID) row.get("campus_id");
            requireSender(jdbc, ctx, campusId);
            boolean office = ctx.actor().grants().stream().anyMatch(g -> OFFICE_ROLES.contains(g.roleKey()));
            if (!office && !ctx.actor().personId().equals(row.get("created_by"))) {
                throw ApiException.notFound();
            }
            int n = jdbc.update("update notice_scheduled set status = 'CANCELLED', cancelled_at = now() where id = ? and status in ('SCHEDULED', 'FAILED')", id);
            if (n == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_settled", "This notice has already gone out or been cancelled.");
            }
            audit.write(jdbc, ctx, "notice.schedule_cancelled", "notice_scheduled", id.toString(), "SUCCESS", null, Map.of());
            return Map.<String, Object>of("cancelled", true);
        });
    }

    /** Moves a waiting notice to another time. A failed notice given a new time is put back in the queue. */
    @PutMapping("/notices/scheduled/{id}/time")
    public Map<String, Object> reschedule(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody Reschedule req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Map<String, Object> row = jdbc.queryForList("select campus_id, created_by from notice_scheduled where id = ?", id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            requireSender(jdbc, ctx, (UUID) row.get("campus_id"));
            boolean office = ctx.actor().grants().stream().anyMatch(g -> OFFICE_ROLES.contains(g.roleKey()));
            if (!office && !ctx.actor().personId().equals(row.get("created_by"))) {
                throw ApiException.notFound();
            }
            try {
                jdbc.update("update notice_scheduled set send_at = ? where id = ?", req.sendAt(), id);
            } catch (DataIntegrityViolationException e) {
                if (String.valueOf(e.getMostSpecificCause().getMessage()).contains("between 5 minutes")) {
                    throw ApiException.badRequest("invalid_send_time", "Choose a time between 5 minutes and 90 days from now.");
                }
                throw new ApiException(HttpStatus.CONFLICT, "already_settled", "This notice has already gone out or been cancelled.");
            }
            audit.write(jdbc, ctx, "notice.rescheduled", "notice_scheduled", id.toString(), "SUCCESS", null, Map.of("sendAt", req.sendAt().toString()));
            return Map.<String, Object>of("sendAt", req.sendAt().toString());
        });
    }

    /** Saved wording for this campus, for everyone who may send notices there. */
    @GetMapping("/campuses/{campusId}/notice-templates")
    public List<Template> templates(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireSender(jdbc, ctx, campusId);
            return listTemplates(jdbc, campusId);
        });
    }

    @PostMapping("/campuses/{campusId}/notice-templates")
    @ResponseStatus(HttpStatus.CREATED)
    public Template saveTemplate(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody TemplateRequest req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireSender(jdbc, ctx, campusId);
            UUID id;
            try {
                id = jdbc.queryForObject("insert into notice_template (tenant_id, campus_id, title, body, created_by) values (?, ?, ?, ?, ?) returning id",
                    UUID.class, ctx.tenant().value(), campusId, req.title().trim(), req.body().trim(), ctx.actor().personId());
            } catch (org.springframework.dao.DuplicateKeyException e) {
                throw new ApiException(HttpStatus.CONFLICT, "duplicate_template", "This campus already has a template with that title.");
            }
            audit.write(jdbc, ctx, "notice.template_saved", "notice_template", id.toString(), "SUCCESS", null, Map.of("campusId", campusId.toString()));
            return listTemplates(jdbc, campusId).stream().filter(t -> t.id().equals(id)).findFirst().orElseThrow(ApiException::notFound);
        });
    }

    /** The person who saved a template, or the office, can remove it. */
    @DeleteMapping("/notice-templates/{templateId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteTemplate(RequestContext ctx, @PathVariable UUID templateId) {
        tenantTx.run(ctx.tenant(), jdbc -> {
            List<Map<String, Object>> row = jdbc.queryForList("select campus_id, created_by from notice_template where id = ?", templateId);
            if (row.isEmpty()) {
                throw ApiException.notFound();
            }
            UUID campusId = (UUID) row.get(0).get("campus_id");
            requireSender(jdbc, ctx, campusId);
            boolean mine = ctx.actor().personId().equals(row.get(0).get("created_by"));
            if (!mine && ctx.actor().grants().stream().noneMatch(g -> OFFICE_ROLES.contains(g.roleKey()))) {
                throw ApiException.forbidden("Only the person who saved a template, or the office, can remove it.");
            }
            jdbc.update("delete from notice_template where id = ?", templateId);
            audit.write(jdbc, ctx, "notice.template_removed", "notice_template", templateId.toString(), "SUCCESS", null, Map.of());
            return null;
        });
    }

    private void requireSender(JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        ScopePath path = access.campusPath(jdbc, ctx, campusId);
        authz.requireOrNotFound(jdbc, ctx, Permission.CAMPUS_READ, Resource.ordinary("notice", campusId, path, null));
        authz.requireOrForbidden(jdbc, ctx, Permission.NOTICE_SEND, Resource.ordinary("notice", campusId, path, null));
    }

    private List<Template> listTemplates(JdbcTemplate jdbc, UUID campusId) {
        return jdbc.query("""
            select t.id, t.title, t.body, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, ''))
              from notice_template t join person p on p.tenant_id = t.tenant_id and p.id = t.created_by
             where t.campus_id = ? order by t.title
            """, (rs, i) -> new Template(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4)), campusId);
    }

    /** Who has opened an announcement and who has not, for the people allowed to send to that campus. Unread first. */
    @GetMapping("/notices/{noticeId}/receipts")
    public List<Receipt> receipts(RequestContext ctx, @PathVariable UUID noticeId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = jdbc.query("select campus_id from notice where id = ? and kind = 'ANNOUNCEMENT'", (rs, i) -> rs.getObject(1, UUID.class), noticeId)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            ScopePath path = access.campusPath(jdbc, ctx, campusId);
            authz.requireOrNotFound(jdbc, ctx, Permission.CAMPUS_READ, Resource.ordinary("notice", campusId, path, null));
            authz.requireOrForbidden(jdbc, ctx, Permission.NOTICE_SEND, Resource.ordinary("notice", campusId, path, null));
            return jdbc.query("""
                select trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), d.read_at
                  from notice_delivery d join person p on p.tenant_id = d.tenant_id and p.id = d.recipient_person_id
                 where d.notice_id = ? and d.channel = 'IN_APP'
                 order by (d.read_at is not null), 1 limit 500
                """, (rs, i) -> new Receipt(rs.getString(1), rs.getObject(2, OffsetDateTime.class)), noticeId);
        });
    }

    /** The signed-in person's own notices, newest first. */
    @GetMapping("/notices/mine")
    public List<InboxItem> inbox(RequestContext ctx) {
        return tenantTx.run(ctx.tenant(), jdbc -> jdbc.query("""
            select d.id, n.kind, n.title, n.body, d.created_at, d.read_at is not null, n.id,
                   (select count(*) from attachment a where a.kind = 'NOTICE' and a.owner_id = n.id)::int
              from notice_delivery d join notice n on n.id = d.notice_id
             where d.recipient_person_id = ? and d.channel = 'IN_APP'
             order by d.created_at desc limit 50
            """, (rs, i) -> new InboxItem(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getObject(5, OffsetDateTime.class), rs.getBoolean(6), rs.getObject(7, UUID.class), rs.getInt(8)), ctx.actor().personId()));
    }

    public record PreferenceView(boolean smsAnnouncements) { }

    public record PreferenceChange(boolean smsAnnouncements) { }

    /** B154: whether the signed-in person gets text messages for ordinary announcements (the app notice always comes). */
    @GetMapping("/notices/preferences")
    public PreferenceView preferences(RequestContext ctx) {
        return tenantTx.run(ctx.tenant(), jdbc -> new PreferenceView(jdbc.query(
            "select sms_announcements from notice_preference where person_id = ?", (rs, i) -> rs.getBoolean(1), ctx.actor().personId())
            .stream().findFirst().orElse(true)));
    }

    @PutMapping("/notices/preferences")
    public PreferenceView changePreferences(RequestContext ctx, @RequestBody PreferenceChange req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            jdbc.update("""
                insert into notice_preference (tenant_id, person_id, sms_announcements) values (?, ?, ?)
                on conflict (tenant_id, person_id) do update set sms_announcements = excluded.sms_announcements, updated_at = now()
                """, ctx.tenant().value(), ctx.actor().personId(), req.smsAnnouncements());
            audit.write(jdbc, ctx, "notice.preference_changed", "person", ctx.actor().personId().toString(), "SUCCESS", null,
                Map.of("smsAnnouncements", req.smsAnnouncements()));
            return new PreferenceView(req.smsAnnouncements());
        });
    }

    @PostMapping("/notices/{deliveryId}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void read(RequestContext ctx, @PathVariable UUID deliveryId) {
        tenantTx.run(ctx.tenant(), jdbc -> {
            int n = jdbc.update("update notice_delivery set read_at = coalesce(read_at, now()) where id = ? and recipient_person_id = ? and channel = 'IN_APP'",
                deliveryId, ctx.actor().personId());
            if (n == 0) {
                throw ApiException.notFound();
            }
            return null;
        });
    }

    // ---- files sent with a notice -----------------------------------------------------------------------------

    private record NoticeOwner(UUID campusId, UUID createdBy) { }

    private NoticeOwner noticeOwner(JdbcTemplate jdbc, UUID id) {
        return jdbc.query("select campus_id, created_by from notice where id = ?", (rs, i) -> new NoticeOwner(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)), id)
            .stream().findFirst().orElseThrow(ApiException::notFound);
    }

    /** The sender, staff who may send notices on the campus, and anyone the notice was delivered to may read its files. */
    private void requireNoticeRead(JdbcTemplate jdbc, RequestContext ctx, UUID id, NoticeOwner n) {
        if (ctx.actor().personId() != null && ctx.actor().personId().equals(n.createdBy())) {
            return;
        }
        Integer delivered = jdbc.queryForObject("select count(*) from notice_delivery where notice_id = ? and recipient_person_id = ?", Integer.class, id, ctx.actor().personId());
        if (delivered != null && delivered > 0) {
            return;
        }
        authz.requireOrNotFound(jdbc, ctx, Permission.NOTICE_SEND, Resource.ordinary("notice", n.campusId(), access.campusPath(jdbc, ctx, n.campusId()), null));
    }

    @PostMapping("/notices/{id}/files")
    @ResponseStatus(HttpStatus.CREATED)
    public List<AttachmentStore.FileView> addNoticeFile(RequestContext ctx, @PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        UploadedFile up = UploadedFile.accept(file, scanner);
        return tenantTx.run(ctx.tenant(), jdbc -> {
            NoticeOwner n = noticeOwner(jdbc, id);
            if (ctx.actor().personId() == null || !ctx.actor().personId().equals(n.createdBy())) {
                throw ApiException.notFound();
            }
            files.add(jdbc, ctx, "NOTICE", id, up);
            return files.list(jdbc, "NOTICE", id);
        });
    }

    @GetMapping("/notices/{id}/files")
    public List<AttachmentStore.FileView> noticeFiles(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireNoticeRead(jdbc, ctx, id, noticeOwner(jdbc, id));
            return files.list(jdbc, "NOTICE", id);
        });
    }

    @GetMapping("/notices/{id}/files/{fileId}")
    public ResponseEntity<byte[]> noticeFile(RequestContext ctx, @PathVariable UUID id, @PathVariable UUID fileId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireNoticeRead(jdbc, ctx, id, noticeOwner(jdbc, id));
            return files.download(jdbc, ctx, "NOTICE", id, fileId);
        });
    }

    // ---- files waiting with a scheduled notice -----------------------------------------------------------------

    /** The writer and office staff may see and add files while the notice still waits; they are copied to the notice when it goes out. */
    private Map<String, Object> scheduledOwner(JdbcTemplate jdbc, RequestContext ctx, UUID id) {
        Map<String, Object> row = jdbc.queryForList("select campus_id, created_by, status from notice_scheduled where id = ?", id)
            .stream().findFirst().orElseThrow(ApiException::notFound);
        requireSender(jdbc, ctx, (UUID) row.get("campus_id"));
        boolean office = ctx.actor().grants().stream().anyMatch(g -> OFFICE_ROLES.contains(g.roleKey()));
        if (!office && !ctx.actor().personId().equals(row.get("created_by"))) {
            throw ApiException.notFound();
        }
        return row;
    }

    @PostMapping("/notices/scheduled/{id}/files")
    @ResponseStatus(HttpStatus.CREATED)
    public List<AttachmentStore.FileView> addScheduledFile(RequestContext ctx, @PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        UploadedFile up = UploadedFile.accept(file, scanner);
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Map<String, Object> row = scheduledOwner(jdbc, ctx, id);
            if (!"SCHEDULED".equals(row.get("status"))) {
                throw new ApiException(HttpStatus.CONFLICT, "already_settled", "This notice has already gone out or been cancelled.");
            }
            files.add(jdbc, ctx, "NOTICE_SCHEDULED", id, up);
            return files.list(jdbc, "NOTICE_SCHEDULED", id);
        });
    }

    @GetMapping("/notices/scheduled/{id}/files")
    public List<AttachmentStore.FileView> scheduledFiles(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            scheduledOwner(jdbc, ctx, id);
            return files.list(jdbc, "NOTICE_SCHEDULED", id);
        });
    }

    @GetMapping("/notices/scheduled/{id}/files/{fileId}")
    public ResponseEntity<byte[]> scheduledFile(RequestContext ctx, @PathVariable UUID id, @PathVariable UUID fileId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            scheduledOwner(jdbc, ctx, id);
            return files.download(jdbc, ctx, "NOTICE_SCHEDULED", id, fileId);
        });
    }
}
