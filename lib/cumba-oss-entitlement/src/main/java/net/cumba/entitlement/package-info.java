/**
 * Feature entitlements: one neutral question, "is feature X entitled?", asked by the component that
 * does the work ({@link net.cumba.entitlement.Entitlements}). A distribution may register one
 * {@link net.cumba.entitlement.IEntitlementProvider} as a service; without one, every feature is
 * entitled. The test-jar of this module carries a grant-all test provider and the JUnit Platform
 * listener that installs it before any test.
 */
package net.cumba.entitlement;
