package net.cumba.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.cumba.bootstrap.instance.InstanceGate;
import net.cumba.bootstrap.itmain.TestMain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The profile directory in the launcher ({@code [bootstrap] profile}, the {@code --profile}
 * argument, the published {@value Launcher#PROFILE_DIR_PROPERTY}; PLAN-feature-profile-directory
 * 2.5). The launcher is generic: the test names no application key, only the expression a
 * distribution would write.
 */
class LauncherProfileTest
{

    private static final String TARGET = "net.cumba.bootstrap.itmain.TestMain";

    /** The application-side input the expression reads (a stand-in for the data browser's). */
    private static final String PROFILE_KEY = "launcher.test.profile";

    /** The published channel, spelled as an application spells it (RV-DBFOLD L4a). */
    private static final String CHANNEL = "bootstrap.profile.channel";

    @TempDir
    Path tmp;

    private ClassLoader originalTccl;

    private Path testClasses;

    private Path out;

    private Path confPath;

    @BeforeEach
    void setUp() throws URISyntaxException
    {
        originalTccl = Thread.currentThread().getContextClassLoader();
        testClasses = Path
                .of(TestMain.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        out = tmp.resolve("out.txt");
        confPath = tmp.resolve("app.conf");
        // Never the real gate: it would take a JVM-lifetime lock in the profile, and a relative
        // profile lies in the working directory (the module directory under Pitest).
        Launcher.setGate(new RecordingGate());
    }


    @AfterEach
    void tearDown()
    {
        Thread.currentThread().setContextClassLoader(originalTccl);
        for (String key : List.of("launcher.test.out", "launcher.test.seen", PROFILE_KEY,
                Launcher.BOOTSTRAP_DIR_PROPERTY, Launcher.PROFILE_DIR_PROPERTY, CHANNEL,
                UserConfig.OVERRIDE_PROPERTY, UserConfig.APPLIED_PROPERTY,
                UserConfig.CANDIDATES_PROPERTY, Launcher.SINGLE_INSTANCE_PROPERTY,
                InstanceGate.DIR_PROPERTY, InstanceGate.LOCKED_PROPERTY,
                InstanceGate.OUTCOME_PROPERTY))
        {
            System.clearProperty(key);
        }
        Launcher.setGate(null);
    }

    /** A gate that records its calls and answers PRIMARY. */
    private static final class RecordingGate implements Launcher.Gate
    {

        final List<Path> scopes = new ArrayList<>();

        final List<List<String>> args = new ArrayList<>();

        @Override
        public InstanceGate.Outcome enter(Path aScope, String[] aArgs)
        {
            scopes.add(aScope);
            args.add(List.of(aArgs));
            return new InstanceGate.Outcome(InstanceGate.Kind.PRIMARY, "", Path.of("unused"));
        }
    }

    /** The shape of the shipped data browser conf, with a test key in place of its own. */
    private String expression()
    {
        return "${sys:" + PROFILE_KEY + ":-${bootstrap.dir}/default-profile}";
    }


    private BootstrapConfig config(Optional<String> aProfile, List<String> aCandidates,
            Optional<String> aScope, List<Map.Entry<String, String>> aExtra, Set<String> aReserved)
    {
        List<Map.Entry<String, String>> properties = new ArrayList<>();
        properties.add(Map.entry("launcher.test.out", out.toString()));
        properties.addAll(aExtra);
        return new BootstrapConfig(confPath, Optional.of(TARGET), ClassLoaderMode.PARENT_FIRST,
                properties, List.of(testClasses.toString()), aCandidates, aReserved, aScope,
                aProfile);
    }


    /** Profile, user overlay and gate, all in the profile directory, as the data browser has it. */
    private BootstrapConfig shippedShape()
    {
        return config(Optional.of(expression()),
                List.of("${bootstrap.profile.dir}/databrowser.conf"),
                Optional.of("${bootstrap.profile.dir}"), List.of(), Set.of(PROFILE_KEY));
    }


    private void launch(BootstrapConfig aConfig, String... aArgs) throws Exception
    {
        Launcher.launch(aConfig, aArgs, pd());
    }


    private List<String> recordedArgs() throws IOException
    {
        String line = Files.readAllLines(out).get(0);
        String joined = line.substring("args=".length());
        return joined.isEmpty() ? List.of() : List.of(joined.split("\\|", -1));
    }


    private static ProtectionDomain pd()
    {
        return LauncherProfileTest.class.getProtectionDomain();
    }


    private Path published()
    {
        return Path.of(System.getProperty(Launcher.PROFILE_DIR_PROPERTY));
    }

    // ---- the argument --------------------------------------------------------------------------


    @Test
    void theGateNeverForwardsTheProfileDirectoryAsAFile() throws Exception
    {
        // Red first (plan phase 3): before the strip, '--profile <dir>' reached the gate, which
        // skips '--' tokens and so forwarded <dir> to the primary as a file to open.
        Path profile = Files.createDirectories(tmp.resolve("existing-profile"));
        RecordingGate gate = new RecordingGate();
        Launcher.setGate(gate);

        launch(config(Optional.of(expression()), List.of(), Optional.of(tmp.toString()), List.of(),
                Set.of()), "--profile", profile.toString(), "a.csv");

        assertEquals(List.of(List.of("a.csv")), gate.args);
    }


    @Test
    void theGateAndTheApplicationReceiveTheArgumentsWithoutTheProfileTokens() throws Exception
    {
        Path profile = Files.createDirectories(tmp.resolve("work-profile"));
        RecordingGate gate = new RecordingGate();
        Launcher.setGate(gate);

        launch(shippedShape(), "a.csv", "--profile", profile.toString(), "--new-window", "b.csv");

        assertEquals(List.of(List.of("a.csv", "--new-window", "b.csv")), gate.args,
                "the gate sees the arguments without the profile tokens, in their order");
        assertEquals(List.of(profile), gate.scopes, "the scope is the chosen profile");
        assertEquals(List.of("a.csv", "--new-window", "b.csv"), recordedArgs(),
                "and so does the application");
        assertEquals(profile, published());
    }


    @Test
    void bothFormsAreStrippedAndTheLastOneWins() throws Exception
    {
        Path first = tmp.resolve("first");
        Path second = tmp.resolve("second");

        launch(shippedShape(), "--profile=" + first, "x.csv", "--profile", second.toString(),
                "y.csv");

        assertEquals(second, published(), "the last one wins");
        assertEquals(List.of("x.csv", "y.csv"), recordedArgs());

        Files.delete(out);
        launch(shippedShape(), "--profile", second.toString(), "--profile=" + first);
        assertEquals(first, published(), "whatever the forms");
        assertEquals(List.of(), recordedArgs());
    }


    @Test
    void anEqualsValueMayHoldAnEqualsSignAndADoubleDash() throws Exception
    {
        launch(shippedShape(), "--profile=" + tmp.resolve("a=b"));
        assertEquals(tmp.resolve("a=b"), published());

        Files.delete(out);
        launch(shippedShape(), "--profile=" + tmp.resolve("--odd"));
        assertEquals(tmp.resolve("--odd"), published(), "the = form takes the value as it is");
    }


    @Test
    void aMissingOrEmptyValueFailsNamingTheArgument()
    {
        BootstrapConfig config = shippedShape();
        for (List<String> args : List.of(List.of("a.csv", "--profile"),
                List.of("--profile", "--new-instance"), List.of("--profile="),
                List.of("--profile=  "), List.of("--profile", ""), List.of("--profile", " ")))
        {
            BootstrapException ex = assertThrows(BootstrapException.class,
                    () -> launch(config, args.toArray(String[]::new)), args::toString);
            assertTrue(ex.getMessage().startsWith(Launcher.PROFILE_ARG + " "), ex::getMessage);
            assertTrue(ex.getMessage().contains("needs a directory"), ex::getMessage);
            assertFalse(Files.exists(out), "the target must not run: " + args);
        }
    }


    @Test
    void aBadPathFailsNamingTheArgument()
    {
        BootstrapConfig config = shippedShape();
        BootstrapException ex = assertThrows(BootstrapException.class,
                () -> launch(config, "--profile=bad\0dir"));
        assertTrue(ex.getMessage().startsWith(Launcher.PROFILE_ARG + " is not a valid path: "),
                ex::getMessage);
        assertFalse(Files.exists(out), "the target must not run");
    }


    @Test
    void aRelativeProfileGivesOneAbsoluteDirectoryToTheOverlayTheGateAndTheApplication()
        throws Exception
    {
        // Review finding (2.5): user-config candidates resolve against bootstrap.dir, the gate and
        // the application against the working directory; the absolute value gives all three one.
        RecordingGate gate = new RecordingGate();
        Launcher.setGate(gate);
        String relative = "target/../pd-relative-profile/./p";
        Path expected = Path.of(relative).toAbsolutePath().normalize();

        launch(shippedShape(), "--profile", relative);

        assertTrue(published().isAbsolute());
        assertEquals(expected, published());
        assertEquals(List.of(expected), gate.scopes);
        assertEquals(expected.resolve("databrowser.conf").toString(),
                System.getProperty(UserConfig.CANDIDATES_PROPERTY));
        assertFalse(Files.exists(expected), "the launcher creates no directory");
    }


    @Test
    void theNewInstanceArgumentStillWorksBesideTheProfile() throws Exception
    {
        RecordingGate gate = new RecordingGate();
        Launcher.setGate(gate);

        launch(shippedShape(), "--profile", tmp.resolve("p").toString(), "--new-instance");

        assertEquals(List.of(), gate.scopes);
        assertEquals("OFF", System.getProperty(InstanceGate.OUTCOME_PROPERTY));
        assertEquals(List.of("--new-instance"), recordedArgs(), "--new-instance is never stripped");
    }


    @Test
    void withoutTheKeyTheArgumentPassesThroughAndNothingIsPublished() throws Exception
    {
        // The coreJ CLI / REST distributions declare no profile: their arguments are theirs.
        System.setProperty(Launcher.PROFILE_DIR_PROPERTY, "stale");
        RecordingGate gate = new RecordingGate();
        Launcher.setGate(gate);

        launch(config(Optional.empty(), List.of(), Optional.of(tmp.toString()), List.of(),
                Set.of()), "--profile", "x", "--profile=y");

        assertEquals(List.of(List.of("--profile", "x", "--profile=y")), gate.args);
        assertEquals(List.of("--profile", "x", "--profile=y"), recordedArgs());
        assertNull(System.getProperty(Launcher.PROFILE_DIR_PROPERTY),
                "a stale value cannot claim a profile");
    }

    // ---- the config default --------------------------------------------------------------------


    @Test
    void withoutTheArgumentTheExpressionDecides() throws Exception
    {
        launch(shippedShape());
        assertEquals(tmp.toAbsolutePath().normalize().resolve("default-profile"), published(),
                "the expression's default");

        Files.delete(out);
        System.setProperty(PROFILE_KEY, tmp.resolve("from-d").toString());
        launch(shippedShape());
        assertEquals(tmp.resolve("from-d"), published(), "the -D the expression reads");

        Files.delete(out);
        launch(shippedShape(), "--profile", tmp.resolve("from-arg").toString());
        assertEquals(tmp.resolve("from-arg"), published(), "the argument beats the expression");
    }


    @Test
    void aBlankDashDCountsAsUnset() throws Exception
    {
        System.setProperty(PROFILE_KEY, "   ");
        launch(shippedShape());
        assertEquals(tmp.toAbsolutePath().normalize().resolve("default-profile"), published());
    }


    @Test
    void aRelativeExpressionValueIsMadeAbsoluteAgainstTheWorkingDirectory() throws Exception
    {
        System.setProperty(PROFILE_KEY, "pd-relative-default");
        launch(shippedShape());
        assertEquals(Path.of("pd-relative-default").toAbsolutePath().normalize(), published());
    }


    @Test
    void theInstallationPropertiesCannotMoveTheProfile() throws Exception
    {
        // Resolved before [properties]: a bundled value for the input is never seen (2.5).
        launch(config(Optional.of(expression()), List.of(), Optional.empty(),
                List.of(Map.entry(PROFILE_KEY, tmp.resolve("bundled").toString())), Set.of()));

        assertEquals(tmp.toAbsolutePath().normalize().resolve("default-profile"), published());
        assertEquals(tmp.resolve("bundled").toString(), System.getProperty(PROFILE_KEY),
                "the bundled value still reaches the application as a property");
    }


    @Test
    void anUnresolvableDefaultPublishesNothingAndTheStartRuns() throws Exception
    {
        // PN-C10: only the explicit channel fails the start. A default the launcher cannot
        // resolve publishes nothing; the application resolves its own default and fallback.
        System.setProperty(Launcher.PROFILE_DIR_PROPERTY, "stale");
        RecordingGate gate = new RecordingGate();
        Launcher.setGate(gate);

        launch(config(Optional.of("${sys:launcher.test.nope}/p"),
                List.of("${bootstrap.profile.dir}/databrowser.conf"),
                Optional.of("${bootstrap.profile.dir}"), List.of(), Set.of()), "a.csv");

        assertNull(System.getProperty(Launcher.PROFILE_DIR_PROPERTY));
        assertEquals("", System.getProperty(UserConfig.CANDIDATES_PROPERTY),
                "the overlay candidate in the profile is skipped");
        assertEquals("EXTRA:error", System.getProperty(InstanceGate.OUTCOME_PROPERTY),
                "the gate's scope cannot resolve: a separate instance, as for any gate failure");
        assertEquals(List.of("a.csv"), recordedArgs(), "the application ran");
    }


    @Test
    void anInvalidDefaultPathPublishesNothingAndTheStartRuns() throws Exception
    {
        System.setProperty(PROFILE_KEY, "bad\0profile");

        launch(shippedShape());

        assertNull(System.getProperty(Launcher.PROFILE_DIR_PROPERTY));
        assertTrue(Files.exists(out), "the application ran");
    }


    @Test
    void theArgumentStillFailsWhenTheDefaultCannotResolve()
    {
        BootstrapConfig config = config(Optional.of("${sys:launcher.test.nope}"), List.of(),
                Optional.empty(), List.of(), Set.of());
        assertThrows(BootstrapException.class, () -> launch(config, "--profile"));
    }

    // ---- the publication -----------------------------------------------------------------------


    @Test
    void theValueIsPublishedBeforeTheSnapshot() throws Exception
    {
        // F12: a bare ${bootstrap.profile.dir} in a candidate resolves only because the launcher
        // publishes it before the snapshot UserConfig.locate reads; ${sys:...} in the overlay too.
        Path profile = Files.createDirectories(tmp.resolve("p"));
        Path overlay = Files.write(profile.resolve("databrowser.conf"),
                List.of("[properties]", "launcher.test.seen = ${sys:bootstrap.profile.dir}"));

        launch(shippedShape(), "--profile", profile.toString());

        assertEquals(overlay.toString(), System.getProperty(UserConfig.APPLIED_PROPERTY));
        assertEquals(profile.toString(), System.getProperty("launcher.test.seen"));
    }


    @Test
    void theChannelIsPublishedBesideTheDirectory() throws Exception
    {
        // RV-DBFOLD L4a (PD-b-L2): the application tells the argument from the config's
        // expression; it cannot tell them apart by the directory, because the expression's
        // default is resolved before a user overlay may move the input the application's own
        // default reads (user.home).
        launch(shippedShape());
        assertEquals("config", System.getProperty(CHANNEL), "the expression's default");

        Files.delete(out);
        System.setProperty(PROFILE_KEY, tmp.resolve("from-d").toString());
        launch(shippedShape());
        assertEquals("config", System.getProperty(CHANNEL),
                "an input the expression reads is the expression's, not the launcher's to name");

        Files.delete(out);
        launch(shippedShape(), "--profile", tmp.resolve("from-arg").toString());
        assertEquals("argument", System.getProperty(CHANNEL), "the launcher argument");
        assertEquals(tmp.resolve("from-arg"), published());
    }


    @Test
    void theChannelIsClearedWheneverNoDirectoryIsPublished() throws Exception
    {
        System.setProperty(CHANNEL, "argument");
        launch(config(Optional.empty(), List.of(), Optional.empty(), List.of(), Set.of()));
        assertNull(System.getProperty(CHANNEL), "without the key a stale channel is cleared");

        Files.delete(out);
        System.setProperty(CHANNEL, "argument");
        launch(config(Optional.of("${sys:launcher.test.nope}/p"), List.of(), Optional.empty(),
                List.of(), Set.of()));
        assertNull(System.getProperty(Launcher.PROFILE_DIR_PROPERTY));
        assertNull(System.getProperty(CHANNEL), "an unresolvable default publishes no channel");
    }


    @Test
    void aUserConfigCannotSetTheChannel() throws Exception
    {
        Path profile = Files.createDirectories(tmp.resolve("p"));
        Path overlay = Files.write(profile.resolve("databrowser.conf"),
                List.of("[properties]", CHANNEL + " = config"));

        BootstrapException ex = assertThrows(BootstrapException.class,
                () -> launch(shippedShape(), "--profile", profile.toString()));
        assertEquals(
                overlay + ": '" + CHANNEL
                        + "' is reserved and cannot be set in a user configuration",
                ex.getMessage());
        assertFalse(Files.exists(out), "the target must not run");
    }


    @Test
    void aUserConfigCannotSetTheProfileDirectoryOrItsInput() throws Exception
    {
        Path profile = Files.createDirectories(tmp.resolve("p"));
        Path overlay = Files.write(profile.resolve("databrowser.conf"),
                List.of("[properties]", Launcher.PROFILE_DIR_PROPERTY + " = /elsewhere"));
        BootstrapConfig config = shippedShape();

        BootstrapException ex = assertThrows(BootstrapException.class,
                () -> launch(config, "--profile", profile.toString()));
        assertEquals(
                overlay + ": '" + Launcher.PROFILE_DIR_PROPERTY
                        + "' is reserved and cannot be set in a user configuration",
                ex.getMessage());

        Files.write(overlay, List.of("[properties]", PROFILE_KEY + " = /elsewhere"));
        ex = assertThrows(BootstrapException.class,
                () -> launch(config, "--profile", profile.toString()));
        assertTrue(ex.getMessage().contains("'" + PROFILE_KEY + "' is reserved"), ex::getMessage);
        assertFalse(Files.exists(out), "the target must not run");
    }


    @Test
    void theProfileNamesAreAContract()
    {
        // The application spells them (it cannot see the launcher's classes at run time).
        assertEquals("--profile", Launcher.PROFILE_ARG);
        assertEquals("bootstrap.profile.dir", Launcher.PROFILE_DIR_PROPERTY);
        assertEquals(CHANNEL, Launcher.PROFILE_CHANNEL_PROPERTY);
        assertEquals("argument", Launcher.PROFILE_CHANNEL_ARGUMENT);
        assertEquals("config", Launcher.PROFILE_CHANNEL_CONFIG);
    }
}
