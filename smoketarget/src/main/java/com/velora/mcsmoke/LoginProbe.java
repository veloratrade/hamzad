package com.velora.mcsmoke;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;

/**
 * 0.2.22 delete-data-wipe smoke: a fake "signed-in mail account" inside a copy, the way an app
 * like a mail client keeps its login: SharedPreferences (token + address), a SQLite row, a
 * session file. With the marker file "login-add" (written by the host's DeleteWipeSmokeActivity)
 * the copy creates them once. Every start reports
 *   login=prefs:<token8|none>,db:<rows|none|ERR>,file:<token8|none>
 * A copy that was deleted and cloned again must report login=prefs:none,db:none,file:none.
 */
final class LoginProbe {
    private LoginProbe() {}

    static String run(Context c) {
        StringBuilder sb = new StringBuilder(" login=");
        try {
            File add = new File(c.getFilesDir(), "login-add");
            if (add.exists()) {
                add.delete();
                String tok = UUID.randomUUID().toString();
                c.getSharedPreferences("mail_login", Context.MODE_PRIVATE).edit()
                        .putString("token", tok).putString("email", "smoke@mail.test").commit();
                SQLiteDatabase db = c.openOrCreateDatabase("mail.db", Context.MODE_PRIVATE, null);
                try {
                    db.execSQL("CREATE TABLE IF NOT EXISTS acct(email TEXT, token TEXT)");
                    db.execSQL("INSERT INTO acct VALUES(?, ?)", new Object[]{"smoke@mail.test", tok});
                } finally {
                    db.close();
                }
                Files.write(new File(c.getFilesDir(), "session.txt").toPath(), tok.getBytes(StandardCharsets.UTF_8));
                sb.insert(0, " loginAdded=true");
            }
            SharedPreferences p = c.getSharedPreferences("mail_login", Context.MODE_PRIVATE);
            String pt = p.getString("token", null);
            sb.append("prefs:").append(pt == null ? "none" : pt.substring(0, 8));
            sb.append(",db:");
            if (!c.getDatabasePath("mail.db").exists()) {
                sb.append("none");
            } else {
                try (SQLiteDatabase db = c.openOrCreateDatabase("mail.db", Context.MODE_PRIVATE, null);
                     Cursor cur = db.rawQuery("SELECT count(*) FROM acct", null)) {
                    sb.append(cur.moveToFirst() ? cur.getInt(0) : 0);
                } catch (Throwable t) {
                    sb.append("ERR");
                }
            }
            File f = new File(c.getFilesDir(), "session.txt");
            String ft = f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : null;
            sb.append(",file:").append(ft == null ? "none" : ft.substring(0, Math.min(8, ft.length())));
        } catch (Throwable t) {
            sb.append("ERR:").append(t.getClass().getSimpleName());
        }
        return sb.toString();
    }
}
