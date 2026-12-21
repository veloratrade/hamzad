package top.niunaijun.blackbox.fake.hook;

/** Test access to package-private ClassInvocationStub helpers. */
public final class ClassInvocationStubAccess {
    private ClassInvocationStubAccess() {}

    public static boolean isHookBug(Throwable t) {
        return ClassInvocationStub.isHookBug(t);
    }
}
