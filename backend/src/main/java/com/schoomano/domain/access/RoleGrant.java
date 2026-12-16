package com.schoomano.domain.access;

import com.schoomano.domain.tenancy.ScopeNode;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;

/** A role held for a scope. {@code custom} holds the permissions of a school-defined role; it is null for the built-in roles. */
public record RoleGrant(String roleKey, ScopeNode scope, Instant validFrom, Instant validTo, Set<Permission> custom) {
    public RoleGrant {
        Objects.requireNonNull(roleKey, "roleKey");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(validFrom, "validFrom");
    }

    public RoleGrant(String roleKey, ScopeNode scope, Instant validFrom, Instant validTo) {
        this(roleKey, scope, validFrom, validTo, null);
    }

    public boolean isActiveAt(Instant now) {
        return !now.isBefore(validFrom) && (validTo == null || now.isBefore(validTo));
    }

    /** What this grant allows: the school's own bundle for a custom role (never more than the allowed set), else the built-in bundle. */
    public Set<Permission> permissions(RoleCatalog catalog) {
        if (custom != null) {
            Set<Permission> allowed = CustomRolePermissions.allowed();
            allowed.retainAll(custom);
            return allowed;
        }
        return catalog.permissionsOf(roleKey);
    }
}
