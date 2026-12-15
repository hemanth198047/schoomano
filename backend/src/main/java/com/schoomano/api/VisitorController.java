package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * M21 visitor log. The campus office records who came in, why and whom they came to see, and closes the visit at
 * check-out. Entries are permanent; a badge number can be on only one person inside at a time.
 */
@RestController
@RequestMapping("/api/v1")
public class VisitorController {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;

    public VisitorController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record VisitCreate(@NotBlank @Size(min = 2, max = 120) String visitorName, @Size(max = 120) String organisation,
                              @Pattern(regexp = "^[0-9+ -]{6,20}$") String phone, @NotBlank @Size(min = 2, max = 200) String purpose,
                              UUID hostPersonId, @Pattern(regexp = "^[A-Za-z0-9-]{1,12}$") String badgeNo,
                              @Pattern(regexp = "AADHAAR|PASSPORT|DRIVING_LICENCE|VOTER_ID|PAN|EMPLOYEE_ID|OTHER") String idChecked) { }

    public record VisitView(UUID id, String visitorName, String organisation, String phone, String purpose, String host, String badgeNo,
                            OffsetDateTime checkedInAt, String checkedInBy, OffsetDateTime checkedOutAt, boolean inside, String idChecked) { }

    public record ExpectedCreate(@NotBlank @Size(min = 2, max = 120) String visitorName, @Size(max = 120) String organisation,
                                 @NotBlank @Size(min = 2, max = 200) String purpose, @NotNull LocalDate expectedOn) { }

    public record Arrival(@Pattern(regexp = "^[0-9+ -]{6,20}$") String phone, @Pattern(regexp = "^[A-Za-z0-9-]{1,12}$") String badgeNo) { }

    public record ExpectedView(UUID id, String visitorName, String organisation, String purpose, LocalDate expectedOn, String host, String status) { }

    public record PassCreate(@NotNull UUID studentId, LocalDate validOn, @NotBlank @Size(min = 3, max = 200) String reason,
                             @NotBlank @Size(min = 2, max = 80) String collectorName, @NotBlank @Size(min = 2, max = 40) String collectorRelation,
                             @Pattern(regexp = "^[0-9+ -]{6,20}$") String collectorPhone) { }

    public record PassView(UUID id, UUID studentId, String student, LocalDate validOn, String reason, String collectorName,
                           String collectorRelation, String collectorPhone, String status, String issuedBy, OffsetDateTime releasedAt,
                           String releasedBy) { }

    /** The office lets a child leave during the day with a named adult. */
    @PostMapping("/campuses/{campusId}/gate-passes")
    @ResponseStatus(HttpStatus.CREATED)
    public PassView issuePass(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody PassCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.VISITOR_EXPECT, campusId);
            LocalDate day = req.validOn() == null ? LocalDate.now(IST) : req.validOn();
            UUID id;
            try {
                id = jdbc.queryForObject("""
                    insert into gate_pass (tenant_id, campus_id, student_person_id, valid_on, reason, collector_name, collector_relation, collector_phone, issued_by)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), campusId, req.studentId(), day, req.reason().trim(), req.collectorName().trim(),
                    req.collectorRelation().trim(), req.collectorPhone() == null ? null : req.collectorPhone().trim(), ctx.actor().personId());
            } catch (DuplicateKeyException e) {
                throw new ApiException(HttpStatus.CONFLICT, "pass_open", "This child already has an open pass for that day.");
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("not enrolled")) {
                    throw ApiException.badRequest("not_enrolled", "This child is not enrolled at this campus.");
                }
                throw ApiException.badRequest("invalid_day", "A pass is for today or the coming week.");
            }
            audit.write(jdbc, ctx, "gate_pass.issued", "gate_pass", id.toString(), "SUCCESS", req.reason().trim(), Map.of("studentId", req.studentId().toString()));
            return passes(jdbc, "p.id = ?", id).get(0);
        });
    }

    @GetMapping("/campuses/{campusId}/gate-passes")
    public List<PassView> listPasses(RequestContext ctx, @PathVariable UUID campusId, @RequestParam(required = false) LocalDate on) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.VISITOR_READ, campusId);
            return passes(jdbc, "p.campus_id = ? and p.valid_on = ?", campusId, on == null ? LocalDate.now(IST) : on);
        });
    }

    /** The gate lets the child go against an open pass, on its day; the guardians are told. */
    @PostMapping("/gate-passes/{id}/release")
    public PassView releasePass(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.VISITOR_RECORD, passCampus(jdbc, id));
            int n;
            try {
                n = jdbc.update("update gate_pass set status = 'RELEASED', released_by = ?, released_at = now() where id = ? and status = 'ISSUED'", ctx.actor().personId(), id);
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "wrong_day", "This pass works only on the day it was issued for.");
            }
            if (n == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "pass_closed", "This pass has already been used or cancelled.");
            }
            int told = jdbc.queryForObject("select gate_pass_notify(?)", Integer.class, id);
            audit.write(jdbc, ctx, "gate_pass.released", "gate_pass", id.toString(), "SUCCESS", null, Map.of("guardiansTold", told));
            return passes(jdbc, "p.id = ?", id).get(0);
        });
    }

    @PostMapping("/gate-passes/{id}/cancel")
    public PassView cancelPass(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.VISITOR_EXPECT, passCampus(jdbc, id));
            if (jdbc.update("update gate_pass set status = 'CANCELLED' where id = ? and status = 'ISSUED'", id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "pass_closed", "This pass has already been used or cancelled.");
            }
            audit.write(jdbc, ctx, "gate_pass.cancelled", "gate_pass", id.toString(), "SUCCESS", null, Map.of());
            return passes(jdbc, "p.id = ?", id).get(0);
        });
    }

    private UUID passCampus(JdbcTemplate jdbc, UUID id) {
        return jdbc.query("select campus_id from gate_pass where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id).stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private List<PassView> passes(JdbcTemplate jdbc, String where, Object... args) {
        return jdbc.query("""
            select p.id, p.student_person_id, trim(coalesce(s.given_name, '') || ' ' || coalesce(s.family_name, '')), p.valid_on, p.reason, p.collector_name,
                   p.collector_relation, p.collector_phone, p.status, trim(coalesce(i.given_name, '') || ' ' || coalesce(i.family_name, '')),
                   p.released_at, trim(coalesce(r.given_name, '') || ' ' || coalesce(r.family_name, ''))
              from gate_pass p join person s on s.tenant_id = p.tenant_id and s.id = p.student_person_id
              join person i on i.tenant_id = p.tenant_id and i.id = p.issued_by
              left join person r on r.tenant_id = p.tenant_id and r.id = p.released_by
             where """ + " " + where + " order by p.valid_on, p.issued_at",
            (rs, n) -> new PassView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, LocalDate.class), rs.getString(5),
                rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10), rs.getObject(11, OffsetDateTime.class),
                rs.getString(12) == null || rs.getString(12).isEmpty() ? null : rs.getString(12)), args);
    }

    public record CollectorCreate(@NotBlank @Size(min = 2, max = 80) String name, @NotBlank @Size(min = 2, max = 40) String relation,
                                  @Pattern(regexp = "^[0-9+ -]{6,20}$") String phone) { }

    public record CollectorView(UUID id, UUID studentId, String name, String relation, String phone, String addedBy) { }

    /** The adults the family has named as allowed to collect this child. The gate-pass form offers them. */
    @GetMapping("/students/{studentId}/collectors")
    public List<CollectorView> collectors(RequestContext ctx, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.VISITOR_READ, studentCampus(jdbc, studentId));
            return collectorRows(jdbc, "c.student_person_id = ? and c.status = 'ACTIVE'", studentId);
        });
    }

    @PostMapping("/students/{studentId}/collectors")
    @ResponseStatus(HttpStatus.CREATED)
    public CollectorView addCollector(RequestContext ctx, @PathVariable UUID studentId, @Valid @RequestBody CollectorCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.VISITOR_EXPECT, studentCampus(jdbc, studentId));
            UUID id;
            try {
                id = jdbc.queryForObject("""
                    insert into authorised_collector (tenant_id, student_person_id, name, relation, phone, added_by) values (?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), studentId, req.name().trim(), req.relation().trim(),
                    req.phone() == null || req.phone().isBlank() ? null : req.phone().trim(), ctx.actor().personId());
            } catch (DuplicateKeyException e) {
                throw new ApiException(HttpStatus.CONFLICT, "duplicate_collector", "This adult is already on the child's list.");
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "too_many_collectors", "A child can have at most six named adults; remove one first.");
            }
            audit.write(jdbc, ctx, "collector.added", "student", studentId.toString(), "SUCCESS", null, Map.of("collectorId", id.toString()));
            return collectorRows(jdbc, "c.id = ?", id).get(0);
        });
    }

    @PostMapping("/collectors/{id}/retire")
    public Map<String, Object> retireCollector(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID studentId = jdbc.query("select student_person_id from authorised_collector where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            require(jdbc, ctx, Permission.VISITOR_EXPECT, studentCampus(jdbc, studentId));
            if (jdbc.update("update authorised_collector set status = 'RETIRED', retired_by = ?, retired_at = now() where id = ? and status = 'ACTIVE'",
                ctx.actor().personId(), id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_retired", "This adult is already off the list.");
            }
            audit.write(jdbc, ctx, "collector.retired", "student", studentId.toString(), "SUCCESS", null, Map.of("collectorId", id.toString()));
            return Map.of("retired", true);
        });
    }

    private UUID studentCampus(JdbcTemplate jdbc, UUID studentId) {
        return jdbc.query("select campus_id from student_enrollment where student_person_id = ? and status = 'ENROLLED' limit 1",
            (rs, i) -> rs.getObject(1, UUID.class), studentId).stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private List<CollectorView> collectorRows(JdbcTemplate jdbc, String where, Object arg) {
        return jdbc.query("""
            select c.id, c.student_person_id, c.name, c.relation, c.phone, trim(coalesce(a.given_name, '') || ' ' || coalesce(a.family_name, ''))
              from authorised_collector c join person a on a.tenant_id = c.tenant_id and a.id = c.added_by
             where %s order by c.added_at
            """.formatted(where), (rs, i) -> new CollectorView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getString(4), rs.getString(5), rs.getString(6)), arg);
    }

    @PostMapping("/campuses/{campusId}/visits")
    @ResponseStatus(HttpStatus.CREATED)
    public VisitView checkIn(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody VisitCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.VISITOR_RECORD, campusId);
            if (req.hostPersonId() != null && jdbc.queryForObject(
                "select count(*) from staff_profile where person_id = ? and campus_id = ? and status = 'ACTIVE'", Long.class, req.hostPersonId(), campusId) == 0) {
                throw ApiException.badRequest("unknown_host", "Choose a member of this campus's staff to visit.");
            }
            try {
                UUID id = jdbc.queryForObject("""
                    insert into visitor_visit (tenant_id, campus_id, visitor_name, organisation, phone, purpose, host_person_id, badge_no, checked_in_by, id_checked)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), campusId, req.visitorName().trim(), blank(req.organisation()), blank(req.phone()),
                    req.purpose().trim(), req.hostPersonId(), blank(req.badgeNo()), ctx.actor().personId(), req.idChecked());
                audit.write(jdbc, ctx, "visitor.checked_in", "visitor_visit", id.toString(), "SUCCESS", null, Map.of());
                if (req.hostPersonId() != null) {
                    jdbc.queryForObject("select notice_tell_staff('VISITOR', ?, ?, ?, ?::uuid[], null)", Integer.class, campusId,
                        "Visitor here to see you: " + req.visitorName().trim(),
                        req.visitorName().trim() + " has arrived at the gate. Purpose: " + req.purpose().trim() + ".", "{" + req.hostPersonId() + "}");
                }
                return visits(jdbc, "v.id = ?", id).get(0);
            } catch (DataIntegrityViolationException e) {
                if (String.valueOf(e.getMostSpecificCause().getMessage()).contains("visitor_badge_in_use")) {
                    throw new ApiException(HttpStatus.CONFLICT, "badge_in_use", "That badge is already on someone inside.");
                }
                throw e;
            }
        });
    }

    /** view=inside (default) lists who is on campus now; view=today lists every visit since midnight, India time. */
    @GetMapping("/campuses/{campusId}/visits")
    public List<VisitView> list(RequestContext ctx, @PathVariable UUID campusId, @RequestParam(defaultValue = "inside") String view) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.VISITOR_READ, campusId);
            return switch (view) {
                case "inside" -> visits(jdbc, "v.campus_id = ? and v.checked_out_at is null", campusId);
                case "today" -> visits(jdbc, "v.campus_id = ? and v.checked_in_at >= ?", campusId, LocalDate.now(IST).atStartOfDay(IST).toOffsetDateTime());
                default -> throw ApiException.badRequest("invalid_view", "View must be inside or today.");
            };
        });
    }

    public record HostView(UUID personId, String name, String designation) { }

    /** Who a visitor can be here to see. The front desk needs the names but not the rest of the staff records. */
    @GetMapping("/campuses/{campusId}/visit-hosts")
    public List<HostView> hosts(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.VISITOR_RECORD, campusId);
            return jdbc.query("""
                select s.person_id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), s.designation
                  from staff_profile s join person p on p.tenant_id = s.tenant_id and p.id = s.person_id
                 where s.campus_id = ? and s.status = 'ACTIVE' order by 2 limit 500
                """, (rs, i) -> new HostView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)), campusId);
        });
    }

    @PostMapping("/visits/{id}/checkout")
    public VisitView checkOut(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = jdbc.queryForList("select campus_id from visitor_visit where id = ?", UUID.class, id).stream().findFirst().orElseThrow(ApiException::notFound);
            require(jdbc, ctx, Permission.VISITOR_RECORD, campusId);
            if (jdbc.update("update visitor_visit set checked_out_at = clock_timestamp(), checked_out_by = ? where id = ? and checked_out_at is null",
                ctx.actor().personId(), id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_out", "This visitor has already checked out.");
            }
            audit.write(jdbc, ctx, "visitor.checked_out", "visitor_visit", id.toString(), "SUCCESS", null, Map.of());
            // Whoever the visitor came to see is told they have gone, so they are not left waiting for them.
            jdbc.query("select visitor_name, host_person_id from visitor_visit where id = ? and host_person_id is not null", rs -> {
                jdbc.queryForObject("select notice_tell_staff('VISITOR', ?, ?, ?, ?::uuid[], null)", Integer.class, campusId,
                    "Visitor has left: " + rs.getString(1), rs.getString(1) + " has checked out at the gate.", "{" + rs.getObject(2, UUID.class) + "}");
            }, id);
            return visits(jdbc, "v.id = ?", id).get(0);
        });
    }

    // ---- pre-registered visitors -----------------------------------------------------------------------------

    /** A staff member announces a guest for today or up to 30 days ahead. The host is always the person announcing. */
    @PostMapping("/campuses/{campusId}/expected-visitors")
    @ResponseStatus(HttpStatus.CREATED)
    public ExpectedView announce(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody ExpectedCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.VISITOR_EXPECT, campusId);
            LocalDate today = LocalDate.now(IST);
            if (req.expectedOn().isBefore(today) || req.expectedOn().isAfter(today.plusDays(30))) {
                throw ApiException.badRequest("invalid_date", "Choose today or a day within the next 30 days.");
            }
            if (jdbc.queryForObject("select count(*) from staff_profile where person_id = ? and campus_id = ? and status = 'ACTIVE'", Long.class,
                ctx.actor().personId(), campusId) == 0) {
                throw ApiException.badRequest("no_profile", "Only staff of this campus can announce a visitor.");
            }
            UUID id = jdbc.queryForObject("""
                insert into expected_visitor (tenant_id, campus_id, host_person_id, visitor_name, organisation, purpose, expected_on) values (?, ?, ?, ?, ?, ?, ?) returning id
                """, UUID.class, ctx.tenant().value(), campusId, ctx.actor().personId(), req.visitorName().trim(), blank(req.organisation()), req.purpose().trim(), req.expectedOn());
            audit.write(jdbc, ctx, "visitor.announced", "expected_visitor", id.toString(), "SUCCESS", null, Map.of());
            return expected(jdbc, "e.id = ?", id).get(0);
        });
    }

    /** view=today (the gate: everyone still expected today) or view=mine (the caller's own announcements from today on). */
    @GetMapping("/campuses/{campusId}/expected-visitors")
    public List<ExpectedView> expectedList(RequestContext ctx, @PathVariable UUID campusId, @RequestParam(defaultValue = "mine") String view) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            LocalDate today = LocalDate.now(IST);
            return switch (view) {
                case "today" -> {
                    require(jdbc, ctx, Permission.VISITOR_RECORD, campusId);
                    yield expected(jdbc, "e.campus_id = ? and e.expected_on = ? and e.status = 'EXPECTED'", campusId, today);
                }
                case "mine" -> {
                    require(jdbc, ctx, Permission.VISITOR_EXPECT, campusId);
                    yield expected(jdbc, "e.campus_id = ? and e.host_person_id = ? and e.expected_on >= ? and e.status = 'EXPECTED'", campusId, ctx.actor().personId(), today);
                }
                default -> throw ApiException.badRequest("invalid_view", "View must be today or mine.");
            };
        });
    }

    @PostMapping("/expected-visitors/{id}/cancel")
    public ExpectedView cancelExpected(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID host = jdbc.queryForList("select host_person_id from expected_visitor where id = ?", UUID.class, id).stream().findFirst().orElseThrow(ApiException::notFound);
            if (!host.equals(ctx.actor().personId())) {
                throw ApiException.notFound();
            }
            if (jdbc.update("update expected_visitor set status = 'CANCELLED' where id = ? and status = 'EXPECTED'", id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_closed", "This announcement is already closed.");
            }
            audit.write(jdbc, ctx, "visitor.announcement_cancelled", "expected_visitor", id.toString(), "SUCCESS", null, Map.of());
            return expected(jdbc, "e.id = ?", id).get(0);
        });
    }

    /** The gate checks an announced guest in: the visit is created from the announcement and the host is told. */
    @PostMapping("/expected-visitors/{id}/arrive")
    public VisitView arrive(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody(required = false) Arrival req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            var row = jdbc.queryForList("select campus_id, host_person_id, visitor_name, organisation, purpose, status from expected_visitor where id = ?", id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            UUID campusId = (UUID) row.get("campus_id");
            require(jdbc, ctx, Permission.VISITOR_RECORD, campusId);
            if (!"EXPECTED".equals(row.get("status"))) {
                throw new ApiException(HttpStatus.CONFLICT, "already_closed", "This announcement is already closed.");
            }
            if (!LocalDate.now(IST).equals(jdbc.queryForObject("select expected_on from expected_visitor where id = ?", LocalDate.class, id))) {
                throw new ApiException(HttpStatus.CONFLICT, "not_today", "This guest is expected on another day.");
            }
            UUID host = (UUID) row.get("host_person_id");
            String name = (String) row.get("visitor_name");
            String purpose = (String) row.get("purpose");
            try {
                UUID visit = jdbc.queryForObject("""
                    insert into visitor_visit (tenant_id, campus_id, visitor_name, organisation, phone, purpose, host_person_id, badge_no, checked_in_by)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), campusId, name, row.get("organisation"), req == null ? null : blank(req.phone()), purpose, host,
                    req == null ? null : blank(req.badgeNo()), ctx.actor().personId());
                jdbc.update("update expected_visitor set status = 'ARRIVED', visit_id = ? where id = ?", visit, id);
                audit.write(jdbc, ctx, "visitor.checked_in", "visitor_visit", visit.toString(), "SUCCESS", null, Map.of("announced", true));
                jdbc.queryForObject("select notice_tell_staff('VISITOR', ?, ?, ?, ?::uuid[], null)", Integer.class, campusId,
                    "Visitor here to see you: " + name, name + " has arrived at the gate. Purpose: " + purpose + ".", "{" + host + "}");
                return visits(jdbc, "v.id = ?", visit).get(0);
            } catch (DataIntegrityViolationException e) {
                if (String.valueOf(e.getMostSpecificCause().getMessage()).contains("visitor_badge_in_use")) {
                    throw new ApiException(HttpStatus.CONFLICT, "badge_in_use", "That badge is already on someone inside.");
                }
                throw e;
            }
        });
    }

    private List<ExpectedView> expected(JdbcTemplate jdbc, String where, Object... args) {
        return jdbc.query("""
            select e.id, e.visitor_name, e.organisation, e.purpose, e.expected_on, trim(coalesce(h.given_name, '') || ' ' || coalesce(h.family_name, '')), e.status
              from expected_visitor e join person h on h.tenant_id = e.tenant_id and h.id = e.host_person_id
             where """ + " " + where + " order by e.expected_on, e.created_at limit 300",
            (rs, i) -> new ExpectedView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getObject(5, LocalDate.class),
                rs.getString(6), rs.getString(7)), args);
    }

    private void require(JdbcTemplate jdbc, RequestContext ctx, Permission permission, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, permission, Resource.ordinary("visitor", null, access.campusPath(jdbc, ctx, campusId), null));
    }

    private List<VisitView> visits(JdbcTemplate jdbc, String where, Object... args) {
        return jdbc.query("""
            select v.id, v.visitor_name, v.organisation, v.phone, v.purpose, trim(coalesce(h.given_name, '') || ' ' || coalesce(h.family_name, '')),
                   v.badge_no, v.checked_in_at, trim(coalesce(b.given_name, '') || ' ' || coalesce(b.family_name, '')), v.checked_out_at, v.id_checked
              from visitor_visit v
              left join person h on h.tenant_id = v.tenant_id and h.id = v.host_person_id
              left join person b on b.tenant_id = v.tenant_id and b.id = v.checked_in_by
             where """ + " " + where + " order by v.checked_in_at desc limit 300",
            (rs, i) -> new VisitView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6) == null || rs.getString(6).isBlank() ? null : rs.getString(6), rs.getString(7), rs.getObject(8, OffsetDateTime.class),
                rs.getString(9), rs.getObject(10, OffsetDateTime.class), rs.getObject(10, OffsetDateTime.class) == null, rs.getString(11)), args);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
