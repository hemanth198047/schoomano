package com.schoomano.platform;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * B205: file bytes kept on a volume mounted for the service (schoomano.files.root). Keys are generated here as
 * {school}/{two hex}/{id}; nothing a person types ever reaches a path, and a key of another school is refused.
 */
@Component
public class BlobDisk {

    private final Path root;

    public BlobDisk(@Value("${schoomano.files.root:}") String root) {
        this.root = root == null || root.isBlank() ? null : Path.of(root).toAbsolutePath().normalize();
    }

    public boolean available() {
        return root != null && Files.isDirectory(root) && Files.isWritable(root);
    }

    public String put(UUID tenant, byte[] bytes) {
        UUID id = UUID.randomUUID();
        String key = tenant + "/" + id.toString().substring(0, 2) + "/" + id;
        Path target = resolve(tenant, key);
        try {
            Files.createDirectories(target.getParent());
            Path tmp = Files.createTempFile(target.getParent(), ".part-", ".tmp");
            Files.write(tmp, bytes);
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new IllegalStateException("file storage is not writable", e);
        }
        return key;
    }

    /** The bytes, or null when the file is not there any more. */
    public byte[] get(UUID tenant, String key) {
        try {
            Path p = resolve(tenant, key);
            return Files.exists(p) ? Files.readAllBytes(p) : null;
        } catch (IOException e) {
            return null;
        }
    }

    public void remove(UUID tenant, String key) {
        try {
            Files.deleteIfExists(resolve(tenant, key));
        } catch (IOException e) {
            // an orphaned file is harmless; it is never served without a row pointing at it
        }
    }

    private Path resolve(UUID tenant, String key) {
        if (root == null || !key.startsWith(tenant + "/") || !key.matches("^[0-9a-f-]{36}/[0-9a-f]{2}/[0-9a-f-]{36}$")) {
            throw new IllegalArgumentException("not a file of this school");
        }
        Path p = root.resolve(key).normalize();
        if (!p.startsWith(root)) {
            throw new IllegalArgumentException("not a file of this school");
        }
        return p;
    }
}
