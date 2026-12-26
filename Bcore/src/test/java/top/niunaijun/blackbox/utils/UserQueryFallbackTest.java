package top.niunaijun.blackbox.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** UserQueryFallback: only the QUERY_USERS refusal is answered locally. */
public class UserQueryFallbackTest {
    @Test
    public void refusalTable() {
        Object[][] t = {
                // throwable, expected
                {new SecurityException("You either need MANAGE_USERS, CREATE_USERS, or QUERY_USERS permission to: query user"), true},
                {new SecurityException("You need MANAGE_USERS permission to: query user"), true},
                {new SecurityException("Calling uid: 10001 doesn't match source uid: 10236"), false},
                {new SecurityException((String) null), false},
                {new IllegalStateException("QUERY_USERS"), false},
                {new RuntimeException(new SecurityException("QUERY_USERS")), false},
                {null, false},
        };
        for (Object[] r : t) {
            assertEquals(String.valueOf(r[0]), r[1], UserQueryFallback.isQueryUsersRefusal((Throwable) r[0]));
        }
    }

    @Test
    public void flagsTable() {
        int base = UserQueryFallback.FLAG_PRIMARY | UserQueryFallback.FLAG_ADMIN | UserQueryFallback.FLAG_FULL;
        int[][] t = {
                // sdk, expected
                {31, base},
                {33, base},
                {34, base | UserQueryFallback.FLAG_MAIN},
                {36, base | UserQueryFallback.FLAG_MAIN},
        };
        for (int[] r : t) assertEquals("sdk " + r[0], r[1], UserQueryFallback.flags(r[0]));
    }

    @Test
    public void requestedUserTable() {
        Object[][] t = {
                // args, fallback, expected
                {new Object[]{0}, 5, 0},
                {new Object[]{10}, 5, 10},
                {new Object[]{"x", 3}, 5, 3},
                {new Object[]{}, 5, 5},
                {null, 7, 7},
        };
        for (Object[] r : t) {
            assertEquals(java.util.Arrays.deepToString((Object[]) r[0]), r[2], UserQueryFallback.requestedUser((Object[]) r[0], (Integer) r[1]));
        }
    }

    @Test
    public void refusedIsMainUserAnswersLikeTheStandInFlags() {
        // API 37 GMS 26.11 calls isMainUser in gms.persistent; the stand-in user is main from API 34.
        assertTrue(UserQueryFallback.isMainUser(37));
        assertTrue(UserQueryFallback.isMainUser(34));
        assertFalse(UserQueryFallback.isMainUser(33));
    }
}
