package io.github.ravenor907.handheldforge

import android.content.Context
import android.util.Log
import androidx.core.content.pm.PackageInfoCompat
import io.github.ravenor907.handheldforge.core.CatalogRefresh
import java.io.File
import kotlin.concurrent.thread

/**
 * The list of systems in use: read once from the saved copy or the app's assets and then held, so it
 * never changes under a finger or a running job (see [CatalogRefresh]).
 */
object CatalogStore {
    private var lists: CatalogRefresh.Lists? = null

    @Synchronized
    fun lists(context: Context): CatalogRefresh.Lists = lists ?: refresher(context).load().also { lists = it }

    /** The next [lists] reads the saved copy again. Does nothing while a job is running. */
    @Synchronized
    fun reload() {
        if (Jobs.state.value !is JobState.Running) lists = null
    }

    /** Once a day, in the background; what it saves is used from the next start. */
    fun refreshInBackground(context: Context) {
        val app = context.applicationContext
        thread(name = "catalog-refresh", isDaemon = true) {
            runCatching { refresher(app).refreshIfDue() }.onFailure { Log.w(TAG, "Couldn't refresh the list: $it") }
        }
    }

    /**
     * For a check the person asked for. Blocking: call off the main thread. True when a valid list was
     * fetched and saved; unless a job is running, [lists] returns it at once.
     */
    fun fetchNow(context: Context): Boolean =
        runCatching { refresher(context).fetch() }.getOrDefault(false).also { if (it) reload() }

    private fun refresher(context: Context): CatalogRefresh {
        val assets = context.assets
        fun asset(name: String) = assets.open(name).bufferedReader().use { it.readText() }
        val version = PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0))
        return CatalogRefresh(
            File(context.filesDir, "catalog"),
            version,
            asset("distros.json"),
            runCatching { asset("labs.json") }.getOrNull(),
            assets.list("keys").orEmpty().map { "keys/$it" }.toSet(),
            userAgent = "HandheldForge-Android/${BuildConfigCompat.versionName(context)}",
            log = { Log.w(TAG, it) },
        )
    }

    private const val TAG = "HandheldForge"
}
