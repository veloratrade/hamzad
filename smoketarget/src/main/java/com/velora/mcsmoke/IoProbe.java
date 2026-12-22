package com.velora.mcsmoke;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 0.2.5 smoke (owner: "inside copies nothing downloads and nothing can be sent"). Inside the
 * copy: DownloadManager download to the public Download folder, HttpURLConnection download to
 * the public Download folder, a MediaStore insert + read back, and ACTION_SEND of a file of the
 * app's own FileProvider to a real (host-side) activity that reads it (logs SHARE_READ).
 * One line: "IO dm=... http=... media=... share=..." (OK:<bytes> or ERR:<reason>).
 * 0.2.10: the download URL can be given (emulator smoke: a local file server on the CI host
 * reached through `adb reverse`, no internet), and before the IO line one line per method:
 * "IOFILE m=<method> name=<file name> res=<OK:bytes|ERR:...> seen=<path the copy saw>"; the
 * smoke then looks each name up in the phone's real /sdcard/Download.
 */
final class IoProbe {
    private static final String TAG = "MCSMOKE";
    static final String URL_SMALL = "https://www.google.com/robots.txt";
    static final ComponentName SINK = new ComponentName("com.velora.multiclone", "com.velora.multiclone.ShareSinkActivity");

    static void start(Activity a) {
        start(a, null);
    }

    /** url: what DownloadManager and HttpURLConnection fetch; null or empty = URL_SMALL. */
    static void start(Activity a, String url) {
        final String u = url == null || url.trim().isEmpty() ? URL_SMALL : url.trim();
        new Thread(() -> run(a, u), "mcsmoke-io").start();
    }

    private static void run(Activity a, String url) {
        String stamp = String.valueOf(System.currentTimeMillis());
        String dmName = "mcsmoke-dm-" + stamp + ".txt";
        String httpName = "mcsmoke-http-" + stamp + ".txt";
        String mediaName = "mcsmoke-media-" + stamp + ".txt";
        String pdfName = "mcsmoke-doc-" + stamp + ".pdf";
        String apkName = "mcsmoke-pkg-" + stamp + ".apk";
        String dm = safe(() -> downloadManager(a, stamp, url));
        file("DownloadManager", dmName, dm, DM_LOCAL[0]);
        String http = safe(() -> http(stamp, url));
        file("HttpURLConnection", httpName, http, SEEN[0]);
        String media = safe(() -> media(a, mediaName, "text/plain", false));
        file("MediaStore.txt", mediaName, media, SEEN[0]);
        // non-media files the way a browser / app saves them: MediaStore.Downloads insert with
        // IS_PENDING (pdf) and a plain insert of an .apk
        String pdf = safe(() -> media(a, pdfName, "application/pdf", true));
        file("MediaStore.pdf", pdfName, pdf, SEEN[0]);
        String apk = safe(() -> media(a, apkName, "application/vnd.android.package-archive", false));
        file("MediaStore.apk", apkName, apk, SEEN[0]);
        String share = safe(() -> share(a, stamp));
        // file names the smoke looks up in the phone's real /sdcard/Download
        String files = "mcsmoke-dm-" + stamp + ".txt,mcsmoke-http-" + stamp + ".txt,mcsmoke-media-" + stamp
                + ".txt,mcsmoke-doc-" + stamp + ".pdf,mcsmoke-pkg-" + stamp + ".apk";
        Log.i(TAG, "IO dm=" + dm + " http=" + http + " media=" + media + " pdf=" + pdf + " apk=" + apk
                + " share=" + share + " files=" + files
                + " dlDir=" + Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).getAbsolutePath()
                + " dmLocal=" + DM_LOCAL[0] + " url=" + url);
    }

    static final String[] DM_LOCAL = {"none"};
    /** Path the copy saw for the last HttpURLConnection / MediaStore file (before each step: none). */
    static final String[] SEEN = {"none"};

    private static void file(String method, String name, String result, String seen) {
        Log.i(TAG, "IOFILE m=" + method + " name=" + name + " res=" + result
                + " seen=" + String.valueOf(seen).replace(' ', '_'));
        SEEN[0] = "none";
    }

    interface Step { String run() throws Exception; }

    private static String safe(Step s) {
        try {
            return s.run();
        } catch (Throwable t) {
            String m = String.valueOf(t.getMessage()).replace(' ', '_');
            if (m.length() > 120) m = m.substring(0, 120);
            return "ERR:" + t.getClass().getSimpleName() + ":" + m;
        }
    }

    private static String downloadManager(Context c, String stamp, String url) throws Exception {
        DownloadManager dmgr = (DownloadManager) c.getSystemService(Context.DOWNLOAD_SERVICE);
        String name = "mcsmoke-dm-" + stamp + ".txt";
        DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url))
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_HIDDEN);
        long id = dmgr.enqueue(r);
        long until = SystemClock.elapsedRealtime() + 90_000;
        while (SystemClock.elapsedRealtime() < until) {
            try (Cursor cur = dmgr.query(new DownloadManager.Query().setFilterById(id))) {
                if (cur != null && cur.moveToFirst()) {
                    int st = cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                    int li = cur.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI);
                    if (li >= 0 && cur.getString(li) != null) DM_LOCAL[0] = cur.getString(li).replace(' ', '_');
                    if (st == DownloadManager.STATUS_SUCCESSFUL) {
                        Uri local = dmgr.getUriForDownloadedFile(id);
                        long n = local != null ? count(c.getContentResolver(), local) : -1;
                        if (n <= 0) {
                            File f = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), name);
                            n = f.length();
                        }
                        return n > 0 ? "OK:" + n : "ERR:empty";
                    }
                    if (st == DownloadManager.STATUS_FAILED) {
                        return "ERR:failed_reason_" + cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON));
                    }
                } else {
                    return "ERR:no_row";
                }
            }
            SystemClock.sleep(1000);
        }
        return "ERR:timeout";
    }

    private static String http(String stamp, String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(20_000);
        conn.setReadTimeout(20_000);
        File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        File out = new File(dir, "mcsmoke-http-" + stamp + ".txt");
        SEEN[0] = out.getAbsolutePath();
        long n = 0;
        try (InputStream in = conn.getInputStream(); OutputStream os = new FileOutputStream(out)) {
            byte[] buf = new byte[8192];
            int k;
            while ((k = in.read(buf)) > 0) { os.write(buf, 0, k); n += k; }
        } finally {
            conn.disconnect();
        }
        long back = out.length();
        return back > 0 && back == n ? "OK:" + back : "ERR:written_" + n + "_read_" + back;
    }

    private static String media(Context c, String name, String mime, boolean pending) throws Exception {
        ContentResolver cr = c.getContentResolver();
        Uri collection = Build.VERSION.SDK_INT >= 29
                ? MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                : MediaStore.Files.getContentUri("external");
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        if (Build.VERSION.SDK_INT >= 29) {
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            if (pending) v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        }
        Uri item = cr.insert(collection, v);
        if (item == null) return "ERR:insert_null";
        SEEN[0] = item.toString();
        byte[] data = ("hamzad " + name).getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = cr.openOutputStream(item)) {
            if (os == null) return "ERR:no_stream";
            os.write(data);
        }
        if (pending && Build.VERSION.SDK_INT >= 29) {
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (cr.update(item, done, null, null) != 1) return "ERR:unpend";
        }
        long n = count(cr, item);
        // the file path MediaStore gives the copy for the item (info for the smoke line)
        try (Cursor q = cr.query(item, new String[]{MediaStore.MediaColumns.DATA}, null, null, null)) {
            if (q != null && q.moveToFirst() && q.getString(0) != null) SEEN[0] = q.getString(0);
        } catch (Throwable ignored) {
        }
        return n == data.length ? "OK:" + n : "ERR:read_" + n;
    }

    private static String share(Activity a, String stamp) throws Exception {
        File dir = new File(a.getFilesDir(), "share");
        dir.mkdirs();
        File f = new File(dir, "mcsmoke-share-" + stamp + ".txt");
        byte[] data = ("hamzad share " + stamp).getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream os = new FileOutputStream(f)) { os.write(data); }
        Uri uri = FileProvider.getUriForFile(a, a.getPackageName() + ".files", f);
        Intent send = new Intent(Intent.ACTION_SEND)
                .setComponent(SINK)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra("expect", data.length)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        send.setClipData(ClipData.newRawUri("share", uri));
        a.runOnUiThread(() -> {
            try {
                a.startActivity(send);
            } catch (Throwable t) {
                Log.i(TAG, "SHARE_READ ERR send " + t);
            }
        });
        return "SENT:" + data.length + ":" + uri.getAuthority();
    }

    static long count(ContentResolver cr, Uri u) throws Exception {
        try (InputStream in = cr.openInputStream(u)) {
            if (in == null) return -1;
            long n = 0;
            byte[] buf = new byte[8192];
            int k;
            while ((k = in.read(buf)) > 0) n += k;
            return n;
        }
    }
}
