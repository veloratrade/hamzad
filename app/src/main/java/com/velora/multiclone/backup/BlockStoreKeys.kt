package com.velora.multiclone.backup

import android.content.Context
import android.util.Log
import com.google.android.gms.auth.blockstore.Blockstore
import com.google.android.gms.auth.blockstore.RetrieveBytesRequest
import com.google.android.gms.auth.blockstore.StoreBytesData
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.TimeUnit

/**
 * The account's backup keyring in Google Block Store (Google Play services). Only Hamzad, signed
 * with its own certificate, can read it back. With [cloud] it is also backed up to Google,
 * end-to-end encrypted with the phone's screen lock (only when E2EE is available: we never ask
 * for an unencrypted cloud copy), and comes back on a new phone set up with Google's restore.
 * Every call blocks (background threads only) and fails soft: null/false = not available
 * (no Google Play services, old version, or an error), and the caller falls back to the code.
 */
object BlockStoreKeys {
    private const val TAG = "MultiCloneBackup"
    private const val KEY = "hamzad.backup.keyring.v2"
    private const val TIMEOUT_S = 20L

    /** True: Block Store's cloud copy is end-to-end encrypted (screen lock set, Android 9+). */
    fun e2eeAvailable(context: Context): Boolean? = runCatching {
        Tasks.await(Blockstore.getClient(context).isEndToEndEncryptionAvailable, TIMEOUT_S, TimeUnit.SECONDS)
    }.onFailure { Log.w(TAG, "block store e2ee check: $it") }.getOrNull()

    fun store(context: Context, bytes: ByteArray, cloud: Boolean): Boolean = runCatching {
        val data = StoreBytesData.Builder().setBytes(bytes).setKey(KEY).setShouldBackupToCloud(cloud).build()
        Tasks.await(Blockstore.getClient(context).storeBytes(data), TIMEOUT_S, TimeUnit.SECONDS)
        true
    }.onFailure { Log.w(TAG, "block store store: $it") }.getOrDefault(false)

    fun retrieve(context: Context): ByteArray? = runCatching {
        val req = RetrieveBytesRequest.Builder().setKeys(listOf(KEY)).build()
        Tasks.await(Blockstore.getClient(context).retrieveBytes(req), TIMEOUT_S, TimeUnit.SECONDS).blockstoreDataMap[KEY]?.bytes
    }.onFailure { Log.w(TAG, "block store retrieve: $it") }.getOrNull()
}
