package top.niunaijun.blackbox.core.system;

/**
 * 0.2.15: decisions about which copy a stub process slot (":pN") runs. Plain Java, unit tested
 * (SlotAdoptionTest).
 *
 * Phone report 0.2.14 (Galaxy A26, Android 17, 11:51): a copy's Google Play services process
 * died; Android then started its stub ":p7" again by itself (other copies still had a service of
 * it bound), and the new process belonged to nothing in the engine. Every service sent there was
 * refused ("MultiCloneProc STALE_SLOT ... in a process assigned to nothing, refusing"), the
 * engine started Google Play services once more in a new slot (:p1, :p23, :p3, :p17 within
 * seconds) and the copies that needed it stopped. Such a process is now given to the copy whose
 * service arrived, unless that would make a second process of one copy or take a slot in use.
 */
public final class SlotAdoption {
    private SlotAdoption() {}

    public static final String SLOT_IN_USE = "slot-in-use";
    public static final String RUNS_ELSEWHERE = "already-running-elsewhere";

    /**
     * Why a stub process that the engine assigned to nothing may not be given to a copy's
     * process; null = adopt it.
     *
     * @param slotHeld          the engine has a record for this slot
     * @param slotHolderAlive   ... and that record's process is alive (or still starting)
     * @param sameRecorded      the engine has a record for this copy's process (another slot)
     * @param sameAlive         ... and that process is alive (or still starting)
     */
    public static String refusal(boolean slotHeld, boolean slotHolderAlive, boolean sameRecorded, boolean sameAlive) {
        if (slotHeld && slotHolderAlive) return SLOT_IN_USE;
        if (sameRecorded && sameAlive) return RUNS_ELSEWHERE;
        return null;
    }

    /**
     * A copy's process is started in a given slot (Android recreated its activity there) while
     * the engine already has a live process of that copy in another slot (for example one restored
     * after the engine restarted): the other one must end, so one copy never runs twice.
     */
    public static boolean endOther(boolean sameRecorded, int sameSlot, int slot, boolean sameAlive) {
        return sameRecorded && sameSlot != slot && sameAlive;
    }
}
