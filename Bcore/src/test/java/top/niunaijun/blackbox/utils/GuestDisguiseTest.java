package top.niunaijun.blackbox.utils;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Harden (anti-detection): what a copy sees must look like a normal install. */
public class GuestDisguiseTest {
    private static final String HOST = "com.velora.multiclone";

    @Test
    public void primaryUserLooksLikeAPhone() {
        assertEquals("Owner", GuestDisguise.PRIMARY_USER_NAME);
        assertFalse(GuestDisguise.isEngineMarker(GuestDisguise.PRIMARY_USER_NAME, HOST));
        assertNull(GuestDisguise.deviceOwnerName());
    }

    @Test
    public void userAgentLosesEngineToken() {
        String ua = "Mozilla/5.0 (Linux; Android 14; SM-A266B) Chrome/131.0 Mobile Safari/537.36";
        assertEquals(ua, GuestDisguise.cleanUserAgent(ua + " BlackBox"));
        assertEquals(ua, GuestDisguise.cleanUserAgent(ua));
        assertNull(GuestDisguise.cleanUserAgent(null));
        assertFalse(GuestDisguise.isEngineMarker(GuestDisguise.cleanUserAgent(ua + " BlackBox"), HOST));
    }

    @Test
    public void runningProcessListsOnlyTheCopy() {
        assertArrayEquals(new String[]{"com.example.app"},
                GuestDisguise.runningPkgList(new String[]{HOST}, HOST, "com.example.app"));
        assertArrayEquals(new String[]{"com.example.app"},
                GuestDisguise.runningPkgList(new String[]{HOST + ":p3", "com.example.app"}, HOST, "com.example.app"));
        assertArrayEquals(new String[]{"com.example.app"},
                GuestDisguise.runningPkgList(null, HOST, "com.example.app"));
        String[] real = {HOST};
        assertArrayEquals(real, GuestDisguise.runningPkgList(real, HOST, null));
    }

    @Test
    public void engineMarkers() {
        assertTrue(GuestDisguise.isEngineMarker("BlackBox_Wifi", HOST));
        assertTrue(GuestDisguise.isEngineMarker("top.niunaijun.blackbox.X", HOST));
        assertTrue(GuestDisguise.isEngineMarker("/data/user/0/com.velora.multiclone/x", HOST));
        assertFalse(GuestDisguise.isEngineMarker("com.example.app", HOST));
        assertFalse(GuestDisguise.isEngineMarker(null, HOST));
    }

    private static String src(String rel) throws Exception {
        File f = new File("src/main/" + rel);
        if (!f.isFile()) f = new File("Bcore/src/main/" + rel);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    /** Regression guard: the engine name never goes back into values a copy reads. */
    @Test
    public void proxiesHandNoEngineNameToCopies() throws Exception {
        String base = "java/top/niunaijun/blackbox/fake/service/";
        for (String f : new String[]{"IActivityManagerProxy.java", "IUserManagerProxy.java",
                "IDevicePolicyManagerProxy.java"}) {
            assertFalse(f, src(base + f).contains("\"BlackBox\""));
        }
        assertFalse(src(base + "IWifiManagerProxy.java").contains("createFromAsciiEncoded(\"BlackBox_Wifi\")"));
        assertFalse(src(base + "IWifiManagerProxy.java").contains("_set_mBSSID(\"ac:62:5a:82:65:c4\")"));
        assertFalse(src(base + "WebViewProxy.java").contains("userAgent + \" BlackBox\""));
    }

    /** Regression guard: no libc property patch at library load (fixed Pixel 6 profile). */
    @Test
    public void nativePropertySpoofIsNotInstalledAtLoad() throws Exception {
        String cpp = src("cpp/Utils/VirtualSpoof.cpp");
        assertFalse(cpp.contains("__attribute__((constructor))"));
        assertTrue(cpp.contains("install_property_get_hook();"));
    }
}
