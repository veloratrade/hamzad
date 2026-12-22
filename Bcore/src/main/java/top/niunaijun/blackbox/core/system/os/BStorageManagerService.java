package top.niunaijun.blackbox.core.system.os;

import android.net.Uri;
import android.os.Process;
import android.os.RemoteException;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.content.Context;

import java.io.File;
import java.util.List;

import black.android.os.storage.BRStorageManager;
import black.android.os.storage.BRStorageVolume;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.core.system.ISystemService;
import top.niunaijun.blackbox.core.system.user.BUserHandle;
import top.niunaijun.blackbox.fake.provider.FileProvider;
import top.niunaijun.blackbox.proxy.ProxyManifest;
import top.niunaijun.blackbox.utils.compat.BuildCompat;


public class BStorageManagerService extends IBStorageManagerService.Stub implements ISystemService {
    private static final BStorageManagerService sService = new BStorageManagerService();

    public static BStorageManagerService get() {
        return sService;
    }

    public BStorageManagerService() {
    }

    @Override
    public StorageVolume[] getVolumeList(int uid, String packageName, int flags, int userId) throws RemoteException {
        StorageVolume[] storageVolumes = null;
        try {
            if (BRStorageManager.get().getVolumeList(0, 0) != null) {
                storageVolumes = BRStorageManager.get().getVolumeList(BUserHandle.getUserId(Process.myUid()), 0);
            }
        } catch (Throwable ignored) {
        }

        if (storageVolumes == null) {
            try {
                Context context = BlackBoxCore.getContext();
                StorageManager storageManager = (StorageManager) context.getSystemService(Context.STORAGE_SERVICE);
                if (storageManager != null) {
                    List<StorageVolume> volumes = storageManager.getStorageVolumes();
                    if (volumes != null) {
                        storageVolumes = volumes.toArray(new StorageVolume[0]);
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        if (storageVolumes == null) {
            return new StorageVolume[]{};
        }

        // 0.2.8: the volumes keep the phone's real paths. Rewriting mPath to the copy's private
        // external dir made Environment.getExternalStoragePublicDirectory(Download) inside a copy
        // = /storage/emulated/0/Android/data/com.velora.multiclone/files/blackbox/storage/emulated/0/Download
        // (CI run 50929090951 API 34, 0.2.5i and 0.2.6: dlDir / DownloadManager local uri there,
        // 0 of the copy's downloads in the phone's /sdcard/Download): DownloadManager and
        // browser-style saves went into Hamzad's private folder, invisible to the user. The copy's
        // private sdcard is still its own: IOCore redirects /storage/emulated/<user> to it for file
        // calls, except the shared public folders (Download, Documents, DCIM, Pictures, ...), and
        // that private folder is the same one as before, so data a copy already stored stays where
        // it is.
        return storageVolumes;
    }

    @Override
    public Uri getUriForFile(String file) throws RemoteException {
        return FileProvider.getUriForFile(BlackBoxCore.getContext(), ProxyManifest.getProxyFileProvider(), new File(file));
    }

    @Override
    public void systemReady() {

    }
}
