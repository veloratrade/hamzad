package top.niunaijun.blackbox.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/** ServiceInstanceKey: one Service object per component, whatever Intent reached it. */
public class ServiceInstanceKeyTest {
    private static final String GMS = "com.google.android.gms";
    private static final String GLMS = "com.google.android.location.internal.GoogleLocationManagerService";

    @Test
    public void bindWithActionAndStartWithComponentShareOneInstance() {
        // bind: act=...GoogleLocationManagerService.START cmp=GLMS; start: cmp=GLMS only
        String bound = ServiceInstanceKey.of(GMS, GLMS, "act=START cmp=" + GLMS);
        String started = ServiceInstanceKey.of(GMS, GLMS, "cmp=" + GLMS);
        assertEquals(bound, started);
    }

    @Test
    public void shortClassNameIsTheSameComponent() {
        assertEquals(ServiceInstanceKey.of(GMS, GMS + ".chimera.PersistentApiService", "a"),
                ServiceInstanceKey.of(GMS, ".chimera.PersistentApiService", "b"));
    }

    @Test
    public void differentComponentsStayApart() {
        assertNotEquals(ServiceInstanceKey.of(GMS, GLMS, null),
                ServiceInstanceKey.of(GMS, GMS + ".chimera.PersistentApiService", null));
        assertNotEquals(ServiceInstanceKey.of(GMS, GLMS, null),
                ServiceInstanceKey.of("com.example.app", GLMS, null));
    }

    @Test
    public void unknownComponentFallsBackToTheIntent() {
        assertEquals("intent:x", ServiceInstanceKey.of(null, GLMS, "x"));
        assertEquals("intent:x", ServiceInstanceKey.of(GMS, "", "x"));
        assertNotEquals(ServiceInstanceKey.of(null, null, "x"), ServiceInstanceKey.of(null, null, "y"));
        assertNull(ServiceInstanceKey.of(null, null, null));
        // a fallback key never collides with a component key
        assertNotEquals(ServiceInstanceKey.of(GMS, GLMS, null), ServiceInstanceKey.of(null, null, "cmp:" + GMS + "/" + GLMS));
    }
}
