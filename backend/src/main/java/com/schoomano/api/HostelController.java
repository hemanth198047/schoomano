package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.ScopeDirectory;
import com.schoomano.platform.TenantTx;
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
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * M23 hostel. A campus has hostel rooms with a capacity; the warden places an enrolled child in one room at a time, signs
 * boarders out and back in, and takes the night roll call. Where a boarder sleeps and when they are out is visible only to
 * the people who run or oversee the hostel at that campus (HOSTEL_READ / HOSTEL_MANAGE), never to teachers or other guardians.
 */
@RestController
@RequestMapping("/api/v1")
public class HostelController {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;
    private final ScopeDirectory scopes;

    public HostelController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access, ScopeDirectory scopes) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
        this.scopes = scopes;
    }

    public record RoomPut(@NotBlank @Size(max = 60) String name, @Min(1) @Max(30) int capacity, Boolean active) { }

    public record RoomView(UUID id, String name, int capacity, int occupied, boolean active) { }

    public record Place(@NotNull UUID studentId) { }

    public record Resident(UUID allotmentId, UUID roomId, String room, UUID studentId, String student, LocalDate since, boolean outNow) { }

    public record OutingCreate(@NotNull OffsetDateTime expectedBack, @NotBlank @Size(min = 2, max = 200) String reason) { }

    public record OutingView(UUID id, UUID studentId, String student, OffsetDateTime outAt, OffsetDateTime expectedBack, String reason,
                             OffsetDateTime inAt, boolean late) { }

    public record Mark(@NotNull UUID studentId, @NotNull @Pattern(regexp = "PRESENT|OUT|ABSENT") String status) { }

    public record RollCallPut(@NotNull LocalDate date, @NotNull @Size(min = 1, max = 400) List<@Valid Mark> marks) { }

    public record RollLine(UUID studentId, String student, String room, boolean outNow, String status) { }

    public record Saved(int saved) { }

    @GetMapping("/campuses/{campusId}/hostel/rooms")
    public List<RoomView> rooms(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.HOSTEL_READ, campusId);
            return jdbc.query("""
                select r.id, r.name, r.capacity, r.active,
                       (select count(*) from hostel_allotment a where a.tenant_id = r.tenant_id and a.room_id = r.id and a.to_date is null)
                  from hostel_room r where r.campus_id = ? order by r.active desc, r.name
                """, (rs, i) -> new RoomView(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3), rs.getInt(5), rs.getBoolean(4)), campusId);
        });
    }

    @PostMapping("/campuses/{campusId}/hostel/rooms")
    @ResponseStatus(HttpStatus.CREATED)
    public RoomView addRoom(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody RoomPut req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.HOSTEL_MANAGE, campusId);
            try {
                UUID id = jdbc.queryForObject("insert into hostel_room (tenant_id, campus_id, name, capacity, created_by) values (?, ?, ?, ?, ?) returning id",
                    UUID.class, ctx.tenant().value(), campusId, req.name().trim(), req.capacity(), ctx.actor().personId());
                audit.write(jdbc, ctx, "hostel.room_added", "hostel_room", id.toString(), "SUCCESS", null, Map.of());
                return new RoomView(id, req.name().trim(), req.capacity(), 0, true);
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "room_exists", "A room with that name already exists.");
            }
        });
    }

    @PutMapping("/hostel/rooms/{roomId}")
    public RoomView changeRoom(RequestContext ctx, @PathVariable UUID roomId, @Valid @RequestBody RoomPut req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = campusOfRoom(jdbc, roomId);
            require(jdbc, ctx, Permission.HOSTEL_MANAGE, campusId);
            try {
                jdbc.update("update hostel_room set name = ?, capacity = ?, active = ? where id = ?", req.name().trim(), req.capacity(),
                    req.active() == null || req.active(), roomId);
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                throw new ApiException(HttpStatus.CONFLICT, m.contains("occupied") ? "room_occupied" : m.contains("room full") ? "room_full" : "room_exists",
                    m.contains("occupied") ? "Move the boarders out before closing this room." : m.contains("room full") ? "More boarders are in this room than that." : "A room with that name already exists.");
            }
            audit.write(jdbc, ctx, "hostel.room_changed", "hostel_room", roomId.toString(), "SUCCESS", null, Map.of());
            return jdbc.query("""
                select r.id, r.name, r.capacity, r.active, (select count(*) from hostel_allotment a where a.room_id = r.id and a.to_date is null)
                  from hostel_room r where r.id = ?
                """, (rs, i) -> new RoomView(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3), rs.getInt(5), rs.getBoolean(4)), roomId).get(0);
        });
    }

    @GetMapping("/campuses/{campusId}/hostel/residents")
    public List<Resident> residents(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.HOSTEL_READ, campusId);
            List<Resident> list = residents(jdbc, campusId);
            audit.write(jdbc, ctx, "hostel.residents_listed", "campus", campusId.toString(), "SUCCESS", null, Map.of("count", String.valueOf(list.size())));
            return list;
        });
    }

    @PostMapping("/hostel/rooms/{roomId}/allotments")
    @ResponseStatus(HttpStatus.CREATED)
    public Resident place(RequestContext ctx, @PathVariable UUID roomId, @Valid @RequestBody Place req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = campusOfRoom(jdbc, roomId);
            require(jdbc, ctx, Permission.HOSTEL_MANAGE, campusId);
            try {
                jdbc.update("insert into hostel_allotment (tenant_id, room_id, student_person_id, from_date, created_by) values (?, ?, ?, ?, ?)",
                    ctx.tenant().value(), roomId, req.studentId(), LocalDate.now(IST), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("room full")) {
                    throw new ApiException(HttpStatus.CONFLICT, "room_full", "This room is full.");
                }
                if (m.contains("room closed")) {
                    throw new ApiException(HttpStatus.CONFLICT, "room_closed", "This room is closed.");
                }
                if (m.contains("not enrolled")) {
                    throw ApiException.badRequest("not_enrolled", "That child is not enrolled at this campus.");
                }
                throw new ApiException(HttpStatus.CONFLICT, "already_placed", "This child already has a hostel room.");
            }
            audit.write(jdbc, ctx, "hostel.placed", "student", req.studentId().toString(), "SUCCESS", null, Map.of("roomId", roomId.toString()));
            return residents(jdbc, campusId).stream().filter(r -> r.studentId().equals(req.studentId())).findFirst().orElseThrow(ApiException::notFound);
        });
    }

    @PostMapping("/hostel/allotments/{allotmentId}/end")
    public Saved end(RequestContext ctx, @PathVariable UUID allotmentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = jdbc.query("select r.campus_id from hostel_allotment a join hostel_room r on r.tenant_id = a.tenant_id and r.id = a.room_id where a.id = ?",
                (rs, i) -> rs.getObject(1, UUID.class), allotmentId).stream().findFirst().orElseThrow(ApiException::notFound);
            require(jdbc, ctx, Permission.HOSTEL_MANAGE, campusId);
            if (jdbc.queryForObject("select count(*) from hostel_outing o join hostel_allotment a on a.tenant_id = o.tenant_id and a.student_person_id = o.student_person_id where a.id = ? and o.in_at is null",
                Integer.class, allotmentId) > 0) {
                throw new ApiException(HttpStatus.CONFLICT, "still_out", "Record the child's return before ending the allotment.");
            }
            int n = jdbc.update("update hostel_allotment set to_date = ? where id = ? and to_date is null", LocalDate.now(IST), allotmentId);
            if (n == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_ended", "This allotment has already ended.");
            }
            audit.write(jdbc, ctx, "hostel.allotment_ended", "hostel_allotment", allotmentId.toString(), "SUCCESS", null, Map.of());
            return new Saved(1);
        });
    }

    @PostMapping("/students/{studentId}/hostel/outings")
    @ResponseStatus(HttpStatus.CREATED)
    public OutingView signOut(RequestContext ctx, @PathVariable UUID studentId, @Valid @RequestBody OutingCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireStudent(jdbc, ctx, Permission.HOSTEL_MANAGE, studentId);
            if (!req.expectedBack().isAfter(OffsetDateTime.now())) {
                throw ApiException.badRequest("invalid_time", "The expected return must be in the future.");
            }
            UUID id;
            try {
                id = jdbc.queryForObject("insert into hostel_outing (tenant_id, student_person_id, expected_back, reason, authorised_by) values (?, ?, ?, ?, ?) returning id",
                    UUID.class, ctx.tenant().value(), studentId, req.expectedBack(), req.reason().trim(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("not a boarder")) {
                    throw ApiException.badRequest("not_a_boarder", "That child does not have a hostel room.");
                }
                throw new ApiException(HttpStatus.CONFLICT, "already_out", "This child is already signed out.");
            }
            audit.write(jdbc, ctx, "hostel.signed_out", "student", studentId.toString(), "SUCCESS", null, Map.of("outingId", id.toString()));
            return outings(jdbc, "o.id = ?", id).get(0);
        });
    }

    @PostMapping("/hostel/outings/{outingId}/back")
    public OutingView signIn(RequestContext ctx, @PathVariable UUID outingId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID studentId = jdbc.query("select student_person_id from hostel_outing where id = ?", (rs, i) -> rs.getObject(1, UUID.class), outingId)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            requireStudent(jdbc, ctx, Permission.HOSTEL_MANAGE, studentId);
            int n = jdbc.update("update hostel_outing set in_at = clock_timestamp(), received_by = ? where id = ? and in_at is null", ctx.actor().personId(), outingId);
            if (n == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_back", "This return is already recorded.");
            }
            audit.write(jdbc, ctx, "hostel.signed_in", "student", studentId.toString(), "SUCCESS", null, Map.of("outingId", outingId.toString()));
            return outings(jdbc, "o.id = ?", outingId).get(0);
        });
    }

    /** Boarders currently out, latest expected return first overdue. */
    @GetMapping("/campuses/{campusId}/hostel/outings")
    public List<OutingView> open(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.HOSTEL_READ, campusId);
            return outings(jdbc, "o.in_at is null and exists (select 1 from hostel_allotment a join hostel_room r on r.tenant_id = a.tenant_id and r.id = a.room_id "
                + "where a.tenant_id = o.tenant_id and a.student_person_id = o.student_person_id and a.to_date is null and r.campus_id = ?)", campusId);
        });
    }

    @GetMapping("/campuses/{campusId}/hostel/roll-call")
    public List<RollLine> rollCall(RequestContext ctx, @PathVariable UUID campusId, @RequestParam(required = false) LocalDate date) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.HOSTEL_READ, campusId);
            LocalDate day = date == null ? LocalDate.now(IST) : date;
            return jdbc.query("""
                select p.id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), r.name,
                       exists (select 1 from hostel_outing o where o.tenant_id = a.tenant_id and o.student_person_id = a.student_person_id and o.in_at is null),
                       c.status
                  from hostel_allotment a join hostel_room r on r.tenant_id = a.tenant_id and r.id = a.room_id
                       join person p on p.tenant_id = a.tenant_id and p.id = a.student_person_id
                       left join hostel_roll_call c on c.tenant_id = a.tenant_id and c.student_person_id = a.student_person_id and c.call_date = ?
                 where r.campus_id = ? and a.from_date <= ? and (a.to_date is null or a.to_date >= ?)
                 order by r.name, 2
                """, (rs, i) -> new RollLine(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBoolean(4), rs.getString(5)), day, campusId, day, day);
        });
    }

    @PutMapping("/campuses/{campusId}/hostel/roll-call")
    public Saved markRollCall(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody RollCallPut req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.HOSTEL_MANAGE, campusId);
            if (req.date().isAfter(LocalDate.now(IST))) {
                throw ApiException.badRequest("future_date", "A roll call cannot be taken for a future day.");
            }
            for (Mark m : req.marks()) {
                int inCampus = jdbc.queryForObject("""
                    select count(*) from hostel_allotment a join hostel_room r on r.tenant_id = a.tenant_id and r.id = a.room_id
                     where a.student_person_id = ? and r.campus_id = ?
                    """, Integer.class, m.studentId(), campusId);
                if (inCampus == 0) {
                    throw ApiException.badRequest("not_a_boarder", "A child on the list does not board at this campus.");
                }
                try {
                    jdbc.update("""
                        insert into hostel_roll_call (tenant_id, student_person_id, call_date, status, recorded_by) values (?, ?, ?, ?, ?)
                        on conflict (tenant_id, student_person_id, call_date) do update set status = excluded.status, recorded_by = excluded.recorded_by, recorded_at = now()
                        """, ctx.tenant().value(), m.studentId(), req.date(), m.status(), ctx.actor().personId());
                } catch (DataIntegrityViolationException e) {
                    throw ApiException.badRequest("not_a_boarder", "A child on the list had no hostel room on that day.");
                }
            }
            audit.write(jdbc, ctx, "hostel.roll_call", "campus", campusId.toString(), "SUCCESS", null,
                Map.of("date", req.date().toString(), "count", String.valueOf(req.marks().size())));
            return new Saved(req.marks().size());
        });
    }

    private List<Resident> residents(JdbcTemplate jdbc, UUID campusId) {
        return jdbc.query("""
            select a.id, r.id, r.name, p.id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), a.from_date,
                   exists (select 1 from hostel_outing o where o.tenant_id = a.tenant_id and o.student_person_id = a.student_person_id and o.in_at is null)
              from hostel_allotment a join hostel_room r on r.tenant_id = a.tenant_id and r.id = a.room_id
                   join person p on p.tenant_id = a.tenant_id and p.id = a.student_person_id
             where r.campus_id = ? and a.to_date is null order by r.name, 5
            """, (rs, i) -> new Resident(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, UUID.class), rs.getString(5),
                rs.getObject(6, LocalDate.class), rs.getBoolean(7)), campusId);
    }

    private List<OutingView> outings(JdbcTemplate jdbc, String where, Object... args) {
        OffsetDateTime now = OffsetDateTime.now();
        return jdbc.query("""
            select o.id, o.student_person_id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), o.out_at, o.expected_back, o.reason, o.in_at
              from hostel_outing o join person p on p.tenant_id = o.tenant_id and p.id = o.student_person_id
             where """ + " " + where + " order by o.expected_back", (rs, i) -> {
                OffsetDateTime expected = rs.getObject(5, OffsetDateTime.class);
                OffsetDateTime in = rs.getObject(7, OffsetDateTime.class);
                return new OutingView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, OffsetDateTime.class), expected,
                    rs.getString(6), in, in == null ? expected.isBefore(now) : in.isAfter(expected));
            }, args);
    }

    private UUID campusOfRoom(JdbcTemplate jdbc, UUID roomId) {
        return jdbc.query("select campus_id from hostel_room where id = ?", (rs, i) -> rs.getObject(1, UUID.class), roomId)
            .stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private void require(JdbcTemplate jdbc, RequestContext ctx, Permission permission, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, permission, Resource.ordinary("hostel", null, access.campusPath(jdbc, ctx, campusId), null));
    }

    private void requireStudent(JdbcTemplate jdbc, RequestContext ctx, Permission permission, UUID studentId) {
        var path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
        authz.requireOrNotFound(jdbc, ctx, permission, Resource.ordinary("hostel_boarder", studentId, path, studentId));
    }
}
