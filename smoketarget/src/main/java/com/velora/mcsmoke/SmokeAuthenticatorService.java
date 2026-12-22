package com.velora.mcsmoke;

import android.accounts.AbstractAccountAuthenticator;
import android.accounts.Account;
import android.accounts.AccountAuthenticatorResponse;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;

/** 0.2.10 smoke: makes com.velora.mcsmoke.account this app's own account type (AccountProbe). */
public class SmokeAuthenticatorService extends Service {
    private Authenticator authenticator;

    @Override
    public IBinder onBind(Intent intent) {
        if (authenticator == null) authenticator = new Authenticator(this);
        return authenticator.getIBinder();
    }

    static final class Authenticator extends AbstractAccountAuthenticator {
        Authenticator(Context c) { super(c); }
        @Override public Bundle editProperties(AccountAuthenticatorResponse r, String t) { return null; }
        @Override public Bundle addAccount(AccountAuthenticatorResponse r, String t, String a, String[] f, Bundle o) { return null; }
        @Override public Bundle confirmCredentials(AccountAuthenticatorResponse r, Account a, Bundle o) { return null; }
        @Override public Bundle getAuthToken(AccountAuthenticatorResponse r, Account a, String t, Bundle o) { return null; }
        @Override public String getAuthTokenLabel(String t) { return t; }
        @Override public Bundle updateCredentials(AccountAuthenticatorResponse r, Account a, String t, Bundle o) { return null; }
        @Override public Bundle hasFeatures(AccountAuthenticatorResponse r, Account a, String[] f) { return null; }
    }
}
