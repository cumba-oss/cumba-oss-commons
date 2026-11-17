package net.cumba.datatable.help;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * {@link URIHelper#openStream(URI)} never waits without bound on the {@code URLConnection} route: a
 * server that accepts and stays silent — before its headers or in the middle of its body — fails
 * the open or the read with a {@link SocketTimeoutException} naming the URI (PACK N URL-TIMEOUT;
 * found by PLAN-bugfix-compute-windows-start P2a: a hanging define over http(s) could never be
 * aborted).
 * <p>
 * Each test is bounded by a JUnit {@link Timeout} on a separate thread (a blocked socket read
 * ignores the interrupt a same-thread timeout relies on), so code without the timeouts reads red as
 * a timeout instead of hanging the build. The bound is 2 s, below Pitest's own timeout, so a mutant
 * that loops (a bulk read answering 0 makes {@code readNBytes} spin) fails the test and is KILLED,
 * not recorded TIMED_OUT. The silent server is a raw {@link ServerSocket}: it holds every accepted
 * socket open until the test ends.
 * </p>
 */
class URIHelperTimeoutTest
{

    /** The read timeout the tests inject: short, so a red run is quick and a green one quicker. */
    private static final int READ_TIMEOUT = 300;

    private ServerSocket server;

    /** Counted down when the test ends: the server then closes the socket it holds. */
    private final CountDownLatch release = new CountDownLatch(1);

    /** Counted down when the acceptor thread has ended. */
    private final CountDownLatch acceptorEnded = new CountDownLatch(1);

    @AfterEach
    void stopServer() throws Exception
    {
        release.countDown();
        if (server != null)
        {
            server.close();
            assertTrue(acceptorEnded.await(5, TimeUnit.SECONDS), "the acceptor must end");
        }
    }


    /**
     * Starts a server that accepts, writes {@code aPrefix} (possibly nothing) and then never sends
     * another byte.
     */
    private URI silentServer(String aUserInfo, String aPrefix) throws IOException
    {
        server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread acceptor = new Thread(() ->
        {
            try
            {
                while (!server.isClosed())
                {
                    try (Socket s = server.accept())
                    {
                        OutputStream out = s.getOutputStream();
                        out.write(aPrefix.getBytes(StandardCharsets.US_ASCII));
                        out.flush();
                        release.await();
                    }
                }
            }
            catch (IOException | InterruptedException closed)
            {
                // the server socket was closed (or the thread interrupted): the test is over
                acceptorEnded.countDown();
            }
            acceptorEnded.countDown();
        }, "URIHelperTimeoutTest-acceptor");
        acceptor.setDaemon(true);
        acceptor.start();
        return URI.create(
                "http://" + aUserInfo + "127.0.0.1:" + server.getLocalPort() + "/define.xml");
    }


    private static InputStream open(URI aUri) throws IOException
    {
        return URIHelper.openStream(aUri, Path::of, URIHelper.CONNECT_TIMEOUT_MILLIS, READ_TIMEOUT);
    }


    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aServerSilentBeforeItsHeadersFailsTheOpenNamingTheUri() throws IOException
    {
        URI uri = silentServer("", "");
        long start = System.nanoTime();

        SocketTimeoutException e = assertThrows(SocketTimeoutException.class, () -> open(uri));

        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(millis < 10_000,
                "the open must end on the read timeout, took " + millis + " ms");
        assertTrue(e.getMessage().startsWith(uri + ": "), e.getMessage());
        assertTrue(e.getMessage().contains("read timeout " + READ_TIMEOUT + " ms"), e.getMessage());
        assertInstanceOf(SocketTimeoutException.class, e.getCause());
    }


    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aServerSilentInTheMiddleOfItsBodyFailsTheReadNamingTheUri() throws IOException
    {
        URI uri = silentServer("",
                "HTTP/1.1 200 OK\r\nContent-Type: application/xml\r\nContent-Length: 100\r\n\r\n<ODM");

        try (InputStream in = open(uri))
        {
            byte[] first = in.readNBytes(4);
            assertEquals("<ODM", new String(first, StandardCharsets.US_ASCII));

            SocketTimeoutException e = assertThrows(SocketTimeoutException.class, in::read);

            assertTrue(e.getMessage().startsWith(uri + ": "), e.getMessage());
            assertInstanceOf(SocketTimeoutException.class, e.getCause());
            SocketTimeoutException bulk = assertThrows(SocketTimeoutException.class,
                    () -> in.read(new byte[8], 0, 8));
            assertTrue(bulk.getMessage().startsWith(uri + ": "), bulk.getMessage());
            SocketTimeoutException skip = assertThrows(SocketTimeoutException.class,
                    () -> in.skip(8));
            assertTrue(skip.getMessage().startsWith(uri + ": "), skip.getMessage());
        }
    }


    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void theMessageDropsTheUserInfo() throws IOException
    {
        URI uri = silentServer("reader:s3cret@", "");

        SocketTimeoutException e = assertThrows(SocketTimeoutException.class, () -> open(uri));

        assertFalse(e.getMessage().contains("s3cret"), e.getMessage());
        assertFalse(e.getMessage().contains("reader"), e.getMessage());
        assertTrue(
                e.getMessage()
                        .startsWith("http://127.0.0.1:" + server.getLocalPort() + "/define.xml: "),
                e.getMessage());
    }


    @Test
    void theProductionTimeoutsAreBounded() throws IOException
    {
        assertEquals(15_000, URIHelper.CONNECT_TIMEOUT_MILLIS);
        assertEquals(60_000, URIHelper.READ_TIMEOUT_MILLIS);
    }


    @Test
    void theConnectionCarriesBothTimeouts() throws IOException
    {
        // nothing is connected: openConnection only builds the object
        URI uri = URI.create("http://127.0.0.1:1/define.xml");
        URLConnection plain = uri.toURL().openConnection();
        assertEquals(0, plain.getConnectTimeout(), "the JDK default (wait forever) this overrides");
        assertEquals(0, plain.getReadTimeout(), "the JDK default (wait forever) this overrides");

        URLConnection c = URIHelper.connection(uri, 1_234, 5_678);

        assertEquals(1_234, c.getConnectTimeout());
        assertEquals(5_678, c.getReadTimeout());
        assertFalse(c.getUseCaches());
        assertEquals("gzip", c.getRequestProperty("Accept-Encoding"));
    }
}
