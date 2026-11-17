package net.cumba.web.api.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/**
 * The two orders in which a body read's alarm and the read's completion can meet, forced
 * deterministically: the alarms are fired by the test, never by a clock.
 *
 * <p>
 * The alarm and the completion are mutually exclusive: a read that completed first is a success and
 * leaves the stream usable (its alarm, arriving late, does nothing); an alarm that fired first
 * makes that read the timed-out one.
 * </p>
 */
class JdkHttpTransportAlarmRaceTest
{

    private static final URI URI_SHOWN = URI.create("http://example.org/stream");

    private static final Duration TIMEOUT = Duration.ofSeconds(60);

    @Test
    void anAlarmArrivingAfterTheReadCompletedChangesNothing() throws IOException
    {
        ManualAlarms alarms = new ManualAlarms();
        TrackingStream source = new TrackingStream(bytes("abcd"), null);
        try (InputStream in = new JdkHttpTransport.IdleTimeoutInputStream(source, URI_SHOWN,
                TIMEOUT, alarms))
        {
            assertEquals('a', in.read());
            // The read returned; its alarm's cancel lost the race and the alarm now runs late.
            alarms.fireAll();
            assertEquals('b', in.read(), "a read that succeeded must not doom the next one");
            byte[] rest = new byte[2];
            assertEquals(2, in.read(rest, 0, 2));
            alarms.fireAll();
            assertEquals(-1, in.read());
            assertEquals(0, source.closes, "a late alarm must not close the stream");
        }
    }


    @Test
    void anAlarmThatFiresDuringTheReadMakesItTheTimedOutRead() throws IOException
    {
        ManualAlarms alarms = new ManualAlarms();
        // The source fires the pending alarm from inside its read, before returning data: the
        // alarm wins although the bytes then arrive.
        TrackingStream source = new TrackingStream(bytes("abcd"), alarms);
        try (InputStream in = new JdkHttpTransport.IdleTimeoutInputStream(source, URI_SHOWN,
                TIMEOUT, alarms))
        {
            SocketTimeoutException failure = assertThrows(SocketTimeoutException.class, in::read);
            assertTrue(failure.getMessage().startsWith(URI_SHOWN + ": no data for 60000 ms"),
                    failure.getMessage());
            assertEquals(1, source.closes, "the alarm closes the stream it ended");
            assertThrows(SocketTimeoutException.class, in::read,
                    "a timed-out body stays timed out");
        }
    }


    @Test
    void aReadThatCompletesCancelsItsAlarm() throws IOException
    {
        ManualAlarms alarms = new ManualAlarms();
        TrackingStream source = new TrackingStream(bytes("abcdef"), null);
        try (InputStream in = new JdkHttpTransport.IdleTimeoutInputStream(source, URI_SHOWN,
                TIMEOUT, alarms))
        {
            assertEquals('a', in.read());
            assertEquals(1, alarms.scheduled.size(), "every read arms one alarm");
            assertTrue(alarms.scheduled.get(0).isCancelled(),
                    "a read that completed first cancels its alarm");

            assertEquals(2, in.skip(2), "a skip is a bounded read too and skips in full");
            assertEquals(2, alarms.scheduled.size());
            assertTrue(alarms.scheduled.get(1).isCancelled());
            assertEquals('d', in.read(), "the skip moved past b and c");
        }
    }


    @Test
    void aReadThatFailsAfterItsAlarmFiredIsTheTimeoutCausedByThatFailure() throws IOException
    {
        ManualAlarms alarms = new ManualAlarms();
        IOException closedUnderTheRead = new IOException("closed by the watchdog");
        InputStream source = new InputStream()
        {

            @Override
            public int read() throws IOException
            {
                alarms.fireAll();
                throw closedUnderTheRead;
            }


            @Override
            public int read(byte[] aBuffer, int aOffset, int aLength) throws IOException
            {
                return read();
            }
        };
        try (InputStream in = new JdkHttpTransport.IdleTimeoutInputStream(source, URI_SHOWN,
                TIMEOUT, alarms))
        {
            SocketTimeoutException failure = assertThrows(SocketTimeoutException.class, in::read);

            assertTrue(failure.getMessage().startsWith(URI_SHOWN + ": no data for 60000 ms"),
                    failure.getMessage());
            assertSame(closedUnderTheRead, failure.getCause(),
                    "the read's own failure is kept as the timeout's cause");
        }
    }


    private static byte[] bytes(String aText)
    {
        return aText.getBytes(StandardCharsets.US_ASCII);
    }

    /** Records every alarm; the returned future's cancel never stops the test from firing it. */
    private static final class ManualAlarms implements JdkHttpTransport.AlarmScheduler
    {

        private final List<Runnable> pending = new ArrayList<>();

        /** The future handed out for every alarm, in order. */
        final List<Future<?>> scheduled = new ArrayList<>();

        @Override
        public Future<?> schedule(Runnable aAlarm, Duration aDelay)
        {
            pending.add(aAlarm);
            Future<?> future = new CompletableFuture<>();
            scheduled.add(future);
            return future;
        }


        void fireAll()
        {
            List<Runnable> due = new ArrayList<>(pending);
            pending.clear();
            due.forEach(Runnable::run);
        }
    }


    /** Counts closes; optionally fires the pending alarms inside each read. */
    private static final class TrackingStream extends ByteArrayInputStream
    {

        private final ManualAlarms fireDuringRead;

        int closes;

        TrackingStream(byte[] aData, ManualAlarms aFireDuringRead)
        {
            super(aData);
            fireDuringRead = aFireDuringRead;
        }


        @Override
        public synchronized int read()
        {
            if (fireDuringRead != null)
            {
                fireDuringRead.fireAll();
            }
            return super.read();
        }


        @Override
        public synchronized int read(byte[] aBuffer, int aOffset, int aLength)
        {
            if (fireDuringRead != null)
            {
                fireDuringRead.fireAll();
            }
            return super.read(aBuffer, aOffset, aLength);
        }


        @Override
        public void close() throws IOException
        {
            closes++;
            super.close();
        }
    }
}
