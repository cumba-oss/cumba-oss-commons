package net.cumba.web.api.http;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
     * Per-request read timeout applied to every outgoing {@link java.net.http.HttpRequest} built by
     * this transport. Hung sockets used to wedge OSB / CDISC Library calls indefinitely; a finite
     * timeout converts them into a normal {@link IOException} via
     * {@link java.net.http.HttpTimeoutException}.
     */
    public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(60);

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
     * timeout. Pass {@code null} to disable the per-request timeout (not recommended in production
     * code).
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
            java.net.http.HttpResponse<java.io.InputStream> jdkResponse = client.send(jdkRequest,
                    java.net.http.HttpResponse.BodyHandlers.ofInputStream());

            // Convert JDK response headers to our format
            Map<String, List<String>> headers = new HashMap<>(jdkResponse.headers().map());

            // Decode gzip transparently. The check uses the JDK's case-insensitive header view; our
            // own header map copy above is a plain HashMap and would be case-sensitive.
            java.io.InputStream body = jdkResponse.body();
            boolean gzip = jdkResponse.headers().firstValue("Content-Encoding")
                    .filter(value -> value.equalsIgnoreCase("gzip")).isPresent();
            if (gzip && body != null)
            {
                body = new GZIPInputStream(body);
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
}
