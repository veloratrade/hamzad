package top.niunaijun.blackbox.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import top.niunaijun.blackbox.utils.TrieTree;

/**
 * 0.2.9: a file inside a folder the copy shares with the phone (Download, Pictures, ...) keeps its
 * own path. Before, IOCore.redirectPath returned the black-list rule's word (the folder), so the
 * copy's FileOutputStream("/storage/emulated/0/Download/x.txt") opened the folder: EISDIR.
 */
public class IOCoreSharedDirTest {

    @Test
    public void trieSearchAnswersTheRuleNotThePath() {
        // the cause: TrieTree.search returns the matched rule (the folder), not the asked path
        TrieTree t = new TrieTree();
        t.add("/storage/emulated/0/Download");
        assertEquals("/storage/emulated/0/Download",
                t.search("/storage/emulated/0/Download/mcsmoke-http-1.txt"));
    }

    @Test
    public void fileInSharedFolderKeepsItsPath() {
        IOCore io = IOCore.get();
        io.addBlackRedirect("/storage/emulated/0/Download");
        io.addBlackRedirect("/sdcard/Download");
        io.addBlackRedirect("/storage/emulated/0/Pictures");
        String[] paths = {
                "/storage/emulated/0/Download/mcsmoke-http-1.txt",
                "/storage/emulated/0/Download/sub/a.pdf",
                "/sdcard/Download/b.apk",
                "/storage/emulated/0/Pictures/c.jpg",
                "/storage/emulated/0/Download",
        };
        for (String p : paths) {
            assertEquals(p, io.redirectPath(p));
        }
    }
}
