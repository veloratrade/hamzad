package top.niunaijun.blackbox.core.system.accounts;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

import org.junit.Test;

public class AccountsCodecTest {

    private static AccountsCodec.Record rec(String type, String name) {
        AccountsCodec.Record r = new AccountsCodec.Record(type, name);
        r.password = "pw-" + name;
        r.userData.put("uid", "42");
        r.userData.put("nullable", null);
        r.authTokens.put("session", "tok\u0641\u0627\u0631\u0633\u06cc");
        r.visibility.put("org.telegram.messenger", 1);
        r.lastAuthenticated = 1797935881761L;
        return r;
    }

    @Test
    public void roundTripKeepsEverySessionField() throws IOException {
        AccountsCodec.Record a = rec("org.telegram.messenger", "+98912");
        AccountsCodec.Record b = rec("com.example.auth", "user@example.com");
        b.password = null;
        List<AccountsCodec.Record> back = AccountsCodec.decode(AccountsCodec.encode(Arrays.asList(a, b)));
        assertEquals(2, back.size());
        AccountsCodec.Record a2 = back.get(0);
        assertEquals(a.type, a2.type);
        assertEquals(a.name, a2.name);
        assertEquals(a.password, a2.password);
        assertEquals(a.userData, a2.userData);
        assertNull(a2.userData.get("nullable"));
        assertTrue(a2.userData.containsKey("nullable"));
        assertEquals(a.authTokens, a2.authTokens);
        assertEquals(a.visibility, a2.visibility);
        assertEquals(a.lastAuthenticated, a2.lastAuthenticated);
        assertNull(back.get(1).password);
    }

    @Test
    public void emptyListRoundTrips() throws IOException {
        assertEquals(0, AccountsCodec.decode(AccountsCodec.encode(Collections.emptyList())).size());
    }

    @Test
    public void onlyTheCopysOwnAccountTypesAreKept() {
        List<AccountsCodec.Record> all = Arrays.asList(
                rec("org.telegram.messenger", "1"), rec("com.google", "x@gmail.com"), rec("org.telegram.messenger", "2"));
        List<AccountsCodec.Record> own = AccountsCodec.owned(all, new HashSet<>(Collections.singletonList("org.telegram.messenger")));
        assertEquals(2, own.size());
        assertEquals("1", own.get(0).name);
        assertEquals(0, AccountsCodec.owned(all, Collections.emptySet()).size());
        assertEquals(0, AccountsCodec.owned(null, Collections.singleton("x")).size());
    }

    @Test
    public void damagedBlobsAreRejected() throws IOException {
        byte[] good = AccountsCodec.encode(Collections.singletonList(rec("t", "n")));
        expectBad(new byte[]{1, 2, 3});
        expectBad(Arrays.copyOf(good, good.length - 3));
        byte[] trailing = Arrays.copyOf(good, good.length + 1);
        expectBad(trailing);
        byte[] wrongMagic = good.clone();
        wrongMagic[0] ^= 1;
        expectBad(wrongMagic);
        expectBad(null);
    }

    private static void expectBad(byte[] b) {
        try {
            AccountsCodec.decode(b);
            fail("accepted a damaged blob");
        } catch (IOException expected) {
        }
    }
}
