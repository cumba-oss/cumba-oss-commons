package net.cumba.datatable.help;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins what the UNC host route (PLAN-file-uri-unc-access FU1) must not change on Linux / macOS,
 * where {@code Path.of} refuses every authority (the owner's condition on FU-Q1: <i>"if this does
 * not affect linux/mac"</i>): {@code file://localhost/<path>} still opens {@code <path>} through
 * {@code URLConnection}, a missing host-less file keeps its exception type and message, and
 * {@code asFile} still refuses a host.
 */
@EnabledOnOs(
{
        OS.LINUX, OS.MAC
})
class URIHelperLocalhostPinTest
{

    private static final byte[] CONTENT = "x".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path tmp;

    @Test
    void aLocalhostUriOpensTheBarePath() throws IOException
    {
        Path file = Files.write(tmp.resolve("x"), CONTENT);
        URI uri = URI.create("file://localhost" + file.toUri().getRawPath());

        try (InputStream in = URIHelper.openStream(uri))
        {
            assertArrayEquals(CONTENT, in.readAllBytes());
        }
    }


    @Test
    void aMissingHostLessFileKeepsItsExceptionAndMessage()
    {
        Path missing = tmp.resolve("missing.csv");

        FileNotFoundException e = assertThrows(FileNotFoundException.class,
                () -> URIHelper.openStream(missing.toUri()).close());
        assertEquals(missing + " (No such file or directory)", e.getMessage());
    }


    @Test
    void asFileStillRefusesAHost()
    {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> URIHelper.asFile(URI.create("file://localhost/tmp/x")));
        assertEquals("URI has an authority component", e.getMessage());
    }
}
