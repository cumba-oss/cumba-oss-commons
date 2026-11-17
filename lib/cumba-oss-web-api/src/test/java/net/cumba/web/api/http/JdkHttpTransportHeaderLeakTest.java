package net.cumba.web.api.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.PrintWriter;
import java.io.StringWriter;
import org.junit.jupiter.api.Test;

/**
 * A header value the JDK client refuses must never reach the exception it raises: the JDK's own
 * message quotes the whole value, and header values carry secrets (API keys, bearer tokens).
 */
class JdkHttpTransportHeaderLeakTest
{

    /** A zero-width space (U+200B) between two halves; the JDK refuses any char above U+00FF. */
    private static final String SECRET = "SENTINEL-HEAD​SENTINEL-TAIL";

    private static final String NAME = "api-key";

    @Test
    void anInvalidHeaderValueNeverReachesTheException()
    {
        HttpRequest request = HttpRequest.get("http://localhost:1/x").header(NAME, SECRET).build();
        IllegalArgumentException failure;
        try (JdkHttpTransport transport = new JdkHttpTransport())
        {
            failure = assertThrows(IllegalArgumentException.class, () -> transport.send(request));
        }

        for (Throwable t = failure; t != null; t = t.getCause())
        {
            String message = String.valueOf(t.getMessage());
            assertFalse(message.contains("SENTINEL"),
                    "the header value leaked into " + t.getClass().getName());
            assertFalse(t.toString().contains("SENTINEL"), "the value leaked into toString()");
        }
        StringWriter trace = new StringWriter();
        failure.printStackTrace(new PrintWriter(trace));
        assertFalse(trace.toString().contains("SENTINEL"),
                "the value leaked into the printed stack trace");
        assertNull(failure.getCause(), "the JDK's exception quotes the value and must not chain");

        String message = failure.getMessage();
        assertTrue(message.contains(NAME), "the header name must stay named: " + message);
        assertTrue(message.contains("U+200B"),
                "the offending code point must be named: " + message);
        assertTrue(message.contains("13"), "the offending position must be named: " + message);
    }


    @Test
    void aRestrictedHeaderNameIsStillReportedByName()
    {
        HttpRequest request = HttpRequest.get("http://localhost:1/x").header("Host", "SENTINEL")
                .build();
        IllegalArgumentException failure;
        try (JdkHttpTransport transport = new JdkHttpTransport())
        {
            failure = assertThrows(IllegalArgumentException.class, () -> transport.send(request));
        }
        assertTrue(failure.getMessage().contains("Host"), failure.getMessage());
        assertFalse(failure.getMessage().contains("SENTINEL"), failure.getMessage());
        assertNull(failure.getCause());
    }


    @Test
    void theOffendingCharacterIsLocatedOnTheJdkBoundaries()
    {
        assertEquals(-1, JdkHttpTransport.firstInvalidValueChar("a b\tc\u00FF~"),
                "space, tab, Latin-1 and printable ASCII are allowed");
        assertEquals(1, JdkHttpTransport.firstInvalidValueChar("a\u0100"));
        assertEquals(1, JdkHttpTransport.firstInvalidValueChar("a\u007F"));
        assertEquals(1, JdkHttpTransport.firstInvalidValueChar("a\u001F"));
        assertEquals(0, JdkHttpTransport.firstInvalidValueChar("\nx"));
    }


    @Test
    void aSupplementaryCharacterIsNamedByItsCodePoint()
    {
        String message = JdkHttpTransport.refusedHeader("X-Key", "ab\uD83D\uDE00").getMessage();
        assertTrue(message.contains("U+1F600") && message.contains("position 2"), message);
    }


    @Test
    void anInvalidFirstCharacterIsNamedAtPositionZero()
    {
        String message = JdkHttpTransport.refusedHeader("X-Key", "\u0001abc").getMessage();
        assertTrue(message.contains("U+0001") && message.contains("position 0"), message);
    }
}
