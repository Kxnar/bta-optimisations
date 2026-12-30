package dev.kxnar.bta.vulkan;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FailedStartsTest {
    @TempDir
    Path config;

    @Test
    void interruptedCheckSkipsNativeCodeUntilExplicitRetry() throws IOException {
        Path marker = config.resolve("marker");
        Files.writeString(marker, "checking");
        assertTrue(FailedStarts.probe(marker, true, () -> fail("retried automatically"))
                .contains("checking Vulkan support"));
        assertEquals("checking", Files.readString(marker));
        assertNull(FailedStarts.probe(marker, false, () -> null));
    }

    @Test
    void cleanCheckLeavesNoMarker() {
        Path marker = config.resolve("marker");
        assertNull(FailedStarts.probe(marker, true, () -> {
            assertTrue(Files.exists(marker));
            return null;
        }));
        assertFalse(Files.exists(marker));
    }

    @Test
    void normalFallbackPreservesPreviousStarts() throws IOException {
        Path marker = config.resolve("marker");
        Files.writeString(marker, "1");
        assertEquals("unsupported", FailedStarts.probe(marker, true, () -> "unsupported"));
        assertEquals("1", Files.readString(marker));
        Files.writeString(marker, "2");
        assertTrue(FailedStarts.probe(marker, true, () -> fail("retried automatically"))
                .contains("2 times"));
        assertEquals("2", Files.readString(marker));
    }
}
