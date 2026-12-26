package top.niunaijun.blackbox.utils;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import top.niunaijun.blackbox.utils.ServiceUnbindPlan.Action;

/** ServiceUnbindPlan: an unbind never creates a Service object; it acts only on one that exists. */
public class ServiceUnbindPlanTest {
    @Test
    public void table() {
        Object[][] t = {
                // hasInstance, startId, activeBindings, lastForIntent, expected
                {true, 0, false, true, Action.UNBIND_AND_DESTROY},
                {true, 0, false, false, Action.UNBIND_AND_DESTROY},
                {true, 0, true, true, Action.UNBIND},
                {true, 0, true, false, Action.NOTHING},
                {true, 3, false, true, Action.UNBIND},
                {true, 3, false, false, Action.NOTHING},
                // the run 51926238844 case: unbind after the object was gone -> no new object
                {false, 0, false, true, Action.NO_INSTANCE_REPORT_DESTROY},
                {false, 0, true, true, Action.NO_INSTANCE_REPORT_DESTROY},
                {false, 2, false, true, Action.NO_INSTANCE},
        };
        for (Object[] r : t) {
            assertEquals(java.util.Arrays.toString(r), r[4], ServiceUnbindPlan.decide(
                    (Boolean) r[0], (Integer) r[1], (Boolean) r[2], (Boolean) r[3]));
        }
    }
}
