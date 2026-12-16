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
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** M18 fixtures: matches and events against other schools. Staff who manage the activity schedule them and record the result. */
@RestController
@RequestMapping("/api/v1")
public class ActivityFixtureController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;

    public ActivityFixtureController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record FixtureCreate(@NotNull LocalDate fixtureOn, @NotBlank @Size(min = 2, max = 80) String opponent, @Size(max = 80) String venue,
                                @NotNull @Pattern(regexp = "HOME|AWAY|NEUTRAL") String homeAway) { }

    public record ResultRequest(@NotNull @Min(0) @Max(999) Integer ourScore, @NotNull @Min(0) @Max(999) Integer theirScore) { }

    public record CancelRequest(@NotBlank @Size(min = 5, max = 200) String reason) { }

    public record FixtureView(UUID id, UUID activityId, LocalDate fixtureOn, String opponent, String venue, String homeAway, String status,
                              Integer ourScore, Integer theirScore, String outcome, String cancelReason) { }

    @PostMapping("/activities/{id}/fixtures")
    @ResponseStatus(HttpStatus.CREATED)
    public FixtureView create(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody FixtureCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, campusOf(jdbc, id));
            UUID fixture;
            try {
                fixture = jdbc.queryForObject("""
                    insert into activity_fixture (tenant_id, activity_id, fixture_on, opponent, venue, home_away, created_by)
                    values (?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), id, req.fixtureOn(), req.opponent().trim(),
                    req.venue() == null || req.venue().isBlank() ? null : req.venue().trim(), req.homeAway(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "fixture_rejected", "A closed activity cannot have new fixtures.");
            }
            audit.write(jdbc, ctx, "activity.fixture_scheduled", "activity", id.toString(), "SUCCESS", null, Map.of("fixtureId", fixture.toString()));
            return one(jdbc, fixture);
        });
    }

    @GetMapping("/activities/{id}/fixtures")
    public List<FixtureView> list(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campus = campusOf(jdbc, id);
            authz.requireOrNotFound(jdbc, ctx, Permission.ACTIVITY_READ, Resource.ordinary("activity", null, access.campusPath(jdbc, ctx, campus), null));
            return jdbc.query(SQL + " where f.activity_id = ? order by f.fixture_on desc, f.created_at desc", MAP, id);
        });
    }

    @PostMapping("/activity-fixtures/{id}/result")
    public FixtureView result(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody ResultRequest req) {
        return close(ctx, id, "activity.fixture_played", (jdbc) -> jdbc.update("""
            update activity_fixture set status = 'PLAYED', our_score = ?, their_score = ?, closed_by = ?, closed_at = now()
             where id = ? and status = 'SCHEDULED'
            """, req.ourScore(), req.theirScore(), ctx.actor().personId(), id));
    }

    @PostMapping("/activity-fixtures/{id}/cancel")
    public FixtureView cancel(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody CancelRequest req) {
        return close(ctx, id, "activity.fixture_cancelled", (jdbc) -> jdbc.update("""
            update activity_fixture set status = 'CANCELLED', cancel_reason = ?, closed_by = ?, closed_at = now()
             where id = ? and status = 'SCHEDULED'
            """, req.reason().trim(), ctx.actor().personId(), id));
    }

    private FixtureView close(RequestContext ctx, UUID id, String action, java.util.function.ToIntFunction<JdbcTemplate> change) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campus = jdbc.query("select a.campus_id from activity_fixture f join activity a on a.id = f.activity_id where f.id = ?",
                (rs, i) -> rs.getObject(1, UUID.class), id).stream().findFirst().orElseThrow(ApiException::notFound);
            manage(jdbc, ctx, campus);
            int n;
            try {
                n = change.applyAsInt(jdbc);
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "fixture_rejected", "A fixture cannot be played before its day.");
            }
            if (n == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_closed", "This fixture is already closed.");
            }
            audit.write(jdbc, ctx, action, "activity_fixture", id.toString(), "SUCCESS", null, Map.of());
            return one(jdbc, id);
        });
    }

    private static final String SQL = """
        select f.id, f.activity_id, f.fixture_on, f.opponent, f.venue, f.home_away, f.status, f.our_score, f.their_score, f.cancel_reason
          from activity_fixture f
        """;

    private static final org.springframework.jdbc.core.RowMapper<FixtureView> MAP = (rs, i) -> {
        Integer ours = (Integer) rs.getObject(8);
        Integer theirs = (Integer) rs.getObject(9);
        String outcome = ours == null || theirs == null ? null : ours > theirs ? "WON" : ours < theirs ? "LOST" : "DRAWN";
        return new FixtureView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, LocalDate.class), rs.getString(4), rs.getString(5),
            rs.getString(6), rs.getString(7), ours, theirs, outcome, rs.getString(10));
    };

    private FixtureView one(JdbcTemplate jdbc, UUID id) {
        return jdbc.query(SQL + " where f.id = ?", MAP, id).stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private UUID campusOf(JdbcTemplate jdbc, UUID activityId) {
        return jdbc.query("select campus_id from activity where id = ?", (rs, i) -> rs.getObject(1, UUID.class), activityId)
            .stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private void manage(JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.ACTIVITY_MANAGE, Resource.ordinary("activity", null, access.campusPath(jdbc, ctx, campusId), null));
    }
}
