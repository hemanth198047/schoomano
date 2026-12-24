package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.domain.tenancy.ScopePath;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.BlobDisk;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** B205: where a school keeps new attachment files. Reading needs CONFIG_READ, changing CONFIG_PUBLISH, at the school group. */
@RestController
@RequestMapping("/api/v1/files/storage")
public class FileStorageController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AttachmentStore store;
    private final BlobDisk disk;

    public FileStorageController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AttachmentStore store, BlobDisk disk) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.store = store;
        this.disk = disk;
    }

    public record Storage(String backend, boolean filesystemAvailable, long databaseFiles, long filesystemFiles) { }

    public record StorageSet(@NotNull @Pattern(regexp = "DATABASE|FILESYSTEM") String backend) { }

    @GetMapping
    public Storage get(RequestContext ctx) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            authz.requireOrNotFound(jdbc, ctx, Permission.CONFIG_READ, Resource.ordinary("file_storage", null, ScopePath.group(ctx.tenant()), null));
            return view(jdbc);
        });
    }

    @PutMapping
    public Storage set(RequestContext ctx, @Valid @RequestBody StorageSet req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Resource r = Resource.ordinary("file_storage", null, ScopePath.group(ctx.tenant()), null);
            authz.requireOrNotFound(jdbc, ctx, Permission.CONFIG_READ, r);
            authz.requireOrForbidden(jdbc, ctx, Permission.CONFIG_PUBLISH, r);
            if ("FILESYSTEM".equals(req.backend()) && !disk.available()) {
                throw new ApiException(HttpStatus.CONFLICT, "no_volume", "No file volume is set up for this service. Ask the operator to provide one.");
            }
            jdbc.update("""
                insert into school_file_storage (tenant_id, backend, set_by) values (?, ?, ?)
                on conflict (tenant_id) do update set backend = excluded.backend, set_by = excluded.set_by, set_at = now()
                """, ctx.tenant().value(), req.backend(), ctx.actor().personId());
            audit.write(jdbc, ctx, "files.storage_set", "tenant", ctx.tenant().value().toString(), "SUCCESS", null, Map.of("backend", req.backend()));
            return view(jdbc);
        });
    }

    private Storage view(org.springframework.jdbc.core.JdbcTemplate jdbc) {
        return new Storage(store.backend(jdbc), disk.available(),
            jdbc.queryForObject("select count(*) from attachment where content is not null", Long.class),
            jdbc.queryForObject("select count(*) from attachment where storage_key is not null", Long.class));
    }
}
