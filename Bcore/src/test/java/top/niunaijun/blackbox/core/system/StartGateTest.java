package top.niunaijun.blackbox.core.system;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class StartGateTest {
    @Test
    public void table() {
        // exists, attached, alive -> decision (record with no start running)
        Object[][] rows = {
                {false, false, false, StartGate.START_NEW},
                {false, true, true, StartGate.START_NEW},
                // committed record that never attached cannot be a live process: drop it
                {true, false, false, StartGate.DROP_STALE},
                {true, false, true, StartGate.DROP_STALE},
                {true, true, true, StartGate.RETURN_EXISTING},
                {true, true, false, StartGate.DROP_STALE},
        };
        for (Object[] r : rows) {
            assertEquals(java.util.Arrays.toString(r), (int) (Integer) r[3],
                    StartGate.forExisting((Boolean) r[0], (Boolean) r[1], (Boolean) r[2]));
        }
    }

    @Test
    public void startingRecordIsNeverHandedOut() {
        // exists, starting, attached, alive -> decision
        // The client is attached (bActivityThread set, initLock opened) BEFORE the start is
        // committed; a second start in that window must wait, not get a record that may still
        // be rolled back.
        Object[][] rows = {
                {false, false, false, false, StartGate.START_NEW},
                {true, true, false, true, StartGate.WAIT_FOR_STARTING},   // provider call running
                {true, true, true, true, StartGate.WAIT_FOR_STARTING},    // attached, not committed
                {true, true, true, false, StartGate.WAIT_FOR_STARTING},   // died mid-start: starter rolls back
                {true, false, true, true, StartGate.RETURN_EXISTING},     // committed + alive
                {true, false, true, false, StartGate.DROP_STALE},         // committed, process gone
                {true, false, false, true, StartGate.DROP_STALE},         // leftover without client
        };
        for (Object[] r : rows) {
            assertEquals(java.util.Arrays.toString(r), (int) (Integer) r[4],
                    StartGate.forExisting((Boolean) r[0], (Boolean) r[1], (Boolean) r[2], (Boolean) r[3]));
        }
    }

    @Test
    public void lastWaitIsFollowedByOneMoreLook() {
        // round -> may wait after looking
        Object[][] rows = {{0, true}, {1, true}, {StartGate.MAX_ROUNDS - 1, true}, {StartGate.MAX_ROUNDS, false}};
        for (Object[] r : rows) {
            assertEquals(java.util.Arrays.toString(r), r[1], StartGate.mayWait((Integer) r[0]));
        }
        int looks = 0, waits = 0;
        for (int round = 0; round <= StartGate.MAX_ROUNDS; round++) {
            looks++;
            if (!StartGate.mayWait(round)) break;
            waits++;
        }
        assertEquals(StartGate.MAX_ROUNDS + 1, looks);
        assertEquals(StartGate.MAX_ROUNDS, waits);
    }

    @Test
    public void boundedWait() {
        // the total wait for another start stays bounded (no endless block like the old initLock.block())
        assertEquals(true, StartGate.WAIT_FOR_STARTING_MS * StartGate.MAX_ROUNDS <= 90_000L);
    }
}
