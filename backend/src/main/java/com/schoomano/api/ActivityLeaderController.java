package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.OffsetDateTime;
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

/** M18: leaders of an activity are members of the campus's staff, up to three; the campus office appoints and ends them. */
@RestController
@RequestMapping("/api/v1")
public class ActivityLeaderController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;

    public ActivityLeaderController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record LeaderCreate(@NotNull UUID personId) { }

    public record LeaderView(UUID id, UUID personId, String name, OffsetDateTime addedAt) { }

    public record MyActivity(UUID id, String name, String kind, String status, int members) { }

    @PostMapping("/activities/{id}/leaders")
    @ResponseStatus(HttpStatus.CREATED)
    public LeaderView appoint(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody LeaderCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = campusOf(jdbc, id);
            require(jdbc, ctx, Permission.ACTIVITY_MANAGE, id, campusId);
            try {
                UUID leader = jdbc.queryForObject("insert into activity_leader (tenant_id, activity_id, person_id, added_by) values (?, ?, ?, ?) returning id",
                    UUID.class, ctx.tenant().value(), id, req.personId(), ctx.actor().personId());
                audit.write(jdbc, ctx, "activity.leader_appointed", "activity", id.toString(), "SUCCESS", null, Map.of("personId", req.personId().toString()));
                String name = jdbc.queryForObject("select name from activity where id = ?", String.class, id);
                jdbc.queryForObject("select notice_tell_staff('ACTIVITY', ?, ?, ?, ?::uuid[], null)", Integer.class, campusId,
                    "You lead " + name, "You have been made a leader of " + name + ". You can see it under your activities.", "{" + req.personId() + "}");
                return leaders(jdbc, "l.id = ?", leader).get(0);
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("activity_leader_one_active")) {
                    throw new ApiException(HttpStatus.CONFLICT, "already_leader", "This person already leads the activity.");
                }
                if (m.contains("at most 3")) {
                    throw new ApiException(HttpStatus.CONFLICT, "too_many_leaders", "An activity can have at most 3 leaders.");
                }
                if (m.contains("closed")) {
                    throw new ApiException(HttpStatus.CONFLICT, "activity_closed", "This activity is closed.");
                }
                if (m.contains("staff of the campus")) {
                    throw ApiException.badRequest("unknown_leader", "Choose a member of this campus's staff.");
                }
                throw e;
            }
        });
    }

    @GetMapping("/activities/{id}/leaders")
    public List<LeaderView> list(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.ACTIVITY_READ, id, campusOf(jdbc, id));
            return leaders(jdbc, "l.activity_id = ? and l.ended_at is null", id);
        });
    }

    @PostMapping("/activity-leaders/{id}/end")
    public Map<String, Object> end(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID activityId = jdbc.queryForList("select activity_id from activity_leader where id = ?", UUID.class, id).stream().findFirst().orElseThrow(ApiException::notFound);
            require(jdbc, ctx, Permission.ACTIVITY_MANAGE, activityId, campusOf(jdbc, activityId));
            if (jdbc.update("update activity_leader set ended_at = now() where id = ? and ended_at is null", id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_ended", "This appointment has already ended.");
            }
            audit.write(jdbc, ctx, "activity.leader_ended", "activity", activityId.toString(), "SUCCESS", null, Map.of());
            return Map.of("ended", true);
        });
    }

    /** The activities of a year that the caller leads. */
    @GetMapping("/academic-years/{yearId}/my-activities")
    public List<MyActivity> mine(RequestContext ctx, @PathVariable UUID yearId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            var year = access.loadYear(jdbc, ctx, yearId);
            authz.requireOrNotFound(jdbc, ctx, Permission.ACTIVITY_READ, Resource.ordinary("activity", null, access.campusPath(jdbc, ctx, year.campusId()), null));
            return jdbc.query("""
                select a.id, a.name, a.kind, a.status, (select count(*) from activity_member m where m.activity_id = a.id and m.status = 'ACTIVE')::int
                  from activity a join activity_leader l on l.tenant_id = a.tenant_id and l.activity_id = a.id and l.ended_at is null
                 where a.academic_year_id = ? and l.person_id = ? order by a.name
                """, (rs, i) -> new MyActivity(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5)), yearId, ctx.actor().personId());
        });
    }

    private UUID campusOf(JdbcTemplate jdbc, UUID activityId) {
        return jdbc.queryForList("select campus_id from activity where id = ?", UUID.class, activityId).stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private void require(JdbcTemplate jdbc, RequestContext ctx, Permission p, UUID activityId, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, p, Resource.ordinary("activity", activityId, access.campusPath(jdbc, ctx, campusId), null));
    }

    private List<LeaderView> leaders(JdbcTemplate jdbc, String where, Object... args) {
        return jdbc.query("select l.id, l.person_id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), l.added_at "
            + "from activity_leader l join person p on p.tenant_id = l.tenant_id and p.id = l.person_id where " + where + " order by l.added_at",
            (rs, i) -> new LeaderView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, OffsetDateTime.class)), args);
    }
}
