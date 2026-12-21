package top.niunaijun.blackbox.utils;

import android.content.pm.ApplicationInfo;
import android.content.pm.ProviderInfo;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 0.2.5: providers of the phone's own system apps that a copy must reach for real.
 *
 * Inside a copy every authority that is not a known one was looked up only among the copy's
 * packages; "downloads" (DownloadManager), "com.android.externalstorage.documents",
 * "com.android.providers.media.documents", "com.android.providers.downloads.documents" (files
 * picked with GET_CONTENT / OPEN_DOCUMENT / the photo picker) and similar resolved to nothing,
 * so DownloadManager.enqueue failed ("Unknown URL content://downloads/...") and a picked or
 * shared file could not be opened (owner: nothing downloads or sends inside copies).
 * A provider of a system app that is not installed inside the engine now goes to the phone,
 * through the same wrapper as other real providers (host identity for the caller).
 */
public final class SystemProviders {
    private SystemProviders() {}

    /** Always real: document/download/media providers of the phone. */
    public static final Set<String> KNOWN_AUTHORITIES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "downloads",
            "com.android.externalstorage.documents",
            "com.android.providers.media.documents",
            "com.android.providers.downloads.documents",
            "com.google.android.providers.media.photopicker",
            "com.android.providers.media.photopicker",
            "media_documents")));

    public static boolean isPhoneSystemProvider(ProviderInfo info) {
        if (info == null) return false;
        try {
            if (info.authority != null) {
                for (String a : info.authority.split(";")) {
                    if (KNOWN_AUTHORITIES.contains(a)) return true;
                }
            }
            ApplicationInfo ai = info.applicationInfo;
            boolean system = ai != null && (ai.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
            if (!system) return false;
            String pkg = info.packageName;
            if (pkg == null) return false;
            // A system app the user also put into this copy's slot (e.g. Google Play services)
            // keeps its providers inside the copy.
            return !top.niunaijun.blackbox.BlackBoxCore.get().isInstalled(pkg,
                    top.niunaijun.blackbox.app.BActivityThread.getUserId());
        } catch (Throwable t) {
            return false;
        }
    }
}
