package net.cumba.datatable.help;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * A {@code file:} URI with a host (a Windows UNC path, {@code \\HOST\share\x}, incl.
 * {@code localhost}) is read through {@code Path.of(uri)}; every other URI keeps its
 * {@code URLConnection} route (PLAN-file-uri-unc-access FU1). Linux cannot make a UNC share and its
 * {@code Path.of} refuses every authority, so the host route is driven through the package-private
 * resolver seam: a resolver maps {@code file://HOST/share/x} to a temp file, as Windows maps it to
 * {@code \\HOST\share\x}.
 */
class URIHelperHostRouteTest
{

    private static final byte[] CONTENT = "a,b\n1,2\n".getBytes(StandardCharsets.UTF_8);

    /** A host that never resolves: the host route must not touch the network. */
    private static final String HOST_URI = "file://share-host.invalid/share/x.xlsx";

    @TempDir
    Path tmp;

    private final List<URI> resolved = new ArrayList<>();

    /**
     * A resolver standing in for Windows' {@code Path.of}: every host URI maps to {@code aTarget}.
     */
    private Function<URI, Path> resolverTo(Path aTarget)
    {
        return u ->
        {
            resolved.add(u);
            return aTarget;
        };
    }


    /** A resolver for a URI that must keep its URLConnection route. */
    private static Path neverCalled(URI aUri)
    {
        return fail("the resolver must not be asked for " + aUri);
    }


    private static byte[] readAll(URI aUri, Function<URI, Path> aResolver) throws IOException
    {
        try (InputStream in = URIHelper.openStream(aUri, aResolver))
        {
            return in.readAllBytes();
        }
    }


    private Path file() throws IOException
    {
        return Files.write(tmp.resolve("x.xlsx"), CONTENT);
    }

    // ---- openStream ----


    @Test
    void aFileUriWithAHostOpensThroughTheResolver() throws IOException
    {
        Path target = file();

        assertArrayEquals(CONTENT, readAll(URI.create(HOST_URI), resolverTo(target)));
        assertEquals(List.of(URI.create(HOST_URI)), resolved);
    }


    @Test
    void theFragmentIsStrippedBeforeTheResolverSeesTheUri() throws IOException
    {
        Path target = file();

        assertArrayEquals(CONTENT, readAll(URI.create(HOST_URI + "#Sheet1"), resolverTo(target)));
        assertEquals(List.of(URI.create(HOST_URI)), resolved,
                "Path.of refuses a fragment, so the member name is dropped first");
    }


    @Test
    void aMissingFileOnTheHostRouteIsReportedAsNotFound()
    {
        Path missing = tmp.resolve("report.xlsx");

        FileNotFoundException e = assertThrows(FileNotFoundException.class,
                () -> readAll(URI.create(HOST_URI), resolverTo(missing)));
        assertEquals(missing + " (not found)", e.getMessage());
        assertInstanceOf(NoSuchFileException.class, e.getCause());
    }


    @Test
    void aFileUriWithoutAHostNeverReachesTheResolver() throws IOException
    {
        assertArrayEquals(CONTENT, readAll(file().toUri(), URIHelperHostRouteTest::neverCalled));
    }


    @Test
    void aHostTheResolverRefusesKeepsTheUrlConnectionRoute() throws IOException
    {
        // what Path.of does with every authority off Windows: today's URLConnection result stays
        URI localhost = URI.create("file://localhost" + file().toUri().getRawPath());
        Function<URI, Path> refusing = u ->
        {
            resolved.add(u);
            throw new IllegalArgumentException("URI has an authority component");
        };

        assertArrayEquals(CONTENT, readAll(localhost, refusing));
        assertEquals(List.of(localhost), resolved, "the host route was tried first");
    }


    @Test
    void aJarUriNeverReachesTheResolver() throws IOException
    {
        Path zip = tmp.resolve("study.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip)))
        {
            out.putNextEntry(new ZipEntry("dm.csv"));
            out.write(CONTENT);
            out.closeEntry();
        }

        assertArrayEquals(CONTENT, readAll(URI.create("jar:" + zip.toUri() + "!/dm.csv"),
                URIHelperHostRouteTest::neverCalled));
    }

    // ---- asFile ----


    @Test
    void asFileMapsAHostThroughTheResolver() throws IOException
    {
        Path target = file();

        assertEquals(target.toFile(),
                URIHelper.asFile(URI.create(HOST_URI + "#Sheet1"), resolverTo(target)));
        assertEquals(List.of(URI.create(HOST_URI)), resolved);
    }


    @Test
    void asFileKeepsTodaysRefusalWhenTheResolverRefusesTheHost()
    {
        Function<URI, Path> refusing = u ->
        {
            throw new IllegalArgumentException("refused");
        };

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> URIHelper.asFile(URI.create(HOST_URI), refusing));
        assertEquals("URI has an authority component", e.getMessage(), "new File(URI)'s message");
    }


    @Test
    void asFileWithoutAHostNeverReachesTheResolver() throws IOException
    {
        Path target = file();

        assertEquals(target.toFile(),
                URIHelper.asFile(target.toUri(), URIHelperHostRouteTest::neverCalled));
    }

    // ---- hostFilePath: the public rule every caller shares ----


    @Test
    void hostFilePathHandsTheFragmentFreeUriToTheResolver() throws IOException
    {
        Path target = file();

        assertEquals(target,
                URIHelper.hostFilePath(URI.create(HOST_URI + "#DM"), resolverTo(target)));
        assertEquals(List.of(URI.create(HOST_URI)), resolved);
    }


    @Test
    void hostFilePathMatchesTheSchemeCaseInsensitively() throws IOException
    {
        Path target = file();
        URI upper = URI.create("FILE://share-host.invalid/share/x.xlsx");

        assertEquals(target, URIHelper.hostFilePath(upper, resolverTo(target)));
        assertEquals(List.of(upper), resolved);
    }


    @Test
    void hostFilePathIsNullWithoutAHostAndNeverAsksTheResolver() throws IOException
    {
        for (URI uri : List.of(file().toUri(), URI.create("file:/share/x.xlsx"),
                URI.create("jar:" + file().toUri() + "!/dm.csv"),
                URI.create("http://share-host.invalid/share/x.xlsx")))
        {
            assertNull(URIHelper.hostFilePath(uri, URIHelperHostRouteTest::neverCalled),
                    uri.toString());
        }
    }


    @Test
    void hostFilePathIsNullWhenTheResolverRefusesTheHost()
    {
        Function<URI, Path> refusing = u ->
        {
            resolved.add(u);
            throw new InvalidPathException(u.toString(), "refused");
        };

        assertNull(URIHelper.hostFilePath(URI.create(HOST_URI), refusing));
        assertEquals(List.of(URI.create(HOST_URI)), resolved, "the resolver was asked once");
    }


    @Test
    @DisabledOnOs(OS.WINDOWS)
    void hostFilePathIsNullForEveryHostOffWindows()
    {
        // Path.of refuses every authority off Windows: the one-argument form keeps the old route
        assertNull(URIHelper.hostFilePath(URI.create(HOST_URI)));
        assertNull(URIHelper.hostFilePath(URI.create("file://localhost/tmp/x.xlsx")));
    }

    // ---- Windows: the real UNC route (needs the admin share, else skipped) ----


    @Test
    @EnabledOnOs(OS.WINDOWS)
    void aRealUncPathOpensOnWindows() throws IOException
    {
        Path unc = Path.of("\\\\localhost\\C$\\Windows\\win.ini");
        assumeTrue(Files.exists(unc), "no \\\\localhost\\C$ admin share");

        try (InputStream in = URIHelper.openStream(unc.toUri()))
        {
            assertArrayEquals(Files.readAllBytes(unc), in.readAllBytes());
        }
    }


    @Test
    @EnabledOnOs(OS.WINDOWS)
    void aLocalhostUriWithADriveKeepsTodaysResultOnWindows() throws IOException
    {
        Path local = Path.of("C:\\Windows\\win.ini");
        assumeTrue(Files.exists(local), "no C:\\Windows\\win.ini");
        URI uri = URI.create("file://localhost/C:/Windows/win.ini");

        byte[] today;
        try
        {
            URLConnection connection = uri.toURL().openConnection();
            connection.setUseCaches(false);
            try (InputStream in = connection.getInputStream())
            {
                today = in.readAllBytes();
            }
        }
        catch (IOException e)
        {
            assertThrows(e.getClass(), () -> URIHelper.openStream(uri).close());
            return;
        }
        try (InputStream in = URIHelper.openStream(uri))
        {
            assertArrayEquals(today, in.readAllBytes());
        }
    }
}
