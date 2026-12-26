package top.niunaijun.blackbox.utils;

/**
 * 0.2.11 (GMS smoke API 36 on PR #11 head e54e777, "upgrade gms30s FAIL": every Google Play services
 * process of the copy died): Play services in a copy calls IUserManager.getUserInfo(userId). On the
 * phone it is privileged; inside a copy it runs as the host (an ordinary app) and the system refuses
 * with "SecurityException: You either need MANAGE_USERS, CREATE_USERS, or QUERY_USERS permission to:
 * query user", which Play services does not catch (FATAL in GmsIntentOperationChimeraService).
 * The real call is still made first; only that refusal is answered locally with a plain full,
 * primary, admin, main user of the requested id (what the copy's single user is). Pure parts here.
 */
public final class UserQueryFallback {
    public static final int FLAG_PRIMARY = 0x00000001;
    public static final int FLAG_ADMIN = 0x00000002;
    public static final int FLAG_FULL = 0x00000400;
    public static final int FLAG_MAIN = 0x00004000;

    private UserQueryFallback() {
    }

    /** True for the system's "no permission to query users" refusal (and only for that). */
    public static boolean isQueryUsersRefusal(Throwable t) {
        if (!(t instanceof SecurityException)) return false;
        String m = t.getMessage();
        if (m == null) return false;
        return m.contains("QUERY_USERS") || m.contains("MANAGE_USERS") || m.contains("CREATE_USERS");
    }

    /** Flags of the stand-in user: full + primary + admin, and main from Android 14 (API 34). */
    public static int flags(int sdkInt) {
        int f = FLAG_PRIMARY | FLAG_ADMIN | FLAG_FULL;
        if (sdkInt >= 34) f |= FLAG_MAIN;
        return f;
    }

    /** Answer for a refused isMainUser(): the stand-in user carries FLAG_MAIN (see {@link #flags}). */
    public static boolean isMainUser(int sdkInt) {
        return (flags(sdkInt) & FLAG_MAIN) != 0;
    }

    /** The user id the call asked about (its first int argument), else [fallback]. */
    public static int requestedUser(Object[] args, int fallback) {
        if (args != null) {
            for (Object a : args) if (a instanceof Integer) return (Integer) a;
        }
        return fallback;
    }
}
