package top.niunaijun.blackbox.fake.service;

/**
 * 0.2.10 (GMS smoke API 35, upgrade phase, "Specified package com.google.android.gms under uid
 * <host> but it is not" from DropBoxManagerService.checkPermission): DropBoxManager.getNextEntry
 * sends context.getOpPackageName() (the copy's package) to the system, which checks it against the
 * host uid. The copy's own package is reported as the host's; the system then answers as for any
 * app without READ_LOGS (no entry).
 */
public class IDropBoxManagerProxy extends OwnPackageServiceProxy {
    public IDropBoxManagerProxy() {
        super("dropbox", "com.android.internal.os.IDropBoxManagerService$Stub");
    }
}
