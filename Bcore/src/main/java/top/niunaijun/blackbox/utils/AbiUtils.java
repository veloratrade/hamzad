package top.niunaijun.blackbox.utils;

import java.io.File;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import top.niunaijun.blackbox.BlackBoxCore;


public class AbiUtils {
    private final Set<String> mLibs = new HashSet<>();
    private boolean mHasNativeLibraries;
    private boolean mScanFailed;
    private static final int MAX_CACHED_APK_SCANS = 128;
    private static final Object sCacheLock = new Object();
    private static final Map<File, CacheEntry> sAbiUtilsMap = new LinkedHashMap<File, CacheEntry>(
            16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<File, CacheEntry> eldest) {
            return size() > MAX_CACHED_APK_SCANS;
        }
    };

    private static final class CacheEntry {
        final long length;
        final long lastModified;
        final AbiUtils scan;

        CacheEntry(long length, long lastModified, AbiUtils scan) {
            this.length = length;
            this.lastModified = lastModified;
            this.scan = scan;
        }

        boolean matches(File file) {
            return length == file.length() && lastModified == file.lastModified();
        }
    }

    public static boolean isSupport(File apkFile) {
        return isSupportPackage(apkFile, null, BlackBoxCore.is64Bit());
    }

    static boolean isSupport(File apkFile, boolean hostIs64Bit) {
        return isSupportPackage(apkFile, null, hostIs64Bit);
    }

    /** ABIs an ARM host process of that bitness runs (the shipped release is ARM-only). */
    static final String[] ARM64_ABIS = {"arm64-v8a"};
    static final String[] ARM32_ABIS = {"armeabi-v7a", "armeabi"};

    /**
     * Whether the engine process can load [baseApk]'s native code: any of its ABIs must be one
     * the device runs at the engine's bitness (Build.SUPPORTED_64/32_BIT_ABIS). On ARM phones
     * that is exactly arm64-v8a / armeabi(-v7a) as before; on x86_64 devices (emulators) it adds
     * x86_64 / x86, which 0.2.2 and older wrongly rejected as "32-bit" (e.g. the emulator's
     * Google Play services).
     */
    public static boolean isSupportPackage(File baseApk, String[] splitApkPaths) {
        boolean is64 = BlackBoxCore.is64Bit();
        return isSupportPackage(baseApk, splitApkPaths, hostAbis(is64,
                is64 ? android.os.Build.SUPPORTED_64_BIT_ABIS : android.os.Build.SUPPORTED_32_BIT_ABIS));
    }

    /** The device's ABIs for the engine's bitness; the ARM table when the platform gives none. */
    static String[] hostAbis(boolean hostIs64Bit, String[] deviceAbis) {
        if (deviceAbis != null && deviceAbis.length > 0) return deviceAbis;
        return hostIs64Bit ? ARM64_ABIS : ARM32_ABIS;
    }

    static boolean isSupportPackage(File baseApk, String[] splitApkPaths,
                                    boolean hostIs64Bit) {
        return isSupportPackage(baseApk, splitApkPaths, hostIs64Bit ? ARM64_ABIS : ARM32_ABIS);
    }

    static boolean isSupportPackage(File baseApk, String[] splitApkPaths, String[] hostAbis) {
        if (baseApk == null) {
            return false;
        }

        Set<String> packageAbis = new HashSet<>();
        boolean hasNativeLibraries = false;
        AbiUtils baseScan = getCachedScan(baseApk);
        if (baseScan == null || baseScan.mScanFailed) {
            return false;
        }
        hasNativeLibraries |= baseScan.mHasNativeLibraries;
        packageAbis.addAll(baseScan.mLibs);

        if (splitApkPaths != null) {
            for (String splitApkPath : splitApkPaths) {
                if (splitApkPath == null || splitApkPath.trim().isEmpty()) {
                    continue;
                }
                AbiUtils splitScan = getCachedScan(new File(splitApkPath));
                if (splitScan == null || splitScan.mScanFailed) {
                    return false;
                }
                hasNativeLibraries |= splitScan.mHasNativeLibraries;
                packageAbis.addAll(splitScan.mLibs);
            }
        }

        if (!hasNativeLibraries) {
            return true;
        }
        for (String abi : hostAbis) {
            if (abi != null && packageAbis.contains(abi)) {
                return true;
            }
        }
        return false;
    }

    private static AbiUtils getCachedScan(File apkFile) {
        if (apkFile == null) {
            return null;
        }
        File cacheKey = apkFile.getAbsoluteFile();
        synchronized (sCacheLock) {
            CacheEntry cached = sAbiUtilsMap.get(cacheKey);
            if (cached != null && cached.matches(apkFile)) {
                return cached.scan;
            }

            long lengthBeforeScan = apkFile.length();
            long modifiedBeforeScan = apkFile.lastModified();
            AbiUtils scan = new AbiUtils(apkFile);
            if (lengthBeforeScan == apkFile.length()
                    && modifiedBeforeScan == apkFile.lastModified()) {
                sAbiUtilsMap.put(cacheKey,
                        new CacheEntry(apkFile.length(), apkFile.lastModified(), scan));
            } else {
                // The APK changed while it was inspected. Use this result once, but do not
                // let it become a stale cache entry for the new contents.
                sAbiUtilsMap.remove(cacheKey);
            }
            return scan;
        }
    }

    public AbiUtils(File apkFile) {
        ZipFile zipFile = null;
        try {
            zipFile = new ZipFile(apkFile);
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                ZipEntry zipEntry = entries.nextElement();
                String name = zipEntry.getName();
                if (zipEntry.isDirectory() || !name.startsWith("lib/") || !name.endsWith(".so")) {
                    continue;
                }
                mHasNativeLibraries = true;
                int slash = name.indexOf('/', 4);
                if (slash > 4) {
                    mLibs.add(name.substring(4, slash));
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
            mScanFailed = true;
        } finally {
            CloseUtils.close(zipFile);
        }
    }

    public boolean is64Bit() {
        return mLibs.contains("arm64-v8a");
    }

    public boolean is32Bit() {
        return mLibs.contains("armeabi") || mLibs.contains("armeabi-v7a");
    }

    public boolean isEmptyAib() {
        return mLibs.isEmpty();
    }
}
