package net.cumba.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The no-UI-toolkit rule of this module (PLAN-swing-commons-extraction §2.7; owner EX1:
 * <i>"Everything outside of a UI or swing repo should avoid swing and be open for command line /
 * swt / Java FX / ..."</i>): no Java source under {@code src/main/java} <b>or</b>
 * {@code src/test/java} of this module names a type of {@code java.awt}, {@code javax.swing},
 * {@code javafx} or {@code org.eclipse.swt}, or of the JDK's toolkit internals {@code sun.awt},
 * {@code sun.swing}, {@code com.sun.awt} and {@code com.sun.java.swing}, except the uses
 * {@link #ALLOWED} names, file by file and type by type. A toolkit enters through a module's hook
 * interfaces, whose implementations live in a UI repository.
 * <p>
 * Comments and string, text-block and char literals are blanked first (line breaks kept, so a
 * finding names its line): a javadoc naming the Swing half does not count, a package spelled with
 * spaces around its dots does. A finding is the qualified type it names ({@code java.awt.Color}; a
 * static import or a member access names its type, a wildcard import {@code java.awt.*}). The guard
 * asserts its reach - a file floor per source root, an anchor file in each - that every finding is
 * allowed, that every allow-list entry is still used (a stale entry is an exemption nobody needs,
 * and it reds), and on every run that it reports planted violations and stale entries and passes
 * planted look-alikes.
 * </p>
 * <p>
 * ⚠ Reach: Java source text of this module only (it reads {@code projectBasedir}, the module's own
 * directory, which Surefire and the Pitest minions set; it cannot widen by accident). A toolkit
 * class reached by reflection (a string) or through a dependency's API is not seen, and neither is
 * a non-Java resource. An allowed type is allowed in its whole file: which member uses it is the
 * entry's {@code use} text, not checked.
 * </p>
 * <p>
 * ⚑ The same guard lives in every module of cumba-commons and in the four cumba-oss-commons modules
 * that twin one - bootstrap, entitlement, help and web-api (PLAN-swing-commons-extraction phase 6
 * findings); only the package, the floors, the anchors and {@link #ALLOWED} differ. The
 * databrowser-meta checker {@code check_guard_copies.py} keeps the copies identical outside that
 * constants block.
 * </p>
 */
class NoUiToolkitSourceGuardTest
{

    /**
     * Every main source file of this module: fewer means the scan looked in the wrong place, or a
     * file left its reach (re-seat it, with the reason, when a file is removed on purpose).
     */
    private static final int MIN_MAIN_FILES = 28;

    /** Every test source file of this module, this one included (same rule as above). */
    private static final int MIN_TEST_FILES = 37;

    /** A main file the scan must have read: the launcher's entry point. */
    private static final String MAIN_ANCHOR = "src/main/java/net/cumba/bootstrap/Bootstrap.java";

    /** A test file the scan must have read: this guard, proving {@code src/test} is in reach. */
    private static final String TEST_ANCHOR = "src/test/java/net/cumba/bootstrap/NoUiToolkitSourceGuardTest.java";

    /**
     * The toolkit uses this module keeps on purpose, one entry per file and qualified type, each
     * with the member it serves: {@code cumba-bootstrap}'s deliberate uses
     * (PLAN-swing-commons-extraction phase 6 findings, option 1).
     */
    private static final List<Allowed> ALLOWED = List.of(new Allowed(
            "src/main/java/net/cumba/bootstrap/Bootstrap.java", "java.awt.GraphicsEnvironment",
            "Bootstrap: the start-failure error dialog (main's headless lambda, errorTextArea, errorPane, showOnTop)"),
            new Allowed("src/main/java/net/cumba/bootstrap/Bootstrap.java", "javax.swing.JDialog",
                    "Bootstrap: the start-failure error dialog (main's headless lambda, errorTextArea, errorPane, showOnTop)"),
            new Allowed("src/main/java/net/cumba/bootstrap/Bootstrap.java",
                    "javax.swing.JOptionPane",
                    "Bootstrap: the start-failure error dialog (main's headless lambda, errorTextArea, errorPane, showOnTop)"),
            new Allowed("src/main/java/net/cumba/bootstrap/Bootstrap.java", "javax.swing.JTextArea",
                    "Bootstrap: the start-failure error dialog (main's headless lambda, errorTextArea, errorPane, showOnTop)"),
            new Allowed("src/main/java/net/cumba/bootstrap/Bootstrap.java",
                    "javax.swing.SwingUtilities",
                    "Bootstrap: the start-failure error dialog (main's headless lambda, errorTextArea, errorPane, showOnTop)"),
            new Allowed("src/main/java/net/cumba/bootstrap/instance/InstanceGate.java",
                    "java.awt.GraphicsEnvironment",
                    "InstanceGate.closeSplashScreen: a hand-off closes this JVM's splash"),
            new Allowed("src/main/java/net/cumba/bootstrap/instance/InstanceGate.java",
                    "java.awt.SplashScreen",
                    "InstanceGate.closeSplashScreen: a hand-off closes this JVM's splash"),
            new Allowed("src/test/java/net/cumba/bootstrap/BootstrapTest.java",
                    "java.awt.GraphicsEnvironment",
                    "BootstrapTest: the error dialog's headless refusal and its pane"),
            new Allowed("src/test/java/net/cumba/bootstrap/BootstrapTest.java",
                    "java.awt.HeadlessException",
                    "BootstrapTest: the error dialog's headless refusal and its pane"),
            new Allowed("src/test/java/net/cumba/bootstrap/BootstrapTest.java",
                    "javax.swing.JOptionPane",
                    "BootstrapTest: the error dialog's headless refusal and its pane"),
            new Allowed("src/test/java/net/cumba/bootstrap/BootstrapTest.java",
                    "javax.swing.JTextArea",
                    "BootstrapTest: the error dialog's headless refusal and its pane"));

    /**
     * A toolkit package as a token (whitespace may surround a dot) at a package boundary - no Java
     * identifier character of any script ({@link Character#isJavaIdentifierPart(int)}) and no dot
     * before it, so {@code org.example.sun.awt} and {@code Øjava.awt} are no toolkit and
     * {@code com.sun.awt} is reported as itself - then its lower-case sub-packages, then the type:
     * the first upper-case segment, or the {@code *} of a wildcard. (The look-behind is bounded:
     * more than 64 white-space characters between a dot and the package are not looked through.)
     */
    private static final Pattern TOOLKIT = Pattern
            .compile("(?<!\\p{javaJavaIdentifierPart})" + "(?<!\\.\\s{0,64})"
                    + "(?:java\\s*\\.\\s*awt\\b" + "|javax\\s*\\.\\s*swing\\b" + "|javafx\\b"
                    + "|org\\s*\\.\\s*eclipse\\s*\\.\\s*swt\\b" + "|sun\\s*\\.\\s*(?:awt|swing)\\b"
                    + "|com\\s*\\.\\s*sun\\s*\\.\\s*(?:awt|java\\s*\\.\\s*swing)\\b)"
                    + "(?:\\s*\\.\\s*[a-z_][A-Za-z0-9_]*)*"
                    + "(?:\\s*\\.\\s*(?:[A-Z$][A-Za-z0-9_$]*|\\*))?");

    @Test
    void neitherMainNorTestCodeNamesAUiToolkitBeyondTheAllowList()
    {
        Map<String, String> sources = sources("main");
        int main = sources.size();
        sources.putAll(sources("test"));
        int test = sources.size() - main;
        assertTrue(main >= MIN_MAIN_FILES, "scanned " + main + " files under src/main/java, floor "
                + MIN_MAIN_FILES + ": the guard lost its reach");
        assertTrue(test >= MIN_TEST_FILES, "scanned " + test + " files under src/test/java, floor "
                + MIN_TEST_FILES + ": the guard lost its reach");
        assertTrue(sources.containsKey(MAIN_ANCHOR), "not scanned: " + MAIN_ANCHOR);
        assertTrue(sources.containsKey(TEST_ANCHOR), "not scanned: " + TEST_ANCHOR);
        assertEquals(List.of(), violations(findings(sources), ALLOWED));
    }


    @Test
    void theGuardReportsPlantedViolationsAndPassesLookAlikes()
    {
        Map<String, String> planted = new LinkedHashMap<>();
        planted.put("p/ImportAwt.java", """
                import java.awt.Color;
                class ImportAwt { }
                """);
        planted.put("p/StaticImportSwing.java", """
                import static javax.swing.SwingUtilities.invokeLater;
                class StaticImportSwing { }
                """);
        planted.put("p/QualifiedFx.java", """
                class QualifiedFx {
                    Object platform = javafx.application.Platform.class;
                }
                """);
        planted.put("p/QualifiedSwt.java", """
                class QualifiedSwt { org.eclipse.swt.widgets.Display display; }
                """);
        planted.put("p/SpacedAwt.java", """
                class SpacedAwt { Object queue = java . awt
                        . EventQueue.class; }
                """);
        planted.put("p/WildcardAwt.java", """
                import java.awt.*;
                class WildcardAwt { }
                """);
        planted.put("p/SunInternals.java", """
                import sun.awt.AppContext;
                class SunInternals { Object util = sun.swing.SwingUtilities2.class; }
                """);
        planted.put("p/ComSunSwing.java", """
                import com.sun.java.swing.plaf.windows.WindowsLookAndFeel;
                class ComSunSwing { }
                """);
        planted.put("p/ComSunAwt.java", """
                import com.sun.awt.AWTUtilities;
                class ComSunAwt { }
                """);
        planted.put("p/Fine.java",
                """
                        /** Hands over to the Swing half: javax.swing, java.awt.Window, javafx, org.eclipse.swt. */
                        class Fine {
                            // as SwingUtilities.invokeAndWait in java.awt.EventQueue would
                            String headless = "java.awt.headless";
                            String block = \"""
                                    javax.swing.JDialog org.eclipse.swt
                                    \""";
                            char quote = '"';
                            Object awtish = net.cumba.java.awtish.Thing.class;
                            String javaxSwingName = "javaxSwing";
                            String internal = "sun.awt.AppContext";
                            Object sunrise = org.sunrise.awt.Thing.class;
                            Object nestedSun = org.example.sun.awt.Thing.class;
                            Object nestedAwt = org.example.java.awt.Thing.class;
                            Object spacedSwing = org.example . javax . swing.Thing.class;
                            Object field = this.javafx;
                            Object nonAscii = Øjava.awt.Thing.class;
                            Object ßjavafx = null;
                        }
                        """);
        List<String> found = violations(findings(planted), List.of());
        assertEquals(List.of("p/ImportAwt.java:1: java.awt.Color",
                "p/StaticImportSwing.java:1: javax.swing.SwingUtilities",
                "p/QualifiedFx.java:2: javafx.application.Platform",
                "p/QualifiedSwt.java:1: org.eclipse.swt.widgets.Display",
                "p/SpacedAwt.java:1: java.awt.EventQueue", "p/WildcardAwt.java:1: java.awt.*",
                "p/SunInternals.java:1: sun.awt.AppContext",
                "p/SunInternals.java:2: sun.swing.SwingUtilities2",
                "p/ComSunSwing.java:1: com.sun.java.swing.plaf.windows.WindowsLookAndFeel",
                "p/ComSunAwt.java:1: com.sun.awt.AWTUtilities"), found,
                "one finding per planted violation, none for p/Fine.java");
    }


    @Test
    void theAllowListCoversOnlyItsFileAndTypeAndRedsWhenStale()
    {
        Map<String, String> planted = new LinkedHashMap<>();
        planted.put("p/Allowed.java", """
                import java.awt.Color;
                import java.awt.event.ActionEvent;
                class Allowed { Object frame = java.awt.Frame.class; }
                """);
        planted.put("p/Other.java", """
                import java.awt.Color;
                class Other { }
                """);
        List<Allowed> allowed = List.of(new Allowed("p/Allowed.java", "java.awt.Color", "kept"),
                new Allowed("p/Allowed.java", "java.awt.event.ActionEvent", "kept"),
                new Allowed("p/Allowed.java", "java.awt.Font", "use removed"),
                new Allowed("p/Gone.java", "javax.swing.JDialog", "file removed"));
        assertEquals(List.of("p/Allowed.java:3: java.awt.Frame", "p/Other.java:1: java.awt.Color",
                "stale allow-list entry: p/Allowed.java no longer names java.awt.Font (use removed)",
                "stale allow-list entry: p/Gone.java no longer names javax.swing.JDialog"
                        + " (file removed)"),
                violations(findings(planted), allowed));
    }


    /**
     * The {@code .java} files under {@code src/<aRoot>/java}, by path relative to the module
     * directory.
     */
    private static Map<String, String> sources(String aRoot)
    {
        Path module = Path.of(System.getProperty("projectBasedir", "."));
        Path root = module.resolve(Path.of("src", aRoot, "java"));
        Map<String, String> out = new LinkedHashMap<>();
        if (!Files.isDirectory(root))
        {
            return out;
        }
        try (Stream<Path> files = Files.walk(root))
        {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).sorted().toList())
            {
                out.put(module.relativize(p).toString().replace('\\', '/'),
                        Files.readString(p, StandardCharsets.UTF_8));
            }
        }
        catch (IOException e)
        {
            throw new UncheckedIOException(e);
        }
        return out;
    }


    /**
     * {@code path:line: type} for every finding no entry of {@code aAllowed} covers, then one line
     * per entry of {@code aAllowed} that covers no finding.
     */
    static List<String> violations(List<Finding> aFindings, List<Allowed> aAllowed)
    {
        List<String> out = new ArrayList<>();
        for (Finding f : aFindings)
        {
            if (aAllowed.stream().noneMatch(a -> a.covers(f)))
            {
                out.add(f.toString());
            }
        }
        for (Allowed a : aAllowed)
        {
            if (aFindings.stream().noneMatch(a::covers))
            {
                out.add("stale allow-list entry: " + a.file() + " no longer names " + a.type()
                        + " (" + a.use() + ")");
            }
        }
        return out;
    }


    /** One finding per toolkit type named in the code of {@code aSources}. */
    static List<Finding> findings(Map<String, String> aSources)
    {
        List<Finding> out = new ArrayList<>();
        aSources.forEach((path, source) ->
        {
            String code = code(source);
            Matcher m = TOOLKIT.matcher(code);
            while (m.find())
            {
                int line = 1
                        + (int) code.substring(0, m.start()).chars().filter(c -> c == '\n').count();
                out.add(new Finding(path, line, m.group().replaceAll("\\s+", "")));
            }
        });
        return out;
    }


    /**
     * The source with comments and string, text-block and char literals blanked: each of their
     * characters becomes a space except a line break, which is kept so that positions keep their
     * line.
     */
    static String code(String aSource)
    {
        StringBuilder out = new StringBuilder(aSource.length());
        int n = aSource.length();
        int i = 0;
        while (i < n)
        {
            int end;
            if (aSource.startsWith("//", i))
            {
                end = aSource.indexOf('\n', i);
                end = end < 0 ? n : end;
            }
            else if (aSource.startsWith("/*", i))
            {
                end = aSource.indexOf("*/", i + 2);
                end = end < 0 ? n : end + 2;
            }
            else if (aSource.startsWith("\"\"\"", i))
            {
                end = literalEnd(aSource, i + 3, "\"\"\"");
            }
            else if (aSource.charAt(i) == '"' || aSource.charAt(i) == '\'')
            {
                end = literalEnd(aSource, i + 1, String.valueOf(aSource.charAt(i)));
            }
            else
            {
                out.append(aSource.charAt(i));
                i++;
                continue;
            }
            for (int k = i; k < end; k++)
            {
                out.append(aSource.charAt(k) == '\n' ? '\n' : ' ');
            }
            i = end;
        }
        return out.toString();
    }


    /**
     * The index after the {@code aClose} that ends a literal whose body starts at {@code aFrom}.
     */
    private static int literalEnd(String aSource, int aFrom, String aClose)
    {
        int n = aSource.length();
        int i = aFrom;
        while (i < n && !aSource.startsWith(aClose, i))
        {
            i += aSource.charAt(i) == '\\' ? 2 : 1;
        }
        return Math.min(n, i + aClose.length());
    }

    /** A toolkit type named at a line of a file (path relative to the module directory). */
    record Finding(String file, int line, String type)
    {

        @Override
        public String toString()
        {
            return file + ":" + line + ": " + type;
        }
    }


    /**
     * An allowed use: {@code file} (relative to the module directory) may name {@code type};
     * {@code use} says which member needs it and why.
     */
    record Allowed(String file, String type, String use)
    {

        boolean covers(Finding aFinding)
        {
            return file.equals(aFinding.file()) && type.equals(aFinding.type());
        }
    }
}
