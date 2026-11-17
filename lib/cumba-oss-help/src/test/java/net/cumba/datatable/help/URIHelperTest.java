package net.cumba.datatable.help;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class URIHelperTest
{

    @Test
    void testGetFileName()
    {
        URI uri = URI.create("file:///path/to/data.csv");
        assertEquals("data.csv", URIHelper.getFileName(uri));
    }


    @Test
    void testGetFileNameNull()
    {
        assertNull(URIHelper.getFileName(null));
    }


    @Test
    void testGetFileNameHttpUri()
    {
        URI uri = URI.create("http://example.com/api/report.xlsx");
        assertEquals("report.xlsx", URIHelper.getFileName(uri));
    }


    @Test
    void testGetFileNameNoPath()
    {
        URI uri = URI.create("file:///");
        assertEquals("", URIHelper.getFileName(uri));
    }


    @Test
    void testAsFileNull()
    {
        assertNull(URIHelper.asFile(null));
    }


    @Test
    void testAsFileNonFileScheme()
    {
        URI uri = URI.create("http://example.com/file.csv");
        assertNull(URIHelper.asFile(uri));
    }


    @Test
    void testAsFilePlain()
    {
        URI uri = URI.create("file:///tmp/data.csv");
        File file = URIHelper.asFile(uri);
        assertNotNull(file);
        assertEquals("data.csv", file.getName());
    }


    @Test
    void testAsFileWithFragmentDropsFragment()
    {
        URI uri = URI.create("file:///tmp/data.csv#section");
        File file = URIHelper.asFile(uri);
        assertNotNull(file);
        assertEquals("data.csv", file.getName());
    }


    /**
     * A blank but present fragment ({@code …/AE.xpt#}) is a fragment component all the same:
     * {@link File#File(URI)} refuses it, so it is dropped like any other.
     */
    @Test
    void testAsFileWithBlankFragmentDropsFragment()
    {
        URI uri = URI.create("file:///tmp/AE.xpt#");
        File file = URIHelper.asFile(uri);
        assertNotNull(file);
        assertEquals(new File(URI.create("file:///tmp/AE.xpt")), file);
    }


    @Test
    void testReplaceFragmentSetsNewFragment()
    {
        URI uri = URI.create("file:///tmp/data.csv#old");
        URI updated = URIHelper.replaceFragment(uri, "new");
        assertEquals("new", updated.getFragment());
        assertEquals("/tmp/data.csv", updated.getPath());
    }


    @Test
    void testReplaceFragmentNullClearsFragment()
    {
        URI uri = URI.create("file:///tmp/data.csv#old");
        URI updated = URIHelper.replaceFragment(uri, null);
        assertNull(updated.getFragment());
    }

    // ===== opaque URIs =====
    //
    // An opaque URI (jar:, mailto:, …) keeps its content in the scheme-specific part and reports a
    // null getPath(). Rebuilding one through the hierarchical (scheme, authority, path, query,
    // fragment) constructor silently loses that content — which is what these tests pin, because
    // jar: URIs are how CdtTableProvider / CdtLibraryProvider address entries inside an archive.


    @Test
    void testReplaceFragmentOnJarUriAddsFragment()
    {
        URI uri = URI.create("jar:file:/tmp/x.jar!/y.cdt");
        URI updated = URIHelper.replaceFragment(uri, "TABLE1");

        assertTrue(updated.isOpaque(), "a jar: URI must stay opaque");
        assertEquals("jar", updated.getScheme());
        assertEquals("file:/tmp/x.jar!/y.cdt", updated.getSchemeSpecificPart(),
                "the scheme-specific part must survive the rebuild");
        assertEquals("TABLE1", updated.getFragment());
        assertEquals("jar:file:/tmp/x.jar!/y.cdt#TABLE1", updated.toString());
    }


    @Test
    void testReplaceFragmentOnJarUriReplacesFragment()
    {
        URI uri = URI.create("jar:file:/tmp/x.jar!/y.cdt#OLD");
        URI updated = URIHelper.replaceFragment(uri, "NEW");

        assertEquals("NEW", updated.getFragment());
        assertEquals("file:/tmp/x.jar!/y.cdt", updated.getSchemeSpecificPart());
    }


    @Test
    void testReplaceFragmentOnJarUriClearsFragment()
    {
        URI uri = URI.create("jar:file:/tmp/x.jar!/y.cdt#OLD");
        URI updated = URIHelper.replaceFragment(uri, null);

        assertNull(updated.getFragment());
        assertEquals("jar:file:/tmp/x.jar!/y.cdt", updated.toString());
    }


    @Test
    void testReplaceFragmentOnMailtoUri()
    {
        URI uri = URI.create("mailto:a@b.c");
        URI updated = URIHelper.replaceFragment(uri, "note");

        assertTrue(updated.isOpaque());
        assertEquals("a@b.c", updated.getSchemeSpecificPart());
        assertEquals("note", updated.getFragment());
    }


    /** Control case: the hierarchical path must be unchanged by the opaque branch. */
    @Test
    void testReplaceFragmentOnHierarchicalUriKeepsAuthorityAndQuery()
    {
        URI uri = URI.create("http://example.com/api/report.xlsx?v=2#old");
        URI updated = URIHelper.replaceFragment(uri, "new");

        assertFalse(updated.isOpaque());
        assertEquals("example.com", updated.getAuthority());
        assertEquals("/api/report.xlsx", updated.getPath());
        assertEquals("v=2", updated.getQuery());
        assertEquals("new", updated.getFragment());
    }

    // ===== getFileName on opaque URIs =====
    //
    // Q11 (owner ruling, 2026-09-11): getFileName(jar:file:/study/x.jar!/dm.cdt) must return
    // "dm.cdt" rather than throw NPE. getPath() is null for an opaque URI, so the fix reads
    // getSchemeSpecificPart() instead - exactly the accessor replaceFragment already uses to
    // rebuild an opaque URI - and reuses the same CDT.getAfterLast(path, '/') split that the
    // hierarchical branch already applied. This is the shape LocalCacheSupport.lookupMemberFindings
    // hits for every library member built via URIHelper.replaceFragment(aUri, name) (Cdt/Xpt/Excel/
    // Rds providers all do this) when the library file itself was opened through an opaque URI.


    @Test
    void testGetFileNameOnJarUriReturnsArchiveEntryName()
    {
        URI uri = URI.create("jar:file:/study/x.jar!/dm.cdt");
        assertEquals("dm.cdt", URIHelper.getFileName(uri));
    }


    @Test
    void testGetFileNameOnJarUriWithFragmentDropsFragment()
    {
        // Fragments occur on this exact path: CdtLibraryProvider / XptLibraryProvider / etc. all
        // build member URIs as replaceFragment(fileUri, memberName). getSchemeSpecificPart()
        // never includes the fragment, so this must behave identically to the no-fragment case.
        URI uri = URI.create("jar:file:/a.jar!/dm.cdt#DM");
        assertEquals("dm.cdt", URIHelper.getFileName(uri));
    }


    @Test
    void testGetFileNameOnNestedJarUri()
    {
        URI uri = URI.create("jar:file:/a.jar!/b.jar!/c.cdt");
        assertEquals("c.cdt", URIHelper.getFileName(uri));
    }


    @Test
    void testGetFileNameOnJarUriEndingInSeparator()
    {
        // No entry name after "!/" - mirrors the existing hierarchical "file:///" -> "" case.
        URI uri = URI.create("jar:file:/a.jar!/");
        assertEquals("", URIHelper.getFileName(uri));
    }


    @Test
    void testGetFileNameOnJarUriWithTrailingSlashEntry()
    {
        URI uri = URI.create("jar:file:/a.jar!/dir/");
        assertEquals("", URIHelper.getFileName(uri));
    }


    @Test
    void testGetFileNameOnOpaqueUriWithoutSeparator()
    {
        // No '/' anywhere in the scheme-specific part: falls back to CDT.getAfterLast's
        // "excerpt not found -> return the whole string" rule, same as it already does for a
        // slash-free hierarchical path.
        URI uri = URI.create("mailto:x@y.z");
        assertEquals("x@y.z", URIHelper.getFileName(uri));
    }


    private static void zip(Path aZip, String aContent) throws IOException
    {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(aZip)))
        {
            zos.putNextEntry(new ZipEntry("ds.json"));
            zos.write(aContent.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
    }


    private static String read(URI aUri) throws IOException
    {
        try (InputStream in = URIHelper.openStream(aUri))
        {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }


    /**
     * The reason {@code openStream} exists: a zip replaced during the session is read afresh. With
     * {@code URL.openStream()} the second read returned the OLD content (measured on Linux), and on
     * Windows the {@code delete} below failed on the cached archive handle.
     */
    @Test
    void openStreamReadsAReplacedZipAfresh(@TempDir Path tmp) throws IOException
    {
        Path zip = tmp.resolve("bundle.zip");
        zip(zip, "{}");
        URI entry = URI.create("jar:" + zip.toUri() + "!/ds.json");
        assertEquals("{}", read(entry));

        Files.delete(zip);
        zip(zip, "{\"v\":2}");

        assertEquals("{\"v\":2}", read(entry), "the replaced zip must be read, not the cached one");
    }


    @Test
    void openStreamReadsAPlainFileAndIgnoresAFragmentOnAZipEntry(@TempDir Path tmp)
        throws IOException
    {
        Path file = tmp.resolve("plain.json");
        Files.writeString(file, "plain", StandardCharsets.UTF_8);
        assertEquals("plain", read(file.toUri()));

        Path zip = tmp.resolve("frag.zip");
        zip(zip, "zipped");
        // A #TABLE fragment is how a member of a multi-table file is addressed; the stream is the
        // entry's content, exactly as with URL.openStream().
        assertEquals("zipped", read(URI.create("jar:" + zip.toUri() + "!/ds.json#TABLE1")));
    }


    @Test
    void anHttpBodyReadsAndSkipsThroughTheTimeoutNamingWrapper() throws IOException
    {
        byte[] body = "0123456789".getBytes(StandardCharsets.US_ASCII);
        HttpServer server = HttpServer
                .create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/body.txt", exchange ->
        {
            try (exchange)
            {
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try (InputStream in = URIHelper.openStream(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/body.txt")))
        {
            byte[] first = new byte[1];
            assertEquals(1, in.read(first, 0, 1), "a bulk read answers the bytes it read");
            assertEquals('0', first[0]);
            assertEquals('1', in.read());
            assertEquals(3, in.skip(3), "the skip reaches the body, not a zero answer");
            for (char expected = '5'; expected <= '9'; expected++)
            {
                assertEquals(expected, in.read());
            }
            assertEquals(-1, in.read());
        }
        finally
        {
            server.stop(0);
        }
    }
}
