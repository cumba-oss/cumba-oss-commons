# cumba-oss-entitlement

The neutral feature-entitlement SPI of the Cumba OSS stack: one question, *"is feature X
entitled?"*, asked by the component that does the work (a format supplier, for example).

- `Entitlements.isEntitled(name)` answers it. The first `IEntitlementProvider` registered as a service
  (`META-INF/services/net.cumba.entitlement.IEntitlementProvider`) decides; **with none, every feature
  is entitled**, which is how the OSS builds run. A provider that fails to load entitles nothing.
- `EntitledFeature` holds the feature names.
- A distributor can register its own provider to switch features off.

Dependencies: JSpecify only.

## Tests

The **test-jar** (`<type>test-jar</type>`, test scope) carries `TestEntitlements` (a mutable
grant-all provider) and `TestEntitlementsInstaller` (a JUnit Platform `LauncherSessionListener`).
It ships no services file: a module opts in by registering the installer in
`src/test/resources/META-INF/services/org.junit.platform.launcher.LauncherSessionListener`.
