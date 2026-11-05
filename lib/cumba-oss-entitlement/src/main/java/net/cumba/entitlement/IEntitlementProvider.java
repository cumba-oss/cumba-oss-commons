package net.cumba.entitlement;

/**
 * Answers whether a named feature may be used in this process. A distribution registers at most one
 * implementation as a service
 * ({@code META-INF/services/net.cumba.entitlement.IEntitlementProvider}); with none, every feature
 * is entitled ({@link Entitlements}).
 */
public interface IEntitlementProvider
{

    /**
     * Tells whether a feature may be used.
     *
     * @param aFeature
     *            the feature name, one of {@link EntitledFeature#all()} or a name of the
     *            distributor's own.
     * @return {@code true} when the feature may be used.
     */
    boolean isEntitled(String aFeature);


    /**
     * A short human-readable reason shown when a feature is not entitled.
     *
     * @param aFeature
     *            the feature name.
     * @return the reason.
     */
    default String reason(String aFeature)
    {
        return "not entitled";
    }
}
