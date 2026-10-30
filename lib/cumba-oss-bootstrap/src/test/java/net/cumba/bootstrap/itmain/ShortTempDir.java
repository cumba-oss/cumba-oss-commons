package net.cumba.bootstrap.itmain;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.extension.AnnotatedElementContext;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.io.TempDirFactory;

/**
 * A {@code @TempDir} short enough to bind Unix domain sockets in, on every platform: on a POSIX
 * system under {@code /tmp} (resolved, so {@code /private/tmp} on macOS), elsewhere under
 * {@code java.io.tmpdir}. The JDK refuses a socket path longer than {@value #MAX_SOCKET_PATH_BYTES}
 * bytes on macOS ({@code sun_path} is 104 bytes there, 108 on Linux, the JDK keeps two), and a
 * macOS {@code java.io.tmpdir} ({@code /var/folders/../T/}, 49 bytes) plus JUnit's
 * {@code junit-<n>} plus a test's {@code settings/instance/s-<16 hex>} is longer than that: the
 * hand-off tests passed on Linux and failed on the Mac. A test that binds a socket roots its
 * directory here ({@code @TempDir(factory = ShortTempDir.class)}), keeping every path it builds -
 * the instance directory, the socket in it, a fallback directory - exactly as the code under test
 * sees it in production; and every bind goes through {@link #requireBindable}, so a path a Mac
 * would refuse reds on Linux too. The directory is created owner-only and deleted by JUnit.
 */
public final class ShortTempDir implements TempDirFactory
{

    /**
     * The longest socket path the JDK binds on macOS (104 - 2; Linux: 108 - 2 = 106, measured), in
     * bytes of the file-system encoding.
     */
    public static final int MAX_SOCKET_PATH_BYTES = 102;

    /**
     * The longest path a test may create for a hand-off: macOS's {@code PATH_MAX} is 1024 bytes
     * including the terminating NUL (Linux: 4096), and the gate hands off only files that exist.
     */
    public static final int MAX_FILE_PATH_BYTES = 1023;

    /** The name prefix of every directory this factory creates. */
    public static final String PREFIX = "cb-";

    @Override
    public Path createTempDirectory(AnnotatedElementContext aElementContext,
            ExtensionContext aExtensionContext)
        throws IOException
    {
        return Files.createTempDirectory(base(), PREFIX);
    }


    /** Where the directories are created: {@code /tmp} (real path) on POSIX, else the default. */
    public static Path base() throws IOException
    {
        Path tmp = Path.of("/tmp");
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")
                && Files.isDirectory(tmp) && Files.isWritable(tmp))
        {
            return tmp.toRealPath();
        }
        return Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
    }


    /**
     * The path itself, after checking that a Mac can create it too: at most
     * {@value #MAX_FILE_PATH_BYTES} bytes as an absolute path.
     *
     * @param aPath
     *            the path a test is about to create
     * @return {@code aPath}
     * @throws IllegalArgumentException
     *             naming the path's length
     */
    public static Path requireCreatable(Path aPath)
    {
        int bytes = aPath.toAbsolutePath().toString().getBytes(StandardCharsets.UTF_8).length;
        if (bytes > MAX_FILE_PATH_BYTES)
        {
            throw new IllegalArgumentException("path of " + bytes + " bytes, macOS creates at most "
                    + MAX_FILE_PATH_BYTES + " (PATH_MAX 1024): " + aPath);
        }
        return aPath;
    }


    /**
     * The socket path itself, after checking that a Mac binds it too: at most
     * {@value #MAX_SOCKET_PATH_BYTES} bytes, and inside a directory of this factory (so a test that
     * went back to the default {@code @TempDir} reds on Linux, where its path is short by chance).
     *
     * @param aSocket
     *            the path a test is about to bind
     * @return {@code aSocket}
     * @throws IllegalArgumentException
     *             naming the path, its length and the remedy
     */
    public static Path requireBindable(Path aSocket) throws IOException
    {
        int bytes = aSocket.toString().getBytes(StandardCharsets.UTF_8).length;
        if (bytes > MAX_SOCKET_PATH_BYTES)
        {
            throw new IllegalArgumentException("socket path of " + bytes + " bytes, macOS binds at"
                    + " most " + MAX_SOCKET_PATH_BYTES + ": " + aSocket
                    + " (root the test directory with @TempDir(factory = ShortTempDir.class))");
        }
        Path base = base();
        Path absolute = aSocket.toAbsolutePath();
        if (!absolute.startsWith(base) || absolute.getNameCount() <= base.getNameCount() + 1
                || !absolute.getName(base.getNameCount()).toString().startsWith(PREFIX))
        {
            throw new IllegalArgumentException("socket path outside a ShortTempDir directory ("
                    + base + File.separator + PREFIX + "*" + "): " + aSocket
                    + " - short here by chance, too long on a Mac");
        }
        return aSocket;
    }
}
