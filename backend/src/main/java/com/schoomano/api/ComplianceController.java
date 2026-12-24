package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import com.schoomano.platform.CsvCells;
import com.schoomano.platform.UploadedFile;
import com.schoomano.domain.documents.UploadRules;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * M24 compliance register. A campus lists its obligations with an owner and a next due date; evidence is recorded
 * against an item and never edited, and moves the due date forward. This is a register of what the school says it
 * must do; the legal content of those obligations is not decided here.
 */
@RestController
@RequestMapping("/api/v1")
public class ComplianceController {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int SOON_DAYS = 30;

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AttachmentStore files;
    private final AcademicAccess access;

    private final com.schoomano.platform.FileScanner scanner;

    public ComplianceController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access, com.schoomano.platform.FileScanner scanner, AttachmentStore files) {
        this.files = files;
        this.scanner = scanner;
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record ItemCreate(@NotBlank @Size(min = 3, max = 160) String title,
                             @NotNull @Pattern(regexp = "FIRE_SAFETY|HEALTH_SAFETY|PRIVACY|SAFEGUARDING|FINANCE|STATUTORY|OTHER") String category,
                             @NotBlank @Size(min = 2, max = 80) String ownerName, @Min(1) @Max(60) Integer repeatMonths, @NotNull LocalDate firstDueOn, UUID ownerPersonId) { }

    public record OwnerChange(@NotNull UUID personId) { }

    public record ItemView(UUID id, String title, String category, String ownerName, Integer repeatMonths, LocalDate nextDueOn, String status,
                           String standing, LocalDate lastDoneOn, String lastReference, int evidenceCount, UUID ownerPersonId, String ownerLinkedName) { }

    public record EvidenceCreate(@NotNull LocalDate doneOn, @Size(min = 2, max = 200) String reference, @Size(max = 1000) String note, LocalDate validUntil) { }

    public record EvidenceView(UUID id, LocalDate doneOn, String reference, String note, LocalDate validUntil, String recordedBy, OffsetDateTime recordedAt,
                           List<FileView> files) { }

    public record FileView(UUID id, String fileName, String contentType, int sizeBytes) { }

    @PostMapping("/campuses/{campusId}/compliance-items")
    @ResponseStatus(HttpStatus.CREATED)
    public ItemView create(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody ItemCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.COMPLIANCE_MANAGE, campusId);
            try {
                UUID id = jdbc.queryForObject("""
                    insert into compliance_item (tenant_id, campus_id, title, category, owner_name, repeat_months, next_due_on, created_by, owner_person_id)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), campusId, req.title().trim(), req.category(), req.ownerName().trim(),
                    req.repeatMonths(), req.firstDueOn(), ctx.actor().personId(), req.ownerPersonId());
                audit.write(jdbc, ctx, "compliance.item_added", "compliance_item", id.toString(), "SUCCESS", null, Map.of("category", req.category()));
                return items(jdbc, "i.id = ?", id).get(0);
            } catch (DataIntegrityViolationException e) {
                if (String.valueOf(e.getMostSpecificCause().getMessage()).contains("only staff")) {
                    throw new ApiException(HttpStatus.CONFLICT, "not_staff", "Only a member of staff can own a compliance item.");
                }
                throw new ApiException(HttpStatus.CONFLICT, "duplicate_item", "This campus already has an item with that title.");
            }
        });
    }

    @GetMapping("/campuses/{campusId}/compliance-items")
    public List<ItemView> list(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.COMPLIANCE_READ, campusId);
            return items(jdbc, "i.campus_id = ?", campusId);
        });
    }

    /** Staff who could own an item at this campus. */
    @GetMapping("/campuses/{campusId}/compliance-owners")
    public List<Map<String, Object>> owners(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.COMPLIANCE_MANAGE, campusId);
            return jdbc.queryForList("""
                select p.id as "personId", trim(p.given_name || ' ' || coalesce(p.family_name, '')) as name
                  from person p
                 where exists (select 1 from role_grant g where g.person_id = p.id and (g.valid_to is null or g.valid_to > now())
                                and (g.scope_level <> 'CAMPUS' or g.scope_id = ?))
                   and not exists (select 1 from student_enrollment e where e.student_person_id = p.id)
                 order by name limit 100
                """, campusId);
        });
    }

    /** Names the member of staff who owns an active item, so reminders reach them. */
    @PostMapping("/compliance-items/{id}/owner")
    public ItemView setOwner(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody OwnerChange req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.COMPLIANCE_MANAGE, itemCampus(jdbc, id));
            try {
                jdbc.update("update compliance_item set owner_person_id = ? where id = ?", req.personId(), id);
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "not_staff", "Only a member of staff can own an active compliance item.");
            }
            audit.write(jdbc, ctx, "compliance.owner_set", "compliance_item", id.toString(), "SUCCESS", null, Map.of("personId", req.personId().toString()));
            return items(jdbc, "i.id = ?", id).get(0);
        });
    }

    @PostMapping("/compliance-items/{id}/retire")
    public ItemView retire(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.COMPLIANCE_MANAGE, itemCampus(jdbc, id));
            if (jdbc.update("update compliance_item set status = 'RETIRED' where id = ? and status = 'ACTIVE'", id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_retired", "This item is already retired.");
            }
            audit.write(jdbc, ctx, "compliance.item_retired", "compliance_item", id.toString(), "SUCCESS", null, Map.of());
            return items(jdbc, "i.id = ?", id).get(0);
        });
    }

    @PostMapping("/compliance-items/{id}/evidence")
    @ResponseStatus(HttpStatus.CREATED)
    public ItemView record(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody EvidenceCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.COMPLIANCE_EVIDENCE, itemCampus(jdbc, id));
            Integer repeat = jdbc.queryForObject("select repeat_months from compliance_item where id = ?", Integer.class, id);
            LocalDate current = jdbc.query("select next_due_on from compliance_item where id = ?", (rs, i) -> rs.getObject(1, LocalDate.class), id).get(0);
            try {
                jdbc.update("""
                    insert into compliance_evidence (tenant_id, item_id, done_on, reference, note, valid_until, recorded_by) values (?, ?, ?, ?, ?, ?, ?)
                    """, ctx.tenant().value(), id, req.doneOn(), blank(req.reference()), blank(req.note()), req.validUntil(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("retired")) {
                    throw new ApiException(HttpStatus.CONFLICT, "item_retired", "This item is retired.");
                }
                throw ApiException.badRequest("invalid_evidence", "The date done cannot be in the future and the expiry cannot be before it.");
            }
            // The due date moves to the expiry if given, else by the repeat interval; a one-off item with neither is done.
            LocalDate proposed = req.validUntil() != null ? req.validUntil() : repeat != null ? req.doneOn().plusMonths(repeat) : null;
            if (proposed == null) {
                jdbc.update("update compliance_item set next_due_on = null where id = ?", id);
            } else if (current == null || proposed.isAfter(current)) {
                jdbc.update("update compliance_item set next_due_on = ? where id = ?", proposed, id);
            }
            audit.write(jdbc, ctx, "compliance.evidence_recorded", "compliance_item", id.toString(), "SUCCESS", null, Map.of());
            return items(jdbc, "i.id = ?", id).get(0);
        });
    }

    @GetMapping("/compliance-items/{id}/evidence")
    public List<EvidenceView> evidence(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.COMPLIANCE_READ, itemCampus(jdbc, id));
            Map<UUID, List<FileView>> files = new java.util.HashMap<>();
            jdbc.query("""
                select f.evidence_id, f.id, f.file_name, f.content_type, f.size_bytes
                  from compliance_evidence_file f join compliance_evidence e on e.tenant_id = f.tenant_id and e.id = f.evidence_id
                 where e.item_id = ? order by f.uploaded_at, f.id
                """, (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                    files.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>())
                        .add(new FileView(rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getInt(5)));
                }, id);
            return jdbc.query("""
                select e.id, e.done_on, e.reference, e.note, e.valid_until,
                       trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), e.recorded_at
                  from compliance_evidence e join person p on p.tenant_id = e.tenant_id and p.id = e.recorded_by
                 where e.item_id = ? order by e.done_on desc, e.recorded_at desc
                """, (rs, i) -> new EvidenceView(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getString(3), rs.getString(4),
                    rs.getObject(5, LocalDate.class), rs.getString(6), rs.getObject(7, OffsetDateTime.class),
                    files.getOrDefault(rs.getObject(1, UUID.class), List.of())), id);
        });
    }

    /** Keeps a PDF, PNG or JPEG (at most 5 MB, five per item of evidence) with an item of evidence. Files are permanent. */
    @PostMapping("/compliance-items/{id}/evidence/{evidenceId}/files")
    @ResponseStatus(HttpStatus.CREATED)
    public FileView attach(RequestContext ctx, @PathVariable UUID id, @PathVariable UUID evidenceId, @RequestPart("file") MultipartFile file) {
        UploadedFile up = UploadedFile.accept(file, scanner);
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.COMPLIANCE_EVIDENCE, itemCampus(jdbc, id));
            if (jdbc.queryForObject("select count(*) from compliance_evidence where id = ? and item_id = ?", Integer.class, evidenceId, id) == 0) {
                throw ApiException.notFound();
            }
            UUID fileId;
            AttachmentStore.Home stored = files.keep(jdbc, ctx, up.bytes());
            try {
                fileId = jdbc.queryForObject("""
                    insert into compliance_evidence_file (tenant_id, evidence_id, file_name, content_type, size_bytes, sha256, content, storage_key, uploaded_by)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), evidenceId, up.fileName(), up.contentType(), up.bytes().length, up.sha256(), stored.content(), stored.key(),
                    ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                files.forget(ctx, stored);
                throw new ApiException(HttpStatus.CONFLICT, "too_many_files", "An item of evidence can have at most 5 files.");
            }
            audit.write(jdbc, ctx, "compliance.file_added", "compliance_item", id.toString(), "SUCCESS", null,
                Map.of("evidenceId", evidenceId.toString(), "fileId", fileId.toString(), "contentType", up.contentType(), "bytes", up.bytes().length));
            return new FileView(fileId, up.fileName(), up.contentType(), up.bytes().length);
        });
    }

    /** Downloads a kept file. Always as an attachment, and every download is recorded. */
    @GetMapping("/compliance-items/{id}/evidence/{evidenceId}/files/{fileId}")
    public ResponseEntity<byte[]> download(RequestContext ctx, @PathVariable UUID id, @PathVariable UUID evidenceId, @PathVariable UUID fileId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.COMPLIANCE_READ, itemCampus(jdbc, id));
            List<Map<String, Object>> rows = jdbc.queryForList("""
                select f.file_name, f.content_type, f.content, f.storage_key, f.sha256 from compliance_evidence_file f
                  join compliance_evidence e on e.tenant_id = f.tenant_id and e.id = f.evidence_id
                 where f.id = ? and f.evidence_id = ? and e.item_id = ?
                """, fileId, evidenceId, id);
            if (rows.isEmpty()) {
                throw ApiException.notFound();
            }
            Map<String, Object> r = rows.get(0);
            audit.write(jdbc, ctx, "compliance.file_read", "compliance_item", id.toString(), "SUCCESS", null, Map.of("fileId", fileId.toString()));
            return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, UploadRules.contentDisposition((String) r.get("file_name")))
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.parseMediaType((String) r.get("content_type")))
                .body(files.read(ctx, r));
        });
    }

    public record CampusStanding(UUID campusId, String campusName, int overdue, int dueSoon, int current, int done, int retired) { }

    /** How every campus the person may see stands: counts of overdue, due soon, up to date, done and retired items. */
    @GetMapping("/compliance/overview")
    public List<CampusStanding> overview(RequestContext ctx) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            List<CampusStanding> out = new ArrayList<>();
            for (var campus : jdbc.query("select id, name from campus where status = 'ACTIVE' order by name",
                    (rs, i) -> Map.entry(rs.getObject(1, UUID.class), rs.getString(2)))) {
                if (!authz.check(jdbc, ctx, Permission.COMPLIANCE_READ, Resource.ordinary("compliance", null, access.campusPath(jdbc, ctx, campus.getKey()), null)).allowed()) {
                    continue;
                }
                List<ItemView> items = items(jdbc, "i.campus_id = ?", campus.getKey());
                out.add(new CampusStanding(campus.getKey(), campus.getValue(), count(items, "OVERDUE"), count(items, "DUE_SOON"),
                    count(items, "CURRENT"), count(items, "DONE"), count(items, "RETIRED")));
            }
            return out;
        });
    }

    /**
     * Everything an inspector asks for in one file: each item with its owner and standing, and every piece of evidence kept
     * for it, newest first. Items with no evidence still appear, so a gap is visible. The export is audited.
     */
    @GetMapping("/campuses/{campusId}/compliance-pack")
    public ResponseEntity<byte[]> pack(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.COMPLIANCE_READ, campusId);
            String campusName = jdbc.queryForObject("select name from campus where id = ?", String.class, campusId);
            StringBuilder csv = new StringBuilder(CsvCells.line(List.of("category", "item", "owner", "repeats_every_months", "next_due_on", "standing",
                "done_on", "reference", "note", "valid_until", "recorded_by", "recorded_at", "files")));
            int rows = 0;
            for (ItemView item : items(jdbc, "i.campus_id = ?", campusId)) {
                List<List<String>> evidence = jdbc.query("""
                    select e.done_on, e.reference, e.note, e.valid_until,
                           trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), e.recorded_at,
                           (select string_agg(f.file_name, '; ' order by f.uploaded_at, f.id) from compliance_evidence_file f where f.tenant_id = e.tenant_id and f.evidence_id = e.id)
                      from compliance_evidence e join person p on p.tenant_id = e.tenant_id and p.id = e.recorded_by
                     where e.item_id = ? order by e.done_on desc, e.recorded_at desc
                    """, (rs, i) -> List.of(str(rs.getObject(1, LocalDate.class)), nz(rs.getString(2)), nz(rs.getString(3)), str(rs.getObject(4, LocalDate.class)),
                        nz(rs.getString(5)), rs.getObject(6, OffsetDateTime.class).atZoneSameInstant(IST).toOffsetDateTime().toString(),
                        nz(rs.getString(7))), item.id());
                List<List<String>> lines = evidence.isEmpty() ? List.of(List.of("", "", "", "", "", "", "")) : evidence;
                for (List<String> e : lines) {
                    List<String> row = new ArrayList<>(List.of(CATEGORY_LABEL.getOrDefault(item.category(), item.category()), item.title(), item.ownerName(),
                        item.repeatMonths() == null ? "" : item.repeatMonths().toString(), str(item.nextDueOn()), item.standing()));
                    row.addAll(e);
                    csv.append(CsvCells.line(row));
                    rows++;
                }
            }
            audit.write(jdbc, ctx, "compliance.pack_exported", "campus", campusId.toString(), "SUCCESS", null, Map.of("rows", rows));
            return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"compliance-" + campusName.replaceAll("[^A-Za-z0-9]+", "-") + "-" + LocalDate.now(IST) + ".csv\"")
                .body(csv.toString().getBytes(StandardCharsets.UTF_8));
        });
    }

    // ---- helpers ---------------------------------------------------------------------------------------------

    private static final Map<String, String> CATEGORY_LABEL = Map.of("FIRE_SAFETY", "Fire safety", "HEALTH_SAFETY", "Health and safety",
        "PRIVACY", "Privacy", "SAFEGUARDING", "Safeguarding", "FINANCE", "Finance", "STATUTORY", "Statutory", "OTHER", "Other");

    private static int count(List<ItemView> items, String standing) {
        return (int) items.stream().filter(i -> standing.equals(i.standing())).count();
    }

    private static String str(LocalDate d) {
        return d == null ? "" : d.toString();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private UUID itemCampus(JdbcTemplate jdbc, UUID id) {
        return jdbc.query("select campus_id from compliance_item where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id)
            .stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private void require(JdbcTemplate jdbc, RequestContext ctx, Permission permission, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, permission, Resource.ordinary("compliance", null, access.campusPath(jdbc, ctx, campusId), null));
    }

    private List<ItemView> items(JdbcTemplate jdbc, String where, Object arg) {
        LocalDate today = LocalDate.now(IST);
        return jdbc.query("""
            select i.id, i.title, i.category, i.owner_name, i.repeat_months, i.next_due_on, i.status,
                   (select max(e.done_on) from compliance_evidence e where e.item_id = i.id),
                   (select e.reference from compliance_evidence e where e.item_id = i.id order by e.done_on desc, e.recorded_at desc limit 1),
                   (select count(*) from compliance_evidence e where e.item_id = i.id),
                   i.owner_person_id, (select trim(p.given_name || ' ' || coalesce(p.family_name, '')) from person p where p.id = i.owner_person_id)
              from compliance_item i
             where """ + " " + where + " order by i.status, i.next_due_on nulls last, i.title", (rs, n) -> {
            LocalDate due = rs.getObject(6, LocalDate.class);
            String status = rs.getString(7);
            String standing = "RETIRED".equals(status) ? "RETIRED" : due == null ? "DONE" : due.isBefore(today) ? "OVERDUE"
                : !due.isAfter(today.plusDays(SOON_DAYS)) ? "DUE_SOON" : "CURRENT";
            return new ItemView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), (Integer) rs.getObject(5), due, status,
                standing, rs.getObject(8, LocalDate.class), rs.getString(9), rs.getInt(10), rs.getObject(11, UUID.class), rs.getString(12));
        }, arg);
    }
}
