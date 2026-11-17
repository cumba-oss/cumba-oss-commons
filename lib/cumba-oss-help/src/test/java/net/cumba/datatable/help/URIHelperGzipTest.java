package net.cumba.datatable.help;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link URIHelper#openStream(URI)} asks an HTTP server for gzip and hands the caller the decoded
 * bytes; {@code file:} and {@code jar:file:} are read raw as before (PLAN-testdata-hosting-gzip
 * B1).
 */
// ⚠ 2 s, preemptive, below Pitest's timeout: a mutant that makes a bulk read answer 0 turns
// readAllBytes() into an endless loop; bounded here, the test fails and the mutant is KILLED
// instead of read as TIMED_OUT.
@Timeout(value = 2, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class URIHelperGzipTest
{

    /** A body that compresses well and is long enough to span several gzip blocks. */
    private static final byte[] BODY = "STUDYID,USUBJID,AESEQ\n".repeat(4_000)
            .getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path tmp;

    private HttpServer server;

    /** The {@code Accept-Encoding} header of every request the server saw ("" when absent). */
    private final List<String> acceptEncodings = new CopyOnWriteArrayList<>();

    @AfterEach
    void stopServer()
    {
        if (server != null)
        {
            server.stop(0);
        }
    }

    /** How the test server answers: gzip only when asked, always, or never. */
    private enum Mode
    {
        NEGOTIATED, ALWAYS, NEVER
    }

    private URI serve(Mode aMode, String aEncodingHeader) throws IOException
    {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/data.csv", exchange -> answer(exchange, aMode, aEncodingHeader));
        server.start();
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/data.csv");
    }


    private void answer(HttpExchange aExchange, Mode aMode, String aEncodingHeader)
        throws IOException
    {
        // try-with-resources closes the exchange exactly once (memory jdk-httpserver-stream-traps)
        try (aExchange)
        {
            String accept = aExchange.getRequestHeaders().getFirst("Accept-Encoding");
            acceptEncodings.add(accept == null ? "" : accept);
            boolean gzip = switch (aMode)
            {
            case NEGOTIATED -> accept != null && accept.contains("gzip");
            case ALWAYS -> true;
            case NEVER -> false;
            };
            byte[] out = gzip ? gzip(BODY) : BODY;
            if (gzip)
            {
                aExchange.getResponseHeaders().set("Content-Encoding", aEncodingHeader);
            }
            aExchange.sendResponseHeaders(200, out.length);
            aExchange.getResponseBody().write(out);
        }
    }


    private static byte[] gzip(byte[] aBytes) throws IOException
    {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bos))
        {
            gz.write(aBytes);
        }
        return bos.toByteArray();
    }


    private static byte[] readAll(URI aUri) throws IOException
    {
        try (InputStream in = URIHelper.openStream(aUri))
        {
            return in.readAllBytes();
        }
    }

    // ---- HTTP: negotiation and decoding ----


    @Test
    void theRequestAsksForGzipAndTheNegotiatedBodyArrivesDecoded() throws IOException
    {
        URI uri = serve(Mode.NEGOTIATED, "gzip");

        assertArrayEquals(BODY, readAll(uri));
        assertEquals(List.of("gzip"), acceptEncodings, "the request carried Accept-Encoding: gzip");
    }


    @Test
    void aGzipBodyIsDecodedEvenWhenTheServerSendsItUnasked() throws IOException
    {
        // the shape of a gz-only file under nginx gzip_static always
        assertArrayEquals(BODY, readAll(serve(Mode.ALWAYS, "gzip")));
    }


    @Test
    void theContentEncodingIsMatchedCaseInsensitively() throws IOException
    {
        assertArrayEquals(BODY, readAll(serve(Mode.ALWAYS, "GZIP")));
    }


    @Test
    void anXGzipContentEncodingIsDecodedAsGzip() throws IOException
    {
        // RFC 9110 §8.4.1.3: a recipient SHOULD treat x-gzip as gzip
        assertArrayEquals(BODY, readAll(serve(Mode.ALWAYS, "x-gzip")));
    }


    @Test
    void aServerAnsweringIdentityIsReadUnchanged() throws IOException
    {
        assertArrayEquals(BODY, readAll(serve(Mode.NEVER, "gzip")));
    }

    // ---- the decode seam ----

    /** A stream that records whether it was closed. */
    private static final class RecordingStream extends ByteArrayInputStream
    {

        boolean closed;

        RecordingStream(byte[] aBytes)
        {
            super(aBytes);
        }


        @Override
        public void close() throws IOException
        {
            closed = true;
            super.close();
        }
    }

    @Test
    void aBrokenGzipHeaderClosesTheUnderlyingStreamBeforeItThrows() throws IOException
    {
        try (RecordingStream in = new RecordingStream(
                "not gzip at all".getBytes(StandardCharsets.UTF_8)))
        {
            IOException e = assertThrows(IOException.class, () -> URIHelper.decode(in, "gzip"));
            assertTrue(e instanceof ZipException || e instanceof EOFException, e.toString());
            assertTrue(in.closed, "the connection's stream is closed, not leaked");
        }
    }


    @Test
    void aCloseFailureAfterABrokenGzipHeaderIsKeptAsSuppressed()
    {
        IOException closeFailure = new IOException("close failed");
        InputStream in = new ByteArrayInputStream("not gzip".getBytes(StandardCharsets.UTF_8))
        {

            @Override
            public void close() throws IOException
            {
                throw closeFailure;
            }
        };

        IOException e = assertThrows(IOException.class, () -> URIHelper.decode(in, "gzip"));
        assertEquals(List.of(closeFailure), List.of(e.getSuppressed()),
                "the header failure is reported, the close failure kept beside it");
    }


    @Test
    void aValidGzipBodyIsLeftOpenUntilTheCallerClosesIt() throws IOException
    {
        RecordingStream in = new RecordingStream(gzip(BODY));

        try (InputStream decoded = URIHelper.decode(in, "gzip"))
        {
            assertArrayEquals(BODY, decoded.readAllBytes());
            assertFalse(in.closed, "still the caller's to close");
        }
        assertTrue(in.closed, "closing the decoded stream closes the underlying one");
    }


    @Test
    void noContentEncodingPassesTheStreamThrough() throws IOException
    {
        try (RecordingStream in = new RecordingStream(BODY))
        {
            assertSame(in, URIHelper.decode(in, null));
            assertSame(in, URIHelper.decode(in, "identity"));
        }
    }

    // ---- file: and jar: are not decoded ----


    @Test
    void aGzipFileOnDiskIsReadRaw() throws IOException
    {
        byte[] gz = gzip(BODY);
        Path file = Files.write(tmp.resolve("data.csv.gz"), gz);

        assertArrayEquals(gz, readAll(file.toUri()));
    }


    @Test
    void aGzipMemberOfAZipIsReadRaw() throws IOException
    {
        byte[] gz = gzip(BODY);
        Path zip = tmp.resolve("study.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip)))
        {
            out.putNextEntry(new ZipEntry("data.csv.gz"));
            out.write(gz);
            out.closeEntry();
        }
        URI member = URI.create("jar:" + zip.toUri() + "!/data.csv.gz");

        assertArrayEquals(gz, readAll(member));
    }
}
