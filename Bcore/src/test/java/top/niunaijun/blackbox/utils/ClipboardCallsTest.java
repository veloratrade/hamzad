package top.niunaijun.blackbox.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 0.2.9, owner's phone (API 37): "SecurityException: Package com.hark.android does not belong
 * to 10490" from IClipboard.getPrimaryClipDescription(callingPackage, attributionTag, userId,
 * deviceId) crashed a Hark copy.
 */
public class ClipboardCallsTest {
    static final String HOST = "com.velora.multiclone";
    static final HostIdentity.VirtualPackages VIRTUAL = p -> "com.hark.android".equals(p);

    @Test public void getPrimaryClipDescriptionNamesTheHost() {
        Class<?>[] types = {String.class, String.class, int.class, int.class};
        Object[] args = {"com.hark.android", "someTag", 0, 0};
        assertEquals(1, HostIdentity.rewriteCallingPackages(types, args, HOST, VIRTUAL));
        assertEquals(HOST, args[0]);
        assertNull(args[1]);
        assertEquals(0, args[2]);
    }

    @Test public void setPrimaryClipNamesTheHost() {
        Class<?>[] types = {Object.class, String.class, String.class, int.class, int.class};
        Object[] args = {new Object(), "com.hark.android", null, 0, 0};
        assertEquals(1, HostIdentity.rewriteCallingPackages(types, args, HOST, VIRTUAL));
        assertEquals(HOST, args[1]);
    }

    @Test public void readQueriesAnswerNoClip() {
        assertTrue(ClipboardCalls.isReadQuery("getPrimaryClipDescription"));
        assertTrue(ClipboardCalls.isReadQuery("hasPrimaryClip"));
        assertTrue(ClipboardCalls.isReadQuery("getPrimaryClip"));
        assertFalse(ClipboardCalls.isReadQuery("setPrimaryClip"));
        assertFalse(ClipboardCalls.isReadQuery(null));
        assertEquals(Boolean.FALSE, ClipboardCalls.emptyAnswer(boolean.class));
        assertNull(ClipboardCalls.emptyAnswer(Object.class));
    }
}
