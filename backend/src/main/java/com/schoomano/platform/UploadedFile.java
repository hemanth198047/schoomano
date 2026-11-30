package com.schoomano.platform;

import com.schoomano.domain.documents.UploadRules;
import java.io.IOException;
import org.springframework.web.multipart.MultipartFile;

/**
 * One place that turns an uploaded file into something safe to keep: the bytes, the type read from them (PDF, PNG or JPEG),
 * a cleaned file name and a checksum. Every module that stores files uses this, so the size and type rules cannot drift apart.
 */
public record UploadedFile(byte[] bytes, String contentType, String fileName, String sha256) {

    public static UploadedFile accept(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw ApiException.badRequest("empty_file", "Choose a file to add.");
        }
        if (file.getSize() > UploadRules.MAX_BYTES) {
            throw ApiException.badRequest("file_too_large", "Files up to 5 MB can be added.");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw ApiException.badRequest("unreadable_file", "The file could not be read.");
        }
        String type = UploadRules.typeOf(bytes).orElseThrow(() ->
            ApiException.badRequest("unsupported_file", "Only PDF, PNG and JPEG files can be added."));
        return new UploadedFile(bytes, type, UploadRules.cleanName(file.getOriginalFilename(), type), UploadRules.sha256(bytes));
    }
}
