package com.schoomano.api;

import com.schoomano.domain.access.GuardianLink;
import com.schoomano.domain.config.ConfigResolver;
import com.schoomano.domain.config.ResolvedConfig;
import com.schoomano.domain.tenancy.ScopePath;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.TenantTx;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * M12 guardian health summary. A guardian can read, never change, the short health summary the school holds for their own child
 * (blood group, allergies, conditions, medicines, emergency flag), only when the school has published the flag
 * "flag.guardian.health_view" as true. Visits, screenings, vaccinations and staff notes are never shown. Only a full ACTIVE
 * link counts: a RESTRICTED, suspended or ended link sees nothing. Every read is audited. Without the flag the answer is the same
 * "not found" a stranger gets.
 */
@RestController
@RequestMapping("/api/v1")
public class GuardianHealthController {

    static final String FLAG = "flag.guardian.health_view";

    private final TenantTx tenantTx;
    private final AuditWriter audit;

    public GuardianHealthController(TenantTx tenantTx, AuditWriter audit) {
        this.tenantTx = tenantTx;
        this.audit = audit;
    }

    public record Summary(UUID studentId, String bloodGroup, String allergies, String conditions, String medicines,
                          String emergencyFlag, OffsetDateTime updatedAt) { }

    @GetMapping("/students/{studentId}/health-summary")
    public Summary summary(RequestContext ctx, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Instant now = Instant.now();
            boolean linked = ctx.actor().guardianLinks().stream()
                .anyMatch(l -> l.studentId().equals(studentId) && l.status() == GuardianLink.Status.ACTIVE && l.isUsableAt(now));
            boolean on = ConfigResolver.resolve(ConfigController.entries(jdbc, FLAG), FLAG, ScopePath.group(ctx.tenant()), now)
                .map(ResolvedConfig::valueJson).map("true"::equals).orElse(false);
            if (!linked || !on) {
                throw ApiException.notFound();
            }
            Summary s = jdbc.query("""
                select blood_group, allergies, conditions, medicines, emergency_flag, updated_at from health_record where student_person_id = ?
                """, (rs, i) -> new Summary(studentId, rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                    rs.getObject(6, OffsetDateTime.class)), studentId).stream().findFirst().orElse(new Summary(studentId, null, null, null, null, null, null));
            audit.write(jdbc, ctx, "health.summary_viewed_by_guardian", "student", studentId.toString(), "SUCCESS", null, Map.of());
            return s;
        });
    }
}
