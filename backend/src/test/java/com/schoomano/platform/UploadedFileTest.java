package com.schoomano.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

/** Every accepted file goes through the scanner, after the type check and before anything is stored. */
class UploadedFileTest {

    private static final byte[] PDF = "%PDF-1.4 hello".getBytes(StandardCharsets.UTF_8);

    @Test
    void aCleanFileIsAcceptedAndWasScannedOnce() {
        AtomicInteger scans = new AtomicInteger();
        UploadedFile up = UploadedFile.accept(new MockMultipartFile("file", "a.pdf", "application/pdf", PDF), (bytes, type) -> {
            scans.incrementAndGet();
            assertEquals("application/pdf", type);
            return Optional.empty();
        });
        assertEquals("a.pdf", up.fileName());
        assertEquals(1, scans.get());
    }

    @Test
    void aFileTheScannerRefusesIsRejectedWithAStableCode() {
        ApiException e = assertThrows(ApiException.class,
            () -> UploadedFile.accept(new MockMultipartFile("file", "a.pdf", "application/pdf", PDF), (bytes, type) -> Optional.of("Test.Threat")));
        assertEquals("file_rejected", e.code());
    }

    @Test
    void aFileOfTheWrongTypeNeverReachesTheScanner() {
        AtomicInteger scans = new AtomicInteger();
        assertThrows(ApiException.class, () -> UploadedFile.accept(
            new MockMultipartFile("file", "a.pdf", "application/pdf", "<html>x</html>".getBytes(StandardCharsets.UTF_8)), (bytes, type) -> {
                scans.incrementAndGet();
                return Optional.empty();
            }));
        assertEquals(0, scans.get());
    }
}
