package net.cumba.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** {@link ProfileOption}'s rules table, without a launch (the launch is LauncherProfileTest's). */
class ProfileOptionTest
{

    private static final Path SRC = Path.of("app.conf");

    private static final String EXPRESSION = "${sys:app.profile:-${env:APP_PROFILE:-/d/default}}";

    private final Map<String, String> env = new HashMap<>();

    private final Map<String, String> sys = new HashMap<>();

    private final List<String> warnings = new ArrayList<>();

    private ProfileOption.Resolution resolve(String expression, String... args)
    {
        VariableResolver resolver = new VariableResolver(env::get, sys::get, Map.of());
        return ProfileOption.resolve(expression, SRC, args, resolver, warnings::add);
    }


    private static Path abs(String path)
    {
        return Path.of(path).toAbsolutePath().normalize();
    }


    @Test
    void theChannelsInTheirOrder()
    {
        assertEquals(Optional.of(abs("/d/default")), resolve(EXPRESSION).directory(), "default");
        env.put("APP_PROFILE", "/d/env");
        assertEquals(Optional.of(abs("/d/env")), resolve(EXPRESSION).directory(), "env");
        sys.put("app.profile", "/d/sys");
        assertEquals(Optional.of(abs("/d/sys")), resolve(EXPRESSION).directory(), "-D");
        assertEquals(Optional.of(abs("/d/arg")),
                resolve(EXPRESSION, "--profile", "/d/arg").directory(), "argument");
        assertEquals(List.of(), warnings);
    }


    @Test
    void onlyTheArgumentIsTheArgumentChannel()
    {
        // RV-DBFOLD L4a: the published channel; -D and env are the expression's inputs
        sys.put("app.profile", "/d/sys");
        assertFalse(resolve(EXPRESSION).fromArgument(), "the expression");
        assertTrue(resolve(EXPRESSION, "--profile", "/d/arg").fromArgument(), "two tokens");
        assertTrue(resolve(EXPRESSION, "--profile=/d/arg").fromArgument(), "equals form");
        sys.remove("app.profile");
        assertFalse(resolve("${sys:app.nope}").fromArgument(), "nothing resolved");
    }


    @Test
    void blankDashDAndEnvCountAsUnset()
    {
        sys.put("app.profile", " ");
        env.put("APP_PROFILE", "\t");
        assertEquals(Optional.of(abs("/d/default")), resolve(EXPRESSION).directory());
    }


    @Test
    void theOtherArgumentsKeepTheirOrder()
    {
        assertEquals(List.of("a", "--x", "b", "c"),
                resolve(EXPRESSION, "a", "--profile", "/p", "--x", "b", "--profile=/q", "c")
                        .args());
        assertEquals(List.of(), resolve(EXPRESSION).args());
    }


    @Test
    void severalArgumentsTheLastWinsWithAWarning()
    {
        ProfileOption.Resolution resolution = resolve(EXPRESSION, "--profile=/one", "--profile",
                "/two", "--profile=/three");
        assertEquals(Optional.of(abs("/three")), resolution.directory());
        assertEquals(List
                .of("bootstrap: WARNING: --profile given 3 times; the last one wins:" + " /three"),
                warnings);
    }


    @Test
    void oneArgumentNoWarning()
    {
        resolve(EXPRESSION, "--profile=/one");
        assertEquals(List.of(), warnings);
    }


    @Test
    void theValueIsStrippedAndNormalised()
    {
        assertEquals(Optional.of(abs("/a/c")),
                resolve(EXPRESSION, "--profile", " /a/b/../c/. ").directory());
    }


    @Test
    void aMissingValueFailsBeforeAnyLaterArgumentIsLookedAt()
    {
        BootstrapException ex = assertThrows(BootstrapException.class,
                () -> resolve(EXPRESSION, "--profile", "--profile=/x"));
        assertEquals("--profile needs a directory: --profile <dir> or --profile=<dir>",
                ex.getMessage());
    }


    @Test
    void anUnresolvableExpressionWarnsAndPublishesNothing()
    {
        ProfileOption.Resolution resolution = resolve("${sys:nope}", "a");
        assertEquals(Optional.empty(), resolution.directory());
        assertEquals(List.of("a"), resolution.args());
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).startsWith("bootstrap: WARNING: app.conf: [bootstrap] profile"
                + " '${sys:nope}' resolves to nothing"), warnings::toString);
    }


    @Test
    void anExpressionThatIsNoPathWarnsAndPublishesNothing()
    {
        sys.put("app.profile", "bad\0path");
        assertEquals(Optional.empty(), resolve(EXPRESSION).directory());
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("is not a valid path"), warnings::toString);
    }


    @Test
    void aSyntaxErrorInTheExpressionStillFails()
    {
        assertThrows(BootstrapException.class, () -> resolve("${sys:unterminated"));
    }
}
