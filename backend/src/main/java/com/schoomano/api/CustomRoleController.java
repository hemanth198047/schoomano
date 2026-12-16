package com.schoomano.api;

import com.schoomano.domain.access.CustomRolePermissions;
import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.domain.tenancy.ScopePath;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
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

/**
 * A school's own roles (ROLE_GRANT_MANAGE, held by the group's administrators). A role is a named bundle of everyday permissions
 * drawn from a short allowed list; it is given to staff for one campus through the usual staff screen. Money, roles, configuration,
 * people, imports and restricted records can never be part of it.
 */
@RestController
@RequestMapping("/api/v1/custom-roles")
public class CustomRoleController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;

    public CustomRoleController(TenantTx tenantTx, Authorizer authz, AuditWriter audit) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
    }

    public record RoleRequest(@NotBlank @Size(min = 3, max = 60) String name, @Size(max = 300) String description, @NotEmpty List<String> permissions) { }

    public record PermissionView(String key, String label) { }

    public record CustomRoleView(UUID id, String roleKey, String name, String description, List<String> permissions, int holders, OffsetDateTime retiredAt) { }

    public record Catalog(List<PermissionView> permissions, List<CustomRoleView> roles) { }

    @GetMapping
    public Catalog list(RequestContext ctx) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx);
            return catalog(jdbc);
        });
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Catalog create(RequestContext ctx, @Valid @RequestBody RoleRequest req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx);
            String[] perms = checked(req);
            String key = "custom_" + slug(req.name());
            if (jdbc.queryForObject("select count(*) from custom_role where role_key = ?", Integer.class, key) > 0) {
                key = key + "_" + UUID.randomUUID().toString().substring(0, 4);
            }
            try {
                jdbc.update("""
                    insert into custom_role (tenant_id, role_key, display_name, description, permissions, created_by)
                    values (?, ?, ?, ?, ?, ?)
                    """, ctx.tenant().value(), key, req.name().trim(), blank(req.description()), perms, ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "name_in_use", "A role with that name already exists.");
            }
            audit.write(jdbc, ctx, "custom_role.created", "custom_role", key, "SUCCESS", null, Map.of("permissions", String.join(",", perms)));
            return catalog(jdbc);
        });
    }

    @PostMapping("/{id}")
    public Catalog edit(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody RoleRequest req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx);
            String[] perms = checked(req);
            String key = live(jdbc, id);
            try {
                jdbc.update("update custom_role set display_name = ?, description = ?, permissions = ? where id = ?",
                    req.name().trim(), blank(req.description()), perms, id);
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "name_in_use", "A role with that name already exists.");
            }
            audit.write(jdbc, ctx, "custom_role.edited", "custom_role", key, "SUCCESS", null, Map.of("permissions", String.join(",", perms)));
            return catalog(jdbc);
        });
    }

    @PostMapping("/{id}/retire")
    public Catalog retire(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx);
            String key = live(jdbc, id);
            Integer holders = jdbc.queryForObject("""
                select count(*) from role_grant where role_key = ? and (valid_to is null or valid_to > now())
                """, Integer.class, key);
            if (holders != null && holders > 0) {
                throw new ApiException(HttpStatus.CONFLICT, "role_in_use", "Someone still has this role. End it for them first.");
            }
            jdbc.update("update custom_role set retired_at = now(), retired_by = ? where id = ?", ctx.actor().personId(), id);
            audit.write(jdbc, ctx, "custom_role.retired", "custom_role", key, "SUCCESS", null, Map.of());
            return catalog(jdbc);
        });
    }

    private static String[] checked(RoleRequest req) {
        List<String> bad = new ArrayList<>();
        for (String p : req.permissions()) {
            if (CustomRolePermissions.parse(List.of(p)).isEmpty()) {
                bad.add(p);
            }
        }
        if (!bad.isEmpty()) {
            throw ApiException.badRequest("permission_not_allowed", "A custom role cannot include: " + String.join(", ", bad));
        }
        return req.permissions().stream().distinct().sorted().toArray(String[]::new);
    }

    private static String slug(String name) {
        String s = name.toLowerCase().replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
        s = s.length() > 24 ? s.substring(0, 24) : s;
        return s.length() < 2 ? "role" : s;
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String live(JdbcTemplate jdbc, UUID id) {
        List<String> rows = jdbc.queryForList("select role_key from custom_role where id = ? and retired_at is null", String.class, id);
        if (rows.isEmpty()) {
            throw ApiException.notFound();
        }
        return rows.get(0);
    }

    private Catalog catalog(JdbcTemplate jdbc) {
        List<PermissionView> perms = CustomRolePermissions.labels().entrySet().stream()
            .map(e -> new PermissionView(e.getKey().name(), e.getValue())).sorted(Comparator.comparing(PermissionView::label)).toList();
        List<CustomRoleView> roles = jdbc.query("""
            select c.id, c.role_key, c.display_name, c.description, c.permissions, c.retired_at,
                   (select count(*) from role_grant g where g.role_key = c.role_key and (g.valid_to is null or g.valid_to > now()))
              from custom_role c where c.retired_at is null order by lower(c.display_name)
            """, (rs, i) -> new CustomRoleView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                List.of((String[]) rs.getArray(5).getArray()), rs.getInt(7), rs.getObject(6, OffsetDateTime.class)));
        return new Catalog(perms, roles);
    }

    private void require(JdbcTemplate jdbc, RequestContext ctx) {
        authz.requireOrNotFound(jdbc, ctx, Permission.ROLE_GRANT_MANAGE, Resource.ordinary("role_grant", null, ScopePath.group(ctx.tenant()), null));
    }
}
