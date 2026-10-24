package net.cumba.web.api.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import net.cumba.web.api.http.HttpRequest;
import net.cumba.web.api.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A gzip cache file that is not gzip must fail <b>loudly</b>.
 *
 * <p>
 * This is the shape that matters here: the alternative — catching the error and answering an empty
 * or absent entry — would send the caller to the network silently on every call, or worse, hand
 * back an empty body that reads as a valid empty response. It also drives the only path on which
 * {@code openCacheFileStream} has a file handle open when the GZIP header check throws.
 * </p>
 */
class GzipCacheCorruptionTest
{

    /** Where Linux lists this process's open file descriptors, as links to their files. */
    private static final Path PROC_FDS = Path.of("/proc/self/fd");

    /** Exposes the protected path helper so the test can plant a corrupt file. */
    private static final class Probe extends GzipFileApiCache
    {

        Probe(Path aDir)
        {
            super(aDir, ".json", null);
        }


        Path bodyOf(String aPath)
        {
            return cacheDir().resolve(toCacheFileName(aPath));
        }


        InputStream openRaw(Path aFile) throws IOException
        {
            return openCacheFileStream(aFile);
        }
    }

    @Test
    void aCacheFileThatIsNotGzipFailsRatherThanReadingAsEmpty(@TempDir Path aDir) throws IOException
    {
        Probe cache = new Probe(aDir);
        Path body = cache.bodyOf("/p");
        Files.createDirectories(body.getParent());
        Files.write(body, "this is not gzip".getBytes(StandardCharsets.UTF_8));

        assertThrows(IOException.class, () -> cache.openRaw(body),
                "the GZIP header check must surface, not degrade to an empty body");
        assertThrows(IOException.class, () -> cache.read("/p"));
    }


    @Test
    void theFileHandleOfACorruptEntryIsClosed(@TempDir Path aDir) throws IOException
    {
        assumeTrue(Files.isDirectory(PROC_FDS), "needs /proc/self/fd (Linux)");
        Probe cache = new Probe(aDir);
        Path body = cache.bodyOf("/p");
        Files.createDirectories(body.getParent());
        Files.write(body, "this is not gzip".getBytes(StandardCharsets.UTF_8));
        Path real = body.toRealPath();

        assertThrows(IOException.class, () -> cache.openRaw(body));
        assertEquals(0, descriptorsOpenOn(real),
                "nothing else ever sees the handle, so the failed open must close it");
    }


    /** How many of this process's file descriptors are open on {@code aFile}. */
    private static long descriptorsOpenOn(Path aFile) throws IOException
    {
        try (Stream<Path> fds = Files.list(PROC_FDS))
        {
            return fds.filter(fd -> aFile.equals(linkTarget(fd))).count();
        }
    }


    private static Path linkTarget(Path aFd)
    {
        try
        {
            return Files.readSymbolicLink(aFd);
        }
        catch (IOException _)
        {
            // the descriptor was closed while listing (the listing's own one, say)
            return aFd;
        }
    }


    @Test
    void aCloseThatFailsAfterTheHeaderCheckIsKeptAsSuppressed(@TempDir Path aDir)
    {
        IOException closeFailure = new IOException("close failed too");
        List<String> closed = new ArrayList<>();
        GzipFileApiCache cache = new GzipFileApiCache(aDir, ".json", null)
        {

            @Override
            protected InputStream openRawCacheFile(Path aCacheFile)
            {
                return new ByteArrayInputStream("not gzip".getBytes(StandardCharsets.UTF_8))
                {

                    @Override
                    public void close() throws IOException
                    {
                        closed.add(aCacheFile.getFileName().toString());
                        throw closeFailure;
                    }
                };
            }
        };
        Path body = aDir.resolve(cache.toCacheFileName("/p"));

        IOException failure = assertThrows(IOException.class,
                () -> cache.openCacheFileStream(body));
        assertEquals(List.of(body.getFileName().toString()), closed,
                "the raw stream is closed once");
        assertEquals(List.of(closeFailure), Arrays.asList(failure.getSuppressed()),
                "the header failure is what surfaces, the close failure rides along");
    }


    @Test
    void theStreamingReadOfACorruptEntryAlsoFails(@TempDir Path aDir) throws IOException
    {
        // A validator that does not need the entry content is what selects the streaming path.
        CacheValidator streaming = new CacheValidator()
        {

            @Override
            public boolean isValid(HttpRequest aRequest, CacheEntry aEntry, long aTimestampMs)
            {
                return true;
            }


            @Override
            public boolean needsContent()
            {
                return false;
            }
        };
        GzipFileApiCache cache = new GzipFileApiCache(aDir, ".json", streaming);
        Path body = aDir.resolve(cache.toCacheFileName("/p"));
        Files.createDirectories(body.getParent());
        Files.write(body, "still not gzip".getBytes(StandardCharsets.UTF_8));

        HttpRequest request = HttpRequest.get("https://example.org/p").build();
        assertThrows(IOException.class, () -> cache.openStream(request));
    }


    @Test
    void aWellFormedEntryStillRoundTripsThroughGzip(@TempDir Path aDir) throws IOException
    {
        GzipFileApiCache cache = new GzipFileApiCache(aDir, ".json", null);
        cache.writeEntry("/p",
                new CacheEntry(200, Map.of(), "payload".getBytes(StandardCharsets.UTF_8)));

        Optional<byte[]> read = cache.read("/p");
        assertTrue(read.isPresent());
        assertEquals("payload", new String(read.orElseThrow(), StandardCharsets.UTF_8));

        HttpRequest request = HttpRequest.get("https://example.org/p").build();
        try (HttpResponse response = cache.openStream(request).orElseThrow())
        {
            assertEquals("payload",
                    new String(response.body().readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}
