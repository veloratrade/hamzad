package top.niunaijun.blackbox.fake.service;

import android.content.ComponentName;

import java.lang.reflect.Method;

import top.niunaijun.blackbox.BlackBoxCore;

/**
 * 0.2.6 round 2 (emulator GMS smoke, API 33): Nearby Sharing in a copy's Google Play services
 * calls TileService.requestListeningState(its tile), i.e. IStatusBarService
 * .requestTileServiceListeningState(ComponentName com.google.android.gms/..., user):
 * "Package com.google.android.gms does not belong to the calling uid <host>". A copy's Quick
 * Settings tile is not registered with the real system, so there is nothing to wake: the request
 * is dropped inside the copy (the same as the system does for a tile that is not added).
 * Calls about components of the host itself, and every other status bar call, are unchanged.
 */
public class IStatusBarServiceProxy extends LocalAnswerServiceProxy {
    public IStatusBarServiceProxy() {
        super("statusbar", "com.android.internal.statusbar.IStatusBarService$Stub");
    }

    @Override
    protected Object localAnswer(Method method, Object[] args) {
        String n = method.getName();
        if (!"requestTileServiceListeningState".equals(n)) return PASS;
        if (args != null) {
            for (Object a : args) {
                if (a instanceof ComponentName
                        && !BlackBoxCore.getHostPkg().equals(((ComponentName) a).getPackageName())) {
                    return null; // void
                }
            }
        }
        return PASS;
    }
}
