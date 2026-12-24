package com.schoomano.api;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.domain.tenancy.ScopePath;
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
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * M17 transport. Campus administrators set up vehicles, routes and stops and assign students within vehicle capacity;
 * the transport attendant records who boarded and got off; a guardian sees their own child's route, stop, driver and
 * today's boarding. Boarding records are permanent and idempotent, so a phone that retries is harmless.
 */
@RestController
@RequestMapping("/api/v1")
public class TransportController {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;
    private final ScopeDirectory scopes;
    private final ObjectMapper json;

    public TransportController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access, ScopeDirectory scopes,
                               ObjectMapper json) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
        this.scopes = scopes;
        this.json = json;
    }

    public record VehicleCreate(@NotBlank @Size(min = 4, max = 20) String registration, @Min(1) @Max(100) int capacity) { }

    public record VehicleView(UUID id, String registration, int capacity) { }

    public record RouteCreate(@NotBlank @Size(min = 2, max = 80) String name, UUID vehicleId, @NotBlank @Size(min = 2, max = 80) String driverName,
                              @Pattern(regexp = "^\\+?[0-9]{8,15}$") String driverPhone) { }

    public record VehicleEdit(@NotBlank @Size(min = 4, max = 20) String registration, @Min(1) @Max(100) int capacity) { }

    public record RouteEdit(@NotBlank @Size(min = 2, max = 80) String name, UUID vehicleId, @NotBlank @Size(min = 2, max = 80) String driverName,
                            @Pattern(regexp = "^\\+?[0-9]{8,15}$") String driverPhone) { }

    public record StopEdit(@NotBlank @Size(min = 2, max = 80) String name, @NotNull LocalTime pickupTime) { }

    public record StopMove(@NotNull @Pattern(regexp = "UP|DOWN") String direction) { }

    public record StopCreate(@NotBlank @Size(min = 2, max = 80) String name, @NotNull LocalTime pickupTime) { }

    public record StopView(UUID id, int sequence, String name, LocalTime pickupTime) { }

    public record RouteView(UUID id, String name, UUID vehicleId, String vehicle, Integer capacity, String driverName, String driverPhone,
                            int assigned, long feePaise, List<StopView> stops) { }

    public record RouteFee(@Min(0) @Max(10000000) long feePaise) { }

    public record RouteInvoice(@NotNull UUID academicYearId, @NotNull LocalDate dueOn) { }

    public record RouteInvoiceResult(int invoiced, int alreadyInvoiced, long totalPaise) { }

    public record AssignmentCreate(@NotNull UUID studentId, @NotNull UUID routeId, @NotNull UUID stopId) { }

    public record BoardingCreate(@NotNull UUID studentId, @NotNull @Pattern(regexp = "MORNING|AFTERNOON") String trip,
                                 @NotNull @Pattern(regexp = "BOARDED|ALIGHTED") String event, LocalDate tripDate) { }

    public record BoardingView(UUID studentId, String trip, String event, LocalDate tripDate, OffsetDateTime recordedAt, boolean replayed) { }

    public record RosterEntry(UUID assignmentId, UUID studentId, String name, String stop, LocalTime pickupTime, List<BoardingView> today, String emergencyFlag) { }

    public record ChildTransport(UUID studentId, String route, String stop, LocalTime pickupTime, String vehicle, String driverName,
                                 String driverPhone, List<BoardingView> today) { }

    // ---- setup -----------------------------------------------------------------------------------------------

    @PostMapping("/campuses/{campusId}/vehicles")
    @ResponseStatus(HttpStatus.CREATED)
    public VehicleView addVehicle(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody VehicleCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, campusId);
            try {
                UUID id = jdbc.queryForObject("insert into vehicle (tenant_id, campus_id, registration, capacity) values (?, ?, ?, ?) returning id",
                    UUID.class, ctx.tenant().value(), campusId, req.registration().trim().toUpperCase(), req.capacity());
                audit.write(jdbc, ctx, "transport.vehicle_added", "vehicle", id.toString(), "SUCCESS", null, Map.of());
                return new VehicleView(id, req.registration().trim().toUpperCase(), req.capacity());
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "duplicate_vehicle", "A vehicle with that registration already exists.");
            }
        });
    }

    @GetMapping("/campuses/{campusId}/vehicles")
    public List<VehicleView> vehicles(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            read(jdbc, ctx, campusId);
            return jdbc.query("select id, registration, capacity from vehicle where campus_id = ? and active order by registration",
                (rs, i) -> new VehicleView(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3)), campusId);
        });
    }

    @PostMapping("/campuses/{campusId}/routes")
    @ResponseStatus(HttpStatus.CREATED)
    public RouteView addRoute(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody RouteCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, campusId);
            if (req.vehicleId() != null && jdbc.queryForObject("select count(*) from vehicle where id = ? and campus_id = ? and active", Long.class,
                req.vehicleId(), campusId) == 0) {
                throw ApiException.badRequest("unknown_vehicle", "Choose a vehicle of this campus.");
            }
            try {
                UUID id = jdbc.queryForObject("""
                    insert into transport_route (tenant_id, campus_id, name, vehicle_id, driver_name, driver_phone) values (?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), campusId, req.name().trim(), req.vehicleId(), req.driverName().trim(), req.driverPhone());
                audit.write(jdbc, ctx, "transport.route_added", "route", id.toString(), "SUCCESS", null, Map.of());
                return routes(jdbc, campusId, id).get(0);
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "duplicate_route", "This campus already has a route with that name.");
            }
        });
    }

    @PostMapping("/routes/{routeId}/stops")
    @ResponseStatus(HttpStatus.CREATED)
    public RouteView addStop(RequestContext ctx, @PathVariable UUID routeId, @Valid @RequestBody StopCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = routeCampus(jdbc, routeId);
            manage(jdbc, ctx, campusId);
            jdbc.update("""
                insert into route_stop (tenant_id, route_id, sequence, name, pickup_time)
                values (?, ?, coalesce((select max(sequence) from route_stop where route_id = ?), 0) + 1, ?, ?)
                """, ctx.tenant().value(), routeId, routeId, req.name().trim(), req.pickupTime());
            return routes(jdbc, campusId, routeId).get(0);
        });
    }

    @GetMapping("/campuses/{campusId}/routes")
    public List<RouteView> routeList(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            read(jdbc, ctx, campusId);
            return routes(jdbc, campusId, null);
        });
    }

    @PutMapping("/vehicles/{vehicleId}")
    public VehicleView editVehicle(RequestContext ctx, @PathVariable UUID vehicleId, @Valid @RequestBody VehicleEdit req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, vehicleCampus(jdbc, vehicleId));
            String reg = req.registration().trim().toUpperCase();
            try {
                jdbc.update("update vehicle set registration = ?, capacity = ? where id = ? and active", reg, req.capacity(), vehicleId);
            } catch (DataIntegrityViolationException e) {
                throw changeRefused(e, "duplicate_vehicle", "A vehicle with that registration already exists.");
            }
            audit.write(jdbc, ctx, "transport.vehicle_edited", "vehicle", vehicleId.toString(), "SUCCESS", null, Map.of());
            return new VehicleView(vehicleId, reg, req.capacity());
        });
    }

    @PostMapping("/vehicles/{vehicleId}/retire")
    public Map<String, String> retireVehicle(RequestContext ctx, @PathVariable UUID vehicleId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, vehicleCampus(jdbc, vehicleId));
            try {
                jdbc.update("update vehicle set active = false where id = ?", vehicleId);
            } catch (DataIntegrityViolationException e) {
                throw changeRefused(e, "vehicle_in_use", "This vehicle is on a running route. Move the route to another vehicle first.");
            }
            audit.write(jdbc, ctx, "transport.vehicle_retired", "vehicle", vehicleId.toString(), "SUCCESS", null, Map.of());
            return Map.of("status", "RETIRED");
        });
    }

    @PutMapping("/routes/{routeId}")
    public RouteView editRoute(RequestContext ctx, @PathVariable UUID routeId, @Valid @RequestBody RouteEdit req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = routeCampus(jdbc, routeId);
            manage(jdbc, ctx, campusId);
            try {
                jdbc.update("update transport_route set name = ?, vehicle_id = ?, driver_name = ?, driver_phone = ? where id = ? and active",
                    req.name().trim(), req.vehicleId(), req.driverName().trim(), req.driverPhone(), routeId);
            } catch (DataIntegrityViolationException e) {
                throw changeRefused(e, "duplicate_route", "This campus already has a route with that name.");
            }
            audit.write(jdbc, ctx, "transport.route_edited", "route", routeId.toString(), "SUCCESS", null, Map.of());
            return routes(jdbc, campusId, routeId).stream().findFirst().orElseThrow(ApiException::notFound);
        });
    }

    @PutMapping("/routes/{routeId}/fee")
    public RouteView setFee(RequestContext ctx, @PathVariable UUID routeId, @Valid @RequestBody RouteFee req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = routeCampus(jdbc, routeId);
            manage(jdbc, ctx, campusId);
            try {
                jdbc.update("update transport_route set fee_paise = ? where id = ? and active", req.feePaise(), routeId);
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "fee_fixed", "Students have been invoiced for this route, so its fee cannot change.");
            }
            audit.write(jdbc, ctx, "transport.route_fee_set", "route", routeId.toString(), "SUCCESS", null, Map.of("feePaise", req.feePaise()));
            return routes(jdbc, campusId, routeId).stream().findFirst().orElseThrow(ApiException::notFound);
        });
    }

    /** B155: one invoice per student on the route this year, once. */
    @PostMapping("/routes/{routeId}/invoices")
    public RouteInvoiceResult invoice(RequestContext ctx, @PathVariable UUID routeId, @Valid @RequestBody RouteInvoice req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = routeCampus(jdbc, routeId);
            authz.requireOrNotFound(jdbc, ctx, Permission.FEE_MANAGE, Resource.ordinary("invoice", null, access.campusPath(jdbc, ctx, campusId), null));
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, req.academicYearId());
            if (!year.campusId().equals(campusId)) {
                throw ApiException.badRequest("wrong_year", "That academic year belongs to another campus.");
            }
            record Row(String name, long fee) { }
            Row r = jdbc.queryForObject("select name, fee_paise from transport_route where id = ? and active", (rs, i) -> new Row(rs.getString(1), rs.getLong(2)), routeId);
            if (r.fee() <= 0) {
                throw ApiException.badRequest("no_fee", "This route has no fee.");
            }
            String batchKey = "transport-" + routeId + "-" + req.academicYearId();
            List<UUID> students = jdbc.queryForList("select student_person_id from transport_assignment where route_id = ? and academic_year_id = ? and status = 'ACTIVE' order by 1",
                UUID.class, routeId, req.academicYearId());
            int invoiced = 0;
            int already = 0;
            try {
                for (UUID student : students) {
                    if (jdbc.queryForObject("select count(*) from invoice where batch_key = ? and student_person_id = ?", Integer.class, batchKey, student) > 0) {
                        already++;
                        continue;
                    }
                    String number = jdbc.queryForObject("select fee_next_invoice_number(?)", String.class, req.academicYearId());
                    UUID invoice = jdbc.queryForObject("""
                        insert into invoice (tenant_id, campus_id, academic_year_id, student_person_id, number, due_on, total_paise, batch_key, issued_by)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                        """, UUID.class, ctx.tenant().value(), campusId, req.academicYearId(), student, number, req.dueOn(), r.fee(), batchKey, ctx.actor().personId());
                    jdbc.update("insert into invoice_line (tenant_id, invoice_id, fee_head_id, description, amount_paise) values (?, ?, null, ?, ?)",
                        ctx.tenant().value(), invoice, "Transport: " + r.name(), r.fee());
                    invoiced++;
                }
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "invoicing_failed", "The fee could not be invoiced. Try again, and check the route's students.");
            }
            audit.write(jdbc, ctx, "transport.fee_invoiced", "route", routeId.toString(), "SUCCESS", null, Map.of("invoiced", invoiced, "alreadyInvoiced", already));
            return new RouteInvoiceResult(invoiced, already, (long) invoiced * r.fee());
        });
    }

    @PostMapping("/routes/{routeId}/retire")
    public Map<String, String> retireRoute(RequestContext ctx, @PathVariable UUID routeId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, routeCampus(jdbc, routeId));
            try {
                jdbc.update("update transport_route set active = false where id = ?", routeId);
            } catch (DataIntegrityViolationException e) {
                throw changeRefused(e, "route_in_use", "Students are still on this route. End their assignments first.");
            }
            audit.write(jdbc, ctx, "transport.route_retired", "route", routeId.toString(), "SUCCESS", null, Map.of());
            return Map.of("status", "RETIRED");
        });
    }

    public record Retired(List<VehicleView> vehicles, List<RetiredRoute> routes) { }

    public record RetiredRoute(UUID id, String name, String vehicle, String driverName) { }

    /** What was retired, so the office can bring it back. */
    @GetMapping("/campuses/{campusId}/retired-transport")
    public Retired retired(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, campusId);
            return new Retired(
                jdbc.query("select id, registration, capacity from vehicle where campus_id = ? and not active order by registration",
                    (rs, i) -> new VehicleView(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3)), campusId),
                jdbc.query("""
                    select r.id, r.name, v.registration, r.driver_name from transport_route r
                      left join vehicle v on v.tenant_id = r.tenant_id and v.id = r.vehicle_id
                     where r.campus_id = ? and not r.active order by r.name
                    """, (rs, i) -> new RetiredRoute(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4)), campusId));
        });
    }

    @PostMapping("/vehicles/{vehicleId}/restore")
    public Map<String, String> restoreVehicle(RequestContext ctx, @PathVariable UUID vehicleId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = jdbc.query("select campus_id from vehicle where id = ?", (rs, i) -> rs.getObject(1, UUID.class), vehicleId)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            manage(jdbc, ctx, campusId);
            jdbc.update("update vehicle set active = true where id = ?", vehicleId);
            audit.write(jdbc, ctx, "transport.vehicle_restored", "vehicle", vehicleId.toString(), "SUCCESS", null, Map.of());
            return Map.of("status", "ACTIVE");
        });
    }

    @PostMapping("/routes/{routeId}/restore")
    public Map<String, String> restoreRoute(RequestContext ctx, @PathVariable UUID routeId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, routeCampus(jdbc, routeId));
            try {
                jdbc.update("update transport_route set active = true where id = ?", routeId);
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "vehicle_retired", "This route's vehicle is retired. Bring the vehicle back first.");
            }
            audit.write(jdbc, ctx, "transport.route_restored", "route", routeId.toString(), "SUCCESS", null, Map.of());
            return Map.of("status", "ACTIVE");
        });
    }

    @PutMapping("/route-stops/{stopId}")
    public RouteView editStop(RequestContext ctx, @PathVariable UUID stopId, @Valid @RequestBody StopEdit req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID routeId = stopRoute(jdbc, stopId);
            UUID campusId = routeCampus(jdbc, routeId);
            manage(jdbc, ctx, campusId);
            jdbc.update("update route_stop set name = ?, pickup_time = ? where id = ?", req.name().trim(), req.pickupTime(), stopId);
            audit.write(jdbc, ctx, "transport.stop_edited", "route", routeId.toString(), "SUCCESS", null, Map.of("stopId", stopId.toString()));
            return routes(jdbc, campusId, routeId).get(0);
        });
    }

    /** Swap a stop with its neighbour. The sequence has a unique key, so the swap goes through a spare number. */
    @PostMapping("/route-stops/{stopId}/move")
    public RouteView moveStop(RequestContext ctx, @PathVariable UUID stopId, @Valid @RequestBody StopMove req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID routeId = stopRoute(jdbc, stopId);
            UUID campusId = routeCampus(jdbc, routeId);
            manage(jdbc, ctx, campusId);
            boolean up = "UP".equals(req.direction());
            int mine = jdbc.queryForObject("select sequence from route_stop where id = ?", Integer.class, stopId);
            List<Map<String, Object>> next = jdbc.queryForList(
                "select id, sequence from route_stop where route_id = ? and sequence " + (up ? "< ? order by sequence desc" : "> ? order by sequence") + " limit 1",
                routeId, mine);
            if (next.isEmpty()) {
                throw new ApiException(HttpStatus.CONFLICT, "stop_at_end", up ? "This is already the first stop." : "This is already the last stop.");
            }
            UUID other = (UUID) next.get(0).get("id");
            int theirs = ((Number) next.get(0).get("sequence")).intValue();
            jdbc.update("update route_stop set sequence = 100000 where id = ?", other);
            jdbc.update("update route_stop set sequence = ? where id = ?", theirs, stopId);
            jdbc.update("update route_stop set sequence = ? where id = ?", mine, other);
            audit.write(jdbc, ctx, "transport.stop_moved", "route", routeId.toString(), "SUCCESS", null, Map.of("stopId", stopId.toString(), "direction", req.direction()));
            return routes(jdbc, campusId, routeId).get(0);
        });
    }

    @DeleteMapping("/route-stops/{stopId}")
    public RouteView removeStop(RequestContext ctx, @PathVariable UUID stopId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID routeId = stopRoute(jdbc, stopId);
            UUID campusId = routeCampus(jdbc, routeId);
            manage(jdbc, ctx, campusId);
            try {
                jdbc.update("delete from route_stop where id = ?", stopId);
            } catch (DataIntegrityViolationException e) {
                throw changeRefused(e, "stop_in_use", "Students have used this stop, so it stays. Rename it instead.");
            }
            audit.write(jdbc, ctx, "transport.stop_removed", "route", routeId.toString(), "SUCCESS", null, Map.of("stopId", stopId.toString()));
            // Close the gap so the order stays 1, 2, 3, ... (ascending updates never collide).
            jdbc.update("update route_stop s set sequence = n.rn from (select id, row_number() over (order by sequence) rn from route_stop where route_id = ?) n where s.id = n.id and s.sequence <> n.rn", routeId);
            return routes(jdbc, campusId, routeId).get(0);
        });
    }

    // ---- assignments -----------------------------------------------------------------------------------------

    @PostMapping("/academic-years/{yearId}/transport-assignments")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, UUID> assign(RequestContext ctx, @PathVariable UUID yearId, @Valid @RequestBody AssignmentCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            manage(jdbc, ctx, year.campusId());
            if (jdbc.queryForObject("select count(*) from transport_route where id = ? and campus_id = ?", Long.class, req.routeId(), year.campusId()) == 0) {
                throw ApiException.badRequest("unknown_route", "Choose a route of this campus.");
            }
            try {
                UUID id = jdbc.queryForObject("""
                    insert into transport_assignment (tenant_id, academic_year_id, student_person_id, route_id, stop_id) values (?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), yearId, req.studentId(), req.routeId(), req.stopId());
                audit.write(jdbc, ctx, "transport.assigned", "student", req.studentId().toString(), "SUCCESS", null, Map.of("routeId", req.routeId().toString()));
                return Map.of("id", id);
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("route full")) {
                    throw new ApiException(HttpStatus.CONFLICT, "route_full", "The vehicle on this route is full.");
                }
                if (m.contains("transport_one_active")) {
                    throw new ApiException(HttpStatus.CONFLICT, "already_assigned", "This student already has a route this year. End it first.");
                }
                throw ApiException.badRequest("invalid_assignment", "The student must be enrolled this year and the stop must be on the route.");
            }
        });
    }

    @PostMapping("/transport-assignments/{id}/end")
    public Map<String, String> end(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = jdbc.query("select r.campus_id from transport_assignment a join transport_route r on r.tenant_id = a.tenant_id and r.id = a.route_id where a.id = ?",
                (rs, i) -> rs.getObject(1, UUID.class), id).stream().findFirst().orElseThrow(ApiException::notFound);
            manage(jdbc, ctx, campusId);
            int n = jdbc.update("update transport_assignment set status = 'ENDED', ended_on = current_date where id = ? and status = 'ACTIVE'", id);
            if (n == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_ended", "This assignment has already ended.");
            }
            audit.write(jdbc, ctx, "transport.assignment_ended", "transport_assignment", id.toString(), "SUCCESS", null, Map.of());
            return Map.of("status", "ENDED");
        });
    }

    // ---- boarding --------------------------------------------------------------------------------------------

    @GetMapping("/routes/{routeId}/roster")
    public List<RosterEntry> roster(RequestContext ctx, @PathVariable UUID routeId, @RequestParam(required = false) LocalDate date) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            read(jdbc, ctx, routeCampus(jdbc, routeId));
            LocalDate day = date == null ? LocalDate.now(IST) : date;
            // The short emergency flag only, and only for staff who may read flags at this campus (no health detail ever).
            boolean flags = authz.check(jdbc, ctx, Permission.HEALTH_OPERATIONAL_FLAG_READ, Resource.ordinary("health_flag", null, access.campusPath(jdbc, ctx, routeCampus(jdbc, routeId)), null)).allowed();
            if (flags) {
                audit.write(jdbc, ctx, "health.flags_listed", "route", routeId.toString(), "SUCCESS", null, Map.of());
            }
            return jdbc.query("""
                select a.id, a.student_person_id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), s.name, s.pickup_time,
                       case when ? then (select h.emergency_flag from health_record h where h.tenant_id = a.tenant_id and h.student_person_id = a.student_person_id) end
                  from transport_assignment a
                  join person p on p.tenant_id = a.tenant_id and p.id = a.student_person_id
                  join route_stop s on s.tenant_id = a.tenant_id and s.id = a.stop_id
                 where a.route_id = ? and a.status = 'ACTIVE' order by s.sequence, 3
                """, (rs, i) -> new RosterEntry(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                    rs.getObject(5, LocalTime.class), events(jdbc, routeId, rs.getObject(2, UUID.class), day), rs.getString(6)), flags, routeId);
        });
    }

    @PostMapping("/routes/{routeId}/boarding")
    public BoardingView board(RequestContext ctx, @PathVariable UUID routeId, @Valid @RequestBody BoardingCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = routeCampus(jdbc, routeId);
            authz.requireOrNotFound(jdbc, ctx, Permission.BOARDING_RECORD, Resource.ordinary("route", routeId, access.campusPath(jdbc, ctx, campusId), null));
            LocalDate day = req.tripDate() == null ? LocalDate.now(IST) : req.tripDate();
            int n;
            try {
                n = jdbc.update("""
                    insert into boarding_event (tenant_id, route_id, student_person_id, trip_date, trip, event, recorded_by)
                    values (?, ?, ?, ?, ?, ?, ?) on conflict (tenant_id, route_id, student_person_id, trip_date, trip, event) do nothing
                    """, ctx.tenant().value(), routeId, req.studentId(), day, req.trip(), req.event(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("not_on_route", "This student is not assigned to this route, or the trip is in the future.");
            }
            if (n == 1) {
                outbox(jdbc, ctx, req.studentId(), "BOARDED".equals(req.event()) ? "transport.boarded" : "transport.alighted",
                    Map.of("routeId", routeId.toString(), "trip", req.trip(), "tripDate", day.toString()));
            }
            BoardingView v = events(jdbc, routeId, req.studentId(), day).stream()
                .filter(e -> e.trip().equals(req.trip()) && e.event().equals(req.event())).findFirst().orElseThrow();
            return new BoardingView(v.studentId(), v.trip(), v.event(), v.tripDate(), v.recordedAt(), n == 0);
        });
    }

    /** A guardian's (or staff member's) view of one child's route and today's boarding. */
    @GetMapping("/students/{studentId}/transport")
    public ChildTransport child(RequestContext ctx, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.TRANSPORT_READ, Resource.ordinary("transport", studentId, path, studentId));
            return jdbc.query("""
                select a.route_id, r.name, s.name, s.pickup_time, v.registration, r.driver_name, r.driver_phone
                  from transport_assignment a
                  join transport_route r on r.tenant_id = a.tenant_id and r.id = a.route_id
                  join route_stop s on s.tenant_id = a.tenant_id and s.id = a.stop_id
                  left join vehicle v on v.tenant_id = r.tenant_id and v.id = r.vehicle_id
                 where a.student_person_id = ? and a.status = 'ACTIVE' order by a.started_on desc limit 1
                """, (rs, i) -> new ChildTransport(studentId, rs.getString(2), rs.getString(3), rs.getObject(4, LocalTime.class), rs.getString(5),
                    rs.getString(6), rs.getString(7), events(jdbc, rs.getObject(1, UUID.class), studentId, LocalDate.now(IST))), studentId)
                .stream().findFirst().orElseThrow(ApiException::notFound);
        });
    }

    // ---- helpers ---------------------------------------------------------------------------------------------

    private void manage(JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.TRANSPORT_MANAGE, Resource.ordinary("transport", null, access.campusPath(jdbc, ctx, campusId), null));
    }

    private void read(JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.TRANSPORT_READ, Resource.ordinary("transport", null, access.campusPath(jdbc, ctx, campusId), null));
    }

    private UUID vehicleCampus(JdbcTemplate jdbc, UUID vehicleId) {
        return jdbc.query("select campus_id from vehicle where id = ? and active", (rs, i) -> rs.getObject(1, UUID.class), vehicleId)
            .stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private UUID stopRoute(JdbcTemplate jdbc, UUID stopId) {
        return jdbc.query("select route_id from route_stop where id = ?", (rs, i) -> rs.getObject(1, UUID.class), stopId)
            .stream().findFirst().orElseThrow(ApiException::notFound);
    }

    /** A database rule or a duplicate name turned the change down; say which, in the office's words. */
    private ApiException changeRefused(DataIntegrityViolationException e, String code, String detail) {
        String m = String.valueOf(e.getMostSpecificCause().getMessage());
        if (m.contains("too small")) {
            return new ApiException(HttpStatus.CONFLICT, "vehicle_too_small", "That vehicle would be too small for the students on its route.");
        }
        if (m.contains("running vehicle")) {
            return ApiException.badRequest("unknown_vehicle", "Choose a running vehicle of this campus.");
        }
        return new ApiException(HttpStatus.CONFLICT, code, detail);
    }

    private UUID routeCampus(JdbcTemplate jdbc, UUID routeId) {
        return jdbc.query("select campus_id from transport_route where id = ?", (rs, i) -> rs.getObject(1, UUID.class), routeId)
            .stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private List<RouteView> routes(JdbcTemplate jdbc, UUID campusId, UUID only) {
        return jdbc.query("""
            select r.id, r.name, r.vehicle_id, v.registration, v.capacity, r.driver_name, r.driver_phone,
                   (select count(*) from transport_assignment a where a.route_id = r.id and a.status = 'ACTIVE'), r.fee_paise
              from transport_route r left join vehicle v on v.tenant_id = r.tenant_id and v.id = r.vehicle_id
             where r.campus_id = ? and r.active and (?::uuid is null or r.id = ?::uuid) order by r.name
            """, (rs, i) -> new RouteView(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4), (Integer) rs.getObject(5), rs.getString(6),
                rs.getString(7), rs.getInt(8), rs.getLong(9), jdbc.query("select id, sequence, name, pickup_time from route_stop where route_id = ? order by sequence",
                (r2, j) -> new StopView(r2.getObject(1, UUID.class), r2.getInt(2), r2.getString(3), r2.getObject(4, LocalTime.class)), rs.getObject(1, UUID.class))),
            campusId, only, only);
    }

    private List<BoardingView> events(JdbcTemplate jdbc, UUID routeId, UUID studentId, LocalDate day) {
        return jdbc.query("""
            select student_person_id, trip, event, trip_date, recorded_at from boarding_event
             where route_id = ? and student_person_id = ? and trip_date = ? order by recorded_at
            """, (rs, i) -> new BoardingView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, LocalDate.class),
                rs.getObject(5, OffsetDateTime.class), false), routeId, studentId, day);
    }

    private void outbox(JdbcTemplate jdbc, RequestContext ctx, UUID studentId, String event, Map<String, Object> payload) {
        try {
            jdbc.update("insert into outbox_event (tenant_id, aggregate_type, aggregate_id, event_type, payload) values (?, 'student', ?, ?, ?::jsonb)",
                ctx.tenant().value(), studentId.toString(), event, json.writeValueAsString(payload));
        } catch (JacksonException e) {
            throw new IllegalStateException(e);
        }
    }
}
