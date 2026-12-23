package top.niunaijun.blackbox.core.system;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SlotAdoptionTest {

    @Test
    public void refusalTable() {
        // slotHeld, holderAlive, sameRecorded, sameAlive -> refusal
        Object[][] rows = {
                {false, false, false, false, null},                          // 11:51 case: orphan stub, copy not running -> adopt
                {true, false, false, false, null},                           // slot record of a dead process -> adopt
                {true, true, false, false, SlotAdoption.SLOT_IN_USE},        // 0.2.6 round 3: slot given to another app
                {true, true, true, true, SlotAdoption.SLOT_IN_USE},
                {false, false, true, true, SlotAdoption.RUNS_ELSEWHERE},     // copy runs in another slot: never twice
                {false, false, true, false, null},                           // its old record is dead -> adopt
                {true, false, true, true, SlotAdoption.RUNS_ELSEWHERE},
        };
        for (Object[] r : rows) {
            assertEquals(java.util.Arrays.toString(r), r[4],
                    SlotAdoption.refusal((Boolean) r[0], (Boolean) r[1], (Boolean) r[2], (Boolean) r[3]));
        }
    }

    @Test
    public void endOtherTable() {
        // sameRecorded, sameSlot, slot, sameAlive -> end the other process
        Object[][] rows = {
                {true, 3, 7, true, true},    // restored headless in :p3, activity recreated in :p7
                {true, 7, 7, true, false},   // same slot: nothing else to end
                {true, 3, 7, false, false},  // the other one is already dead
                {false, -1, 7, false, false},
        };
        for (Object[] r : rows) {
            assertEquals(java.util.Arrays.toString(r), r[4],
                    SlotAdoption.endOther((Boolean) r[0], (Integer) r[1], (Integer) r[2], (Boolean) r[3]));
        }
    }
}
