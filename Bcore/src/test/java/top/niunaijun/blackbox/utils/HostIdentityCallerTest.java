package top.niunaijun.blackbox.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 0.2.6 round 2, phone log 0.2.5 (Samsung SM-A266B, Android 17):
 *  1. "Unknown calling package name 'com.hark.android'" (GMS in a copy saw every caller as the
 *     uid that started its process)                     -> resolveHostCaller / PidCache
 *  2. FATAL NPE SyncNotedAppOp.getOpMode() on null     -> appOpsAllowed
 *  3. getUidProcessState / getCurrentUserId SecurityException -> uidProcessState
 *  5. "Calling uid: 10001 doesn't match source uid: 10490" -> copyProviderSourceUid (own uid)
 */
public class HostIdentityCallerTest {
    private static final int HOST_UID = 10490;
    private static final int MY_PID = 5000;
    private static final int GMS = 10001;
    private static final int HARK = 10002;

    private static HostIdentity.PidAppIds pids(int... pidAppId) {
        Map<Integer, Integer> m = new HashMap<>();
        for (int i = 0; i + 1 < pidAppId.length; i += 2) m.put(pidAppId[i], pidAppId[i + 1]);
        return pid -> m.containsKey(pid) ? m.get(pid) : -1;
    }

    // ---- item 1: the caller of each call, not the process's callingBUid

    @Test
    public void callerFromAnotherCopyIsThatCopysUid() {
        // GMS (this process, appId 10001) is called by the cloned app's process (pid 6000)
        assertEquals(HARK, HostIdentity.resolveHostCaller(6000, MY_PID, GMS, pids(6000, HARK, 7000, GMS)));
        // and by another GMS process (persistent -> ui): GMS itself
        assertEquals(GMS, HostIdentity.resolveHostCaller(7000, MY_PID, GMS, pids(6000, HARK, 7000, GMS)));
    }

    @Test
    public void noIncomingCallIsTheCopyItself() {
        assertEquals(GMS, HostIdentity.resolveHostCaller(MY_PID, MY_PID, GMS, pids()));
    }

    @Test
    public void unknownCallerKeepsTheOldAnswer() {
        // host main process / engine (:black) are not copy processes
        assertEquals(-1, HostIdentity.resolveHostCaller(4000, MY_PID, GMS, pids(6000, HARK)));
        // oneway call: no pid from the kernel
        assertEquals(-1, HostIdentity.resolveHostCaller(0, MY_PID, GMS, pids(6000, HARK)));
        // engine unreachable
        assertEquals(-1, HostIdentity.resolveHostCaller(6000, MY_PID, GMS, pid -> {
            throw new IllegalStateException("engine gone");
        }));
        assertEquals(-1, HostIdentity.resolveHostCaller(6000, MY_PID, GMS, null));
        // not an app uid (system uid, or a full multi-user uid) is never reported as a caller
        assertEquals(-1, HostIdentity.resolveHostCaller(6000, MY_PID, GMS, pids(6000, 1000)));
        assertEquals(-1, HostIdentity.resolveHostCaller(6000, MY_PID, GMS, pids(6000, 310002)));
        assertEquals(-1, HostIdentity.resolveHostCaller(MY_PID, MY_PID, -1, pids()));
    }

    @Test
    public void pidCacheAsksTheEngineOncePerPidAndRetriesMissesSoon() {
        HostIdentity.PidCache cache = new HostIdentity.PidCache();
        AtomicInteger calls = new AtomicInteger();
        Map<Integer, Integer> engine = new HashMap<>();
        engine.put(6000, HARK);
        HostIdentity.PidAppIds src = pid -> {
            calls.incrementAndGet();
            return engine.containsKey(pid) ? engine.get(pid) : -1;
        };
        assertEquals(HARK, cache.get(6000, 0, src));
        assertEquals(HARK, cache.get(6000, 1000, src));
        assertEquals(1, calls.get());
        // a process not yet registered: asked again after the short miss TTL
        assertEquals(-1, cache.get(6100, 0, src));
        engine.put(6100, GMS);
        assertEquals(-1, cache.get(6100, 10, src));
        assertEquals(GMS, cache.get(6100, HostIdentity.PidCache.MISS_TTL_MS + 1, src));
        // a hit expires too
        int before = calls.get();
        cache.get(6000, HostIdentity.PidCache.HIT_TTL_MS + 1, src);
        assertEquals(before + 1, calls.get());
    }

    // ---- item 5: provider of another copy gets OUR uid as source uid

    @Test
    public void copyProviderSourceUidIsTheCallersOwnUid() {
        assertEquals(HARK, HostIdentity.copyProviderSourceUid(HARK, HOST_UID));
        assertEquals(HOST_UID, HostIdentity.copyProviderSourceUid(-1, HOST_UID));
    }

    // ---- item 2: AppOps answers of the method's own type

    /** Same simple name and field as android.app.SyncNotedAppOp (API 30+, 4-arg hidden ctor). */
    static class SyncNotedAppOp {
        final int mOpMode;
        final int mOpCode;
        final String mAttributionTag;
        final String mPackageName;

        SyncNotedAppOp(int opMode, int opCode, String attributionTag, String packageName) {
            mOpMode = opMode;
            mOpCode = opCode;
            mAttributionTag = attributionTag;
            mPackageName = packageName;
        }

        /** The public constructor: MODE_IGNORED. */
        SyncNotedAppOp(int opCode, String attributionTag) {
            this(1, opCode, attributionTag, "x");
        }
    }

    /** A release that only has the public (op, tag) constructor. */
    static class OnlyPublic {
        static class SyncNotedAppOp {
            int mOpMode;
            int mOpCode;

            SyncNotedAppOp(int opCode, String attributionTag) {
                mOpMode = 1; // MODE_IGNORED
                mOpCode = opCode;
            }
        }
    }

    @Test
    public void noteOperationGetsAnAllowedSyncNotedAppOp() {
        // noteOperation(int code, int uid, String packageName, String attributionTag, boolean, String, boolean)
        Object[] args = {42, HOST_UID, "com.velora.multiclone", null, false, null, false};
        Object r = HostIdentity.appOpsAllowed(SyncNotedAppOp.class, args);
        assertNotNull("null here was the FATAL NPE in AppOpsManager", r);
        SyncNotedAppOp op = (SyncNotedAppOp) r;
        assertEquals(0, op.mOpMode); // MODE_ALLOWED
        assertEquals(42, op.mOpCode);
        assertEquals("com.velora.multiclone", op.mPackageName);
        assertNull(op.mAttributionTag);
        // SafeReturn passes it through unchanged
        assertTrue(SafeReturn.coerce(SyncNotedAppOp.class, r) == r);
    }

    @Test
    public void syncNotedAppOpFromThePublicConstructorIsForcedToAllowed() {
        Object r = HostIdentity.appOpsAllowed(OnlyPublic.SyncNotedAppOp.class, new Object[]{7, 10490, "a.b"});
        assertNotNull(r);
        assertEquals(0, ((OnlyPublic.SyncNotedAppOp) r).mOpMode);
        assertEquals(7, ((OnlyPublic.SyncNotedAppOp) r).mOpCode);
    }

    @Test
    public void otherAppOpsReturnTypes() {
        assertEquals(0, HostIdentity.appOpsAllowed(int.class, new Object[]{1}));
        assertEquals(0, HostIdentity.appOpsAllowed(Integer.class, null));
        assertEquals(Boolean.TRUE, HostIdentity.appOpsAllowed(boolean.class, null));
        assertNull(HostIdentity.appOpsAllowed(void.class, null));
        assertNull(HostIdentity.appOpsAllowed(String.class, null));
        assertEquals(0L, HostIdentity.appOpsAllowed(long.class, null));
    }

    // ---- item 3: process state answered locally

    @Test
    public void importanceMapsToProcessState() {
        assertEquals(2, HostIdentity.procStateForImportance(100));
        assertEquals(4, HostIdentity.procStateForImportance(125));
        assertEquals(6, HostIdentity.procStateForImportance(200));
        assertEquals(7, HostIdentity.procStateForImportance(230));
        assertEquals(10, HostIdentity.procStateForImportance(300));
        assertEquals(16, HostIdentity.procStateForImportance(400));
        assertEquals(20, HostIdentity.procStateForImportance(1000));
    }

    @Test
    public void uidProcessStateOfOwnAndOtherCopies() {
        int[] p = {MY_PID, 6000, 6001, 7000};
        int[] imp = {300, 100, 400, 125};
        HostIdentity.PidAppIds look = pids(6000, HARK, 6001, HARK, 7000, GMS);
        // GMS (this process, service) asks about the cloned app: its best process is foreground
        assertEquals(2, HostIdentity.uidProcessState(HARK, HOST_UID, GMS, MY_PID, p, imp, look));
        // about itself (0.2.5 rewrote its own uid to the host uid): best of MY_PID (300) and 7000 (125)
        assertEquals(4, HostIdentity.uidProcessState(HOST_UID, HOST_UID, GMS, MY_PID, p, imp, look));
        // a copy uid with no process
        assertEquals(20, HostIdentity.uidProcessState(10077, HOST_UID, GMS, MY_PID, p, imp, look));
        assertEquals(20, HostIdentity.uidProcessState(HARK, HOST_UID, GMS, MY_PID, null, null, look));
    }

    @Test
    public void ownSideUids() {
        HostIdentity.VirtualUids v = uid -> uid == HARK || uid == GMS;
        assertTrue(HostIdentity.isOwnSideUid(HOST_UID, HOST_UID, v));
        assertTrue(HostIdentity.isOwnSideUid(HARK, HOST_UID, v));
        assertFalse(HostIdentity.isOwnSideUid(10300, HOST_UID, v)); // a real app: the system answers
        assertFalse(HostIdentity.isOwnSideUid(1000, HOST_UID, v));
        assertFalse(HostIdentity.isOwnSideUid(HARK, HOST_UID, null));
    }

    // ---- PackageInstaller from a copy (Play Store: "Error getting sessions ... does not belong")

    @Test
    public void installerCallsNamingACopyAreAnsweredInTheCopy() {
        HostIdentity.VirtualPackages v = p -> p.equals("com.android.vending") || p.equals("com.google.android.gms");
        String host = "com.velora.multiclone";
        assertTrue(HostIdentity.installerAnswer("getMySessions", new Object[]{"com.android.vending", 0}, host, v)
                == HostIdentity.INSTALLER_EMPTY_LIST);
        Object create = HostIdentity.installerAnswer("createSession",
                new Object[]{null, "com.android.vending", null, 0}, host, v);
        assertTrue(create instanceof SecurityException);
        assertFalse(((SecurityException) create).getMessage().contains("does not belong"));
        // the host's own calls and calls without a package go to the real installer
        assertNull(HostIdentity.installerAnswer("getMySessions", new Object[]{host, 0}, host, v));
        assertNull(HostIdentity.installerAnswer("getAllSessions", new Object[]{0}, host, v));
        assertNull(HostIdentity.installerAnswer("getSessionInfo", new Object[]{12}, host, v));
        assertNull(HostIdentity.installerAnswer("getMySessions", null, host, v));
    }

    // ---- permission checks about a copy's uid (GMS checking the cloned app's location permission)

    @Test
    public void permissionChecksAboutCopiesAskAboutTheHost() {
        HostIdentity.VirtualUids v = uid -> uid == HARK || uid == GMS;
        assertEquals(HOST_UID, HostIdentity.permissionCheckUid(HARK, HOST_UID, GMS, v)); // another copy
        assertEquals(HOST_UID, HostIdentity.permissionCheckUid(GMS, HOST_UID, GMS, v));  // itself
        assertEquals(HOST_UID, HostIdentity.permissionCheckUid(HOST_UID, HOST_UID, GMS, v));
        assertEquals(10300, HostIdentity.permissionCheckUid(10300, HOST_UID, GMS, v));    // a real app
        assertEquals(1000, HostIdentity.permissionCheckUid(1000, HOST_UID, GMS, v));      // system
    }

    // ---- MediaStore: Downloads is the phone's real collection

    @Test
    public void downloadsAreRealOtherCollectionsVirtual() {
        assertTrue(HostIdentity.isRealMediaPath("/external_primary/downloads"));
        assertTrue(HostIdentity.isRealMediaPath("/external_primary/downloads/123"));
        assertTrue(HostIdentity.isRealMediaPath("/external/downloads/7"));
        assertFalse(HostIdentity.isRealMediaPath("/external_primary/images/media"));
        assertFalse(HostIdentity.isRealMediaPath("/external/file"));
        assertFalse(HostIdentity.isRealMediaPath("/downloads"));
        assertFalse(HostIdentity.isRealMediaPath(null));
    }
}
