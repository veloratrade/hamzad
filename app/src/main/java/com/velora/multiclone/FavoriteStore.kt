package com.velora.multiclone

import android.content.Context
import com.velora.multiclone.core.Favorites

/**
 * 0.2.13 «مورد علاقه»: the starred apps (package names), in the host's own settings — kept across
 * restarts and updates, never inside a copy. Every copy of a starred app counts as a favorite.
 * Rules (order, filter, storage format) are in [Favorites] (clonecore, unit-tested).
 */
object FavoriteStore {
    private const val PREFS = "multiclone_settings"
    private const val KEY = "favorite_apps"
    private const val KEY_ONLY = "copies_only_favorites"
    @Volatile private var cache: Set<String>? = null

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun all(context: Context = MultiCloneApp.appContext): Set<String> =
        cache ?: runCatching { Favorites.decode(prefs(context).getString(KEY, null)) }.getOrDefault(emptySet()).also { cache = it }

    fun isFavorite(pkg: String, context: Context = MultiCloneApp.appContext): Boolean = pkg in all(context)

    /** Stars / unstars [pkg]; returns whether it is a favorite now. */
    fun toggle(context: Context, pkg: String): Boolean = synchronized(this) {
        val next = Favorites.toggle(all(context), pkg)
        prefs(context).edit().putString(KEY, Favorites.encode(next)).apply()
        cache = next
        pkg in next
    }

    /** «فقط مورد علاقه» on «کلون‌های من». */
    fun onlyFavorites(context: Context): Boolean = prefs(context).getBoolean(KEY_ONLY, false)

    fun setOnlyFavorites(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_ONLY, on).apply()
    }
}
