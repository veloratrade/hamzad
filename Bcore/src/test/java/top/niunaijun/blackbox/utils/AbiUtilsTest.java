package top.niunaijun.blackbox.utils;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AbiUtilsTest {
    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void nativeLibraryCompatibilityUsesTheHostProcessBitness() throws Exception {
        File apk = new File(temporaryFolder.getRoot(), "arm64.apk");
        writeApkWithLibrary(apk, "lib/arm64-v8a/libnative.so", new byte[16]);

        assertTrue(AbiUtils.isSupport(apk, true));
        assertFalse(AbiUtils.isSupport(apk, false));
    }

    @Test
    public void updatesAtTheSamePathInvalidateTheCachedAbiScan() throws Exception {
        File apk = new File(temporaryFolder.getRoot(), "updated.apk");
        writeApkWithLibrary(apk, "lib/arm64-v8a/libnative.so", new byte[16]);
        long oldLength = apk.length();
        assertTrue(AbiUtils.isSupport(apk, true));

        writeApkWithLibrary(apk, "lib/x86_64/libnative.so", new byte[512]);

        assertTrue(oldLength != apk.length());
        assertFalse(AbiUtils.isSupport(apk, true));
    }

    @Test
    public void apksWithoutNativeLibrariesRemainCompatibleWithEitherBitness() throws Exception {
        File apk = new File(temporaryFolder.getRoot(), "no-native-libs.apk");
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(apk))) {
            zip.putNextEntry(new ZipEntry("classes.dex"));
            zip.write(new byte[]{1, 2, 3});
            zip.closeEntry();
        }

        assertTrue(AbiUtils.isSupport(apk, true));
        assertTrue(AbiUtils.isSupport(apk, false));
    }

    @Test
    public void nativeLibrariesInAbiSplitAreIncludedInPackageCompatibility() throws Exception {
        File baseApk = new File(temporaryFolder.getRoot(), "base.apk");
        File arm64Split = new File(temporaryFolder.getRoot(), "split_config.arm64_v8a.apk");
        writeApkWithoutNativeLibraries(baseApk);
        writeApkWithLibrary(arm64Split, "lib/arm64-v8a/libnative.so", new byte[16]);

        assertTrue(AbiUtils.isSupportPackage(
                baseApk, new String[]{arm64Split.getAbsolutePath()}, true));
        assertFalse(AbiUtils.isSupportPackage(
                baseApk, new String[]{arm64Split.getAbsolutePath()}, false));
    }

    @Test
    public void packageSupportsHostWhenAnySplitContainsMatchingAbi() throws Exception {
        File baseApk = new File(temporaryFolder.getRoot(), "base.apk");
        File arm64Split = new File(temporaryFolder.getRoot(), "split_config.arm64_v8a.apk");
        File arm32Split = new File(temporaryFolder.getRoot(), "split_config.armeabi_v7a.apk");
        writeApkWithoutNativeLibraries(baseApk);
        writeApkWithLibrary(arm64Split, "lib/arm64-v8a/libnative.so", new byte[16]);
        writeApkWithLibrary(arm32Split, "lib/armeabi-v7a/libnative.so", new byte[16]);

        String[] splits = {arm64Split.getAbsolutePath(), arm32Split.getAbsolutePath()};
        assertTrue(AbiUtils.isSupportPackage(baseApk, splits, true));
        assertTrue(AbiUtils.isSupportPackage(baseApk, splits, false));
    }

    @Test
    public void packageWithOnlyUnsupportedAbiInSplitsIsRejected() throws Exception {
        File baseApk = new File(temporaryFolder.getRoot(), "base.apk");
        File x86Split = new File(temporaryFolder.getRoot(), "split_config.x86_64.apk");
        writeApkWithoutNativeLibraries(baseApk);
        writeApkWithLibrary(x86Split, "lib/x86_64/libnative.so", new byte[16]);

        assertFalse(AbiUtils.isSupportPackage(
                baseApk, new String[]{x86Split.getAbsolutePath()}, true));
        assertFalse(AbiUtils.isSupportPackage(
                baseApk, new String[]{x86Split.getAbsolutePath()}, false));
    }

    @Test
    public void unreadableSplitFailsClosed() throws Exception {
        File baseApk = new File(temporaryFolder.getRoot(), "base.apk");
        File missingSplit = new File(temporaryFolder.getRoot(), "missing-split.apk");
        writeApkWithoutNativeLibraries(baseApk);

        assertFalse(AbiUtils.isSupportPackage(
                baseApk, new String[]{missingSplit.getAbsolutePath()}, true));
    }

    /** Table: package ABIs x device ABIs (engine bitness) -> can the engine load it. */
    @Test
    public void deviceAbiTable() throws Exception {
        Object[][] rows = {
                // package lib dir, device ABIs at the engine's bitness, supported
                {"arm64-v8a", new String[]{"arm64-v8a"}, true},            // ARM phone, 64-bit
                {"armeabi-v7a", new String[]{"arm64-v8a"}, false},         // 32-bit-only app
                {"armeabi-v7a", new String[]{"armeabi-v7a", "armeabi"}, true},
                {"x86_64", new String[]{"x86_64", "arm64-v8a"}, true},     // emulator GMS
                {"x86_64", new String[]{"arm64-v8a"}, false},
                {"x86", new String[]{"x86_64"}, false},
                {"arm64-v8a", new String[]{"x86_64", "arm64-v8a"}, true},  // native bridge
        };
        int i = 0;
        for (Object[] r : rows) {
            File apk = new File(temporaryFolder.getRoot(), "t" + (i++) + ".apk");
            writeApkWithLibrary(apk, "lib/" + r[0] + "/libnative.so", new byte[16]);
            org.junit.Assert.assertEquals(r[0] + " on " + java.util.Arrays.toString((String[]) r[1]),
                    r[2], AbiUtils.isSupportPackage(apk, null, (String[]) r[1]));
        }
    }

    @Test
    public void hostAbisFallBackToArmWhenThePlatformGivesNone() {
        org.junit.Assert.assertArrayEquals(AbiUtils.ARM64_ABIS, AbiUtils.hostAbis(true, null));
        org.junit.Assert.assertArrayEquals(AbiUtils.ARM32_ABIS, AbiUtils.hostAbis(false, new String[0]));
        String[] dev = {"x86_64"};
        org.junit.Assert.assertArrayEquals(dev, AbiUtils.hostAbis(true, dev));
    }

    private static void writeApkWithoutNativeLibraries(File apk) throws Exception {
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(apk))) {
            zip.putNextEntry(new ZipEntry("classes.dex"));
            zip.write(new byte[]{1, 2, 3});
            zip.closeEntry();
        }
    }

    private static void writeApkWithLibrary(File apk, String libraryPath, byte[] library)
            throws Exception {
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(apk))) {
            zip.putNextEntry(new ZipEntry(libraryPath));
            zip.write(library);
            zip.closeEntry();
        }
    }
}
