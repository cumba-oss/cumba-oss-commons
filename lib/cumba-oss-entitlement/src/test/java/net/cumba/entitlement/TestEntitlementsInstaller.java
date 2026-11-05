package net.cumba.entitlement;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.platform.launcher.LauncherSession;
import org.junit.platform.launcher.LauncherSessionListener;

/**
 * JUnit Platform {@link LauncherSessionListener} that puts the grant-all {@link TestEntitlements}
 * in charge when a launcher session opens, before any test. A module whose test JVM carries a real
 * provider registers it in
 * {@code src/test/resources/META-INF/services/org.junit.platform.launcher.LauncherSessionListener},
 * so its tests never read a licence, whatever the class-path order.
 */
public final class TestEntitlementsInstaller implements LauncherSessionListener
{

    private static final AtomicInteger SESSIONS = new AtomicInteger();

    @Override
    public void launcherSessionOpened(LauncherSession aSession)
    {
        SESSIONS.incrementAndGet();
        TestEntitlements.grantAll();
    }


    /**
     * How many launcher sessions this JVM opened through the listener: the evidence that it ran
     * (under Surefire and under Pitest alike).
     *
     * @return the count.
     */
    public static int sessionsOpened()
    {
        return SESSIONS.get();
    }
}
