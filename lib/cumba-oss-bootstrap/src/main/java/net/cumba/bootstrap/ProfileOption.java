package net.cumba.bootstrap;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The profile directory of a config that names {@code [bootstrap] profile}: the launcher argument
 * {@value Launcher#PROFILE_ARG} wins over the config's expression, and the arguments lose the
 * profile tokens before the gate and the target see them.
 *
 * <p>
 * Rules (PLAN-feature-profile-directory 2.3 / 2.5):
 * <ul>
 * <li>both forms, {@code --profile DIR} and {@code --profile=DIR}; several: the last one wins, with
 * a warning;
 * <li>the argument is the <em>explicit</em> channel: a missing value ({@code --profile} as the last
 * token or followed by another {@code --} option), an empty or blank value, or a value that is no
 * path fails the start, naming the argument;
 * <li>the expression is the default, and may read the application's own inputs (a {@code -D}, an
 * environment variable) with {@code :-}. Its value is not the launcher's to judge: one that cannot
 * be resolved, is blank or is no path publishes <em>nothing</em>, with a warning, and the start
 * runs - the application then resolves its profile itself and decides (coordinator ruling PN-C10:
 * only an explicit channel fails a start, the default keeps its fallback). A syntax error in the
 * expression still fails, as everywhere in the config;
 * <li>the result is absolute against the working directory and normalised, whatever the channel, so
 * the overlay candidates (relative to {@code bootstrap.dir}), the gate and the application see one
 * directory. Nothing is created.
 * </ul>
 */
final class ProfileOption
{

    private static final String EQUALS_FORM = Launcher.PROFILE_ARG + "=";

    /**
     * What the launcher does with the profile.
     *
     * @param args
     *            the arguments without the profile tokens, in their order
     * @param directory
     *            the absolute, normalised profile directory; empty when the default could not be
     *            resolved
     * @param fromArgument
     *            whether the {@value Launcher#PROFILE_ARG} argument chose the directory (published
     *            as {@value Launcher#PROFILE_CHANNEL_ARGUMENT}); {@code false} for the expression
     */
    record Resolution(List<String> args, Optional<Path> directory, boolean fromArgument)
    {

        /** Canonicalises the list to an immutable copy. */
        Resolution
        {
            args = List.copyOf(args);
        }
    }

    private ProfileOption()
    {
    }


    /**
     * Resolves the profile directory of a config that names {@code [bootstrap] profile}.
     *
     * @param expression
     *            the raw {@code [bootstrap] profile} value
     * @param source
     *            the config file, for messages
     * @param args
     *            the launcher's arguments
     * @param resolver
     *            resolves the expression (environment, system properties, {@code bootstrap.dir})
     * @param warn
     *            receives the warnings
     * @return the stripped arguments and the directory
     * @throws BootstrapException
     *             on a bad {@value Launcher#PROFILE_ARG} or a syntax error in the expression
     */
    static Resolution resolve(String expression, Path source, String[] args,
            VariableResolver resolver, Consumer<String> warn)
    {
        List<String> rest = new ArrayList<>(args.length);
        String value = null;
        int given = 0;
        for (int i = 0; i < args.length; i++)
        {
            String arg = args[i];
            if (Launcher.PROFILE_ARG.equals(arg))
            {
                if (i + 1 == args.length || args[i + 1].startsWith("--"))
                {
                    throw missing();
                }
                value = args[++i];
            }
            else if (arg.startsWith(EQUALS_FORM))
            {
                value = arg.substring(EQUALS_FORM.length());
            }
            else
            {
                rest.add(arg);
                continue;
            }
            if (value.isBlank())
            {
                throw missing();
            }
            given++;
        }
        if (given > 1)
        {
            warn.accept("bootstrap: WARNING: " + Launcher.PROFILE_ARG + " given " + given
                    + " times; the last one wins: " + value);
        }
        Optional<Path> directory = value != null ? Optional.of(explicit(value))
                : fromExpression(expression, source, resolver, warn);
        return new Resolution(rest, directory, value != null);
    }


    private static BootstrapException missing()
    {
        return new BootstrapException(Launcher.PROFILE_ARG + " needs a directory: "
                + Launcher.PROFILE_ARG + " <dir> or " + EQUALS_FORM + "<dir>");
    }


    private static Path explicit(String value)
    {
        try
        {
            return absolute(value);
        }
        catch (InvalidPathException e)
        {
            throw new BootstrapException(Launcher.PROFILE_ARG + " is not a valid path: '" + value
                    + "' (" + e.getMessage() + ")", e);
        }
    }


    private static Optional<Path> fromExpression(String expression, Path source,
            VariableResolver resolver, Consumer<String> warn)
    {
        Optional<String> resolved = resolver.resolveCandidate(expression, source);
        if (resolved.isEmpty() || resolved.get().isBlank())
        {
            warn.accept("bootstrap: WARNING: " + source + ": [bootstrap] profile '" + expression
                    + "' resolves to nothing; no profile directory is published");
            return Optional.empty();
        }
        try
        {
            return Optional.of(absolute(resolved.get()));
        }
        catch (InvalidPathException e)
        {
            warn.accept("bootstrap: WARNING: " + source + ": [bootstrap] profile '" + expression
                    + "' is not a valid path: '" + resolved.get() + "' (" + e.getMessage()
                    + "); no profile directory is published");
            return Optional.empty();
        }
    }


    private static Path absolute(String value)
    {
        return Path.of(value.strip()).toAbsolutePath().normalize();
    }
}
