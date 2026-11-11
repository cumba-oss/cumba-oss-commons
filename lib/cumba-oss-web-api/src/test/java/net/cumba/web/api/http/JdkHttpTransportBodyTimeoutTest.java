package net.cumba.web.api.http;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Timeout.ThreadMode;

/**
 * The request timeout of {@link JdkHttpTransport} bounds every wait for data, not only the wait for
 * the response headers: a server that sends its headers and part of the body and then goes silent
 * fails the body read instead of blocking the reading thread forever.
 *
 * <p>
 * The servers are raw {@link ServerSocket}s, so the stall can sit exactly mid-body. The JUnit
 * timeouts run in {@link ThreadMode#SEPARATE_THREAD} mode: a same-thread timeout cannot end a
 * blocked read, so without them a regression would hang the build instead of failing a test.
 * </p>
 */
class JdkHttpTransportBodyTimeoutTest
{

    private static final Duration SHORT = Duration.ofMillis(500);

    private static final byte[] PARTIAL = "partial-body".getBytes(StandardCharsets.US_ASCII);

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = ThreadMode.SEPARATE_THREAD)
    void aBodyThatStallsMidStreamFailsTheReadNamingTheUri() throws Exception
    {
        try (StallingServer server = new StallingServer(
                "HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\n", PARTIAL);
                JdkHttpTransport transport = new JdkHttpTransport(HttpClient.newHttpClient(),
                        SHORT))
        {
            URI uri = server.uri("user:secret", "/data?x=1");
            try (HttpResponse response = transport.send(HttpRequest.get(uri).build()))
            {
                // Owned by response, whose try-with-resources closes it.
                @SuppressWarnings("PMD.CloseResource")
                InputStream body = response.body();
                byte[] head = body.readNBytes(PARTIAL.length);
                assertArrayEquals(PARTIAL, head, "the bytes that did arrive are delivered");

                SocketTimeoutException failure = assertThrows(SocketTimeoutException.class,
                        body::read);
                String message = failure.getMessage();
                assertTrue(message.contains("http://127.0.0.1:" + server.port() + "/data?x=1"),
                        message);
                assertFalse(message.contains("secret"), "user info never reaches a message");
                assertTrue(message.contains("500 ms"), message);
            }
        }
    }


    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = ThreadMode.SEPARATE_THREAD)
    void aGzipBodyThatStallsInItsHeaderFailsTheSend() throws Exception
    {
        // Two bytes of the ten-byte gzip header: the decoder reads its header while the response
        // is being opened, so the stall is met inside send().
        try (StallingServer server = new StallingServer(
                "HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\nContent-Length: 1000\r\n\r\n",
                new byte[]
                {
                        (byte) 0x1f, (byte) 0x8b
                });
                JdkHttpTransport transport = new JdkHttpTransport(HttpClient.newHttpClient(),
                        SHORT))
        {
            URI uri = server.uri(null, "/z");
            SocketTimeoutException failure = assertThrows(SocketTimeoutException.class,
                    () -> transport.send(HttpRequest.get(uri).build()).close());
            assertTrue(failure.getMessage().contains(uri.toString()), failure.getMessage());
        }
    }


    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = ThreadMode.SEPARATE_THREAD)
    void aSlowButSteadyStreamIsNotCutOff() throws Exception
    {
        // A streamed answer (server-sent events) may last far longer than the timeout as a whole;
        // only silence counts. Six chunks 200 ms apart run 1.2 s against a 500 ms bound.
        int chunks = 6;
        try (DrippingServer server = new DrippingServer(chunks, 200);
                JdkHttpTransport transport = new JdkHttpTransport(HttpClient.newHttpClient(),
                        SHORT))
        {
            try (HttpResponse response = transport.send(HttpRequest.get(server.uri()).build());
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(response.body(), StandardCharsets.US_ASCII)))
            {
                int lines = 0;
                while (reader.readLine() != null)
                {
                    lines++;
                }
                assertEquals(chunks, lines, "every chunk arrives; the total duration is unbounded");
            }
        }
    }


    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = ThreadMode.SEPARATE_THREAD)
    void anOpenButIdleCallerIsNotCutOff() throws Exception
    {
        // The bound covers a read waiting for data, never the caller's own pause between reads.
        try (DrippingServer server = new DrippingServer(2, 0);
                JdkHttpTransport transport = new JdkHttpTransport(HttpClient.newHttpClient(),
                        SHORT))
        {
            try (HttpResponse response = transport.send(HttpRequest.get(server.uri()).build()))
            {
                Thread.sleep(3 * SHORT.toMillis());
                byte[] all = response.body().readAllBytes();
                assertEquals("chunk-0\nchunk-1\n", new String(all, StandardCharsets.US_ASCII));
            }
        }
    }


    @Test
    void theTimeoutNamesTheUriWithoutItsUserInfo()
    {
        SocketTimeoutException named = JdkHttpTransport.bodyTimedOut(
                URI.create("https://me:pw@example.org:8443/a/b?q=1#f"), Duration.ofSeconds(60));
        assertEquals("https://example.org:8443/a/b?q=1#f: no data for 60000 ms while reading"
                + " the response body (read timeout 60000 ms)", named.getMessage());
        assertInstanceOf(SocketTimeoutException.class, named);
    }

    /** Sends the headers and a first piece of the body, then stays silent until closed. */
    private static final class StallingServer implements AutoCloseable
    {

        private final ServerSocket socket;

        private final CountDownLatch done = new CountDownLatch(1);

        private final Thread thread;

        @SuppressWarnings("PMD.EmptyCatchBlock")
        StallingServer(String aHead, byte[] aBodyStart) throws IOException
        {
            socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            thread = Thread.ofPlatform().daemon().start(() ->
            {
                try (Socket client = socket.accept())
                {
                    readRequestHead(client.getInputStream());
                    OutputStream out = client.getOutputStream();
                    out.write(aHead.getBytes(StandardCharsets.US_ASCII));
                    out.write(aBodyStart);
                    out.flush();
                    done.await();
                }
                catch (IOException | InterruptedException e)
                {
                    // The test ends the server; nothing to report.
                }
            });
        }


        int port()
        {
            return socket.getLocalPort();
        }


        URI uri(String aUserInfo, String aPathAndQuery)
        {
            return URI.create("http://" + (aUserInfo == null ? "" : aUserInfo + "@") + "127.0.0.1:"
                    + port() + aPathAndQuery);
        }


        @Override
        public void close() throws Exception
        {
            done.countDown();
            socket.close();
            thread.join(5_000);
        }
    }


    /** Sends a chunked body of {@code chunk-<i>\n} lines, a fixed pause apart. */
    private static final class DrippingServer implements AutoCloseable
    {

        private final ServerSocket socket;

        private final Thread thread;

        @SuppressWarnings("PMD.EmptyCatchBlock")
        DrippingServer(int aChunks, long aPauseMillis) throws IOException
        {
            socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            thread = Thread.ofPlatform().daemon().start(() ->
            {
                try (Socket client = socket.accept())
                {
                    readRequestHead(client.getInputStream());
                    OutputStream out = client.getOutputStream();
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n"
                            + "Transfer-Encoding: chunked\r\n\r\n")
                                    .getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    for (int i = 0; i < aChunks; i++)
                    {
                        Thread.sleep(aPauseMillis);
                        byte[] data = ("chunk-" + i + "\n").getBytes(StandardCharsets.US_ASCII);
                        out.write((Integer.toHexString(data.length) + "\r\n")
                                .getBytes(StandardCharsets.US_ASCII));
                        out.write(data);
                        out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
                        out.flush();
                    }
                    out.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    // Let the client read the end before the socket closes.
                    Thread.sleep(1_000);
                }
                catch (IOException | InterruptedException e)
                {
                    // The test ends the server; nothing to report.
                }
            });
        }


        URI uri()
        {
            return URI.create("http://127.0.0.1:" + socket.getLocalPort() + "/sse");
        }


        @Override
        public void close() throws Exception
        {
            socket.close();
            thread.interrupt();
            thread.join(5_000);
        }
    }

    /** Consumes the request line and headers (up to the empty line); the request has no body. */
    private static void readRequestHead(InputStream aIn) throws IOException
    {
        int matched = 0;
        byte[] end = "\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
        int b;
        while (matched < end.length && (b = aIn.read()) != -1)
        {
            matched = b == end[matched] ? matched + 1 : (b == end[0] ? 1 : 0);
        }
    }
}
