package com.schoomano.api;

import com.schoomano.domain.documents.UploadRules;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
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

    public AttachmentStore(AuditWriter audit) {
        this.audit = audit;
    }

    public FileView add(JdbcTemplate jdbc, RequestContext ctx, String kind, UUID ownerId, UploadedFile up) {
        UUID id;
        try {
            id = jdbc.queryForObject("""
                insert into attachment (tenant_id, kind, owner_id, file_name, content_type, size_bytes, sha256, content, uploaded_by)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                """, UUID.class, ctx.tenant().value(), kind, ownerId, up.fileName(), up.contentType(), up.bytes().length, up.sha256(), up.bytes(),
                ctx.actor().personId());
        } catch (DataIntegrityViolationException e) {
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
            "select file_name, content_type, content from attachment where id = ? and kind = ? and owner_id = ?", fileId, kind, ownerId);
        if (rows.isEmpty()) {
            throw ApiException.notFound();
        }
        Map<String, Object> r = rows.get(0);
        audit.write(jdbc, ctx, "attachment.read", kind.toLowerCase(), ownerId.toString(), "SUCCESS", null, Map.of("fileId", fileId.toString()));
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, UploadRules.contentDisposition((String) r.get("file_name")))
            .header("X-Content-Type-Options", "nosniff")
            .header(HttpHeaders.CACHE_CONTROL, "no-store")
            .contentType(MediaType.parseMediaType((String) r.get("content_type")))
            .body((byte[]) r.get("content"));
    }
}
