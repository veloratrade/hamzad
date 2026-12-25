package top.niunaijun.blackbox.core.system;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteException;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.IBActivityThread;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.core.system.pm.BPackageManagerService;
import top.niunaijun.blackbox.core.system.user.BUserHandle;
import top.niunaijun.blackbox.core.system.user.BUserManagerService;
import top.niunaijun.blackbox.entity.AppConfig;
import top.niunaijun.blackbox.proxy.ProxyManifest;
import top.niunaijun.blackbox.utils.BzFileUtils;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.ApplicationThreadCompat;
import top.niunaijun.blackbox.utils.compat.BundleCompat;
import top.niunaijun.blackbox.utils.provider.ProviderCall;


public class BProcessManagerService implements ISystemService {
    public static final String TAG = "BProcessManager";

    public static BProcessManagerService sBProcessManagerService = new BProcessManagerService();
    private final Map<Integer, Map<String, ProcessRecord>> mProcessMap = new HashMap<>();
    // 0.2.6 round 2: copy-on-write so findProcessByPidNoLock can read it without mProcessLock.
    private final List<ProcessRecord> mPidsSelfLocked = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final Object mProcessLock = new Object();

    public static BProcessManagerService get() {
        return sBProcessManagerService;
    }

    public ProcessRecord startProcessLocked(String packageName, String processName, int userId, int bpid, int callingPid) {
        if (userId < 0 || !BUserManagerService.get().exists(userId)) {
            return null;
        }
        ApplicationInfo info = BPackageManagerService.get().getApplicationInfo(packageName, 0, userId);
        if (info == null)
            return null;
        int appId = BPackageManagerService.get().getAppId(packageName);
        if (appId < 0) {
            return null;
        }
        int buid = BUserHandle.getUid(userId, appId);
        int callingBUid = getBUidByPidOrPackageName(callingPid, packageName);
        // 0.2.22 (:black hang, Galaxy A26 reports #9/#10/#14/#15): the slow part of a start (the
        // provider call that makes Android start the stub process and waits for it, and the calls
        // into the new copy) used to run while holding mProcessLock. The starting copy calls back
        // into the engine during bindApplication (findProcessByPid & co. took the same lock), so
        // every engine binder thread ended up waiting on mProcessLock ("pending transaction to
        // <black>:0" = no free binder thread) until the copy hit its startup ANR, and the main
        // process saw an engine that never answered. Now a start reserves its record under the lock,
        // talks to the copy WITHOUT the lock, and commits or rolls back under the lock again.
        for (int round = 0; round <= StartGate.MAX_ROUNDS; round++) {
            ProcessRecord pending = null;
            ProcessRecord app = null;
            int slot = bpid;
            synchronized (mProcessLock) {
                if (!BUserManagerService.get().exists(userId)) {
                    return null;
                }
                Map<String, ProcessRecord> bProcess = mProcessMap.get(buid);
                String processKey = getProcessKey(packageName, processName);
                if (bProcess == null) {
                    bProcess = new HashMap<>();
                }
                if (slot == -1) {
                    ProcessRecord existing = bProcess.get(processKey);
                    switch (StartGate.forExisting(existing != null, existing != null && existing.starting,
                            existing != null && existing.bActivityThread != null,
                            existing != null && isAlive(existing))) {
                        case StartGate.RETURN_EXISTING:
                            return existing;
                        case StartGate.WAIT_FOR_STARTING:
                            pending = existing;
                            break;
                        case StartGate.DROP_STALE:
                            Slog.w(TAG, "stale process record " + processName + " (bpid " + existing.bpid + "), dropping");
                            bProcess.remove(processKey);
                            mPidsSelfLocked.remove(existing);
                            break;
                        default:
                            break;
                    }
                }
                if (pending != null && !StartGate.mayWait(round)) {
                    break;
                }
                if (pending == null) {
                    app = reserveLocked(info, packageName, processName, userId, appId, buid, slot, callingBUid, bProcess, processKey);
                    if (app == null) return null;
                }
            }
            if (pending != null) {
                // Another thread is starting this same process: wait for it outside the lock.
                pending.startDone.block(StartGate.WAIT_FOR_STARTING_MS);
                continue;
            }
            boolean ok = false;
            try {
                ok = initAppProcessL(app);
            } catch (Throwable t) {
                Slog.w(TAG, "MultiCloneProc init " + processName + " failed: " + t);
                app.kill();
            }
            synchronized (mProcessLock) {
                app.starting = false;
                Map<String, ProcessRecord> bProcess = mProcessMap.get(buid);
                String processKey = getProcessKey(packageName, processName);
                if (!ok) {
                    if (bProcess != null && bProcess.get(processKey) == app) {
                        bProcess.remove(processKey);
                        if (bProcess.isEmpty()) mProcessMap.remove(buid);
                    }
                    mPidsSelfLocked.remove(app);
                } else {
                    if (app.pid <= 0) {
                        app.pid = getPid(BlackBoxCore.getContext(), ProxyManifest.getProcessName(app.bpid));
                    }
                    top.niunaijun.blackbox.utils.ProcessGuard.BACKOFF.started(
                            top.niunaijun.blackbox.utils.ProcessGuard.key(userId, packageName, processName),
                            top.niunaijun.blackbox.utils.ProcessGuard.now());
                }
            }
            // wake threads waiting for this start (they re-check the map)
            app.initLock.open();
            app.startDone.open();
            if (!ok) return null;
            notifyChanged();
            return app;
        }
        Slog.w(TAG, "MultiCloneProc START_GAVE_UP pkg=" + packageName + " proc=" + processName + " user=" + userId
                + ": still starting after " + StartGate.MAX_ROUNDS + " waits");
        return null;
    }

    /** Under mProcessLock: picks the slot and records the new process (not yet started). */
    private ProcessRecord reserveLocked(ApplicationInfo info, String packageName, String processName, int userId,
                                        int appId, int buid, int bpid, int callingBUid,
                                        Map<String, ProcessRecord> bProcess, String processKey) {
        ProcessRecord app;
        {
            if (bpid == -1) {
                // 0.2.5 crash-loop backoff (ProcessGuard): a process of a copy that keeps dying
                // right after its start waits before the next start, so it cannot keep the
                // engine server busy.
                String guardKey = top.niunaijun.blackbox.utils.ProcessGuard.key(userId, packageName, processName);
                long wait = top.niunaijun.blackbox.utils.ProcessGuard.BACKOFF.waitMs(guardKey,
                        top.niunaijun.blackbox.utils.ProcessGuard.now());
                if (wait > 0) {
                    Slog.w(TAG, "MultiCloneProc BACKOFF pkg=" + packageName + " proc=" + processName
                            + " user=" + userId + " waitMs=" + wait);
                    return null;
                }
                bpid = getUsingBPidL();
                Slog.d(TAG, "init bUid = " + buid + ", bPid = " + bpid);
            }
            if (bpid == -1) {
                throw new RuntimeException("No processes available");
            }
            // 0.2.15: one copy = one process. Android recreating a copy's activity in its old slot
            // while the engine already runs that copy elsewhere (e.g. restored after the engine
            // restarted) ends the other process instead of leaving two on the same data.
            ProcessRecord same = bProcess.get(processKey);
            if (same != null && SlotAdoption.endOther(true, same.bpid, bpid, isAlive(same))) {
                Slog.w(TAG, "MultiCloneProc DUPLICATE pkg=" + packageName + " proc=" + processName + " user=" + userId
                        + " running in p" + same.bpid + ", starting in p" + bpid + ": ending p" + same.bpid);
                bProcess.remove(processKey);
                mPidsSelfLocked.remove(same);
                removeProc(same);
                same.kill();
            }
            // 0.2.5: one stub slot (bpid) = one process record; an explicit slot (restart path)
            // drops any other record still holding it.
            for (ProcessRecord other : new ArrayList<>(mPidsSelfLocked)) {
                if (other.bpid == bpid && !(other.getPackageName().equals(packageName)
                        && other.processName.equals(processName) && other.userId == userId)) {
                    Slog.w(TAG, "slot p" + bpid + " was still recorded for " + other.processName + ", dropping that record");
                    mPidsSelfLocked.remove(other);
                    Map<String, ProcessRecord> m = mProcessMap.get(BUserHandle.getUid(other.userId, other.buid));
                    if (m != null) {
                        m.remove(getProcessKey(other.getPackageName(), other.processName), other);
                    }
                }
            }
            app = new ProcessRecord(info, processName);
            app.uid = Process.myUid();
            app.bpid = bpid;
            app.buid = appId;
            app.callingBUid = callingBUid;
            app.userId = userId;
            app.starting = true;

            bProcess.put(processKey, app);
            mPidsSelfLocked.add(app);

            mProcessMap.put(buid, bProcess);
        }
        return app;
    }

    // ---- 0.2.15: engine restart recovery (used inside the engine server process only)

    /** Called (any thread) after a copy process started or ended; the host keeps the running list. */
    public static volatile Runnable sChangeListener;

    private static void notifyChanged() {
        Runnable r = sChangeListener;
        if (r == null) return;
        try {
            r.run();
        } catch (Throwable t) {
            Slog.w(TAG, "change listener failed: " + t);
        }
    }

    private static boolean isAlive(ProcessRecord r) {
        if (r.bActivityThread == null) return true; // still starting
        try {
            return r.bActivityThread.asBinder().isBinderAlive();
        } catch (Throwable t) {
            return false;
        }
    }

    /** The engine's live process records (copy of the list). */
    public List<ProcessRecord> liveRecords() {
        List<ProcessRecord> out = new ArrayList<>();
        for (ProcessRecord r : mPidsSelfLocked) {
            if (isAlive(r)) out.add(r);
        }
        return out;
    }

    /**
     * Starts the main process of a copy without any screen (after the engine restarted).
     * Returns its pid, 0 when it already runs, -1 when it could not be started.
     */
    public int restoreProcess(String packageName, int userId) {
        ProcessRecord existing = findProcessRecord(packageName, packageName, userId);
        if (existing != null && isAlive(existing)) return 0;
        ProcessRecord r = startProcessLocked(packageName, packageName, userId, -1, Process.myPid());
        if (r == null || r.bActivityThread == null) return -1;
        try {
            r.bActivityThread.bindApplication();
        } catch (Throwable t) {
            Slog.w(TAG, "MultiCloneRestore bind " + packageName + "@" + userId + " failed: " + t);
            return -1;
        }
        return r.pid > 0 ? r.pid : 1;
    }

    /**
     * 0.2.15: a stub process the engine assigned to nothing (Android restarted it for a service
     * still bound by other copies) asks to run [packageName]'s [processName]. See SlotAdoption.
     * Returns true when the process was assigned (its AppConfig was delivered).
     */
    public boolean adoptSlot(String packageName, String processName, int userId, int callingPid) {
        if (findProcessByPid(callingPid) != null) {
            return false;
        }
        int bpid = parseBPid(getProcessName(BlackBoxCore.getContext(), callingPid));
        if (bpid < 0) {
            return false;
        }
        synchronized (mProcessLock) {
            ProcessRecord holder = null;
            for (ProcessRecord r : mPidsSelfLocked) {
                if (r.bpid == bpid) {
                    holder = r;
                    break;
                }
            }
            ProcessRecord same = findProcessRecord(packageName, processName, userId);
            String why = SlotAdoption.refusal(holder != null, holder != null && isAlive(holder),
                    same != null && (holder == null || same != holder), same != null && isAlive(same));
            if (why != null) {
                Slog.w(TAG, "MultiCloneProc SLOT_ADOPT refused p" + bpid + " pkg=" + packageName + " proc=" + processName
                        + " user=" + userId + ": " + why);
                return false;
            }
        }
        ProcessRecord app = startProcessLocked(packageName, processName, userId, bpid, callingPid);
        Slog.w(TAG, "MultiCloneProc SLOT_ADOPT p" + bpid + " pkg=" + packageName + " proc=" + processName
                + " user=" + userId + " ok=" + (app != null));
        return app != null;
    }

    private int getUsingBPidL() {
        ActivityManager manager = (ActivityManager) BlackBoxCore.getContext().getSystemService(Context.ACTIVITY_SERVICE);
        Set<Integer> usingPs = new HashSet<>();
        for (ProcessRecord processRecord : mPidsSelfLocked) {
            usingPs.add(processRecord.bpid);
        }
        if (manager != null) {
            List<ActivityManager.RunningAppProcessInfo> runningAppProcesses = manager.getRunningAppProcesses();
            if (runningAppProcesses != null) {
                for (ActivityManager.RunningAppProcessInfo runningAppProcess : runningAppProcesses) {
                    int i = parseBPid(runningAppProcess.processName);
                    if (i >= 0) {
                        usingPs.add(i);
                    }
                }
            }
        }
        for (int i = 0; i < ProxyManifest.FREE_COUNT; i++) {
            if (usingPs.contains(i)) {
                continue;
            }
            return i;
        }
        return -1;
    }

    public void restartAppProcess(String packageName, String processName, int userId) {
        int callingPid = Binder.getCallingPid();
        if (findProcessByPid(callingPid) != null) {
            return;
        }
        String stubProcessName = getProcessName(BlackBoxCore.getContext(), callingPid);
        int bpid = parseBPid(stubProcessName);
        if (bpid >= 0) {
            startProcessLocked(packageName, processName, userId, bpid, callingPid);
        }
    }

    private int parseBPid(String stubProcessName) {
        String prefix;
        if (stubProcessName == null) {
            return -1;
        } else {
            prefix = BlackBoxCore.getHostPkg() + ":p";
        }
        if (stubProcessName.startsWith(prefix)) {
            try {
                return Integer.parseInt(stubProcessName.substring(prefix.length()));
            } catch (NumberFormatException e) {
                
            }
        }
        return -1;
    }

    private boolean initAppProcessL(ProcessRecord record) {
        Log.d(TAG, "initProcess: " + record.processName);
        AppConfig appConfig = record.getClientConfig();
        Bundle bundle = new Bundle();
        bundle.putParcelable(AppConfig.KEY, appConfig);
        Bundle init = ProviderCall.callSafely(record.getProviderAuthority(), "_Black_|_init_process_", null, bundle);
        IBinder appThread = BundleCompat.getBinder(init, "_Black_|_client_");
        int reportedPid = init == null ? -1 : init.getInt("_Black_|_pid_", -1);
        record.pid = reportedPid > 0 ? reportedPid
                : getPid(BlackBoxCore.getContext(), ProxyManifest.getProcessName(record.bpid));
        if (appThread == null || !appThread.isBinderAlive()) {
            record.kill();
            return false;
        }
        if (!attachClientL(record, appThread)) {
            return false;
        }

        createProc(record);
        return true;
    }

    private boolean attachClientL(final ProcessRecord app, final IBinder appThread) {
        IBActivityThread activityThread = IBActivityThread.Stub.asInterface(appThread);
        if (activityThread == null) {
            app.kill();
            return false;
        }
        try {
            appThread.linkToDeath(new IBinder.DeathRecipient() {
                @Override
                public void binderDied() {
                    Log.d(TAG, "App Died: " + app.processName);
                    appThread.unlinkToDeath(this, 0);
                    onProcessDie(app);
                }
            }, 0);
        } catch (RemoteException e) {
            Log.w(TAG, "Client binder died during process attach: " + app.processName, e);
            app.kill();
            return false;
        }
        app.bActivityThread = activityThread;
        try {
            IBinder activityThreadBinder = activityThread.getActivityThread();
            if (activityThreadBinder != null) {
                app.appThread = ApplicationThreadCompat.asInterface(activityThreadBinder);
            }
        } catch (RemoteException e) {
            Log.w(TAG, "Could not attach the Android application thread: " + app.processName, e);
            app.kill();
            return false;
        }
        if (app.appThread == null) {
            Log.w(TAG, "Client returned no Android application thread: " + app.processName);
            app.kill();
            return false;
        }
        app.initLock.open();
        return true;
    }

    public void onProcessDie(ProcessRecord record) {
        try {
            long delay = top.niunaijun.blackbox.utils.ProcessGuard.BACKOFF.died(
                    top.niunaijun.blackbox.utils.ProcessGuard.key(record.userId, record.getPackageName(), record.processName),
                    top.niunaijun.blackbox.utils.ProcessGuard.now());
            if (delay > 0) {
                Slog.w(TAG, "MultiCloneProc CRASHLOOP pkg=" + record.getPackageName() + " proc=" + record.processName
                        + " user=" + record.userId + " nextStartInMs=" + delay);
            }
        } catch (Throwable ignored) {
        }
        synchronized (mProcessLock) {
            record.kill();
            int processUid = BUserHandle.getUid(record.userId, record.buid);
            Map<String, ProcessRecord> process = mProcessMap.get(processUid);
            boolean wasCurrentProcess = false;
            if (process != null) {
                String processKey = getProcessKey(record.getPackageName(), record.processName);
                if (process.get(processKey) == record) {
                    process.remove(processKey);
                    wasCurrentProcess = true;
                    if (process.isEmpty()) {
                        mProcessMap.remove(processUid);
                    }
                }
            }
            mPidsSelfLocked.remove(record);
            if (wasCurrentProcess) {
                removeProc(record);
            }
        }
        notifyChanged();
    }

    public ProcessRecord findProcessRecord(String packageName, String processName, int userId) {
        int appId = BPackageManagerService.get().getAppId(packageName);
        if (appId < 0) {
            return null;
        }
        int buid = BUserHandle.getUid(userId, appId);
        synchronized (mProcessLock) {
            Map<String, ProcessRecord> processRecordMap = mProcessMap.get(buid);
            if (processRecordMap == null)
                return null;
            return processRecordMap.get(getProcessKey(packageName, processName));
        }
    }

    public void killAllByPackageName(String packageName) {
        synchronized (mProcessLock) {
            for (ProcessRecord processRecord : new ArrayList<>(mPidsSelfLocked)) {
                if (!packageName.equals(processRecord.getPackageName())) {
                    continue;
                }
                int processUid = BUserHandle.getUid(processRecord.userId, processRecord.buid);
                Map<String, ProcessRecord> process = mProcessMap.get(processUid);
                if (process != null) {
                    process.remove(getProcessKey(packageName, processRecord.processName), processRecord);
                    if (process.isEmpty()) {
                        mProcessMap.remove(processUid);
                    }
                }
                mPidsSelfLocked.remove(processRecord);
                removeProc(processRecord);
                processRecord.kill();
            }
        }
        notifyChanged();
    }

    public void killPackageAsUser(String packageName, int userId) {
        int appId = BPackageManagerService.get().getAppId(packageName);
        if (appId < 0) {
            return;
        }
        int processUid = BUserHandle.getUid(userId, appId);
        synchronized (mProcessLock) {
            Map<String, ProcessRecord> process = mProcessMap.get(processUid);
            if (process == null)
                return;
            for (ProcessRecord value : new ArrayList<>(process.values())) {
                if (!packageName.equals(value.getPackageName())) {
                    continue;
                }
                process.remove(getProcessKey(packageName, value.processName), value);
                removeProc(value);
                value.kill();
                mPidsSelfLocked.remove(value);
            }
            if (process.isEmpty()) {
                mProcessMap.remove(processUid);
            }
        }
        notifyChanged();
    }

    public void killAllByUserId(int userId) {
        if (userId < 0) {
            return;
        }
        synchronized (mProcessLock) {
            for (ProcessRecord processRecord : new ArrayList<>(mPidsSelfLocked)) {
                if (processRecord.userId != userId) {
                    continue;
                }

                int processUid = BUserHandle.getUid(processRecord.userId, processRecord.buid);
                Map<String, ProcessRecord> process = mProcessMap.get(processUid);
                if (process != null) {
                    process.remove(getProcessKey(processRecord.getPackageName(), processRecord.processName), processRecord);
                    if (process.isEmpty()) {
                        mProcessMap.remove(processUid);
                    }
                }
                mPidsSelfLocked.remove(processRecord);
                removeProc(processRecord);
                processRecord.kill();
            }
        }
        notifyChanged();
    }

    public List<ProcessRecord> getPackageProcessAsUser(String packageName, int userId) {
        int appId = BPackageManagerService.get().getAppId(packageName);
        if (appId < 0) {
            return new ArrayList<>();
        }
        int processUid = BUserHandle.getUid(userId, appId);
        synchronized (mProcessLock) {
            Map<String, ProcessRecord> process = mProcessMap.get(processUid);
            if (process == null)
                return new ArrayList<>();
            List<ProcessRecord> packageProcesses = new ArrayList<>();
            for (ProcessRecord processRecord : process.values()) {
                if (packageName.equals(processRecord.getPackageName())) {
                    packageProcesses.add(processRecord);
                }
            }
            return packageProcesses;
        }
    }

    private static String getProcessKey(String packageName, String processName) {
        return packageName.length() + ":" + packageName + processName;
    }

    public int getBUidByPidOrPackageName(int pid, String packageName) {
        ProcessRecord callingProcess = findProcessByPid(pid);
        if (callingProcess == null) {
            return BPackageManagerService.get().getAppId(packageName);
        }
        return BUserHandle.getAppId(callingProcess.buid);
    }

    public int getUserIdByCallingPid(int callingPid) {
        ProcessRecord callingProcess = findProcessByPid(callingPid);
        if (callingProcess == null) {
            return 0;
        }
        return callingProcess.userId;
    }

    /** Same as findProcessByPid without mProcessLock (copy-on-write list). */
    public ProcessRecord findProcessByPidNoLock(int pid) {
        if (pid <= 0) return null;
        for (ProcessRecord processRecord : mPidsSelfLocked) {
            if (processRecord.pid == pid)
                return processRecord;
        }
        return null;
    }

    /**
     * 0.2.22: no mProcessLock. Every engine call from a copy asks this (caller identity); with the
     * lock it queued behind a start that waits for that same copy (see startProcessLocked).
     * mPidsSelfLocked is copy-on-write, so the read is safe.
     */
    public ProcessRecord findProcessByPid(int pid) {
        for (ProcessRecord processRecord : mPidsSelfLocked) {
            if (processRecord.pid == pid)
                return processRecord;
        }
        return null;
    }

    private static String getProcessName(Context context, int pid) {
        if (context != null) {
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                List<ActivityManager.RunningAppProcessInfo> runningAppProcesses = am.getRunningAppProcesses();
                if (runningAppProcesses != null) {
                    for (ActivityManager.RunningAppProcessInfo info : runningAppProcesses) {
                        if (info.pid == pid) {
                            return info.processName;
                        }
                    }
                }
            }
        }
        ProcessRecord record = BProcessManagerService.get().findProcessByPid(pid);
        return record != null ? record.processName : null;
    }

    public static int getPid(Context context, String processName) {
        try {
            if (context == null || processName == null) {
                return -1;
            }
            ActivityManager manager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (manager == null) {
                return -1;
            }
            List<ActivityManager.RunningAppProcessInfo> runningAppProcesses = manager.getRunningAppProcesses();
            if (runningAppProcesses == null) {
                return -1;
            }
            for (ActivityManager.RunningAppProcessInfo runningAppProcess : runningAppProcesses) {
                if (runningAppProcess.processName.equals(processName)) {
                    return runningAppProcess.pid;
                }
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return -1;
    }

    private static void createProc(ProcessRecord record) {
        File cmdline = new File(BEnvironment.getProcDir(record.bpid), "cmdline");
        try {
            BzFileUtils.writeToFile(record.processName.getBytes(), cmdline);
        } catch (IOException ignored) {
        }
    }

    private static void removeProc(ProcessRecord record) {
        BzFileUtils.deleteDir(BEnvironment.getProcDir(record.bpid));
    }

    @Override
    public void systemReady() {
        BzFileUtils.deleteDir(BEnvironment.getProcDir());
    }
}
