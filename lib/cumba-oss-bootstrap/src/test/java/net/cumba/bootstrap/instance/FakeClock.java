package net.cumba.bootstrap.instance;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A clock the test drives: {@link #sleep} advances it by the requested time (no real pause) and
 * every {@link #nanoTime} reading may advance it by a configured step, which is how a test makes
 * reply-driven loops (the start cap) see time pass without a thread hand-shake.
 *
 * <p>
 * It also fails a client that would never end on it: a polling loop that reads the clock again and
 * again without a pause (on this clock no time passes, so it spins for ever), and one that pauses
 * on past every window it is meant to wait out. Both throw an {@link AssertionError} at once
 * instead of leaving the test to the runner's time-out; a correct client stays far below both
 * bounds.
 * </p>
 */
final class FakeClock implements Clock
{

    /** Clock readings in a row without a {@link #sleep}: a polling loop that never pauses. */
    static final long MAX_READINGS_WITHOUT_SLEEP = 10_000;

    /** Pauses in all: ten times the longest window (the start cap) in retry steps. */
    static final long MAX_SLEEPS = 10
            * (HandOffClient.START_CAP_MILLIS / HandOffClient.RETRY_MILLIS);

    private final AtomicLong nanos = new AtomicLong(1_000_000_000L);

    private volatile long stepPerReadingMillis;

    private final AtomicLong sleeps = new AtomicLong();

    private final AtomicLong readingsSinceSleep = new AtomicLong();

    private volatile Runnable onSleep = () ->
    {
    };

    /**
     * A hook run on every {@link #sleep}: "meanwhile, elsewhere" (a primary writing its endpoint).
     */
    void onSleep(Runnable aHook)
    {
        onSleep = aHook;
    }


    /** The time each {@link #nanoTime} call advances the clock by, after the reading. */
    void stepPerReading(long aMillis)
    {
        stepPerReadingMillis = aMillis;
    }


    void advance(long aMillis)
    {
        nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(aMillis));
    }


    long sleeps()
    {
        return sleeps.get();
    }


    @Override
    public long nanoTime()
    {
        if (readingsSinceSleep.incrementAndGet() > MAX_READINGS_WITHOUT_SLEEP)
        {
            throw new AssertionError("the client read the clock " + MAX_READINGS_WITHOUT_SLEEP
                    + " times without a pause: a busy spin");
        }
        return nanos.getAndAdd(TimeUnit.MILLISECONDS.toNanos(stepPerReadingMillis));
    }


    @Override
    public void sleep(long aMillis)
    {
        readingsSinceSleep.set(0);
        if (sleeps.incrementAndGet() > MAX_SLEEPS)
        {
            throw new AssertionError(
                    "the client paused " + MAX_SLEEPS + " times: it waits past every window");
        }
        advance(aMillis);
        onSleep.run();
    }
}
