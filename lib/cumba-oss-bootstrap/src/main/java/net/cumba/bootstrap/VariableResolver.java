package net.cumba.bootstrap;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;

/**
 * Resolves {@code ${...}} references in config values. The lookups are injected so the resolver can
 * be unit-tested without mutating real environment variables or system properties.
 *
 * <p>
 * Supported tokens:
 *
 * <ul>
 * <li>{@code ${name}} — an earlier {@code [properties]} key (the {@code earlierProperties} map),
 * falling back to a system property.
 * <li>{@code ${env:NAME}} — the environment variable {@code NAME} only.
 * <li>{@code ${sys:name}} — the system property {@code name} only.
 * <li>{@code ${...:-default}} — any of the above, using the literal {@code default} when the
 * reference is unset, empty or blank - only whitespace (the shell's {@code :-}, extended to blank
 * values, including its laziness: the default is resolved only when it is actually used).
 * <li>{@code $$} — a literal {@code $}.
 * </ul>
 *
 * <p>
 * References may nest: both the variable name and the {@code :-default} may themselves contain
 * {@code ${...}} (e.g. {@code ${env:X:-${bootstrap.dir}}}). A looked-up <em>value</em> is not
 * re-resolved, so a value that happens to contain {@code ${...}} cannot trigger recursion. A
 * reference that resolves to nothing and has no default is a hard error.
 */
public final class VariableResolver
{

    private static final String ENV_PREFIX = "env:";

    private static final String SYS_PREFIX = "sys:";

    private static final String DEFAULT_SEPARATOR = ":-";

    private final UnaryOperator<String> envLookup;

    private final UnaryOperator<String> sysLookup;

    private final Map<String, String> earlierProperties;

    /**
     * Creates a resolver.
     *
     * @param envLookup
     *            maps an environment variable name to its value (or {@code null})
     * @param sysLookup
     *            maps a system property name to its value (or {@code null})
     * @param earlierProperties
     *            already-resolved {@code [properties]} keys, consulted before {@code sysLookup} for
     *            bare {@code ${name}} references; the resolver keeps a live reference so entries
     *            added after construction are seen
     */
    public VariableResolver(UnaryOperator<String> envLookup, UnaryOperator<String> sysLookup,
            Map<String, String> earlierProperties)
    {
        this.envLookup = envLookup;
        this.sysLookup = sysLookup;
        this.earlierProperties = earlierProperties;
    }


    /**
     * Resolves every {@code ${...}} reference in {@code value}.
     *
     * @param value
     *            the raw config value
     * @param source
     *            the config file, for error messages
     * @return the fully resolved value
     * @throws BootstrapException
     *             on an unterminated variable reference or an unresolved reference with no default
     */
    public String resolve(String value, Path source)
    {
        // Strict mode never yields null: an unresolvable reference throws instead.
        return Objects.requireNonNull(resolve(value, source, false));
    }


    /**
     * Resolves a candidate location leniently: a candidate whose references cannot all be satisfied
     * is skipped rather than failing the launch. Used for {@code [bootstrap] user-config} only,
     * where a candidate naming a platform's variable ({@code ${env:APPDATA}}) is expected to be
     * unset on every other platform.
     *
     * <p>
     * "Cannot be satisfied" means a reference that is unset, empty <em>or blank</em> and has no
     * usable default. A reference with a default that resolves is satisfied:
     * {@code ${env:XDG_CONFIG_HOME:-${sys:user.home}/.config}} with the variable unset yields the
     * default. Syntax errors (an unterminated reference, an empty name) still throw — a typo in a
     * bundled candidate must fail loudly on every platform, not be skipped silently everywhere.
     *
     * @param value
     *            the raw candidate value
     * @param source
     *            the config file, for error messages
     * @return the resolved candidate, or empty when a reference cannot be satisfied
     * @throws BootstrapException
     *             on a syntax error in the value
     */
    Optional<String> resolveCandidate(String value, Path source)
    {
        return Optional.ofNullable(resolve(value, source, true));
    }


    /**
     * The resolution loop. In lenient mode an unsatisfiable reference makes the whole value
     * {@code null}; in strict mode it throws, so strict mode never returns {@code null}. Lenient
     * mode still scans the rest of the value, so a syntax error AFTER an unset reference fails on
     * every platform rather than only where that reference happens to be set.
     */
    private @Nullable String resolve(String value, Path source, boolean lenient)
    {
        boolean unsatisfied = false;
        StringBuilder out = new StringBuilder(value.length());
        int i = 0;
        int n = value.length();
        while (i < n)
        {
            char c = value.charAt(i);
            if (c == '$' && i + 1 < n && value.charAt(i + 1) == '$')
            {
                out.append('$');
                i += 2;
            }
            else if (c == '$' && i + 1 < n && value.charAt(i + 1) == '{')
            {
                int close = matchingBrace(value, i + 2);
                if (close < 0)
                {
                    throw new BootstrapException(
                            source + ": unterminated ${...} in value: " + value);
                }
                String token = resolveToken(value.substring(i + 2, close), source, value, lenient);
                if (token == null)
                {
                    unsatisfied = true;
                }
                else
                {
                    out.append(token);
                }
                i = close + 1;
            }
            else
            {
                out.append(c);
                i++;
            }
        }
        return unsatisfied ? null : out.toString();
    }


    /**
     * Finds the closing brace that matches the opening dollar-brace just before {@code start},
     * counting nested groups so a reference whose default itself contains a reference matches the
     * outer brace.
     *
     * @param value
     *            the whole value being scanned
     * @param start
     *            index of the first character after the opening dollar-brace
     * @return index of the matching closing brace, or {@code -1} if unbalanced
     */
    private static int matchingBrace(String value, int start)
    {
        int depth = 1;
        for (int i = start; i < value.length(); i++)
        {
            char c = value.charAt(i);
            if (c == '$' && i + 1 < value.length() && value.charAt(i + 1) == '{')
            {
                depth++;
                i++;
            }
            else if (c == '}')
            {
                depth--;
                if (depth == 0)
                {
                    return i;
                }
            }
        }
        return -1;
    }


    private @Nullable String resolveToken(String token, Path source, String wholeValue,
            boolean lenient)
    {
        // Split on the ':-' BEFORE resolving anything. Both halves may themselves contain ${...}
        // (e.g. ${env:X:-${bootstrap.dir}}) and each is resolved on its own, which buys two
        // properties the old resolve-then-split order did not have:
        //
        // 1. the default is evaluated only when it is needed, as in the shell. '${env:A:-${env:B}}'
        // must yield A when A is set, not fail because B happens to be unset;
        // 2. a ':-' arriving inside a looked-up VALUE is never mistaken for the separator.
        //
        // A looked-up value is still not re-resolved, so no value can trigger recursion.
        String specText = token;
        String defaultText = null;
        int dd = separatorIndex(token);
        if (dd >= 0)
        {
            specText = token.substring(0, dd);
            defaultText = token.substring(dd + DEFAULT_SEPARATOR.length());
        }
        String spec = resolve(specText, source, lenient);
        if (spec == null)
        {
            return null;
        }

        String resolved;
        if (spec.startsWith(ENV_PREFIX))
        {
            resolved = envLookup
                    .apply(requireName(spec.substring(ENV_PREFIX.length()), source, wholeValue));
        }
        else if (spec.startsWith(SYS_PREFIX))
        {
            resolved = sysLookup
                    .apply(requireName(spec.substring(SYS_PREFIX.length()), source, wholeValue));
        }
        else
        {
            resolved = bareLookup(requireName(spec, source, wholeValue));
        }

        // Blank counts as empty: a value of only whitespace is never a usable path or name, and a
        // blank -D or environment variable must fall to the default like an empty one.
        if (resolved == null || resolved.isBlank())
        {
            if (defaultText != null)
            {
                return resolve(defaultText, source, lenient);
            }
            if (lenient)
            {
                return null;
            }
            if (resolved == null)
            {
                throw new BootstrapException(source + ": unresolved variable '${" + token
                        + "}' (and no ':-default') in value: " + wholeValue);
            }
        }
        return resolved;
    }


    /**
     * Finds the {@code :-} that separates a reference's name from its default, ignoring any that
     * sits inside a nested {@code ${...}} group — {@code ${${a:-b}}} has no top-level separator,
     * its inner reference does.
     *
     * @param token
     *            the raw token between the outer braces
     * @return the index of the separator, or {@code -1} when the token has no default
     */
    private static int separatorIndex(String token)
    {
        int depth = 0;
        for (int i = 0; i < token.length(); i++)
        {
            char c = token.charAt(i);
            if (c == '$' && i + 1 < token.length() && token.charAt(i + 1) == '{')
            {
                depth++;
                i++;
            }
            else if (c == '}')
            {
                depth--;
            }
            else if (depth == 0 && c == ':' && i + 1 < token.length() && token.charAt(i + 1) == '-')
            {
                return i;
            }
        }
        return -1;
    }


    private static String requireName(String name, Path source, String wholeValue)
    {
        if (name.isBlank())
        {
            throw new BootstrapException(
                    source + ": empty variable name in a ${...} reference in value: " + wholeValue);
        }
        return name;
    }


    private String bareLookup(String name)
    {
        if (earlierProperties.containsKey(name))
        {
            return earlierProperties.get(name);
        }
        return sysLookup.apply(name);
    }
}
