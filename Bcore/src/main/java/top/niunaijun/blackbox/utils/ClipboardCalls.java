package top.niunaijun.blackbox.utils;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** 0.2.9: IClipboard read-only queries and their "no clip" answer (see IClipboardProxy). */
public final class ClipboardCalls {
    private ClipboardCalls() {
    }

    private static final Set<String> READ_QUERIES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "getPrimaryClip", "getPrimaryClipDescription", "hasPrimaryClip", "hasClipboardText",
            "getPrimaryClipSource")));

    public static boolean isReadQuery(String method) {
        return method != null && READ_QUERIES.contains(method);
    }

    /** false for boolean, null for everything else (ClipData, ClipDescription, String). */
    public static Object emptyAnswer(Class<?> returnType) {
        if (returnType == boolean.class || returnType == Boolean.class) return Boolean.FALSE;
        return null;
    }
}
