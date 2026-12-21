package top.niunaijun.blackbox.fake.service;

import java.lang.reflect.Method;

/**
 * 0.2.6 round 2 (emulator GMS smoke, API 33-37): Google Play services in a copy asked
 * SafetyCenterManager.isSafetyCenterEnabled(), which needs READ_SAFETY_CENTER_STATUS (granted to
 * the real, privileged GMS only): SecurityException, FATAL in the copy's GMS
 * (PersistentIntentOperationChimeraService). A copy is not a privileged app: Safety Center is
 * reported as disabled, so GMS skips its Safety Center sources, exactly as on a phone without it.
 */
public class ISafetyCenterManagerProxy extends LocalAnswerServiceProxy {
    public ISafetyCenterManagerProxy() {
        super("safety_center", "android.safetycenter.ISafetyCenterManager$Stub");
    }

    @Override
    protected Object localAnswer(Method method, Object[] args) {
        if ("isSafetyCenterEnabled".equals(method.getName())) return Boolean.FALSE;
        return PASS;
    }
}
