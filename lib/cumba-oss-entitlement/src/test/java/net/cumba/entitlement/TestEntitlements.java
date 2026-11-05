package net.cumba.entitlement;

import java.util.Arrays;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The test provider of this module's test-jar: grants everything until told to deny names.
 * Installed before any test by {@link TestEntitlementsInstaller}; a test that denies restores it
 * with {@link #grantAll()} (or {@link #restore()} after installing another provider). Never
 * shipped.
 */
public final class TestEntitlements implements IEntitlementProvider
{

    /** The one instance the installer puts in charge. */
    public static final TestEntitlements INSTANCE = new TestEntitlements();

    private volatile Set<String> deniedNames = Set.of();

    private TestEntitlements()
    {
    }


    @Override
    public boolean isEntitled(String aFeature)
    {
        return !deniedNames.contains(aFeature);
    }


    @Override
    public String reason(String aFeature)
    {
        return "\"" + aFeature + "\" is denied by the test";
    }


    /**
     * Puts this provider in charge, granting everything, and forgets the recorded refusals.
     *
     * @return the provider.
     */
    public static TestEntitlements grantAll()
    {
        INSTANCE.deniedNames = Set.of();
        Entitlements.installForTests(INSTANCE);
        return INSTANCE;
    }


    /**
     * Puts this provider in charge, denying exactly the given names, and forgets the recorded
     * refusals.
     *
     * @param aNames
     *            the feature names to deny.
     * @return the provider.
     */
    public static TestEntitlements deny(String... aNames)
    {
        INSTANCE.deniedNames = Set.copyOf(Arrays.asList(aNames));
        Entitlements.installForTests(INSTANCE);
        return INSTANCE;
    }


    /**
     * Puts another provider in charge (a test of the real gate), or none ({@code null}: everything
     * entitled by the OSS default). Undo with {@link #restore()}.
     *
     * @param aProvider
     *            the provider, or {@code null}.
     */
    public static void install(@Nullable IEntitlementProvider aProvider)
    {
        Entitlements.installForTests(aProvider);
    }


    /**
     * Forgets whatever is in charge, so the next question resolves the registered services again,
     * as a production process would.
     */
    public static void resolveFromServices()
    {
        Entitlements.forgetForTests();
    }


    /** Back to the session's state: this provider in charge, granting everything. */
    public static void restore()
    {
        grantAll();
    }
}
