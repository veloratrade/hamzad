package top.niunaijun.blackbox.utils;

import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ProviderInfo;
import android.net.Uri;
import android.os.Parcelable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.provider.FileProviderHandler;

/**
 * 0.2.5: content URIs that leave a copy for a real app (share, open with, chooser).
 *
 * A copy's FileProvider (e.g. "com.example.fileprovider") exists only inside the engine; the
 * phone's apps cannot open its URIs, so "send"/"share" from a copy delivered nothing (owner
 * report). Before an activity intent goes to the phone, every content URI of the copy's own
 * providers (in getData(), EXTRA_STREAM, ClipData, and the EXTRA_INTENT / EXTRA_INITIAL_INTENTS
 * of a chooser) is converted to the host's FileProvider URI for the same file, and read (and,
 * when asked, write) permission is granted on it. URIs of other providers are left alone.
 */
public final class OutgoingUris {
    private OutgoingUris() {}

    public interface Converter {
        /** Converted URI, or null to keep [uri]. */
        Uri convert(Uri uri);
    }

    /** Returns how many URIs were converted. Never throws. */
    public static int rewrite(Intent intent) {
        try {
            final Context ctx = BActivityThread.getApplication();
            final Set<String> own = ownAuthorities();
            if (ctx == null || own.isEmpty()) return 0;
            return rewrite(intent, uri -> {
                if (uri == null || !"content".equals(uri.getScheme()) || !own.contains(uri.getAuthority())) return null;
                try {
                    return FileProviderHandler.convertFileUri(ctx, uri);
                } catch (Throwable t) {
                    return null;
                }
            }, 0);
        } catch (Throwable t) {
            Slog.w("OutgoingUris", "rewrite failed: " + t);
            return 0;
        }
    }

    static Set<String> ownAuthorities() {
        Set<String> out = new HashSet<>();
        try {
            List<ProviderInfo> providers = BActivityThread.getProviders();
            if (providers != null) {
                for (ProviderInfo p : providers) {
                    if (p != null && p.authority != null) {
                        for (String a : p.authority.split(";")) out.add(a);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    @SuppressWarnings("deprecation")
    public static int rewrite(Intent intent, Converter c, int depth) {
        if (intent == null || depth > 3) return 0;
        int n = 0;
        Uri data = intent.getData();
        Uri d2 = c.convert(data);
        if (d2 != null) {
            intent.setDataAndType(d2, intent.getType());
            n++;
        }
        try {
            Parcelable stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream instanceof Uri) {
                Uri s2 = c.convert((Uri) stream);
                if (s2 != null) {
                    intent.putExtra(Intent.EXTRA_STREAM, s2);
                    n++;
                }
            } else {
                ArrayList<Parcelable> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (list != null) {
                    ArrayList<Uri> out = new ArrayList<>();
                    boolean changed = false;
                    for (Parcelable p : list) {
                        Uri u = p instanceof Uri ? (Uri) p : null;
                        Uri u2 = c.convert(u);
                        if (u2 != null) { changed = true; n++; out.add(u2); } else if (u != null) out.add(u);
                    }
                    if (changed) intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, out);
                }
            }
        } catch (Throwable ignored) {
        }
        ClipData clip = intent.getClipData();
        if (clip != null) {
            ClipData rebuilt = null;
            for (int i = 0; i < clip.getItemCount(); i++) {
                ClipData.Item item = clip.getItemAt(i);
                Uri u2 = c.convert(item.getUri());
                if (u2 != null) n++;
                ClipData.Item ni = u2 != null ? new ClipData.Item(item.getText(), item.getHtmlText(), item.getIntent(), u2) : item;
                if (rebuilt == null) rebuilt = new ClipData(clip.getDescription(), ni); else rebuilt.addItem(ni);
            }
            if (rebuilt != null) intent.setClipData(rebuilt);
        }
        try {
            Parcelable inner = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (inner instanceof Intent) {
                int k = rewrite((Intent) inner, c, depth + 1);
                if (k > 0) { intent.putExtra(Intent.EXTRA_INTENT, (Intent) inner); n += k; }
            }
            Parcelable[] initial = intent.getParcelableArrayExtra(Intent.EXTRA_INITIAL_INTENTS);
            if (initial != null) {
                for (Parcelable p : initial) if (p instanceof Intent) n += rewrite((Intent) p, c, depth + 1);
            }
        } catch (Throwable ignored) {
        }
        if (n > 0) {
            int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION;
            if ((intent.getFlags() & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0) flags |= Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
            intent.addFlags(flags);
        }
        return n;
    }
}
