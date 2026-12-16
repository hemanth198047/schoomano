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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * M17 papers of vehicles (insurance, fitness, PUC, permit) and drivers (licence, badge) with their expiry. A newer paper of the
 * same kind replaces the current one, which stays on record. The list shows what has expired or expires within 30 days first.
 */
@RestController
@RequestMapping("/api/v1")
public class TransportDocumentController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;

    public TransportDocumentController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record VehicleDocument(@NotNull @Pattern(regexp = "INSURANCE|FITNESS|PUC|PERMIT|OTHER") String kind,
                                  @NotBlank @Size(min = 2, max = 60) String reference, LocalDate issuedOn, @NotNull LocalDate validUntil) { }

    public record DriverDocument(@NotNull UUID personId, @NotNull @Pattern(regexp = "LICENCE|BADGE|OTHER") String kind,
                                 @NotBlank @Size(min = 2, max = 60) String reference, LocalDate issuedOn, @NotNull LocalDate validUntil) { }

    public record DocumentView(UUID id, String subjectType, UUID subjectId, String subject, String kind, String reference, LocalDate issuedOn,
                               LocalDate validUntil, String state, long daysLeft) { }

    @PostMapping("/vehicles/{id}/documents")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, UUID> addVehicle(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody VehicleDocument req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = jdbc.query("select campus_id from vehicle where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            manage(jdbc, ctx, campusId);
            return Map.of("id", save(jdbc, ctx, campusId, id, null, req.kind(), req.reference(), req.issuedOn(), req.validUntil()));
        });
    }

    @PostMapping("/campuses/{campusId}/driver-documents")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, UUID> addDriver(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody DriverDocument req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, campusId);
            return Map.of("id", save(jdbc, ctx, campusId, null, req.personId(), req.kind(), req.reference(), req.issuedOn(), req.validUntil()));
        });
    }

    private UUID save(JdbcTemplate jdbc, RequestContext ctx, UUID campusId, UUID vehicleId, UUID personId, String kind, String reference,
                      LocalDate issuedOn, LocalDate validUntil) {
        try {
            jdbc.update("""
                update transport_document set superseded_at = now()
                 where superseded_at is null and kind = ? and vehicle_id is not distinct from ? and person_id is not distinct from ?
                """, kind, vehicleId, personId);
            UUID id = jdbc.queryForObject("""
                insert into transport_document (tenant_id, campus_id, vehicle_id, person_id, kind, reference, issued_on, valid_until, recorded_by)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                """, UUID.class, ctx.tenant().value(), campusId, vehicleId, personId, kind, reference.trim(), issuedOn, validUntil, ctx.actor().personId());
            audit.write(jdbc, ctx, "transport.document_recorded", vehicleId != null ? "vehicle" : "person",
                (vehicleId != null ? vehicleId : personId).toString(), "SUCCESS", null, Map.of("kind", kind));
            return id;
        } catch (DataIntegrityViolationException e) {
            String m = String.valueOf(e.getMostSpecificCause().getMessage());
            if (m.contains("staff")) {
                throw ApiException.badRequest("not_staff", "A driver must be a staff member.");
            }
            throw ApiException.badRequest("invalid_document", "Check the kind and that the paper ends after it starts.");
        }
    }

    /** Current papers, those expired or running out first. {@code scope=attention} keeps only expired or expiring within 30 days. */
    @GetMapping("/campuses/{campusId}/transport-documents")
    public List<DocumentView> list(RequestContext ctx, @PathVariable UUID campusId,
                                   @RequestParam(defaultValue = "all") @Pattern(regexp = "all|attention") String scope) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            authz.requireOrNotFound(jdbc, ctx, Permission.TRANSPORT_READ, Resource.ordinary("transport", null, access.campusPath(jdbc, ctx, campusId), null));
            return jdbc.query("""
                select * from (
                  select d.id, case when d.vehicle_id is not null then 'VEHICLE' else 'DRIVER' end as subject_type,
                         coalesce(d.vehicle_id, d.person_id) as subject_id,
                         coalesce(v.registration, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, ''))) as subject,
                         d.kind, d.reference, d.issued_on, d.valid_until,
                         (d.valid_until - (now() at time zone 'Asia/Kolkata')::date) as days_left
                    from transport_document d left join vehicle v on v.tenant_id = d.tenant_id and v.id = d.vehicle_id
                    left join person p on p.tenant_id = d.tenant_id and p.id = d.person_id
                   where d.campus_id = ? and d.superseded_at is null) x
                 where (? = 'all' or days_left <= 30)
                 order by days_left, subject, kind
                """, (rs, i) -> {
                    long left = rs.getLong(9);
                    return new DocumentView(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getObject(7, LocalDate.class), rs.getObject(8, LocalDate.class),
                        left < 0 ? "EXPIRED" : left <= 30 ? "EXPIRING" : "VALID", left);
                }, campusId, scope);
        });
    }

    private void manage(JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.TRANSPORT_MANAGE, Resource.ordinary("transport", null, access.campusPath(jdbc, ctx, campusId), null));
    }
}
