package net.cumba.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.GraphicsEnvironment;
import java.awt.HeadlessException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import net.cumba.bootstrap.itmain.TestMain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BootstrapTest
{

    @TempDir
    Path tmp;

    private ClassLoader originalTccl;

    private Path out;

    private Path conf;

    /** What the code under test reported on its error stream. */
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();

    private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

    @BeforeEach
    void setUp() throws URISyntaxException, IOException
    {
        originalTccl = Thread.currentThread().getContextClassLoader();
        Path testClasses = Path
                .of(TestMain.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        out = tmp.resolve("out.txt");
        conf = tmp.resolve("app.conf");
        Files.write(conf,
                List.of("[bootstrap]", "main-class = net.cumba.bootstrap.itmain.TestMain",
                        "[properties]", "launcher.test.out = " + out, "foo = baz", "[classpath]",
                        testClasses.toString()));
    }


    @AfterEach
    void tearDown()
    {
        Thread.currentThread().setContextClassLoader(originalTccl);
        System.clearProperty("foo");
        System.clearProperty("launcher.test.out");
        System.clearProperty(Launcher.BOOTSTRAP_DIR_PROPERTY);
        System.clearProperty(ConfigLocator.CONFIG_OVERRIDE_PROPERTY);
    }


    @Test
    void runLoadsConfigAndLaunches() throws Exception
    {
        UnaryOperator<String> sys = key -> ConfigLocator.CONFIG_OVERRIDE_PROPERTY.equals(key)
                ? conf.toString()
                : null;
        Bootstrap.run(new String[]
        {
                "a", "b"
        }, getClass().getProtectionDomain(), sys);

        List<String> recorded = Files.readAllLines(out);
        assertTrue(recorded.contains("args=a|b"), recorded::toString);
        assertTrue(recorded.contains("foo=baz"), recorded::toString);
    }


    @Test
    void mainHappyPathDoesNotExit() throws Exception
    {
        System.setProperty(ConfigLocator.CONFIG_OVERRIDE_PROPERTY, conf.toString());
        Bootstrap.main(new String[]
        {
                "z"
        });

        List<String> recorded = Files.readAllLines(out);
        assertTrue(recorded.contains("args=z"), recorded::toString);
    }


    @Test
    void runFailsWhenConfigMissing()
    {
        Path missing = tmp.resolve("nope.conf");
        UnaryOperator<String> sys = key -> ConfigLocator.CONFIG_OVERRIDE_PROPERTY.equals(key)
                ? missing.toString()
                : null;
        BootstrapException ex = assertThrows(BootstrapException.class,
                () -> Bootstrap.run(new String[] {}, getClass().getProtectionDomain(), sys));
        assertTrue(ex.getMessage().contains("not found"));
    }


    @Test
    void runFailsWhenLaunchedFromNonJarWithoutOverride()
    {
        UnaryOperator<String> sys = _ -> null;
        BootstrapException ex = assertThrows(BootstrapException.class,
                () -> Bootstrap.run(new String[] {}, getClass().getProtectionDomain(), sys));
        assertTrue(ex.getMessage().contains("not loaded from a .jar"));
    }


    @Test
    void errorDialogIsOffUnlessTheLauncherOptsIn()
    {
        List<String> shown = new ArrayList<>();
        assertFalse(Bootstrap.showErrorDialogIfEnabled("boom", _ -> null, () -> false, shown::add,
                err));
        assertFalse(Bootstrap.showErrorDialogIfEnabled("boom", _ -> "false", () -> false,
                shown::add, err));
        assertTrue(shown.isEmpty());
    }


    @Test
    void errorDialogIsShownWhenOptedInWithADisplay()
    {
        List<String> shown = new ArrayList<>();
        UnaryOperator<String> sys = k -> Bootstrap.ERROR_DIALOG_PROPERTY.equals(k) ? "true" : null;
        assertTrue(Bootstrap.showErrorDialogIfEnabled("boom", sys, () -> false, shown::add, err));
        assertEquals(List.of("boom"), shown);
    }


    @Test
    void errorDialogIsNotShownHeadless()
    {
        List<String> shown = new ArrayList<>();
        assertFalse(Bootstrap.showErrorDialogIfEnabled("boom", _ -> "true", () -> true, shown::add,
                err));
        assertTrue(shown.isEmpty());
    }


    @Test
    void aFailingDialogNeverEscapes()
    {
        // and says so on the error stream, beside the failure it could not show
        assertFalse(Bootstrap.showErrorDialogIfEnabled("boom", _ -> "true", () -> false, _ ->
        {
            throw new UnsatisfiedLinkError("no awt");
        }, err));
        assertEquals(
                "bootstrap: cannot show the error dialog: java.lang.UnsatisfiedLinkError:"
                        + " no awt" + System.lineSeparator(),
                errBytes.toString(StandardCharsets.UTF_8));
    }


    /** The message {@link Bootstrap#run} fails with for a missing config. */
    private String missingConfigFailure(UnaryOperator<String> sys)
    {
        return assertThrows(BootstrapException.class,
                () -> Bootstrap.run(new String[] {}, getClass().getProtectionDomain(), sys))
                        .getMessage();
    }


    @Test
    void launchReportsALauncherFailureOnTheErrorStreamWithExitCodeTwo() throws Exception
    {
        Path missing = tmp.resolve("nope.conf");
        UnaryOperator<String> sys = key -> ConfigLocator.CONFIG_OVERRIDE_PROPERTY.equals(key)
                ? missing.toString()
                : null;
        List<String> shown = new ArrayList<>();
        String failure = missingConfigFailure(sys);

        int rc = Bootstrap.launch(new String[] {}, getClass().getProtectionDomain(), sys, err,
                () -> false, shown::add);

        assertEquals(2, rc, "the documented exit status of a launcher-side failure");
        assertEquals("bootstrap: " + failure + System.lineSeparator(),
                errBytes.toString(StandardCharsets.UTF_8));
        assertTrue(failure.contains("not found"), failure);
        assertTrue(shown.isEmpty(), "no dialog unless the launcher opts in");
    }


    @Test
    void launchShowsTheFailureInTheOptedInDialog() throws Exception
    {
        Path missing = tmp.resolve("nope.conf");
        UnaryOperator<String> sys = key -> switch (key)
        {
        case ConfigLocator.CONFIG_OVERRIDE_PROPERTY -> missing.toString();
        case Bootstrap.ERROR_DIALOG_PROPERTY -> "true";
        default -> null;
        };
        List<String> shown = new ArrayList<>();
        String failure = missingConfigFailure(sys);

        assertEquals(2, Bootstrap.launch(new String[] {}, getClass().getProtectionDomain(), sys,
                err, () -> false, shown::add));
        assertEquals(List.of(failure), shown);
        assertEquals("bootstrap: " + failure + System.lineSeparator(),
                errBytes.toString(StandardCharsets.UTF_8));
    }


    @Test
    void aDialogThatFailsInLaunchKeepsTheFailureAndTheExitCode() throws Exception
    {
        Path missing = tmp.resolve("nope.conf");
        UnaryOperator<String> sys = key -> switch (key)
        {
        case ConfigLocator.CONFIG_OVERRIDE_PROPERTY -> missing.toString();
        case Bootstrap.ERROR_DIALOG_PROPERTY -> "true";
        default -> null;
        };
        String failure = missingConfigFailure(sys);

        assertEquals(2, Bootstrap.launch(new String[] {}, getClass().getProtectionDomain(), sys,
                err, () -> false, _ ->
                {
                    throw new IllegalStateException("no dialog");
                }));
        assertEquals("bootstrap: " + failure + System.lineSeparator()
                + "bootstrap: cannot show the error dialog: java.lang.IllegalStateException:"
                + " no dialog" + System.lineSeparator(), errBytes.toString(StandardCharsets.UTF_8));
    }


    @Test
    void launchReturnsZeroWhenTheTargetRan() throws Exception
    {
        UnaryOperator<String> sys = key -> ConfigLocator.CONFIG_OVERRIDE_PROPERTY.equals(key)
                ? conf.toString()
                : null;
        assertEquals(0, Bootstrap.launch(new String[]
        {
                "q"
        }, getClass().getProtectionDomain(), sys, err, () -> false, _ ->
        {
            throw new AssertionError("no dialog on success");
        }));
        assertTrue(Files.readAllLines(out).contains("args=q"));
        assertEquals("", errBytes.toString(StandardCharsets.UTF_8));
    }


    @Test
    void errorDialogTextCarriesTheFailure()
    {
        String text = Bootstrap.errorDialogText("config broken");
        assertTrue(text.contains("config broken"));
        // An error in the user overlay must not send the user only to the file beside the jar.
        assertTrue(text.contains("from your user configuration file"), text);
    }


    @Test
    void errorTextAreaWrapsAndIsReadOnly()
    {
        var text = Bootstrap.errorTextArea("/a/very/long/path/databrowser.conf:9: broken");
        assertTrue(text.getLineWrap());
        assertTrue(text.getWrapStyleWord());
        assertFalse(text.isEditable());
        assertFalse(text.isOpaque(), "drawn on the option pane's background, not a white box");
        assertTrue(text.getText().contains("databrowser.conf:9: broken"));
    }


    @Test
    void aConfigThatIsNotUtf8IsReportedAsSuch() throws Exception
    {
        // "ANSI" / Windows-1252 with an umlaut: 0xE4 is not valid UTF-8.
        Files.write(conf, "[bootstrap]\n# J\u00e4ger\nmain-class = a.B\n"
                .getBytes(StandardCharsets.ISO_8859_1));
        UnaryOperator<String> sys = key -> ConfigLocator.CONFIG_OVERRIDE_PROPERTY.equals(key)
                ? conf.toString()
                : null;
        BootstrapException ex = assertThrows(BootstrapException.class,
                () -> Bootstrap.run(new String[0], getClass().getProtectionDomain(), sys));
        assertTrue(ex.getMessage().contains("is not UTF-8 text"), ex::getMessage);
    }


    @Test
    void anInterruptedDialogIsReportedAsNotShown()
    {
        try
        {
            IllegalStateException ex = assertThrows(IllegalStateException.class,
                    () -> Bootstrap.showErrorDialog("boom", _ ->
                    {
                        throw new InterruptedException();
                    }));
            assertTrue(Thread.currentThread().isInterrupted(), "the interrupt flag is restored");
            assertTrue(ex.getMessage().contains("interrupted"));
            assertFalse(Bootstrap.showErrorDialogIfEnabled("boom", _ -> "true", () -> false,
                    m -> Bootstrap.showErrorDialog(m, _ ->
                    {
                        throw new InterruptedException();
                    }), err));
        }
        finally
        {
            Thread.interrupted(); // clear the flag for the following tests
        }
    }


    @Test
    void aFailureInsideTheDialogBecomesUnchecked()
    {
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> Bootstrap.showErrorDialog("boom", _ ->
                {
                    throw new java.lang.reflect.InvocationTargetException(new AssertionError("x"));
                }));
        assertTrue(ex.getCause() instanceof AssertionError);
    }


    @Test
    void theDialogTaskIsHandedToTheEdtRunner()
    {
        List<Runnable> tasks = new ArrayList<>();
        Bootstrap.showErrorDialog("boom", tasks::add);
        assertEquals(1, tasks.size(), "exactly one task; it is not run headless here");
    }


    @Test
    void theDialogTaskBuildsTheDialogWhichAHeadlessJvmRefuses()
    {
        // With a display the task would show a modal dialog and wait for a click.
        assumeTrue(GraphicsEnvironment.isHeadless(), "needs a headless JVM");
        List<Runnable> tasks = new ArrayList<>();
        Bootstrap.showErrorDialog("boom", tasks::add);
        assertEquals(1, tasks.size());
        // The task creates the dialog; AWT refuses a window without a display, which
        // showErrorDialogIfEnabled then reports as "not shown".
        assertThrows(HeadlessException.class, tasks.get(0)::run);
    }


    @Test
    void errorPaneIsAnErrorMessageWithTheWrappingText()
    {
        var pane = Bootstrap.errorPane("config broken");
        assertEquals(javax.swing.JOptionPane.ERROR_MESSAGE, pane.getMessageType());
        assertTrue(pane.getMessage() instanceof javax.swing.JTextArea);
    }
}
