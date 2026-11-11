package net.cumba.web.api.http;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

/**
 * {@link HttpTransport} implementation backed by {@link java.net.http.HttpClient}.
 *
 * <p>
 * This is the default transport. It uses the JDK's built-in HTTP client (HTTP/2 capable) with
 * configurable timeouts and redirect policy.
 * </p>
 *
 * <p>
 * Usage:
 *
 * <pre>
 *
 * HttpTransport transport = new JdkHttpTransport();
 *
 * // or with custom config:
 * HttpTransport transport = new JdkHttpTransport(
 *         HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
 * </pre>
 */
public final class JdkHttpTransport implements HttpTransport, AutoCloseable
{

    /**
     * Per-request read timeout: how long this transport waits for data. It bounds the wait for the
     * response headers (applied to every outgoing {@link java.net.http.HttpRequest}, a timeout is a
     * {@link java.net.http.HttpTimeoutException}) and then every read of the response body that
     * finds no data (a timeout is a {@link SocketTimeoutException} naming the URI). Only silence
     * counts: a body that keeps delivering, such as a long stream of server-sent events, may take
     * any time in total. Hung sockets used to wedge OSB / CDISC Library calls indefinitely; a
     * finite timeout converts them into a normal {@link IOException}.
     */
    public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(60);

    /**
     * Ends stalled body reads for every transport: one daemon thread, started by the executor on
     * the first scheduled alarm (none while no timed body is read).
     */
    private static final ScheduledExecutorService WATCHDOG = createWatchdog();

    private final HttpClient client;

    private final Duration requestTimeout;

    /**
     * Creates a transport with a default {@link HttpClient} (30s connect timeout, follow redirects)
     * and the {@linkplain #DEFAULT_REQUEST_TIMEOUT default per-request read timeout}.
     */
    public JdkHttpTransport()
    {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30))
                .followRedirects(HttpClient.Redirect.NORMAL).build());
    }


    /**
     * Creates a transport with a pre-configured {@link HttpClient} and the
     * {@linkplain #DEFAULT_REQUEST_TIMEOUT default per-request read timeout}.
     */
    public JdkHttpTransport(HttpClient client)
    {
        this(client, DEFAULT_REQUEST_TIMEOUT);
    }


    /**
     * Creates a transport with a pre-configured {@link HttpClient} and a custom per-request read
     * timeout (see {@link #DEFAULT_REQUEST_TIMEOUT} for what it bounds). Pass {@code null} to
     * disable the per-request timeout, for the headers and the body alike (not recommended in
     * production code).
     */
    public JdkHttpTransport(HttpClient client, Duration requestTimeout)
    {
        this.client = client;
        this.requestTimeout = requestTimeout;
    }


    @Override
    public HttpResponse send(HttpRequest request) throws IOException
    {
        java.net.http.HttpRequest.Builder jdkBuilder = java.net.http.HttpRequest.newBuilder()
                .uri(request.uri());
        if (requestTimeout != null)
        {
            jdkBuilder.timeout(requestTimeout);
        }

        // Map method + body
        java.net.http.HttpRequest.BodyPublisher bodyPublisher = request.body() != null
                ? java.net.http.HttpRequest.BodyPublishers.ofInputStream(request::body)
                : java.net.http.HttpRequest.BodyPublishers.noBody();

        jdkBuilder.method(request.method().name(), bodyPublisher);

        // Map headers
        for (var entry : request.headers().entrySet())
        {
            for (String value : entry.getValue())
            {
                addHeader(jdkBuilder, entry.getKey(), value);
            }
        }

        // Advertise gzip support unless the caller already set an Accept-Encoding. The JDK
        // HttpClient neither requests nor transparently decodes gzip, so we negotiate it here and
        // decode the response below. Header names are matched case-insensitively so a caller's
        // lowercase header is not duplicated.
        boolean callerSetAcceptEncoding = request.headers().keySet().stream()
                .anyMatch(name -> name.equalsIgnoreCase("Accept-Encoding"));
        if (!callerSetAcceptEncoding)
        {
            jdkBuilder.header("Accept-Encoding", "gzip");
        }

        java.net.http.HttpRequest jdkRequest = jdkBuilder.build();

        try
        {
            java.net.http.HttpResponse<InputStream> jdkResponse = client.send(jdkRequest,
                    java.net.http.HttpResponse.BodyHandlers.ofInputStream());

            // Convert JDK response headers to our format
            Map<String, List<String>> headers = new HashMap<>(jdkResponse.headers().map());

            // Decode gzip transparently. The check uses the JDK's case-insensitive header view; our
            // own header map copy above is a plain HashMap and would be case-sensitive.
            // The JDK's request timeout ends with the response headers; the body's reads are
            // bounded here, below the gzip decoder so its header read is covered too.
            InputStream body = jdkResponse.body();
            if (body != null && requestTimeout != null)
            {
                body = new IdleTimeoutInputStream(body, request.uri(), requestTimeout);
            }
            boolean gzip = jdkResponse.headers().firstValue("Content-Encoding")
                    .filter(value -> value.equalsIgnoreCase("gzip")).isPresent();
            if (gzip && body != null)
            {
                body = gzipDecoded(body);
                // The body is now decoded, so headers describing the encoded form no longer apply.
                // Remove them (case-insensitively) to keep the response — and any cache entry
                // derived from it — honest.
                headers.keySet().removeIf(name -> name.equalsIgnoreCase("Content-Encoding")
                        || name.equalsIgnoreCase("Content-Length"));
            }

            return new HttpResponse(jdkResponse.statusCode(), headers, body);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new IOException("HTTP request interrupted: " + request, e);
        }
    }


    private static ScheduledExecutorService createWatchdog()
    {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, runnable -> Thread
                .ofPlatform().daemon().name("cumba-http-body-watchdog").unstarted(runnable));
        // A read that returns in time cancels its alarm; drop it from the queue right away.
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }


    /**
     * Wraps {@code aBody} in a gzip decoder, which reads the gzip header at once; if that fails,
     * {@code aBody} is closed so the connection is not leaked.
     */
    private static InputStream gzipDecoded(InputStream aBody) throws IOException
    {
        try
        {
            return new GZIPInputStream(aBody);
        }
        catch (IOException | RuntimeException e)
        {
            try
            {
                aBody.close();
            }
            catch (IOException closeFailure)
            {
                e.addSuppressed(closeFailure);
            }
            throw e;
        }
    }


    /**
     * The failure of a body read that found no data within {@code aTimeout}: a
     * {@link SocketTimeoutException} naming the URI, its user info dropped so a password never
     * reaches a log. Package-private for tests.
     */
    static SocketTimeoutException bodyTimedOut(URI aUri, Duration aTimeout)
    {
        URI shown = aUri;
        if (aUri.getRawUserInfo() != null)
        {
            try
            {
                shown = new URI(aUri.getScheme(), null, aUri.getHost(), aUri.getPort(),
                        aUri.getPath(), aUri.getQuery(), aUri.getFragment());
            }
            catch (URISyntaxException e)
            {
                shown = URI.create(aUri.getScheme() + "://" + aUri.getHost());
            }
        }
        return new SocketTimeoutException(shown + ": no data for " + aTimeout.toMillis()
                + " ms while reading the response body (read timeout " + aTimeout.toMillis()
                + " ms)");
    }


    /**
     * Adds one header to the JDK builder without letting a refused value escape into an exception.
     *
     * <p>
     * For a value outside what HTTP allows, the JDK throws {@code IllegalArgumentException} with a
     * message quoting the whole value, and header values carry secrets (API keys, bearer tokens).
     * The JDK exception is therefore replaced, never chained, by one naming only the header name
     * and the first offending character's code point and position.
     * </p>
     */
    @SuppressWarnings("PMD.PreserveStackTrace")
    private static void addHeader(java.net.http.HttpRequest.Builder aBuilder, String aName,
            String aValue)
    {
        try
        {
            aBuilder.header(aName, aValue);
        }
        catch (IllegalArgumentException e)
        {
            // Deliberately not chained: the JDK message holds the value.
            throw refusedHeader(aName, aValue);
        }
    }


    /**
     * Builds the value-free replacement for a header the JDK refused. Package-private for tests.
     */
    static IllegalArgumentException refusedHeader(String aName, String aValue)
    {
        int index = firstInvalidValueChar(aValue);
        if (index < 0)
        {
            return new IllegalArgumentException("Header '" + aName
                    + "' was refused by the HTTP client: an invalid or restricted header name,"
                    + " or a value it does not accept (value not shown)");
        }
        return new IllegalArgumentException(String.format(java.util.Locale.ROOT,
                "Header '%s' has an invalid value: character U+%04X at position %d is not"
                        + " allowed in an HTTP header (value not shown)",
                aName, aValue.codePointAt(index), index));
    }


    /**
     * Returns the index of the first character the JDK HTTP client refuses in a header value
     * (anything above U+00FF, a control character other than tab, or DEL), or {@code -1}.
     */
    static int firstInvalidValueChar(String aValue)
    {
        for (int i = 0; i < aValue.length(); i++)
        {
            char c = aValue.charAt(i);
            if (c > 0xFF || c == 0x7F || (c < 0x20 && c != '\t'))
            {
                return i;
            }
        }
        return -1;
    }


    /**
     * Closes the underlying {@link HttpClient}, releasing any held resources (threads,
     * connections).
     */
    @Override
    public void close()
    {
        client.close();
    }

    /**
     * A response body whose every read is bounded: when a read finds no data within the timeout,
     * the watchdog closes the JDK body stream, which ends the blocked read, and the read fails with
     * {@link #bodyTimedOut}. The time between reads is the caller's and is not bounded.
     */
    private static final class IdleTimeoutInputStream extends FilterInputStream
    {

        private final URI uri;

        private final Duration timeout;

        private volatile boolean timedOut;

        IdleTimeoutInputStream(InputStream aIn, URI aUri, Duration aTimeout)
        {
            super(aIn);
            uri = aUri;
            timeout = aTimeout;
        }


        @Override
        public int read() throws IOException
        {
            ScheduledFuture<?> alarm = arm();
            try
            {
                return super.read();
            }
            catch (IOException e)
            {
                throw renamed(e);
            }
            finally
            {
                alarm.cancel(false);
            }
        }


        @Override
        public int read(byte[] aBuffer, int aOffset, int aLength) throws IOException
        {
            ScheduledFuture<?> alarm = arm();
            try
            {
                return super.read(aBuffer, aOffset, aLength);
            }
            catch (IOException e)
            {
                throw renamed(e);
            }
            finally
            {
                alarm.cancel(false);
            }
        }


        @Override
        public long skip(long aCount) throws IOException
        {
            ScheduledFuture<?> alarm = arm();
            try
            {
                return super.skip(aCount);
            }
            catch (IOException e)
            {
                throw renamed(e);
            }
            finally
            {
                alarm.cancel(false);
            }
        }


        private ScheduledFuture<?> arm() throws SocketTimeoutException
        {
            if (timedOut)
            {
                throw bodyTimedOut(uri, timeout);
            }
            return WATCHDOG.schedule(this::expire, timeout.toNanos(), TimeUnit.NANOSECONDS);
        }


        @SuppressWarnings("PMD.EmptyCatchBlock")
        private void expire()
        {
            timedOut = true;
            try
            {
                in.close();
            }
            catch (IOException e)
            {
                // The read this ends reports the timeout; a failing close adds nothing.
            }
        }


        private IOException renamed(IOException aFailure)
        {
            if (!timedOut)
            {
                return aFailure;
            }
            SocketTimeoutException named = bodyTimedOut(uri, timeout);
            named.initCause(aFailure);
            return named;
        }
    }
}
