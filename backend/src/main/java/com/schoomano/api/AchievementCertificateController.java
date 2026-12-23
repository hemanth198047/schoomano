package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.domain.tenancy.ScopePath;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.ScopeDirectory;
import com.schoomano.platform.TenantTx;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** M18: the facts printed on a certificate for one recorded achievement. Voided achievements have none. */
@RestController
@RequestMapping("/api/v1")
public class AchievementCertificateController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final ScopeDirectory scopes;

    public AchievementCertificateController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, ScopeDirectory scopes) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.scopes = scopes;
    }

    public record Certificate(UUID achievementId, String studentName, String activityName, String title, String level, LocalDate achievedOn,
                              String note, String campusName, String leadName, String serial) { }

    @GetMapping("/activity-achievements/{id}/certificate")
    public Certificate certificate(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            List<Object[]> rows = jdbc.query("""
                select x.student_person_id, trim(coalesce(s.given_name, '') || ' ' || coalesce(s.family_name, '')), a.name, x.title, x.level,
                       x.achieved_on, x.note, c.name, a.lead_name
                  from activity_achievement x join activity a on a.tenant_id = x.tenant_id and a.id = x.activity_id
                  join person s on s.tenant_id = x.tenant_id and s.id = x.student_person_id
                  join campus c on c.tenant_id = a.tenant_id and c.id = a.campus_id
                 where x.id = ? and x.voided_at is null
                """, (rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                    rs.getObject(6, LocalDate.class), rs.getString(7), rs.getString(8), rs.getString(9)}, id);
            if (rows.isEmpty()) {
                throw ApiException.notFound();
            }
            Object[] r = rows.get(0);
            UUID studentId = (UUID) r[0];
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.ACTIVITY_READ, Resource.ordinary("activity", studentId, path, studentId));
            audit.write(jdbc, ctx, "activity.certificate_viewed", "activity_achievement", id.toString(), "SUCCESS", null, Map.of());
            return new Certificate(id, (String) r[1], (String) r[2], (String) r[3], (String) r[4], (LocalDate) r[5], (String) r[6], (String) r[7],
                (String) r[8], "ACH-" + id.toString().substring(0, 8).toUpperCase());
        });
    }
}
