package top.niunaijun.blackbox.utils;

/**
 * What the copy's service dispatcher does with an unbind, like Android's ActivityThread
 * (handleUnbindService / handleStopService act only on a Service object that exists).
 *
 * The dispatcher used to look the Service up with getOrCreateService() on unbind too, so an
 * unbind that arrived after the object was already destroyed (or never created in this process)
 * built a brand-new Service just to run onCreate, onUnbind and onDestroy on it and drop it.
 * androidx LifecycleService posts its lifecycle events to the main thread and holds its owner
 * only weakly; the dropped object can be collected before those posted events run, and the
 * LifecycleRegistry then throws "LifecycleOwner of this LifecycleRegistry is already garbage
 * collected" on the main thread (GMS smoke API 36, run 51926238844: com.android.vending:background
 * FATAL 11 ms after a fresh BackgroundProcessEndpointService instance was created).
 */
public final class ServiceUnbindPlan {
    public enum Action {
        /** Another Intent (or the started state) keeps the object: nothing to call. */
        NOTHING,
        /** Last client of this Intent: onUnbind only. */
        UNBIND,
        /** Last client of the component and not started: onUnbind, then onDestroy. */
        UNBIND_AND_DESTROY,
        /** No Service object exists here: never create one; only report the destroy if due. */
        NO_INSTANCE_REPORT_DESTROY,
        /** No Service object exists here and the service stays started: nothing to do. */
        NO_INSTANCE
    }

    private ServiceUnbindPlan() {
    }

    /**
     * @param hasInstance      a live Service object exists for the component in this process
     * @param startId          the engine's start id for the service (0 = not started)
     * @param activeBindings   another Intent is still bound to the component after this unbind
     * @param lastForIntent    this unbind removed the last client of its Intent
     */
    public static Action decide(boolean hasInstance, int startId, boolean activeBindings, boolean lastForIntent) {
        boolean destroy = startId == 0 && !activeBindings;
        if (!hasInstance) {
            return startId == 0 ? Action.NO_INSTANCE_REPORT_DESTROY : Action.NO_INSTANCE;
        }
        if (destroy) return Action.UNBIND_AND_DESTROY;
        if (lastForIntent) return Action.UNBIND;
        return Action.NOTHING;
    }
}
