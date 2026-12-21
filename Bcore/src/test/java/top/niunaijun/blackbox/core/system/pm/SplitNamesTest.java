package top.niunaijun.blackbox.core.system.pm;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class SplitNamesTest {
    @Test
    public void platformStyleSplitPaths() {
        assertArrayEquals(new String[]{"config.arm64_v8a", "config.xxhdpi", "config.fa"},
                SplitNames.fromPaths(new String[]{
                        "/data/app/~~x==/com.game-y==/split_config.arm64_v8a.apk",
                        "/data/app/~~x==/com.game-y==/split_config.xxhdpi.apk",
                        "split_config.fa.apk"}));
    }

    @Test
    public void featureSplitAndOddNames() {
        assertEquals("assetpack_main", SplitNames.fromPath("/a/b/split_assetpack_main.apk"));
        assertEquals("base_extra", SplitNames.fromPath("/a/b/base_extra.APK"));
        assertEquals("", SplitNames.fromPath(null));
    }

    @Test
    public void nullStaysNull() {
        assertNull(SplitNames.fromPaths(null));
    }
}
