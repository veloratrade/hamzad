package top.niunaijun.blackbox.utils;

import java.io.File;

/**
 * MultiClone: the upstream engine uploaded crash logs to a third-party server. That code is
 * removed entirely; logs never leave the device (the user can copy/share a report by hand).
 */
public class LogSender {
    public static final boolean UPLOAD_DISABLED = true;

    public static String send(String chatId, File logFile, String caption) {
        return "Log upload is not part of this build";
    }
}
