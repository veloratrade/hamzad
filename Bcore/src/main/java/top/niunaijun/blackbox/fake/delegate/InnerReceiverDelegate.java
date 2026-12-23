package top.niunaijun.blackbox.fake.delegate;

import android.content.IIntentReceiver;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;

import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IInterface;
import android.os.SystemClock;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

import black.android.content.BRIIntentReceiver;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.proxy.record.ProxyBroadcastRecord;
import top.niunaijun.blackbox.utils.Slog;


public class InnerReceiverDelegate extends IIntentReceiver.Stub {
    public static final String TAG = "InnerReceiverDelegate";

    private static final Map<IBinder, InnerReceiverDelegate> sInnerReceiverDelegate = new HashMap<>();
    private final WeakReference<IIntentReceiver> mIntentReceiver;

    private InnerReceiverDelegate(IIntentReceiver iIntentReceiver) {
        this.mIntentReceiver = new WeakReference<>(iIntentReceiver);
    }

    public static InnerReceiverDelegate getDelegate(IBinder iBinder) {
        return sInnerReceiverDelegate.get(iBinder);
    }

    public static IIntentReceiver createProxy(IIntentReceiver base) {
        if (base instanceof InnerReceiverDelegate) {
            return base;
        }
        final IBinder iBinder = base.asBinder();
        InnerReceiverDelegate delegate = sInnerReceiverDelegate.get(iBinder);
        if (delegate == null) {
            try {
                iBinder.linkToDeath(new DeathRecipient() {
                    @Override
                    public void binderDied() {
                        sInnerReceiverDelegate.remove(iBinder);
                        iBinder.unlinkToDeath(this, 0);
                    }
                }, 0);
            } catch (RemoteException e) {
                e.printStackTrace();
            }
            delegate = new InnerReceiverDelegate(base);
            sInnerReceiverDelegate.put(iBinder, delegate);
        }
        return delegate;
    }

    @Override
    public void performReceive(Intent intent, int resultCode, String data, Bundle extras, boolean ordered, boolean sticky, int sendingUser) throws RemoteException {
        intent.setExtrasClassLoader(BlackBoxCore.getApplication().getClassLoader());
        ProxyBroadcastRecord proxyBroadcastRecord = ProxyBroadcastRecord.create(intent);
        Intent perIntent;
        if (proxyBroadcastRecord.mIntent != null) {
            proxyBroadcastRecord.mIntent.setExtrasClassLoader(BlackBoxCore.getApplication().getClassLoader());
            perIntent = proxyBroadcastRecord.mIntent;
        } else {
            perIntent = intent;
        }
        IIntentReceiver iIntentReceiver = mIntentReceiver.get();
        String action = perIntent.getAction();
        // 0.2.17: Android waits for SCREEN_ON/OFF (ordered before Android 14, unordered with a
        // result receiver since) and the framework never reports it finished for a receiver
        // behind this delegate: every copy was ended with a background ANR. Say "done" first,
        // then run the receiver as a normal unordered delivery.
        if (BroadcastPolicy.finishFirst(Build.VERSION.SDK_INT, action, ordered) && finishEarly(intent, resultCode, data)) {
            sAcked++;
            ordered = false;
        }
        if (iIntentReceiver == null) {
            return;
        }
        String app = null;
        try {
            app = BActivityThread.getAppPackageName();
        } catch (Throwable ignored) {
        }
        if (BroadcastPolicy.coalesce(app, action, sticky)) {
            if (!ordered) {
                coalesce(iIntentReceiver, perIntent, resultCode, data, extras, sticky, sendingUser);
                return;
            }
        }
        deliver(iIntentReceiver, perIntent, resultCode, data, extras, ordered, sticky, sendingUser);
    }

    private static void deliver(IIntentReceiver r, Intent intent, int resultCode, String data, Bundle extras,
                                boolean ordered, boolean sticky, int sendingUser) {
        BRIIntentReceiver.get(r).performReceive(intent, resultCode, data, extras, ordered, sticky, sendingUser);
    }

    // ---- 0.2.17 early finish -------------------------------------------------------------

    /** Counters for «گزارش خطا» (this process). */
    public static volatile int sAcked;
    public static volatile int sMerged;
    private static volatile Method sFinish;
    private static volatile boolean sFinishBroken;

    /**
     * Tells Android this ordered broadcast is finished for this receiver, the way the framework's
     * own PendingResult does: Android 14+ (one queue per process) identifies the receiver by the
     * process's ApplicationThread, Android 13 and older by the receiver binder (this delegate,
     * which the copy registered in place of LoadedApk's InnerReceiver). False when it could not be
     * sent; the broadcast is then delivered ordered as before.
     */
    private boolean finishEarly(Intent intent, int resultCode, String data) {
        if (sFinishBroken) return false;
        try {
            Object am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
            Method m = sFinish;
            if (m == null) {
                for (Method c : am.getClass().getMethods()) {
                    if (c.getName().equals("finishReceiver") && c.getParameterTypes().length == 6) {
                        m = c;
                        break;
                    }
                }
                if (m == null) {
                    sFinishBroken = true;
                    Slog.w(TAG, "MultiCloneRcv no finishReceiver(6)");
                    return false;
                }
                sFinish = m;
            }
            IBinder token;
            if (Build.VERSION.SDK_INT >= 34) {
                Object at = Class.forName("android.app.ActivityThread").getMethod("currentActivityThread").invoke(null);
                Object appThread = at.getClass().getMethod("getApplicationThread").invoke(at);
                token = ((IInterface) appThread).asBinder();
            } else {
                token = asBinder();
            }
            // result extras are never read for these broadcasts; none are passed back (no FDs)
            m.invoke(am, token, resultCode, data, null, false, intent.getFlags());
            Slog.d(TAG, "MultiCloneRcv ACK_EARLY " + intent.getAction());
            return true;
        } catch (Throwable t) {
            Slog.w(TAG, "MultiCloneRcv early finish failed: " + t);
            return false;
        }
    }

    // ---- 0.2.17 merge of bursts (copies of Google Play services) -------------------------

    private static final BroadcastPolicy.Coalescer sCoalescer = new BroadcastPolicy.Coalescer(BroadcastPolicy.COALESCE_WINDOW_MS);
    private static final Map<String, Object[]> sHeld = new HashMap<>();
    private static Handler sHandler;

    private static synchronized Handler handler() {
        if (sHandler == null) {
            HandlerThread t = new HandlerThread("hz-bcast-merge");
            t.start();
            sHandler = new Handler(t.getLooper());
        }
        return sHandler;
    }

    private void coalesce(IIntentReceiver r, Intent intent, int resultCode, String data, Bundle extras,
                          boolean sticky, int sendingUser) {
        final String key = System.identityHashCode(this) + "/" + intent.getAction();
        long now = SystemClock.uptimeMillis();
        BroadcastPolicy.Decision d;
        long delay;
        synchronized (sCoalescer) {
            d = sCoalescer.offer(key, now);
            if (d != BroadcastPolicy.Decision.DELIVER_NOW) {
                sHeld.put(key, new Object[]{r, intent, resultCode, data, extras, sticky, sendingUser});
                sMerged++;
            }
            delay = sCoalescer.delay(key, now);
            if ((sMerged & 63) == 1) sCoalescer.prune(now);
        }
        if (d == BroadcastPolicy.Decision.DELIVER_NOW) {
            deliver(r, intent, resultCode, data, extras, false, sticky, sendingUser);
        } else if (d == BroadcastPolicy.Decision.HOLD_AND_SCHEDULE) {
            handler().postDelayed(() -> flush(key), delay);
        }
    }

    private static void flush(String key) {
        Object[] h;
        synchronized (sCoalescer) {
            if (!sCoalescer.flush(key, SystemClock.uptimeMillis())) return;
            h = sHeld.remove(key);
        }
        if (h == null) return;
        try {
            deliver((IIntentReceiver) h[0], (Intent) h[1], (Integer) h[2], (String) h[3], (Bundle) h[4],
                    false, (Boolean) h[5], (Integer) h[6]);
        } catch (Throwable t) {
            Slog.w(TAG, "MultiCloneRcv merged delivery failed: " + t);
        }
    }
}
