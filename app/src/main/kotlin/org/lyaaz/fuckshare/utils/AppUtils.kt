package org.lyaaz.fuckshare.utils

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import org.lyaaz.fuckshare.ClearCacheWorker
import timber.log.Timber
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Utility class containing common helpers for the application.
 */
object AppUtils {

    private const val SHARED_CACHE_DIR = "shared"
    private val uuidDirRegex = Regex(
        "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
    )
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    val randomString: String
        get() = UUID.randomUUID().toString()

    fun getPrefs(context: Context): SharedPreferences {
        val prefsName = "${context.packageName}_preferences"
        return context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    }

    fun sharedCacheDir(context: Context): File {
        return File(context.cacheDir, SHARED_CACHE_DIR)
    }

    /**
     * Lists shared cache entries plus legacy root-level UUID temp directories from older versions.
     */
    fun listCacheEntries(context: Context): List<File> {
        val entries = mutableListOf<File>()
        sharedCacheDir(context).listFiles()?.let { entries.addAll(it) }
        context.cacheDir.listFiles()?.forEach { file ->
            if (file.isDirectory && uuidDirRegex.matches(file.name)) {
                entries.add(file)
            }
        }
        return entries
    }

    fun scheduleClearCacheWorker(context: Context) {
        val clearCacheWorkRequest: PeriodicWorkRequest = PeriodicWorkRequest.Builder(
            ClearCacheWorker::class.java,
            1, TimeUnit.DAYS
        ).setInitialDelay(1, TimeUnit.HOURS).build()

        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(
                ClearCacheWorker.id,
                ExistingPeriodicWorkPolicy.KEEP,
                clearCacheWorkRequest
            )
    }

    /**
     * Displays a toast message. When [length] > 0, cancels the toast after [length] milliseconds;
     * when [length] <= 0, shows a standard [Toast.LENGTH_LONG] toast (used for error notifications).
     */
    fun showToast(context: Context, message: String, length: Int) {
        val appContext = context.applicationContext
        val showAction = {
            val toast = Toast.makeText(appContext, message, Toast.LENGTH_LONG)
            toast.show()
            if (length > 0) {
                mainHandler.postDelayed({ toast.cancel() }, length.toLong())
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            showAction()
        } else {
            mainHandler.post(showAction)
        }
    }

    /**
     * Clears shared cache files older than [timeDurationMillis].
     * When [timeDurationMillis] <= 0, removes all files in the shared cache directory.
     */
    fun clearCache(context: Context, timeDurationMillis: Long): Boolean {
        Timber.d("Clearing cache with time duration: $timeDurationMillis")
        val cacheFiles = listCacheEntries(context)
        if (cacheFiles.isEmpty()) return true
        val clearAll = timeDurationMillis <= 0L
        val timeBefore = System.currentTimeMillis() - timeDurationMillis

        var success = true
        for (file in cacheFiles) {
            if ((clearAll || file.lastModified() < timeBefore) && !file.deleteRecursively()) {
                success = false
            }
        }
        return success
    }

    fun getActivityStatus(context: Context, activityName: String): Boolean {
        val pm = context.applicationContext.packageManager
        val cn = ComponentName(context.packageName, activityName)
        val status = when (pm.getComponentEnabledSetting(cn)) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> false
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            else -> {
                runCatching {
                    val packageInfo = pm.getPackageInfo(
                        context.packageName,
                        PackageManager.GET_ACTIVITIES or PackageManager.MATCH_DISABLED_COMPONENTS
                    )
                    packageInfo.activities
                        ?.firstOrNull { it.name == activityName }
                        ?.enabled
                        ?: false
                }.getOrElse { false }
            }
        }
        Timber.d("Activity status: $activityName: $status")
        return status
    }

    fun setActivityStatus(context: Context, activityName: String, enable: Boolean) {
        val pm = context.applicationContext.packageManager
        val cn = ComponentName(context.packageName, activityName)
        val status =
            if (enable) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        pm.setComponentEnabledSetting(cn, status, PackageManager.DONT_KILL_APP)
        Timber.d("set activity status: $activityName: $enable")
    }

    fun hasOverlayPermission(context: Context): Boolean {
        return android.provider.Settings.canDrawOverlays(context)
    }

    fun isDebugMode(context: Context): Boolean {
        return context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    }

    fun Activity.disableTransitions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    fun Activity.disableCloseTransition() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private val debugTree by lazy {
        object : Timber.DebugTree() {
            override fun createStackElementTag(element: StackTraceElement): String {
                return "${element.className}:${element.lineNumber}#${element.methodName}"
            }
        }
    }

    private val releaseTree by lazy {
        object : Timber.DebugTree() {
            override fun createStackElementTag(element: StackTraceElement): String {
                return "${element.className}#${element.methodName}"
            }

            override fun isLoggable(tag: String?, priority: Int): Boolean {
                return priority >= Log.WARN
            }
        }
    }

    @Synchronized
    fun timberPlantTree(context: Context) {
        if (Timber.treeCount == 0) {
            val tree = if (isDebugMode(context)) debugTree else releaseTree
            Timber.plant(tree)
        }
    }

    fun copyToClipboard(context: Context, text: String) {
        val clipboard =
            context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText(text, text)
        clipboard.setPrimaryClip(clip)
    }
}
