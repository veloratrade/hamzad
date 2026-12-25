package top.niunaijun.blackbox.core.system;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class StartGateTest {
    @Test
    public void table() {
        // exists, attached, alive -> decision
        Object[][] rows = {
                {false, false, false, StartGate.START_NEW},
                {false, true, true, StartGate.START_NEW},
                {true, false, false, StartGate.WAIT_FOR_STARTING},
                {true, false, true, StartGate.WAIT_FOR_STARTING},
                {true, true, true, StartGate.RETURN_EXISTING},
                {true, true, false, StartGate.DROP_STALE},
        };
        for (Object[] r : rows) {
            assertEquals(java.util.Arrays.toString(r), (int) (Integer) r[3],
                    StartGate.forExisting((Boolean) r[0], (Boolean) r[1], (Boolean) r[2]));
        }
    }

    @Test
    public void boundedWait() {
        // the total wait for another start stays bounded (no endless block like the old initLock.block())
        assertEquals(true, StartGate.WAIT_FOR_STARTING_MS * StartGate.MAX_ROUNDS <= 90_000L);
    }
}
