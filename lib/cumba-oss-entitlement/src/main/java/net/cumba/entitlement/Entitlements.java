package net.cumba.entitlement;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The process-wide answer to "is feature X entitled?". The first {@link IEntitlementProvider}
 * registered as a service wins; with none, every feature is entitled. The provider is resolved
 * once, on the first question, through this class's own class loader (never the thread context
 * loader). Resolving reads nothing but the service registration.
 *
 * <p>
 * A provider that fails to load is replaced by one that entitles nothing: a broken registration
 * never grants silently.
 * </p>
 */
public final class Entitlements
{

    private static final Object LOCK = new Object();

    /** The resolved provider; {@code null} until the first question. */
    private static volatile @Nullable Resolution resolution;

    /** The features asked about and refused, in first-refusal order. Guarded by {@link #LOCK}. */
    private static final Set<String> DENIED = new LinkedHashSet<>();

    /** The resolved provider, or none. */
    private record Resolution(@Nullable IEntitlementProvider provider)
    {
    }


    /** What a provider that failed to load is replaced with: nothing is entitled. */
    record BrokenProvider(String failure) implements IEntitlementProvider
    {

        @Override
        public boolean isEntitled(String aFeature)
        {
            return false;
        }


        @Override
        public String reason(String aFeature)
        {
            return "the entitlement provider failed to load: " + failure;
        }
    }

    private Entitlements()
    {
    }


    /**
     * Tells whether a feature is entitled; a refusal is recorded in {@link #denied()}.
     *
     * @param aFeature
     *            the feature name.
     * @return {@code true} when no provider is registered or the provider entitles it.
     */
    public static boolean isEntitled(String aFeature)
    {
        IEntitlementProvider p = resolve().provider();
        if (p == null || p.isEntitled(aFeature))
        {
            return true;
        }
        synchronized (LOCK)
        {
            DENIED.add(aFeature);
        }
        return false;
    }


    /**
     * Tells whether every feature of a list is entitled; each refusal is recorded.
     *
     * @param aFeatures
     *            the feature names.
     * @return {@code true} when all are entitled (also for an empty list).
     */
    public static boolean areEntitled(List<String> aFeatures)
    {
        boolean res = true;
        for (String f : aFeatures)
        {
            // every name is asked, so each refusal is recorded, not only the first
            res &= isEntitled(f);
        }
        return res;
    }


    /**
     * The provider's reason for refusing a feature.
     *
     * @param aFeature
     *            the feature name.
     * @return the reason; empty when no provider is registered.
     */
    public static String reason(String aFeature)
    {
        IEntitlementProvider p = resolve().provider();
        return p == null ? "" : p.reason(aFeature);
    }


    /**
     * The features this process asked about and was refused, in first-refusal order.
     *
     * @return an immutable snapshot.
     */
    public static Set<String> denied()
    {
        Set<String> snapshot;
        synchronized (LOCK)
        {
            snapshot = new LinkedHashSet<>(DENIED);
        }
        return Collections.unmodifiableSet(snapshot);
    }


    /**
     * The active provider, for a distribution's own check that the provider it ships is the one in
     * charge. Resolving reads no entitlement.
     *
     * @return the provider, or empty when none is registered.
     */
    public static Optional<IEntitlementProvider> provider()
    {
        return Optional.ofNullable(resolve().provider());
    }


    /**
     * The active provider's class.
     *
     * @return the class, or empty when none is registered.
     */
    public static Optional<Class<?>> providerClass()
    {
        return provider().map(Object::getClass);
    }


    /**
     * Replaces the provider (the test-jar's installer only; package-private, so no production
     * caller outside this package can reach it). {@code null} means "no provider".
     *
     * @param aProvider
     *            the provider, or {@code null}.
     */
    static void installForTests(@Nullable IEntitlementProvider aProvider)
    {
        synchronized (LOCK)
        {
            resolution = new Resolution(aProvider);
            DENIED.clear();
        }
    }


    /** Forgets the provider and the refusals, so the next question resolves the services again. */
    static void forgetForTests()
    {
        synchronized (LOCK)
        {
            resolution = null;
            DENIED.clear();
        }
    }


    private static Resolution resolve()
    {
        Resolution r = resolution;
        if (r != null)
        {
            return r;
        }
        synchronized (LOCK)
        {
            r = resolution;
            if (r == null)
            {
                r = new Resolution(load(Entitlements.class.getClassLoader()));
                resolution = r;
            }
        }
        return r;
    }


    /**
     * Loads the first provider registered as a service in a class loader (package-private so the
     * test can hand it a loader with a registration of its own).
     *
     * @param aLoader
     *            the class loader whose service registrations are read.
     * @return the provider; {@code null} when none is registered; a {@link BrokenProvider} when the
     *         registration fails to load.
     */
    static @Nullable IEntitlementProvider load(ClassLoader aLoader)
    {
        try
        {
            return ServiceLoader.load(IEntitlementProvider.class, aLoader).findFirst().orElse(null);
        }
        catch (ServiceConfigurationError ex)
        {
            return new BrokenProvider(String.valueOf(ex.getMessage()));
        }
    }
}
