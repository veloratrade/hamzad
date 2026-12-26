package top.niunaijun.blackbox.fake.service;

import android.content.Context;
import android.os.Bundle;

import java.lang.reflect.Method;
import java.util.ArrayList;

import black.android.content.pm.BRUserInfo;
import black.android.os.BRIUserManagerStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.UserQueryFallback;


public class IUserManagerProxy extends BinderInvocationStub {
    public IUserManagerProxy() {
        super(BRServiceManager.get().getService(Context.USER_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRIUserManagerStub.get().asInterface(BRServiceManager.get().getService(Context.USER_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.USER_SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @ProxyMethod("getApplicationRestrictions")
    public static class GetApplicationRestrictions extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // Privacy-first: never delegate per-app restrictions to the host.
            // Sandboxed apps normally do not have enterprise restrictions, and
            // Chromium-based browsers crash if the framework throws here.
            return new Bundle();
        }
    }

    @ProxyMethod("getApplicationRestrictionsForUser")
    public static class GetApplicationRestrictionsForUser extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // Android 14+/16 paths may call the "*ForUser" variant directly.
            // Return an empty bundle rather than leaking host policy state or
            // surfacing a SecurityException for the sandbox package/uid pair.
            return new Bundle();
        }
    }

    @ProxyMethod("getProfileParent")
    public static class GetProfileParent extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object blackBox = BRUserInfo.get()._new(BActivityThread.getUserId(), "BlackBox", BRUserInfo.get().FLAG_PRIMARY());
            return blackBox;
        }
    }

    @ProxyMethod("getProfileIds")
    public static class GetProfileIds extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            // UserManager.getUserProfiles() reaches this binder method on Android 13+.
            // Do not delegate a virtual user ID to the host UserManagerService: its
            // cross-user permission check rejects the sandbox caller and can crash
            // Chromium browsers during first-run. BlackBox has no host-profile
            // relationship for virtual users, so expose only this guest's own ID.
            int virtualUserId = BActivityThread.getUserId();
            int requestedUserId = args != null && args.length > 0 && args[0] instanceof Integer
                    ? (Integer) args[0] : virtualUserId;
            return requestedUserId == virtualUserId ? new int[]{virtualUserId} : new int[0];
        }
    }

    @ProxyMethod("getUsers")
    public static class getUsers extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return new ArrayList<>();
        }
    }

    /** 0.2.11: see {@link UserQueryFallback} (Play services in a copy, "query user" refusal). */
    @ProxyMethod("getUserInfo")
    public static class GetUserInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(who, args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                if (!UserQueryFallback.isQueryUsersRefusal(cause)) throw cause;
                int id = UserQueryFallback.requestedUser(args, 0);
                Slog.w("IUserManagerProxy", "getUserInfo(" + id + ") refused to the copy; local stand-in");
                return BRUserInfo.get()._new(id, "Owner", UserQueryFallback.flags(android.os.Build.VERSION.SDK_INT));
            }
        }
    }

    /**
     * GMS smoke API 37 (run 51926238844, Play services 26.11.36): com.google.android.gms.persistent
     * calls UserManager.isMainUser() (IUserManager.isMainUser, API 34+) on a highpool thread; in a
     * copy it runs as the host and the system refuses with "You either need MANAGE_USERS,
     * CREATE_USERS, or QUERY_USERS permission to: query user", uncaught -> FATAL, crash loop
     * (soak fatal=14, crashloopBackoffs=7). Same answer as getUserInfo's stand-in: the copy's single
     * user is the main user. The real call is still made first; only that refusal is answered.
     */
    @ProxyMethod("isMainUser")
    public static class IsMainUser extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(who, args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                if (!UserQueryFallback.isQueryUsersRefusal(cause)) throw cause;
                Slog.w("IUserManagerProxy", "isMainUser(" + UserQueryFallback.requestedUser(args, 0)
                        + ") refused to the copy; local stand-in");
                return UserQueryFallback.isMainUser(android.os.Build.VERSION.SDK_INT);
            }
        }
    }
}
