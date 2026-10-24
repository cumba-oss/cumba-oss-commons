package net.cumba.bootstrap.instance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

class PlatformAndGrantTest
{

    @Test
    void osNamesMapToThePlatforms()
    {
        assertEquals(Platform.WINDOWS, Platform.fromOsName("Windows 11"));
        assertEquals(Platform.MACOS, Platform.fromOsName("Mac OS X"));
        assertEquals(Platform.MACOS, Platform.fromOsName("Darwin"));
        assertEquals(Platform.LINUX, Platform.fromOsName("Linux"));
        assertEquals(Platform.OTHER, Platform.fromOsName("FreeBSD"));
        assertEquals(Platform.OTHER, Platform.fromOsName(""));
        assertEquals(Platform.fromOsName(System.getProperty("os.name", "")), Platform.current());
    }


    @Test
    void onlyWindowsGetsTheNativeGrant() throws Exception
    {
        assertSame(ForegroundGrant.NONE, ForegroundGrant.forPlatform(Platform.LINUX));
        assertSame(ForegroundGrant.NONE, ForegroundGrant.forPlatform(Platform.MACOS));
        assertSame(ForegroundGrant.NONE, ForegroundGrant.forPlatform(Platform.OTHER));
        assertEquals(new ForegroundGrant.Result(1, 0), ForegroundGrant.NONE.allow(4711),
                "the no-op grant reads as granted, no error");
        ForegroundGrant windows = ForegroundGrant.forPlatform(Platform.WINDOWS);
        assertNotSame(ForegroundGrant.NONE, windows);
        // the binding is looked up on the first call, not on selection: this build host has no
        // user32.dll, so the call throws - which the client logs and survives
        assumeTrue(Platform.current() != Platform.WINDOWS);
        assertThrows(ForegroundGrant.NativeCallException.class, () -> windows.allow(1));
    }


    @Test
    @EnabledOnOs(OS.WINDOWS)
    void theWindowsGrantAnswersTheNativeCall() throws Exception
    {
        // user32.dll exists here: the call is made and its BOOL / GetLastError come back. Only a
        // Windows run executes this; the Linux build hosts skip it (and never cover the lambda).
        assertNotNull(
                ForegroundGrant.forPlatform(Platform.WINDOWS).allow(ProcessHandle.current().pid()));
    }
}
