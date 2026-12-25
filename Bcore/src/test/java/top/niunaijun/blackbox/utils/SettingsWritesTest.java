package top.niunaijun.blackbox.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.UndeclaredThrowableException;

import org.junit.Test;

public class SettingsWritesTest {

    @Test
    public void writesAreRecognised() {
        assertTrue(SettingsWrites.isWriteCall(new Object[]{null, "settings", "PUT_secure", "backup_enabled", null}));
        assertTrue(SettingsWrites.isWriteCall(new Object[]{"com.velora.multiclone", "PUT_global", "x", null}));
        assertTrue(SettingsWrites.isWriteCall(new Object[]{"DELETE_system", "x"}));
        assertTrue(SettingsWrites.isWriteCall(new Object[]{"RESET_secure", null}));
    }

    @Test
    public void readsAreNotWrites() {
        assertFalse(SettingsWrites.isWriteCall(new Object[]{null, "settings", "GET_secure", "android_id", null}));
        assertFalse(SettingsWrites.isWriteCall(new Object[]{"GET_global", "", 3}));
        assertFalse(SettingsWrites.isWriteCall(null));
        assertFalse(SettingsWrites.isWriteMethod(null));
        assertFalse(SettingsWrites.isWriteMethod("LIST_secure"));
    }

    @Test
    public void spoofedSecureReadsAreRecognised() {
        assertEquals("location_mode", SettingsWrites.spoofedSecureReadKey(
                new Object[]{null, "settings", "GET_secure", "location_mode", null}));
        assertEquals("location_providers_allowed", SettingsWrites.spoofedSecureReadKey(
                new Object[]{"com.google.android.gms", "GET_secure", "location_providers_allowed"}));
        assertEquals("android_id", SettingsWrites.spoofedSecureReadKey(
                new Object[]{"GET_secure", "android_id"}));
        assertNull(SettingsWrites.spoofedSecureReadKey(
                new Object[]{"PUT_secure", "location_mode", null}));
        assertNull(SettingsWrites.spoofedSecureReadKey(
                new Object[]{"GET_secure", "backup_enabled"}));
        assertNull(SettingsWrites.spoofedSecureReadKey(null));
    }

    @Test
    public void spoofedSecureValuesAreCoherentWithFakeLocation() {
        assertEquals("0", SettingsWrites.spoofedSecureValue("location_mode", false, "id"));
        assertEquals("", SettingsWrites.spoofedSecureValue("location_providers_allowed", false, "id"));
        assertEquals("3", SettingsWrites.spoofedSecureValue("location_mode", true, "id"));
        assertEquals("gps,network",
                SettingsWrites.spoofedSecureValue("location_providers_allowed", true, "id"));
        assertEquals("id", SettingsWrites.spoofedSecureValue("android_id", false, "id"));
        assertNull(SettingsWrites.spoofedSecureValue("other", false, "id"));
    }

    @Test
    public void refusalSeenThroughReflectionWrappers() {
        Throwable t = new InvocationTargetException(new SecurityException("Permission denial: writing to settings"));
        assertTrue(SettingsWrites.isRefusal(t));
        assertFalse(SettingsWrites.isRefusal(new InvocationTargetException(new IllegalStateException("dead"))));
    }

    @Test
    public void unwrapGivesTheRealException() {
        SecurityException se = new SecurityException("x");
        assertSame(se, SettingsWrites.unwrap(new InvocationTargetException(se)));
        assertSame(se, SettingsWrites.unwrap(new UndeclaredThrowableException(new InvocationTargetException(se))));
        assertSame(se, SettingsWrites.unwrap(se));
    }
}
