package com.schoomano.api;

import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.http.ResponseEntity;
import com.schoomano.platform.UploadedFile;
import com.schoomano.platform.FileScanner;
import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * B159 / M16 staff contracts and the exit workflow. HR reads and the office (HR_MANAGE) writes. A new contract closes the one
 * that was running; leaving needs four clearances before the profile is marked as left.
 */
@RestController
@RequestMapping("/api/v1")
public class StaffExitController {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final List<String> ITEMS = List.of("HAND_OVER", "ASSETS_RETURNED", "FINANCE_CLEARED", "ACCESS_REMOVED");

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;
    private final AttachmentStore files;
    private final FileScanner scanner;

    public StaffExitController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access, AttachmentStore files, FileScanner scanner) {
        this.files = files;
        this.scanner = scanner;
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record ContractCreate(@NotNull @Pattern(regexp = "PERMANENT|FIXED_TERM|PROBATION|CONSULTANT") String kind, @NotNull LocalDate startsOn,
                                 LocalDate endsOn, @Size(max = 500) String notes) { }

    public record ContractClose(@NotNull LocalDate closedOn) { }

    public record ContractView(UUID id, String kind, LocalDate startsOn, LocalDate endsOn, String notes, String status, LocalDate closedOn) { }

    public record ExitStart(@NotNull LocalDate lastDay, @NotBlank @Size(min = 3, max = 300) String reason) { }

    public record Clearance(@NotNull @Pattern(regexp = "HAND_OVER|ASSETS_RETURNED|FINANCE_CLEARED|ACCESS_REMOVED") String item, @Size(max = 300) String note) { }

    public record ItemView(String item, String doneBy, OffsetDateTime doneAt, String note) { }

    public record ExitView(UUID id, UUID personId, LocalDate lastDay, String reason, String status, List<ItemView> done, List<String> remaining) { }

    // ---- contracts -------------------------------------------------------------------------------------------

    @PostMapping("/campuses/{campusId}/staff/{personId}/contracts")
    @ResponseStatus(HttpStatus.CREATED)
    public List<ContractView> addContract(RequestContext ctx, @PathVariable UUID campusId, @PathVariable UUID personId, @Valid @RequestBody ContractCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, campusId, personId);
            requireStaff(jdbc, campusId, personId);
            if (!"PERMANENT".equals(req.kind()) && req.endsOn() == null) {
                throw ApiException.badRequest("end_needed", "A contract that is not permanent needs an end date.");
            }
            if (req.endsOn() != null && req.endsOn().isBefore(req.startsOn())) {
                throw ApiException.badRequest("end_before_start", "The contract cannot end before it starts.");
            }
            try {
                jdbc.update("""
                    update staff_contract set status = 'ENDED', closed_on = greatest(starts_on, ?::date - 1)
                     where person_id = ? and status = 'RUNNING'
                    """, req.startsOn(), personId);
                jdbc.update("insert into staff_contract (tenant_id, person_id, kind, starts_on, ends_on, notes, recorded_by) values (?, ?, ?, ?, ?, ?, ?)",
                    ctx.tenant().value(), personId, req.kind(), req.startsOn(), req.endsOn(),
                    req.notes() == null || req.notes().isBlank() ? null : req.notes().trim(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "contract_rejected", "This contract cannot be recorded: the staff member may have left.");
            }
            audit.write(jdbc, ctx, "hr.contract_added", "staff_profile", personId.toString(), "SUCCESS", null, Map.of("kind", req.kind()));
            return contracts(jdbc, personId);
        });
    }

    @GetMapping("/campuses/{campusId}/staff/{personId}/contracts")
    public List<ContractView> contractList(RequestContext ctx, @PathVariable UUID campusId, @PathVariable UUID personId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            read(jdbc, ctx, campusId, personId);
            requireStaff(jdbc, campusId, personId);
            return contracts(jdbc, personId);
        });
    }

    @PostMapping("/contracts/{id}/close")
    public List<ContractView> closeContract(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody ContractClose req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Object[] c = jdbc.query("select c.person_id, p.campus_id from staff_contract c join staff_profile p on p.tenant_id = c.tenant_id and p.person_id = c.person_id where c.id = ?",
                (rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}, id).stream().findFirst().orElseThrow(ApiException::notFound);
            manage(jdbc, ctx, (UUID) c[1], (UUID) c[0]);
            try {
                if (jdbc.update("update staff_contract set status = 'ENDED', closed_on = ? where id = ? and status = 'RUNNING'", req.closedOn(), id) == 0) {
                    throw new ApiException(HttpStatus.CONFLICT, "already_closed", "This contract is already closed.");
                }
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("bad_date", "A contract cannot close before it starts.");
            }
            audit.write(jdbc, ctx, "hr.contract_closed", "staff_profile", c[0].toString(), "SUCCESS", null, Map.of());
            return contracts(jdbc, (UUID) c[0]);
        });
    }

    // ---- leaving ---------------------------------------------------------------------------------------------

    @PostMapping("/campuses/{campusId}/staff/{personId}/exit")
    @ResponseStatus(HttpStatus.CREATED)
    public ExitView startExit(RequestContext ctx, @PathVariable UUID campusId, @PathVariable UUID personId, @Valid @RequestBody ExitStart req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, campusId, personId);
            requireStaff(jdbc, campusId, personId);
            LocalDate joined = jdbc.queryForObject("select joined_on from staff_profile where person_id = ?", LocalDate.class, personId);
            if (req.lastDay().isBefore(joined)) {
                throw ApiException.badRequest("before_joining", "The last day cannot be before the day this person joined.");
            }
            UUID id;
            try {
                id = jdbc.queryForObject("insert into staff_exit (tenant_id, person_id, last_day, reason, started_by) values (?, ?, ?, ?, ?) returning id",
                    UUID.class, ctx.tenant().value(), personId, req.lastDay(), req.reason().trim(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "exit_open", "An exit is already open for this person, or they have left.");
            }
            audit.write(jdbc, ctx, "hr.exit_started", "staff_profile", personId.toString(), "SUCCESS", null, Map.of("lastDay", req.lastDay().toString()));
            return exit(jdbc, id);
        });
    }

    @GetMapping("/campuses/{campusId}/staff/{personId}/exit")
    public ExitView currentExit(RequestContext ctx, @PathVariable UUID campusId, @PathVariable UUID personId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            read(jdbc, ctx, campusId, personId);
            requireStaff(jdbc, campusId, personId);
            UUID id = jdbc.query("select id from staff_exit where person_id = ? order by started_at desc limit 1", (rs, i) -> rs.getObject(1, UUID.class), personId)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            return exit(jdbc, id);
        });
    }

    @PostMapping("/staff-exits/{id}/clear")
    public ExitView clear(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody Clearance req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Object[] x = open(jdbc, ctx, id);
            try {
                jdbc.update("insert into staff_exit_item (tenant_id, exit_id, item, done_by, note) values (?, ?, ?, ?, ?)",
                    ctx.tenant().value(), id, req.item(), ctx.actor().personId(), req.note() == null || req.note().isBlank() ? null : req.note().trim());
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "already_cleared", "That clearance is already recorded.");
            }
            audit.write(jdbc, ctx, "hr.exit_cleared", "staff_profile", x[0].toString(), "SUCCESS", null, Map.of("item", req.item()));
            return exit(jdbc, id);
        });
    }

    /** Completing marks the person as left on their last day and closes the contract that was running. */
    @PostMapping("/staff-exits/{id}/complete")
    public ExitView complete(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Object[] x = open(jdbc, ctx, id);
            LocalDate lastDay = (LocalDate) x[1];
            if (lastDay.isAfter(LocalDate.now(IST))) {
                throw new ApiException(HttpStatus.CONFLICT, "too_early", "The last day has not come yet.");
            }
            try {
                jdbc.update("update staff_exit set status = 'COMPLETED', closed_by = ?, closed_at = now() where id = ?", ctx.actor().personId(), id);
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "not_cleared", "Every clearance must be done first.");
            }
            jdbc.update("update staff_profile set status = 'LEFT', left_on = ? where person_id = ?", lastDay, x[0]);
            jdbc.update("update staff_contract set status = 'ENDED', closed_on = greatest(starts_on, ?::date) where person_id = ? and status = 'RUNNING'", lastDay, x[0]);
            audit.write(jdbc, ctx, "hr.exit_completed", "staff_profile", x[0].toString(), "SUCCESS", null, Map.of("lastDay", lastDay.toString()));
            return exit(jdbc, id);
        });
    }

    @PostMapping("/staff-exits/{id}/withdraw")
    public ExitView withdraw(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Object[] x = open(jdbc, ctx, id);
            jdbc.update("update staff_exit set status = 'WITHDRAWN', closed_by = ?, closed_at = now() where id = ?", ctx.actor().personId(), id);
            audit.write(jdbc, ctx, "hr.exit_withdrawn", "staff_profile", x[0].toString(), "SUCCESS", null, Map.of());
            return exit(jdbc, id);
        });
    }

    // ---- helpers ---------------------------------------------------------------------------------------------

    /** Loads an open exit as {personId, lastDay} after checking the caller may manage that person's campus. */
    private Object[] open(JdbcTemplate jdbc, RequestContext ctx, UUID id) {
        Object[] x = jdbc.query("""
            select e.person_id, e.last_day, e.status, p.campus_id from staff_exit e
              join staff_profile p on p.tenant_id = e.tenant_id and p.person_id = e.person_id where e.id = ?
            """, (rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getString(3), rs.getObject(4, UUID.class)}, id)
            .stream().findFirst().orElseThrow(ApiException::notFound);
        manage(jdbc, ctx, (UUID) x[3], (UUID) x[0]);
        if (!"OPEN".equals(x[2])) {
            throw new ApiException(HttpStatus.CONFLICT, "exit_closed", "This exit is already closed.");
        }
        return x;
    }

    private ExitView exit(JdbcTemplate jdbc, UUID id) {
        List<ItemView> done = jdbc.query("""
            select i.item, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), i.done_at, i.note
              from staff_exit_item i left join person p on p.tenant_id = i.tenant_id and p.id = i.done_by where i.exit_id = ? order by i.done_at
            """, (rs, i) -> new ItemView(rs.getString(1), rs.getString(2), rs.getObject(3, OffsetDateTime.class), rs.getString(4)), id);
        List<String> remaining = ITEMS.stream().filter(it -> done.stream().noneMatch(d -> d.item().equals(it))).toList();
        return jdbc.queryForObject("select id, person_id, last_day, reason, status from staff_exit where id = ?",
            (rs, i) -> new ExitView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, LocalDate.class), rs.getString(4), rs.getString(5), done, remaining), id);
    }

    private List<ContractView> contracts(JdbcTemplate jdbc, UUID personId) {
        return jdbc.query("select id, kind, starts_on, ends_on, notes, status, closed_on from staff_contract where person_id = ? order by starts_on desc, recorded_at desc",
            (rs, i) -> new ContractView(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, LocalDate.class), rs.getObject(4, LocalDate.class),
                rs.getString(5), rs.getString(6), rs.getObject(7, LocalDate.class)), personId);
    }

    private void requireStaff(JdbcTemplate jdbc, UUID campusId, UUID personId) {
        if (jdbc.queryForObject("select count(*) from staff_profile where person_id = ? and campus_id = ?", Integer.class, personId, campusId) == 0) {
            throw ApiException.notFound();
        }
    }

    private void manage(JdbcTemplate jdbc, RequestContext ctx, UUID campusId, UUID personId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.HR_MANAGE, Resource.ordinary("staff_profile", personId, access.campusPath(jdbc, ctx, campusId), null));
    }

    private void read(JdbcTemplate jdbc, RequestContext ctx, UUID campusId, UUID personId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.HR_READ, Resource.ordinary("staff_profile", personId, access.campusPath(jdbc, ctx, campusId), null));
    }

    // ---- contract documents ----------------------------------------------------------------------------------

    private Object[] contractOwner(JdbcTemplate jdbc, UUID id) {
        return jdbc.query("select c.person_id, p.campus_id from staff_contract c join staff_profile p on p.tenant_id = c.tenant_id and p.person_id = c.person_id where c.id = ?",
            (rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}, id).stream().findFirst().orElseThrow(ApiException::notFound);
    }

    @PostMapping("/contracts/{id}/files")
    @ResponseStatus(HttpStatus.CREATED)
    public List<AttachmentStore.FileView> addContractFile(RequestContext ctx, @PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        UploadedFile up = UploadedFile.accept(file, scanner);
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Object[] c = contractOwner(jdbc, id);
            manage(jdbc, ctx, (UUID) c[1], (UUID) c[0]);
            files.add(jdbc, ctx, "STAFF_CONTRACT", id, up);
            return files.list(jdbc, "STAFF_CONTRACT", id);
        });
    }

    @GetMapping("/contracts/{id}/files")
    public List<AttachmentStore.FileView> contractFiles(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Object[] c = contractOwner(jdbc, id);
            read(jdbc, ctx, (UUID) c[1], (UUID) c[0]);
            return files.list(jdbc, "STAFF_CONTRACT", id);
        });
    }

    @GetMapping("/contracts/{id}/files/{fileId}")
    public ResponseEntity<byte[]> contractFile(RequestContext ctx, @PathVariable UUID id, @PathVariable UUID fileId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Object[] c = contractOwner(jdbc, id);
            read(jdbc, ctx, (UUID) c[1], (UUID) c[0]);
            return files.download(jdbc, ctx, "STAFF_CONTRACT", id, fileId);
        });
    }

    // ---- the staff record, also after the person has left (B172) ------------------------------------------------

    public record ProfileEdit(@NotBlank @Size(min = 2, max = 80) String designation, @Size(max = 80) String department,
                              @NotNull @Pattern(regexp = "FULL_TIME|PART_TIME|CONTRACT") String employmentType, @NotBlank @Size(min = 3, max = 200) String reason) { }

    /** Corrects designation, department and kind of employment. Allowed after the person has left, because records are corrected years later; the reason is kept. */
    @PutMapping("/campuses/{campusId}/staff/{personId}/profile")
    public Map<String, Object> editProfile(RequestContext ctx, @PathVariable UUID campusId, @PathVariable UUID personId, @Valid @RequestBody ProfileEdit req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            authz.requireOrNotFound(jdbc, ctx, Permission.HR_MANAGE, Resource.ordinary("staff", null, access.campusPath(jdbc, ctx, campusId), null));
            List<Map<String, Object>> before = jdbc.queryForList("select designation, department, employment_type, status from staff_profile where person_id = ? and campus_id = ?", personId, campusId);
            if (before.isEmpty()) {
                throw ApiException.notFound();
            }
            String dept = req.department() == null || req.department().isBlank() ? null : req.department().trim();
            jdbc.update("update staff_profile set designation = ?, department = ?, employment_type = ? where person_id = ? and campus_id = ?",
                req.designation().trim(), dept, req.employmentType(), personId, campusId);
            Map<String, Object> was = before.get(0);
            audit.write(jdbc, ctx, "staff.profile_edited", "staff_profile", personId.toString(), "SUCCESS", req.reason().trim(),
                Map.of("wasDesignation", String.valueOf(was.get("designation")), "wasDepartment", String.valueOf(was.get("department")),
                    "wasEmploymentType", String.valueOf(was.get("employment_type")), "status", String.valueOf(was.get("status"))));
            return Map.<String, Object>of("designation", req.designation().trim(), "department", dept == null ? "" : dept, "employmentType", req.employmentType());
        });
    }
}
