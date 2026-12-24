package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.FileScanner;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.TenantTx;
import com.schoomano.platform.UploadedFile;
import com.schoomano.domain.documents.UploadRules;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * M21 facilities. Staff book the campus's rooms for a purpose (two bookings can never overlap, enforced in the
 * database) and report maintenance problems; the campus office moves a problem OPEN, IN_PROGRESS, RESOLVED with a note.
 * Rooms themselves are the timetable's rooms.
 */
@RestController
@RequestMapping("/api/v1")
public class FacilityController {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AttachmentStore files;
    private final AcademicAccess access;

    private final FileScanner scanner;

    public FacilityController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access, FileScanner scanner, AttachmentStore files) {
        this.files = files;
        this.scanner = scanner;
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record BookingCreate(@NotBlank @Size(min = 2, max = 200) String purpose, @NotNull OffsetDateTime startsAt, @NotNull OffsetDateTime endsAt) { }

    public record BookingView(UUID id, UUID roomId, String roomName, String purpose, OffsetDateTime startsAt, OffsetDateTime endsAt,
                              String bookedBy, boolean mine, String status, UUID seriesId, String decisionNote) { }

    public record ApprovalSetting(boolean required) { }

    public record Decision(@Size(max = 300) String note) { }

    public record Decided(int decided) { }

    /** The first booking plus how many weeks it repeats for, counting the first (2 to 12). */
    public record RecurringBookingCreate(@NotBlank @Size(min = 2, max = 200) String purpose, @NotNull OffsetDateTime startsAt,
                                         @NotNull OffsetDateTime endsAt, @Min(2) @Max(12) int weeks) { }

    public record EquipmentRequest(@NotBlank @Size(min = 2, max = 60) String item, @Min(1) @Max(999) int quantity) { }

    public record EquipmentLine(UUID id, UUID roomId, String item, int quantity) { }

    public record SeriesView(UUID seriesId, List<BookingView> bookings) { }

    public record SeriesCancelled(int cancelled) { }

    public record IssueCreate(UUID roomId, @NotBlank @Size(min = 3, max = 120) String title, @Size(max = 2000) String description,
                              @NotNull @Pattern(regexp = "LOW|NORMAL|URGENT") String priority) { }

    public record IssueView(UUID id, UUID roomId, String roomName, String title, String description, String priority, String status,
                            String reportedBy, OffsetDateTime reportedAt, String resolution, OffsetDateTime resolvedAt,
                            UUID assignedToId, String assignedTo, UUID reportedById, List<PhotoView> photos) { }

    public record PlanRequest(@NotBlank @Size(min = 3, max = 120) String title, @Size(max = 2000) String description, UUID roomId,
                              @NotNull @Pattern(regexp = "LOW|NORMAL|URGENT") String priority,
                              @Min(7) @Max(366) int everyDays, @NotNull LocalDate firstDue) { }

    public record PlanView(UUID id, String title, String description, UUID roomId, String roomName, String priority, int everyDays,
                           LocalDate nextDue, boolean active, String by) { }

    public record PhotoView(UUID id, String fileName) { }

    public record Assignee(UUID personId, String name, String designation) { }

    /** A missing person clears the assignment. */
    public record Assign(UUID personId) { }

    public record Resolution(@NotBlank @Size(min = 2, max = 1000) String resolution) { }

    // ---- bookings --------------------------------------------------------------------------------------------

    @PostMapping("/rooms/{roomId}/bookings")
    @ResponseStatus(HttpStatus.CREATED)
    public BookingView book(RequestContext ctx, @PathVariable UUID roomId, @Valid @RequestBody BookingCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = jdbc.query("select campus_id from room where id = ?", (rs, i) -> rs.getObject(1, UUID.class), roomId)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            require(jdbc, ctx, Permission.FACILITY_REQUEST, campusId);
            try {
                UUID id = jdbc.queryForObject("""
                    insert into room_booking (tenant_id, room_id, booked_by, purpose, starts_at, ends_at, status) values (?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), roomId, ctx.actor().personId(), req.purpose().trim(), req.startsAt(), req.endsAt(),
                    initialStatus(jdbc, ctx, roomId, campusId));
                audit.write(jdbc, ctx, "facility.room_booked", "room", roomId.toString(), "SUCCESS", null, Map.of("bookingId", id.toString()));
                return bookings(jdbc, ctx, "b.id = ?", id).get(0);
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("already booked")) {
                    throw new ApiException(HttpStatus.CONFLICT, "room_booked", "That room is already booked for part of that time.");
                }
                if (m.contains("retired")) {
                    throw new ApiException(HttpStatus.CONFLICT, "room_retired", "That room is no longer in use.");
                }
                throw ApiException.badRequest("invalid_time", "Bookings must start in the future, end after they start, and last at most 12 hours.");
            }
        });
    }

    /** Books the same slot every week. Either every week is booked or none is, and a clash names the date that failed. */
    @PostMapping("/rooms/{roomId}/bookings/recurring")
    @ResponseStatus(HttpStatus.CREATED)
    public SeriesView bookWeekly(RequestContext ctx, @PathVariable UUID roomId, @Valid @RequestBody RecurringBookingCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = jdbc.query("select campus_id from room where id = ?", (rs, i) -> rs.getObject(1, UUID.class), roomId)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            require(jdbc, ctx, Permission.FACILITY_REQUEST, campusId);
            UUID series = UUID.randomUUID();
            String initial = initialStatus(jdbc, ctx, roomId, campusId);
            for (int week = 0; week < req.weeks(); week++) {
                OffsetDateTime starts = req.startsAt().atZoneSameInstant(IST).plusWeeks(week).toOffsetDateTime();
                OffsetDateTime ends = req.endsAt().atZoneSameInstant(IST).plusWeeks(week).toOffsetDateTime();
                try {
                    jdbc.update("""
                        insert into room_booking (tenant_id, room_id, booked_by, purpose, starts_at, ends_at, series_id, status) values (?, ?, ?, ?, ?, ?, ?, ?)
                        """, ctx.tenant().value(), roomId, ctx.actor().personId(), req.purpose().trim(), starts, ends, series, initial);
                } catch (DataIntegrityViolationException e) {
                    String m = String.valueOf(e.getMostSpecificCause().getMessage());
                    String day = starts.atZoneSameInstant(IST).toLocalDate().toString();
                    if (m.contains("already booked")) {
                        throw new ApiException(HttpStatus.CONFLICT, "room_booked", "The room is already booked for part of that time on " + day + ". Nothing was booked.");
                    }
                    if (m.contains("retired")) {
                        throw new ApiException(HttpStatus.CONFLICT, "room_retired", "That room is no longer in use.");
                    }
                    throw ApiException.badRequest("invalid_time", "Bookings must start in the future, end after they start, and last at most 12 hours.");
                }
            }
            audit.write(jdbc, ctx, "facility.room_booked_weekly", "room", roomId.toString(), "SUCCESS", null,
                Map.of("seriesId", series.toString(), "weeks", String.valueOf(req.weeks())));
            return new SeriesView(series, bookings(jdbc, ctx, "b.series_id = ?", series));
        });
    }

    /** Cancels the weeks that have not started yet. The person who booked, or a facility manager, may do it. */
    @PostMapping("/booking-series/{seriesId}/cancel")
    public SeriesCancelled cancelSeries(RequestContext ctx, @PathVariable UUID seriesId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Map<String, Object> row = jdbc.queryForList("""
                select r.campus_id, b.booked_by from room_booking b join room r on r.tenant_id = b.tenant_id and r.id = b.room_id
                 where b.series_id = ? limit 1
                """, seriesId).stream().findFirst().orElseThrow(ApiException::notFound);
            UUID campusId = (UUID) row.get("campus_id");
            boolean mine = ctx.actor().personId().equals(row.get("booked_by"));
            require(jdbc, ctx, mine ? Permission.FACILITY_REQUEST : Permission.FACILITY_MANAGE, campusId);
            int n = jdbc.update("update room_booking set status = 'CANCELLED' where series_id = ? and status in ('BOOKED','PENDING') and starts_at > now()", seriesId);
            if (n == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_cancelled", "There are no upcoming bookings left in this series.");
            }
            audit.write(jdbc, ctx, "facility.series_cancelled", "room_booking", seriesId.toString(), "SUCCESS", null, Map.of("cancelled", String.valueOf(n)));
            return new SeriesCancelled(n);
        });
    }

    @GetMapping("/campuses/{campusId}/bookings")
    public List<BookingView> bookings(RequestContext ctx, @PathVariable UUID campusId,
                                      @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.FACILITY_READ, campusId);
            LocalDate start = from != null ? from : LocalDate.now(IST);
            LocalDate end = to != null ? to : start.plusDays(14);
            if (end.isBefore(start) || end.isAfter(start.plusDays(92))) {
                throw ApiException.badRequest("invalid_range", "Choose a range of up to three months.");
            }
            return bookings(jdbc, ctx, "r.campus_id = ? and b.status in ('BOOKED','PENDING') and b.starts_at >= ? and b.starts_at < ?",
                campusId, start.atStartOfDay(IST).toOffsetDateTime(), end.plusDays(1).atStartOfDay(IST).toOffsetDateTime());
        });
    }

    @PostMapping("/bookings/{id}/cancel")
    public BookingView cancel(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Map<String, Object> row = jdbc.queryForList("""
                select r.campus_id, b.booked_by from room_booking b join room r on r.tenant_id = b.tenant_id and r.id = b.room_id where b.id = ?
                """, id).stream().findFirst().orElseThrow(ApiException::notFound);
            UUID campusId = (UUID) row.get("campus_id");
            boolean mine = ctx.actor().personId().equals(row.get("booked_by"));
            require(jdbc, ctx, mine ? Permission.FACILITY_REQUEST : Permission.FACILITY_MANAGE, campusId);
            if (jdbc.update("update room_booking set status = 'CANCELLED' where id = ? and status in ('BOOKED','PENDING')", id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_cancelled", "This booking is already cancelled.");
            }
            audit.write(jdbc, ctx, "facility.booking_cancelled", "room_booking", id.toString(), "SUCCESS", null, Map.of());
            return bookings(jdbc, ctx, "b.id = ?", id).get(0);
        });
    }

    // ---- booking approval ------------------------------------------------------------------------------------

    /** Rooms on the campus whose bookings wait for a manager. */
    @GetMapping("/campuses/{campusId}/room-approval")
    public List<UUID> approvalRooms(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.FACILITY_READ, campusId);
            return jdbc.query("select a.room_id from room_approval_rule a join room r on r.tenant_id = a.tenant_id and r.id = a.room_id where r.campus_id = ?",
                (rs, i) -> rs.getObject(1, UUID.class), campusId);
        });
    }

    @PutMapping("/rooms/{roomId}/approval")
    public ApprovalSetting setApproval(RequestContext ctx, @PathVariable UUID roomId, @Valid @RequestBody ApprovalSetting req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = jdbc.query("select campus_id from room where id = ?", (rs, i) -> rs.getObject(1, UUID.class), roomId)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            require(jdbc, ctx, Permission.FACILITY_MANAGE, campusId);
            if (req.required()) {
                jdbc.update("insert into room_approval_rule (tenant_id, room_id, created_by) values (?, ?, ?) on conflict do nothing",
                    ctx.tenant().value(), roomId, ctx.actor().personId());
            } else {
                jdbc.update("delete from room_approval_rule where room_id = ?", roomId);
            }
            audit.write(jdbc, ctx, "facility.room_approval_set", "room", roomId.toString(), "SUCCESS", null, Map.of("required", String.valueOf(req.required())));
            return req;
        });
    }

    @PostMapping("/bookings/{id}/approve")
    public BookingView approve(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody(required = false) Decision req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireDecider(jdbc, ctx, "b.id = ?", id);
            tellBooker(jdbc, ctx, decide(jdbc, ctx, "b.id = ?", id, "BOOKED", req), "BOOKED", req);
            audit.write(jdbc, ctx, "facility.booking_approved", "room_booking", id.toString(), "SUCCESS", null, Map.of());
            return bookings(jdbc, ctx, "b.id = ?", id).get(0);
        });
    }

    @PostMapping("/bookings/{id}/reject")
    public BookingView reject(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody(required = false) Decision req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireDecider(jdbc, ctx, "b.id = ?", id);
            tellBooker(jdbc, ctx, decide(jdbc, ctx, "b.id = ?", id, "REJECTED", req), "REJECTED", req);
            audit.write(jdbc, ctx, "facility.booking_rejected", "room_booking", id.toString(), "SUCCESS", null, Map.of());
            return bookings(jdbc, ctx, "b.id = ?", id).get(0);
        });
    }

    /** Decides every waiting week of a series in one go; if one week cannot be approved none is. */
    @PostMapping("/booking-series/{seriesId}/approve")
    public Decided approveSeries(RequestContext ctx, @PathVariable UUID seriesId, @Valid @RequestBody(required = false) Decision req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireDecider(jdbc, ctx, "b.series_id = ?", seriesId);
            List<UUID> done = decide(jdbc, ctx, "b.series_id = ?", seriesId, "BOOKED", req);
            tellBooker(jdbc, ctx, done, "BOOKED", req);
            int n = done.size();
            audit.write(jdbc, ctx, "facility.series_approved", "room_booking", seriesId.toString(), "SUCCESS", null, Map.of("approved", String.valueOf(n)));
            return new Decided(n);
        });
    }

    @PostMapping("/booking-series/{seriesId}/reject")
    public Decided rejectSeries(RequestContext ctx, @PathVariable UUID seriesId, @Valid @RequestBody(required = false) Decision req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireDecider(jdbc, ctx, "b.series_id = ?", seriesId);
            List<UUID> done = decide(jdbc, ctx, "b.series_id = ?", seriesId, "REJECTED", req);
            tellBooker(jdbc, ctx, done, "REJECTED", req);
            int n = done.size();
            audit.write(jdbc, ctx, "facility.series_rejected", "room_booking", seriesId.toString(), "SUCCESS", null, Map.of("rejected", String.valueOf(n)));
            return new Decided(n);
        });
    }

    private void requireDecider(JdbcTemplate jdbc, RequestContext ctx, String where, UUID id) {
        UUID campusId = jdbc.query("select r.campus_id from room_booking b join room r on r.tenant_id = b.tenant_id and r.id = b.room_id where " + where + " limit 1",
            (rs, i) -> rs.getObject(1, UUID.class), id).stream().findFirst().orElseThrow(ApiException::notFound);
        require(jdbc, ctx, Permission.FACILITY_MANAGE, campusId);
    }

    private List<UUID> decide(JdbcTemplate jdbc, RequestContext ctx, String where, UUID id, String outcome, Decision req) {
        String note = req == null || req.note() == null || req.note().isBlank() ? null : req.note().trim();
        List<UUID> waiting = jdbc.query("select b.id from room_booking b where " + where + " and b.status = 'PENDING' order by b.starts_at",
            (rs, i) -> rs.getObject(1, UUID.class), id);
        if (waiting.isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT, "not_pending", "Nothing is waiting for a decision here.");
        }
        for (UUID b : waiting) {
            try {
                jdbc.update("update room_booking set status = ?, decided_by = ?, decided_at = now(), decision_note = ? where id = ? and status = 'PENDING'",
                    outcome, ctx.actor().personId(), note, b);
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("already booked")) {
                    throw new ApiException(HttpStatus.CONFLICT, "room_booked", "The room has since been booked for part of that time. Nothing was approved.");
                }
                throw new ApiException(HttpStatus.CONFLICT, "booking_started", "That booking has already started, so it cannot be approved.");
            }
        }
        return waiting;
    }

    /** One notice to whoever asked, for a single booking or a whole series. The office is not told about its own decision. */
    private void tellBooker(JdbcTemplate jdbc, RequestContext ctx, List<UUID> decided, String outcome, Decision req) {
        Map<String, Object> row = jdbc.queryForMap("""
            select r.campus_id, b.booked_by, b.purpose, r.name, b.starts_at from room_booking b join room r on r.tenant_id = b.tenant_id and r.id = b.room_id
             where b.id = ? order by b.starts_at
            """, decided.get(0));
        UUID person = (UUID) row.get("booked_by");
        if (person.equals(ctx.actor().personId())) {
            return;
        }
        String what = decided.size() > 1 ? decided.size() + " weekly bookings of " + row.get("name") : row.get("name") + " on " + formatIst(((java.sql.Timestamp) row.get("starts_at")).toInstant().atOffset(java.time.ZoneOffset.UTC));
        boolean yes = "BOOKED".equals(outcome);
        String note = req == null || req.note() == null || req.note().isBlank() ? "" : " Note: " + req.note().trim();
        jdbc.queryForObject("select notice_tell_staff('OPERATIONS', ?, ?, ?, ?::uuid[], null)", Integer.class, row.get("campus_id"),
            (yes ? "Booking approved: " : "Booking not approved: ") + row.get("purpose"),
            (yes ? "Approved: " : "Not approved: ") + what + "." + note, "{" + person + "}");
    }

    private static String formatIst(OffsetDateTime t) {
        return t.atZoneSameInstant(IST).format(java.time.format.DateTimeFormatter.ofPattern("d MMM, h:mm a"));
    }

    /** A booking of a room that needs approval waits, unless the person can manage facilities. */
    private String initialStatus(JdbcTemplate jdbc, RequestContext ctx, UUID roomId, UUID campusId) {
        boolean needs = Boolean.TRUE.equals(jdbc.queryForObject("select exists (select 1 from room_approval_rule where room_id = ?)", Boolean.class, roomId));
        if (!needs) {
            return "BOOKED";
        }
        boolean manager = authz.check(jdbc, ctx, Permission.FACILITY_MANAGE, Resource.ordinary("facility", null, access.campusPath(jdbc, ctx, campusId), null)).allowed();
        return manager ? "BOOKED" : "PENDING";
    }

    // ---- room equipment --------------------------------------------------------------------------------------

    @GetMapping("/campuses/{campusId}/room-equipment")
    public List<EquipmentLine> equipment(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.FACILITY_READ, campusId);
            return jdbc.query("""
                select e.id, e.room_id, e.item, e.quantity from room_equipment e join room r on r.tenant_id = e.tenant_id and r.id = e.room_id
                 where r.campus_id = ? order by r.name, lower(e.item)
                """, (rs, i) -> new EquipmentLine(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getInt(4)), campusId);
        });
    }

    /** Adds an item to a room, or changes its count when the room already has it. */
    @PutMapping("/rooms/{roomId}/equipment")
    public EquipmentLine setEquipment(RequestContext ctx, @PathVariable UUID roomId, @Valid @RequestBody EquipmentRequest req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = jdbc.query("select campus_id from room where id = ?", (rs, i) -> rs.getObject(1, UUID.class), roomId)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            require(jdbc, ctx, Permission.FACILITY_MANAGE, campusId);
            String item = req.item().trim();
            try {
                List<UUID> have = jdbc.query("select id from room_equipment where room_id = ? and lower(btrim(item)) = lower(?)",
                    (rs, i) -> rs.getObject(1, UUID.class), roomId, item);
                UUID id;
                if (have.isEmpty()) {
                    id = jdbc.queryForObject("""
                        insert into room_equipment (tenant_id, room_id, item, quantity, created_by) values (?, ?, ?, ?, ?) returning id
                        """, UUID.class, ctx.tenant().value(), roomId, item, req.quantity(), ctx.actor().personId());
                } else {
                    id = have.get(0);
                    jdbc.update("update room_equipment set quantity = ? where id = ?", req.quantity(), id);
                }
                audit.write(jdbc, ctx, "facility.equipment_set", "room", roomId.toString(), "SUCCESS", null,
                    Map.of("item", item, "quantity", String.valueOf(req.quantity())));
                return new EquipmentLine(id, roomId, jdbc.queryForObject("select item from room_equipment where id = ?", String.class, id), req.quantity());
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "room_retired", "That room is no longer in use.");
            }
        });
    }

    @DeleteMapping("/room-equipment/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeEquipment(RequestContext ctx, @PathVariable UUID id) {
        tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = jdbc.query("select r.campus_id from room_equipment e join room r on r.tenant_id = e.tenant_id and r.id = e.room_id where e.id = ?",
                (rs, i) -> rs.getObject(1, UUID.class), id).stream().findFirst().orElseThrow(ApiException::notFound);
            require(jdbc, ctx, Permission.FACILITY_MANAGE, campusId);
            jdbc.update("delete from room_equipment where id = ?", id);
            audit.write(jdbc, ctx, "facility.equipment_removed", "room_equipment", id.toString(), "SUCCESS", null, Map.of());
            return null;
        });
    }

    // ---- maintenance -----------------------------------------------------------------------------------------

    @PostMapping("/campuses/{campusId}/maintenance")
    @ResponseStatus(HttpStatus.CREATED)
    public IssueView report(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody IssueCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.FACILITY_REQUEST, campusId);
            try {
                UUID id = jdbc.queryForObject("""
                    insert into maintenance_request (tenant_id, campus_id, room_id, title, description, priority, reported_by) values (?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), campusId, req.roomId(), req.title().trim(),
                    req.description() == null || req.description().isBlank() ? null : req.description().trim(), req.priority(), ctx.actor().personId());
                audit.write(jdbc, ctx, "facility.issue_reported", "maintenance_request", id.toString(), "SUCCESS", null, Map.of("priority", req.priority()));
                return issues(jdbc, "m.id = ?", id).get(0);
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("unknown_room", "That room is not on this campus.");
            }
        });
    }

    @GetMapping("/campuses/{campusId}/maintenance")
    public List<IssueView> issues(RequestContext ctx, @PathVariable UUID campusId, @RequestParam(required = false) String status) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.FACILITY_READ, campusId);
            if (status != null && !status.matches("OPEN|IN_PROGRESS|RESOLVED")) {
                throw ApiException.badRequest("invalid_status", "Status must be OPEN, IN_PROGRESS or RESOLVED.");
            }
            return status == null ? issues(jdbc, "m.campus_id = ?", campusId) : issues(jdbc, "m.campus_id = ? and m.status = ?", campusId, status);
        });
    }

    /** Active staff of the campus who can be given a request. Names and roles only; the HR record stays behind HR_READ. */
    @GetMapping("/campuses/{campusId}/maintenance/assignees")
    public List<Assignee> assignees(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.FACILITY_MANAGE, campusId);
            return jdbc.query("""
                select s.person_id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), s.designation
                  from staff_profile s join person p on p.tenant_id = s.tenant_id and p.id = s.person_id
                 where s.campus_id = ? and s.status = 'ACTIVE' order by 2
                """, (rs, i) -> new Assignee(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)), campusId);
        });
    }

    /** Adds a photo of the problem. The person who reported it, or a facility manager, may. Permanent; scanned before it is stored. */
    @PostMapping("/maintenance/{id}/photos")
    @ResponseStatus(HttpStatus.CREATED)
    public IssueView addPhoto(RequestContext ctx, @PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        UploadedFile up = UploadedFile.accept(file, scanner);
        if (!up.contentType().startsWith("image/")) {
            throw ApiException.badRequest("photos_only", "Add a PNG or JPEG photo.");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Map<String, Object> row = jdbc.queryForList("select campus_id, reported_by, status from maintenance_request where id = ?", id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            boolean mine = ctx.actor().personId().equals(row.get("reported_by"));
            require(jdbc, ctx, mine ? Permission.FACILITY_REQUEST : Permission.FACILITY_MANAGE, (UUID) row.get("campus_id"));
            if ("RESOLVED".equals(row.get("status"))) {
                throw new ApiException(HttpStatus.CONFLICT, "already_resolved", "This request is resolved and takes no more photos.");
            }
            AttachmentStore.Home stored = files.keep(jdbc, ctx, up.bytes());
            try {
                UUID photo = jdbc.queryForObject("""
                    insert into maintenance_photo (tenant_id, request_id, file_name, content_type, size_bytes, sha256, content, storage_key, uploaded_by)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), id, up.fileName(), up.contentType(), up.bytes().length, up.sha256(), stored.content(), stored.key(),
                    ctx.actor().personId());
                audit.write(jdbc, ctx, "facility.photo_added", "maintenance_request", id.toString(), "SUCCESS", null, Map.of("photoId", photo.toString()));
            } catch (DataIntegrityViolationException e) {
                files.forget(ctx, stored);
                throw new ApiException(HttpStatus.CONFLICT, "too_many_photos", "A request can have at most 5 photos.");
            }
            return issues(jdbc, "m.id = ?", id).get(0);
        });
    }

    /** Downloads a photo. Always as an attachment. Anyone who can see the campus's requests may. */
    @GetMapping("/maintenance/{id}/photos/{photoId}")
    public ResponseEntity<byte[]> photo(RequestContext ctx, @PathVariable UUID id, @PathVariable UUID photoId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = jdbc.query("select campus_id from maintenance_request where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            require(jdbc, ctx, Permission.FACILITY_READ, campusId);
            List<Map<String, Object>> rows = jdbc.queryForList(
                "select file_name, content_type, content, storage_key, sha256 from maintenance_photo where id = ? and request_id = ?", photoId, id);
            if (rows.isEmpty()) {
                throw ApiException.notFound();
            }
            Map<String, Object> r = rows.get(0);
            return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, UploadRules.contentDisposition((String) r.get("file_name")))
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.parseMediaType((String) r.get("content_type")))
                .body(files.read(ctx, r));
        });
    }

    // ---- planned maintenance ---------------------------------------------------------------------------------

    @GetMapping("/campuses/{campusId}/maintenance-plans")
    public List<PlanView> plans(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.FACILITY_READ, campusId);
            return plans(jdbc, "p.campus_id = ?", campusId);
        });
    }

    /** A job that comes round again. The first request is raised on the first due date, then every so many days. */
    @PostMapping("/campuses/{campusId}/maintenance-plans")
    @ResponseStatus(HttpStatus.CREATED)
    public PlanView createPlan(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody PlanRequest req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.FACILITY_MANAGE, campusId);
            try {
                UUID id = jdbc.queryForObject("""
                    insert into maintenance_plan (tenant_id, campus_id, room_id, title, description, priority, every_days, next_due, created_by)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), campusId, req.roomId(), req.title().trim(),
                    req.description() == null || req.description().isBlank() ? null : req.description().trim(), req.priority(), req.everyDays(),
                    req.firstDue(), ctx.actor().personId());
                audit.write(jdbc, ctx, "facility.plan_created", "maintenance_plan", id.toString(), "SUCCESS", null,
                    Map.of("everyDays", String.valueOf(req.everyDays())));
                return plans(jdbc, "p.id = ?", id).get(0);
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("past")) {
                    throw ApiException.badRequest("invalid_date", "The first due date cannot be in the past.");
                }
                throw ApiException.badRequest("invalid_plan", "Check the room and the interval.");
            }
        });
    }

    @PostMapping("/maintenance-plans/{id}/stop")
    public PlanView stopPlan(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = jdbc.query("select campus_id from maintenance_plan where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            require(jdbc, ctx, Permission.FACILITY_MANAGE, campusId);
            if (jdbc.update("update maintenance_plan set active = false, stopped_at = now() where id = ? and active", id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_stopped", "This plan is already stopped.");
            }
            audit.write(jdbc, ctx, "facility.plan_stopped", "maintenance_plan", id.toString(), "SUCCESS", null, Map.of());
            return plans(jdbc, "p.id = ?", id).get(0);
        });
    }

    private List<PlanView> plans(JdbcTemplate jdbc, String where, Object... args) {
        return jdbc.query("""
            select p.id, p.title, p.description, p.room_id, r.name, p.priority, p.every_days, p.next_due, p.active,
                   trim(coalesce(c.given_name, '') || ' ' || coalesce(c.family_name, ''))
              from maintenance_plan p left join room r on r.tenant_id = p.tenant_id and r.id = p.room_id
                   join person c on c.tenant_id = p.tenant_id and c.id = p.created_by
             where """ + " " + where + " order by not p.active, p.next_due, p.title",
            (rs, i) -> new PlanView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, UUID.class), rs.getString(5),
                rs.getString(6), rs.getInt(7), rs.getObject(8, LocalDate.class), rs.getBoolean(9), rs.getString(10)), args);
    }

    @PostMapping("/maintenance/{id}/start")
    public IssueView start(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, id);
            if (jdbc.update("update maintenance_request set status = 'IN_PROGRESS' where id = ? and status = 'OPEN'", id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "not_open", "Only an open request can be started.");
            }
            audit.write(jdbc, ctx, "facility.issue_started", "maintenance_request", id.toString(), "SUCCESS", null, Map.of());
            return issues(jdbc, "m.id = ?", id).get(0);
        });
    }

    @PostMapping("/maintenance/{id}/resolve")
    public IssueView resolve(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody Resolution req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, id);
            if (jdbc.update("update maintenance_request set status = 'RESOLVED', resolution = ?, resolved_at = clock_timestamp() where id = ? and status = 'IN_PROGRESS'",
                    req.resolution().trim(), id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "not_in_progress", "Start the work before resolving the request.");
            }
            audit.write(jdbc, ctx, "facility.issue_resolved", "maintenance_request", id.toString(), "SUCCESS", null, Map.of());
            IssueView done = issues(jdbc, "m.id = ?", id).get(0);
            tell(jdbc, id, "reported_by", "Your request is resolved: " + done.title(), "The campus office marked it resolved. What was done: " + done.resolution());
            return done;
        });
    }

    /** Gives the request to a named member of staff (or, with no person, takes it back). The assignee is told. */
    @PostMapping("/maintenance/{id}/assign")
    public IssueView assign(RequestContext ctx, @PathVariable UUID id, @RequestBody Assign req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, id);
            if ("RESOLVED".equals(jdbc.queryForObject("select status from maintenance_request where id = ?", String.class, id))) {
                throw new ApiException(HttpStatus.CONFLICT, "already_resolved", "A resolved request keeps its assignee.");
            }
            try {
                jdbc.update("update maintenance_request set assigned_to = ? where id = ?", req.personId(), id);
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_assignee", "Choose an active member of staff of this campus.");
            }
            audit.write(jdbc, ctx, "facility.issue_assigned", "maintenance_request", id.toString(), "SUCCESS", null,
                Map.of("assigned", req.personId() != null));
            IssueView view = issues(jdbc, "m.id = ?", id).get(0);
            if (req.personId() != null && !req.personId().equals(ctx.actor().personId())) {
                tell(jdbc, id, "assigned_to", "A request was given to you: " + view.title(), "Priority " + view.priority() + ". Reported by " + view.reportedBy() + ".");
            }
            return view;
        });
    }

    private void tell(JdbcTemplate jdbc, UUID requestId, String column, String title, String body) {
        UUID campus = jdbc.queryForObject("select campus_id from maintenance_request where id = ?", UUID.class, requestId);
        UUID person = jdbc.queryForObject("select " + column + " from maintenance_request where id = ?", UUID.class, requestId);
        if (person != null) {
            jdbc.queryForObject("select notice_tell_staff('OPERATIONS', ?, ?, ?, ?::uuid[], null)", Integer.class, campus, title, body, "{" + person + "}");
        }
    }

    // ---- helpers ---------------------------------------------------------------------------------------------

    private void manage(JdbcTemplate jdbc, RequestContext ctx, UUID requestId) {
        UUID campusId = jdbc.query("select campus_id from maintenance_request where id = ?", (rs, i) -> rs.getObject(1, UUID.class), requestId)
            .stream().findFirst().orElseThrow(ApiException::notFound);
        require(jdbc, ctx, Permission.FACILITY_MANAGE, campusId);
    }

    private void require(JdbcTemplate jdbc, RequestContext ctx, Permission permission, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, permission, Resource.ordinary("facility", null, access.campusPath(jdbc, ctx, campusId), null));
    }

    private List<BookingView> bookings(JdbcTemplate jdbc, RequestContext ctx, String where, Object... args) {
        UUID me = ctx.actor().personId();
        RowMapper<BookingView> map = (rs, i) -> new BookingView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
            rs.getObject(5, OffsetDateTime.class), rs.getObject(6, OffsetDateTime.class), rs.getString(7), me.equals(rs.getObject(8, UUID.class)), rs.getString(9), rs.getObject(10, UUID.class), rs.getString(11));
        return jdbc.query("""
            select b.id, b.room_id, r.name, b.purpose, b.starts_at, b.ends_at,
                   trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), b.booked_by, b.status, b.series_id, b.decision_note
              from room_booking b join room r on r.tenant_id = b.tenant_id and r.id = b.room_id
                   join person p on p.tenant_id = b.tenant_id and p.id = b.booked_by
             where """ + " " + where + " order by b.starts_at", map, args);
    }

    private List<IssueView> issues(JdbcTemplate jdbc, String where, Object... args) {
        RowMapper<IssueView> map = (rs, i) -> new IssueView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
            rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getObject(9, OffsetDateTime.class), rs.getString(10),
            rs.getObject(11, OffsetDateTime.class), rs.getObject(12, UUID.class), rs.getString(13), rs.getObject(14, UUID.class), List.of());
        List<IssueView> found = jdbc.query("""
            select m.id, m.room_id, r.name, m.title, m.description, m.priority, m.status,
                   trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), m.reported_at, m.resolution, m.resolved_at,
                   m.assigned_to, trim(coalesce(a.given_name, '') || ' ' || coalesce(a.family_name, '')), m.reported_by
              from maintenance_request m left join room r on r.tenant_id = m.tenant_id and r.id = m.room_id
                   left join person a on a.tenant_id = m.tenant_id and a.id = m.assigned_to
                   join person p on p.tenant_id = m.tenant_id and p.id = m.reported_by
             where """ + " " + where + " order by m.status = 'RESOLVED', case m.priority when 'URGENT' then 0 when 'NORMAL' then 1 else 2 end, m.reported_at desc", map, args);
        if (found.isEmpty()) {
            return found;
        }
        Map<UUID, List<PhotoView>> photos = new java.util.HashMap<>();
        jdbc.query("select request_id, id, file_name from maintenance_photo where request_id = any(?) order by uploaded_at",
            rs -> {
                photos.computeIfAbsent(rs.getObject(1, UUID.class), k -> new java.util.ArrayList<>())
                    .add(new PhotoView(rs.getObject(2, UUID.class), rs.getString(3)));
            }, (Object) found.stream().map(IssueView::id).toArray(UUID[]::new));
        return found.stream().map(v -> new IssueView(v.id(), v.roomId(), v.roomName(), v.title(), v.description(), v.priority(), v.status(),
            v.reportedBy(), v.reportedAt(), v.resolution(), v.resolvedAt(), v.assignedToId(), v.assignedTo(), v.reportedById(),
            photos.getOrDefault(v.id(), List.of()))).toList();
    }
}
