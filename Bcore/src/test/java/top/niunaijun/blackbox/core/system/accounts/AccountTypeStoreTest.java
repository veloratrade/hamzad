package top.niunaijun.blackbox.core.system.accounts;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AccountTypeStoreTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void remembersTypesAcrossInstancesAndUnionsThem() throws Exception {
        File dir = new File(tmp.getRoot(), "account_types");
        AccountTypeStore a = new AccountTypeStore(dir);
        assertTrue(a.remember("com.velora.mcsmoke", Collections.singletonList("com.velora.mcsmoke.account")));
        assertTrue(a.remember("com.velora.mcsmoke", Arrays.asList("com.velora.mcsmoke.account", "x.second")));
        Set<String> read = new AccountTypeStore(dir).read("com.velora.mcsmoke");
        assertEquals(2, read.size());
        assertTrue(read.contains("com.velora.mcsmoke.account"));
        assertTrue(read.contains("x.second"));
        assertTrue(new AccountTypeStore(dir).read("other.app").isEmpty());
    }

    @Test
    public void unsafePackageNamesAreRefused() throws Exception {
        AccountTypeStore s = new AccountTypeStore(tmp.getRoot());
        assertTrue(s.remember("../evil", Collections.singletonList("t")));
        assertFalse(new File(tmp.getRoot().getParentFile(), "evil.types").exists());
        assertTrue(s.read("../evil").isEmpty());
        assertFalse(AccountTypeStore.isPackageName("a/b"));
        assertFalse(AccountTypeStore.isPackageName(""));
        assertTrue(AccountTypeStore.isPackageName("com.atomicmail.app"));
    }

    @Test
    public void typesWithLineBreaksAreSkippedAndForgetRemoves() throws Exception {
        AccountTypeStore s = new AccountTypeStore(tmp.getRoot());
        s.remember("p.q", Arrays.asList("ok.type", "bad\ntype", " "));
        assertEquals(Collections.singleton("ok.type"), s.read("p.q"));
        s.forget("p.q");
        assertTrue(s.read("p.q").isEmpty());
    }
}
