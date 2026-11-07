package net.cumba.entitlement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EntitlementsTest
{

    @AfterEach
    void restore()
    {
        TestEntitlements.restore();
    }


    @Test
    void withNoProviderRegisteredEverythingIsEntitled()
    {
        // this module registers no IEntitlementProvider service: the OSS default; resolving
        // again also forgets the refusals recorded under the provider before
        TestEntitlements.deny("sql");
        assertFalse(Entitlements.isEntitled("sql"));
        TestEntitlements.resolveFromServices();
        assertEquals(Set.of(), Entitlements.denied());
        assertEquals(Optional.empty(), Entitlements.providerClass());
        for (String f : EntitledFeature.all())
        {
            assertTrue(Entitlements.isEntitled(f), f);
        }
        assertTrue(Entitlements.isEntitled("a-name-no-one-knows"));
        assertEquals("", Entitlements.reason("sql"));
        assertEquals(Set.of(), Entitlements.denied());
    }


    @Test
    void aProviderDecidesAndItsRefusalsAreRecordedInFirstRefusalOrder()
    {
        TestEntitlements.deny("sql", "ai", "core");
        assertTrue(Entitlements.isEntitled("csv"));
        assertFalse(Entitlements.isEntitled("core"));
        assertFalse(Entitlements.isEntitled("sql"));
        assertFalse(Entitlements.isEntitled("core"));
        assertEquals(List.of("core", "sql"), List.copyOf(Entitlements.denied()));
        assertEquals("\"sql\" is denied by the test", Entitlements.reason("sql"));
        assertEquals(Optional.of(TestEntitlements.class), Entitlements.providerClass());
        assertSame(TestEntitlements.INSTANCE, Entitlements.provider().orElseThrow());
    }


    @Test
    void areEntitledAsksEveryNameSoEveryRefusalIsRecorded()
    {
        TestEntitlements.deny("export", "xlsx");
        assertFalse(Entitlements.areEntitled(List.of("export", "xlsx")));
        assertEquals(List.of("export", "xlsx"), List.copyOf(Entitlements.denied()));
        assertTrue(Entitlements.areEntitled(List.of()));
        assertTrue(Entitlements.areEntitled(List.of("csv", "sql")));
    }


    @Test
    void deniedIsASnapshot()
    {
        TestEntitlements.deny("ai");
        Set<String> before = Entitlements.denied();
        assertFalse(Entitlements.isEntitled("ai"));
        assertEquals(Set.of(), before);
        Set<String> after = Entitlements.denied();
        assertThrows(UnsupportedOperationException.class, () -> after.add("x"));
    }


    @Test
    void installingAProviderForgetsEarlierRefusals()
    {
        TestEntitlements.deny("ai");
        assertFalse(Entitlements.isEntitled("ai"));
        TestEntitlements.grantAll();
        assertEquals(Set.of(), Entitlements.denied());
        assertTrue(Entitlements.isEntitled("ai"));
    }


    @Test
    void theDefaultReasonIsNotEntitled()
    {
        IEntitlementProvider none = f -> false;
        TestEntitlements.install(none);
        assertEquals("not entitled", Entitlements.reason("sql"));
        assertFalse(Entitlements.isEntitled("sql"));
    }


    @Test
    void anExplicitNullProviderEntitlesEverything()
    {
        TestEntitlements.install(null);
        assertTrue(Entitlements.isEntitled("sql"));
        assertEquals(Optional.empty(), Entitlements.provider());
    }


    @Test
    void theSessionListenerInstalledTheGrantAllProvider()
    {
        // the evidence that the LauncherSessionListener runs in this JVM (Surefire and Pitest)
        assertTrue(TestEntitlementsInstaller.sessionsOpened() > 0,
                "the TestEntitlementsInstaller never ran");
    }


    @Test
    void aProviderThatFailedToLoadEntitlesNothingAndSaysWhy()
    {
        TestEntitlements.install(new Entitlements.BrokenProvider("boom"));
        assertFalse(Entitlements.isEntitled("csv"));
        assertEquals("the entitlement provider failed to load: boom", Entitlements.reason("csv"));
    }


    @Test
    void aRegisteredProviderIsTheOneLoaded(@TempDir Path aDir) throws IOException
    {
        try (URLClassLoader loader = registering(aDir, RegisteredProvider.class.getName()))
        {
            assertInstanceOf(RegisteredProvider.class, Entitlements.load(loader));
        }
    }


    @Test
    void withNoRegistrationNothingIsLoaded(@TempDir Path aDir) throws IOException
    {
        try (URLClassLoader loader = new URLClassLoader(new URL[]
        {
                aDir.toUri().toURL()
        }, EntitlementsTest.class.getClassLoader()))
        {
            assertNull(Entitlements.load(loader));
        }
    }


    @Test
    void aRegistrationThatFailsToLoadBecomesAProviderThatEntitlesNothing(@TempDir Path aDir)
        throws IOException
    {
        String missing = "net.cumba.entitlement.NoSuchEntitlementProvider";
        try (URLClassLoader loader = registering(aDir, missing))
        {
            IEntitlementProvider p = assertInstanceOf(Entitlements.BrokenProvider.class,
                    Entitlements.load(loader));
            assertFalse(p.isEntitled("csv"));
            String reason = p.reason("csv");
            assertTrue(reason.startsWith("the entitlement provider failed to load: "), reason);
            // the ServiceConfigurationError's message names the class that failed to load
            assertTrue(reason.contains(missing), reason);
        }
    }


    /** A class loader whose only service registration names {@code aProviderClass}. */
    private static URLClassLoader registering(Path aDir, String aProviderClass) throws IOException
    {
        Path services = Files.createDirectories(aDir.resolve("META-INF").resolve("services"));
        Files.writeString(services.resolve(IEntitlementProvider.class.getName()),
                aProviderClass + "\n");
        return new URLClassLoader(new URL[]
        {
                aDir.toUri().toURL()
        }, EntitlementsTest.class.getClassLoader());
    }

    /** The provider {@link #aRegisteredProviderIsTheOneLoaded} registers as a service. */
    public static final class RegisteredProvider implements IEntitlementProvider
    {

        @Override
        public boolean isEntitled(String aFeature)
        {
            return false;
        }
    }
}
