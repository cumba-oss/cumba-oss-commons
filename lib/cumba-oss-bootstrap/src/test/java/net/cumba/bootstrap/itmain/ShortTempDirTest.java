package net.cumba.bootstrap.itmain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import net.cumba.bootstrap.instance.Endpoint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The guard that keeps the socket tests green on a Mac: a socket path a Mac would refuse
 * ({@link ShortTempDir#MAX_SOCKET_PATH_BYTES}) or one outside a {@link ShortTempDir} directory reds
 * on Linux too, before the bind - where Linux alone would bind up to 106 bytes and a default
 * {@code @TempDir} is short by chance.
 */
class ShortTempDirTest
{

    @TempDir(factory = ShortTempDir.class)
    Path tmp;

    /** A path under {@code tmp} of exactly {@code aBytes} bytes. */
    private Path socketOf(int aBytes)
    {
        // a one-byte separator on every platform
        return tmp.resolve("s".repeat(aBytes - bytes(tmp) - 1));
    }


    private static int bytes(Path aPath)
    {
        return aPath.toString().getBytes(StandardCharsets.UTF_8).length;
    }


    @Test
    void aStandInFromALongBaseDirectoryIsRefusedBeforeTheBind()
    {
        // the Mac CI's shape: a long base directory; refused by the guard, not by the bind
        Path instanceDir = tmp.resolve("d".repeat(111 - tmp.toString().length()))
                .resolve(Endpoint.DIR_NAME);
        assertTrue(instanceDir.toString().length() > 110, instanceDir.toString());
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new StandInServer(instanceDir, instanceDir,
                        n -> StandInServer.Script.accepted()).close());
        assertTrue(e.getMessage().contains(
                "macOS binds at most " + ShortTempDir.MAX_SOCKET_PATH_BYTES + ": " + instanceDir),
                e.getMessage());
        assertFalse(Files.exists(instanceDir), "refused before anything was created");
    }


    @Test
    void aPathLinuxBindsButAMacDoesNotIsRefused() throws IOException
    {
        // 103..106 bytes: Linux binds it, a Mac does not - the gap a Linux-only CI cannot see
        for (int n = ShortTempDir.MAX_SOCKET_PATH_BYTES + 1; n <= 106; n++)
        {
            Path socket = socketOf(n);
            assertEquals(n, bytes(socket));
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> ShortTempDir.requireBindable(socket));
            assertTrue(e.getMessage().startsWith("socket path of " + n + " bytes"), e.getMessage());
        }
        Path longest = socketOf(ShortTempDir.MAX_SOCKET_PATH_BYTES);
        assertEquals(longest, ShortTempDir.requireBindable(longest), "the limit itself binds");
    }


    @Test
    void aSocketOutsideAShortTempDirIsRefused() throws IOException
    {
        // what a default @TempDir gives on Linux: short, but no ShortTempDir directory
        Path base = ShortTempDir.base();
        for (Path socket : new Path[]
        {
                base.resolve("junit-1").resolve("s-x"), base.resolve("s-x"),
                base.resolve(ShortTempDir.PREFIX + "1"), Path.of("relative", "s-x")
        })
        {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> ShortTempDir.requireBindable(socket));
            assertTrue(e.getMessage().startsWith("socket path outside a ShortTempDir directory"),
                    e.getMessage());
        }
        Path inside = tmp.resolve("s-x");
        assertEquals(inside, ShortTempDir.requireBindable(inside));
    }


    @Test
    void theFactoryDirectoryIsOwnerOnlyAndLeavesRoomForTheDeepestTestSocket() throws IOException
    {
        assertEquals(ShortTempDir.base(), tmp.getParent());
        assertTrue(tmp.getFileName().toString().startsWith(ShortTempDir.PREFIX));
        if (Files.getFileStore(tmp).supportsFileAttributeView("posix"))
        {
            assertEquals("rwx------",
                    PosixFilePermissions.toString(Files.getPosixFilePermissions(tmp)));
        }
        // the deepest socket the hand-off tests bind: a fallback directory in the instance one
        Path deepest = tmp.resolve("settings").resolve(Endpoint.DIR_NAME).resolve("fallback")
                .resolve(Endpoint.SOCKET_PREFIX + StandInServer.hex(16));
        assertEquals(deepest, ShortTempDir.requireBindable(deepest));
    }


    @Test
    void aPathAMacCannotCreateIsRefused()
    {
        // macOS's PATH_MAX is 1024 bytes with the NUL, Linux's 4096: the gap a Linux-only CI
        // cannot see (nothing is created here)
        Path longest = tmp.resolve("p".repeat(ShortTempDir.MAX_FILE_PATH_BYTES - bytes(tmp) - 1));
        assertEquals(ShortTempDir.MAX_FILE_PATH_BYTES, bytes(longest));
        assertEquals(longest, ShortTempDir.requireCreatable(longest), "the limit itself");
        Path over = Path.of(longest + "p");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> ShortTempDir.requireCreatable(over));
        assertTrue(
                e.getMessage().startsWith("path of " + (ShortTempDir.MAX_FILE_PATH_BYTES + 1)
                        + " bytes, macOS creates at most " + ShortTempDir.MAX_FILE_PATH_BYTES),
                e.getMessage());
    }
}
