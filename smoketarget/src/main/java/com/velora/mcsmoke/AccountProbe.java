package com.velora.mcsmoke;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.content.Context;
import android.os.Bundle;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;

/**
 * 0.2.10 smoke (account backup): this app's own AccountManager account inside a copy.
 * With the marker file "acct-add" (written by the host's FullRestoreSmokeActivity) the copy adds
 * one account of its own type with a password and a random user-data token, and keeps the token
 * in its files ("acct-expected", restored with the copy's data). Every start reports
 *   acct=<n>:<name>  acctPw=ok|missing|ERR  acctTok=ok|missing|differs|none
 * A copy restored from a backup must report acct=1:smoke@hamzad acctPw=ok acctTok=ok.
 */
final class AccountProbe {
    static final String TYPE = "com.velora.mcsmoke.account";
    static final String NAME = "smoke@hamzad";
    static final String PASSWORD = "pw-smoke-1";
    static final String TOKEN_KEY = "smoke_token";

    private AccountProbe() {}

    static String run(Context c) {
        StringBuilder sb = new StringBuilder();
        try {
            AccountManager am = AccountManager.get(c);
            File add = new File(c.getFilesDir(), "acct-add");
            File expected = new File(c.getFilesDir(), "acct-expected");
            if (add.exists()) {
                add.delete();
                String tok = UUID.randomUUID().toString();
                Bundle data = new Bundle();
                data.putString(TOKEN_KEY, tok);
                boolean ok = am.addAccountExplicitly(new Account(NAME, TYPE), PASSWORD, data);
                Files.write(expected.toPath(), tok.getBytes(StandardCharsets.UTF_8));
                sb.append(" acctAdded=").append(ok);
            }
            Account[] list = am.getAccountsByType(TYPE);
            sb.append(" acct=").append(list.length);
            Account mine = null;
            for (Account a : list) if (NAME.equals(a.name)) mine = a;
            if (mine != null) sb.append(':').append(mine.name);
            String pw = mine == null ? null : am.getPassword(mine);
            sb.append(" acctPw=").append(pw == null ? "missing" : PASSWORD.equals(pw) ? "ok" : "differs");
            String want = expected.exists() ? new String(Files.readAllBytes(expected.toPath()), StandardCharsets.UTF_8) : null;
            String got = mine == null ? null : am.getUserData(mine, TOKEN_KEY);
            sb.append(" acctTok=").append(want == null ? "none" : got == null ? "missing" : want.equals(got) ? "ok" : "differs");
        } catch (Throwable t) {
            sb.append(" acct=ERR:").append(t.getClass().getSimpleName());
        }
        return sb.toString();
    }
}
