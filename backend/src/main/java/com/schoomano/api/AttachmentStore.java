package com.schoomano.api;

import com.schoomano.domain.documents.UploadRules;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.BlobDisk;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.UploadedFile;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * B163: keeps and serves files attached to records of several modules. The calling controller decides who may add and who may
 * read (and has already checked it); this class stores the bytes, lists them and serves a download as an attachment, recording
 * every add and every download.
 */
@Component
public class AttachmentStore {

    public record FileView(UUID id, String fileName, String contentType, int sizeBytes, String by, OffsetDateTime at) { }

    private final AuditWriter audit;
    private final BlobDisk disk;

    public AttachmentStore(AuditWriter audit, BlobDisk disk) {
        this.audit = audit;
        this.disk = disk;
    }

    /** Where this school keeps new files; the filesystem only when the operator has provided a volume. */
    public String backend(JdbcTemplate jdbc) {
        String b = jdbc.query("select backend from school_file_storage", (rs, i) -> rs.getString(1)).stream().findFirst().orElse("DATABASE");
        return "FILESYSTEM".equals(b) && disk.available() ? "FILESYSTEM" : "DATABASE";
    }

    /** Where a new file's bytes go: the database column or a key on the school's volume, by the school's choice. */
    public record Home(byte[] content, String key) { }

    public Home keep(JdbcTemplate jdbc, RequestContext ctx, byte[] bytes) {
        return "FILESYSTEM".equals(backend(jdbc)) ? new Home(null, disk.put(ctx.tenant().value(), bytes)) : new Home(bytes, null);
    }

    /** Takes back a file written for an insert that then failed. */
    public void forget(RequestContext ctx, Home h) {
        if (h.key() != null) {
            disk.remove(ctx.tenant().value(), h.key());
        }
    }

    public void forgetKey(RequestContext ctx, String key) {
        if (key != null) {
            disk.remove(ctx.tenant().value(), key);
        }
    }

    /** The bytes of a stored row (columns content, storage_key, sha256); a file kept on the volume is checked against its checksum. */
    public byte[] read(RequestContext ctx, Map<String, Object> row) {
        byte[] bytes = (byte[]) row.get("content");
        if (bytes != null) {
            return bytes;
        }
        bytes = disk.get(ctx.tenant().value(), (String) row.get("storage_key"));
        if (bytes == null || !row.get("sha256").equals(UploadRules.sha256(bytes))) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "file_unavailable", "This file cannot be read right now. Tell the school's administrator.");
        }
        return bytes;
    }

    public FileView add(JdbcTemplate jdbc, RequestContext ctx, String kind, UUID ownerId, UploadedFile up) {
        UUID id;
        boolean onDisk = "FILESYSTEM".equals(backend(jdbc));
        String key = onDisk ? disk.put(ctx.tenant().value(), up.bytes()) : null;
        try {
            id = jdbc.queryForObject("""
                insert into attachment (tenant_id, kind, owner_id, file_name, content_type, size_bytes, sha256, content, storage_key, uploaded_by)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                """, UUID.class, ctx.tenant().value(), kind, ownerId, up.fileName(), up.contentType(), up.bytes().length, up.sha256(),
                onDisk ? null : up.bytes(), key, ctx.actor().personId());
        } catch (DataIntegrityViolationException e) {
            if (key != null) {
                disk.remove(ctx.tenant().value(), key);
            }
            throw new ApiException(HttpStatus.CONFLICT, "too_many_files", "A record can have at most 5 files.");
        }
        audit.write(jdbc, ctx, "attachment.added", kind.toLowerCase(), ownerId.toString(), "SUCCESS", null,
            Map.of("fileId", id.toString(), "contentType", up.contentType(), "bytes", up.bytes().length));
        return list(jdbc, kind, ownerId).stream().filter(f -> f.id().equals(id)).findFirst().orElseThrow();
    }

    public List<FileView> list(JdbcTemplate jdbc, String kind, UUID ownerId) {
        return jdbc.query("""
            select f.id, f.file_name, f.content_type, f.size_bytes, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), f.uploaded_at
              from attachment f left join person p on p.tenant_id = f.tenant_id and p.id = f.uploaded_by
             where f.kind = ? and f.owner_id = ? order by f.uploaded_at
            """, (rs, i) -> new FileView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getString(5),
                rs.getObject(6, OffsetDateTime.class)), kind, ownerId);
    }

    public ResponseEntity<byte[]> download(JdbcTemplate jdbc, RequestContext ctx, String kind, UUID ownerId, UUID fileId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "select file_name, content_type, content, storage_key, sha256 from attachment where id = ? and kind = ? and owner_id = ?", fileId, kind, ownerId);
        if (rows.isEmpty()) {
            throw ApiException.notFound();
        }
        Map<String, Object> r = rows.get(0);
        byte[] bytes = (byte[]) r.get("content");
        if (bytes == null) {
            bytes = disk.get(ctx.tenant().value(), (String) r.get("storage_key"));
            if (bytes == null || !r.get("sha256").equals(UploadRules.sha256(bytes))) {
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "file_unavailable", "This file cannot be read right now. Tell the school's administrator.");
            }
        }
        audit.write(jdbc, ctx, "attachment.read", kind.toLowerCase(), ownerId.toString(), "SUCCESS", null, Map.of("fileId", fileId.toString()));
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, UploadRules.contentDisposition((String) r.get("file_name")))
            .header("X-Content-Type-Options", "nosniff")
            .header(HttpHeaders.CACHE_CONTROL, "no-store")
            .contentType(MediaType.parseMediaType((String) r.get("content_type")))
            .body(bytes);
    }
}
