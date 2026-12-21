package top.niunaijun.blackbox.fake.service;

import java.lang.reflect.Method;

import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Slog;

/**
 * 0.2.6 round 3 (CI run 50914963812, API 34: FATAL "SecurityException: No
 * android.permission.TETHER_PRIVILEGED or android.permission.WRITE_SETTINGS permission" in
 * Google Play services of a copy, at ConnectivityManager.isTetheringSupported ->
 * TetheringManager.throwIfPermissionFailure, from TetherListenerChimeraService.onDestroy; the
 * network stack logged "Bad call made by uid 1073. Package com.google.android.gms does not
 * belong to uid <host>"). The tethering service checks the caller's package against the host
 * uid and then a privilege only the phone's real GMS holds. A copy cannot tether: every call
 * that answers through a result listener is answered here with TETHER_ERROR_UNSUPPORTED (the
 * app then sees "tethering not supported", no exception); every other call names the host
 * package instead of the copy's.
 */
public class ITetheringConnectorProxy extends LocalAnswerServiceProxy {
    private static final String TAG = "ITetheringConnector";
    /** TetheringManager.TETHER_ERROR_UNSUPPORTED */
    static final int TETHER_ERROR_UNSUPPORTED = 3;

    public ITetheringConnectorProxy() {
        super("tethering", "android.net.ITetheringConnector$Stub");
    }

    @Override
    protected Object localAnswer(Method method, Object[] args) {
        Object listener = args == null || args.length == 0 ? null : args[args.length - 1];
        if (listener != null && answerUnsupported(listener)) {
            Slog.w(TAG, "tethering." + method.getName() + " of a copy answered: unsupported");
            return null; // oneway, void
        }
        MethodParameterUtils.replaceAllAppPkg(args);
        return PASS;
    }

    /** Calls listener.onResult(TETHER_ERROR_UNSUPPORTED) when it is an IIntResultListener. */
    static boolean answerUnsupported(Object listener) {
        try {
            Method m = listener.getClass().getMethod("onResult", int.class);
            m.invoke(listener, TETHER_ERROR_UNSUPPORTED);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
