package org.lyaaz.fuckshare

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.lyaaz.fuckshare.utils.AppUtils
import org.lyaaz.ui.ActionPreferenceItem
import org.lyaaz.ui.DropDownPreference
import org.lyaaz.ui.PreferenceCategory
import org.lyaaz.ui.SettingsList
import org.lyaaz.ui.SettingsScaffold
import org.lyaaz.ui.SwitchPreferenceItem
import org.lyaaz.ui.TextFieldPreference
import org.lyaaz.ui.keyboardAsState
import timber.log.Timber
import org.lyaaz.ui.theme.AppTheme as Theme

class SettingsActivity : ComponentActivity() {

    private var currentUiMode: Int? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        currentUiMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        setContent {
            Theme {
                SettingsScaffold(
                    title = stringResource(R.string.app_name)
                ) {
                    SettingsScreen()
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val newUiMode = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (newUiMode != currentUiMode) {
            Timber.i("Night mode changed from $currentUiMode to $newUiMode")
            recreate()
        }
    }
}

@Preview
@Composable
fun SettingsScreenPreview() {
    Theme {
        SettingsScaffold(title = stringResource(R.string.app_name)) {
            SettingsScreen()
        }
    }
}

@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val prefs = remember { AppUtils.getPrefs(context) }
    val settings = remember { Settings.getInstance(prefs) }
    val isKeyboardOpen by keyboardAsState()
    var prefsResetGeneration by remember { mutableIntStateOf(0) }

    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changedKey ->
            // On Android 11+ (minSdk 30), prefs.edit { clear() } notifies with changedKey == null.
            if (changedKey == null) {
                prefsResetGeneration++
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    LaunchedEffect(isKeyboardOpen) {
        if (!isKeyboardOpen) {
            focusManager.clearFocus()
            Timber.d("clear focus as keyboard closed")
        }
    }

    key(prefsResetGeneration) {
        SettingsList {
            item {
                MetadataCategory(settings, prefs)
            }
            item {
                RenameCategory(settings, prefs)
            }
            item {
                VideoToGIFCategory(settings, prefs)
            }
            item {
                MiscellaneousCategory(settings, prefs)
            }
        }
    }
}

@Composable
fun MetadataCategory(settings: Settings, prefs: SharedPreferences) {
    val focusManager = LocalFocusManager.current
    var enableRemoveExif by remember { mutableStateOf(settings.enableRemoveExif) }
    var enableFallbackToFile by remember { mutableStateOf(settings.enableFallbackToFile) }
    var exifTagsToKeep by remember { mutableStateOf(settings.exifTagsToKeep.joinToString(", ")) }

    PreferenceCategory(title = stringResource(R.string.title_metadata)) {
        SwitchPreferenceItem(
            title = stringResource(R.string.title_enable_remove_exif),
            summary = stringResource(R.string.desc_enable_remove_exif),
            checked = enableRemoveExif,
            onCheckedChange = {
                enableRemoveExif = it
                prefs.edit { putBoolean(Settings.PREF_ENABLE_REMOVE_EXIF, it) }
            }
        )
        AnimatedVisibility(
            visible = enableRemoveExif
        ) {
            Column {
                SwitchPreferenceItem(
                    title = stringResource(R.string.title_enable_fallback_to_file),
                    summary = stringResource(R.string.desc_enable_fallback_to_file),
                    checked = enableFallbackToFile,
                    enabled = enableRemoveExif,
                    onCheckedChange = {
                        enableFallbackToFile = it
                        prefs.edit { putBoolean(Settings.PREF_ENABLE_FALLBACK_TO_FILE, it) }
                    }
                )
                TextFieldPreference(
                    title = stringResource(R.string.title_exif_tags_to_keep),
                    summary = stringResource(R.string.desc_exif_tags_to_keep),
                    value = exifTagsToKeep,
                    onValueChange = {
                        if (it.contains('\n')) {
                            focusManager.clearFocus()
                        }
                        exifTagsToKeep = it.filter { c ->
                            c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in " ,-_"
                        }
                        prefs.edit { putString(Settings.PREF_EXIF_TAGS_TO_KEEP, exifTagsToKeep) }
                    }
                )
            }
        }
    }
}

@Composable
fun RenameCategory(settings: Settings, prefs: SharedPreferences) {
    var enableFileTypeSniff by remember { mutableStateOf(settings.enableFileTypeSniff) }
    var enableImageRename by remember { mutableStateOf(settings.enableImageRename) }
    var enableVideoRename by remember { mutableStateOf(settings.enableVideoRename) }
    var enableFileRename by remember { mutableStateOf(settings.enableFileRename) }

    PreferenceCategory(title = stringResource(R.string.title_rename)) {
        SwitchPreferenceItem(
            title = stringResource(R.string.title_enable_file_type_sniff),
            summary = stringResource(R.string.desc_enable_file_type_sniff),
            checked = enableFileTypeSniff,
            onCheckedChange = {
                enableFileTypeSniff = it
                prefs.edit { putBoolean(Settings.PREF_ENABLE_FILE_TYPE_SNIFF, it) }
            }
        )
        SwitchPreferenceItem(
            title = stringResource(R.string.title_enable_image_rename),
            summary = null,
            checked = enableImageRename,
            onCheckedChange = {
                enableImageRename = it
                prefs.edit { putBoolean(Settings.PREF_ENABLE_IMAGE_RENAME, it) }
            }
        )
        SwitchPreferenceItem(
            title = stringResource(R.string.title_enable_video_rename),
            summary = null,
            checked = enableVideoRename,
            onCheckedChange = {
                enableVideoRename = it
                prefs.edit { putBoolean(Settings.PREF_ENABLE_VIDEO_RENAME, it) }
            }
        )
        SwitchPreferenceItem(
            title = stringResource(R.string.title_enable_others_rename),
            summary = null,
            checked = enableFileRename,
            onCheckedChange = {
                enableFileRename = it
                prefs.edit { putBoolean(Settings.PREF_ENABLE_FILE_RENAME, it) }
            }
        )
    }
}

@Composable
fun VideoToGIFCategory(settings: Settings, prefs: SharedPreferences) {
    val focusManager = LocalFocusManager.current
    val qualityResMap = remember {
        mapOf(
            Settings.VideoToGIFQualityOptions.LOW to R.string.option_low,
            Settings.VideoToGIFQualityOptions.MEDIUM to R.string.option_medium,
            Settings.VideoToGIFQualityOptions.HIGH to R.string.option_high,
            Settings.VideoToGIFQualityOptions.CUSTOM to R.string.option_custom
        )
    }

    var enableVideoToGIF by remember { mutableStateOf(settings.enableVideoToGIF) }
    var videoToGIFForceWithAudio by remember { mutableStateOf(settings.videoToGIFForceWithAudio) }
    var videoToGIFSizeKB by remember { mutableStateOf(settings.videoToGifSizeKB.toString()) }
    var videoToGIFQuality by remember {
        mutableStateOf(Settings.VideoToGIFQualityOptions.fromValue(settings.videoToGIFQuality))
    }
    var videoToGIFCustomOption by remember { mutableStateOf(settings.videoToGIFCustomOption) }

    PreferenceCategory(title = stringResource(R.string.title_video_to_gif)) {
        SwitchPreferenceItem(
            title = stringResource(R.string.title_enable_video_to_gif),
            summary = stringResource(R.string.desc_enable_video_to_gif),
            checked = enableVideoToGIF,
            onCheckedChange = {
                enableVideoToGIF = it
                prefs.edit { putBoolean(Settings.PREF_ENABLE_VIDEO_TO_GIF, it) }
            }
        )
        AnimatedVisibility(
            visible = enableVideoToGIF
        ) {
            Column {
                SwitchPreferenceItem(
                    title = stringResource(R.string.title_video_to_gif_force_with_audio),
                    summary = null,
                    checked = videoToGIFForceWithAudio,
                    onCheckedChange = {
                        videoToGIFForceWithAudio = it
                        prefs.edit { putBoolean(Settings.PREF_VIDEO_TO_GIF_FORCE_WITH_AUDIO, it) }
                    }
                )
                TextFieldPreference(
                    title = stringResource(R.string.title_video_to_gif_size_KB),
                    summary = null,
                    value = videoToGIFSizeKB,
                    unit = stringResource(R.string.unit_kB),
                    onValueChange = { input ->
                        if (input.isEmpty()) {
                            videoToGIFSizeKB = ""
                            prefs.edit { putInt(Settings.PREF_VIDEO_TO_GIF_SIZE_KB, 0) }
                            return@TextFieldPreference
                        }
                        if (!input.all { it.isDigit() }) return@TextFieldPreference
                        val intValue = input.toIntOrNull() ?: return@TextFieldPreference
                        val normalized = intValue.toString()
                        videoToGIFSizeKB = normalized
                        prefs.edit { putInt(Settings.PREF_VIDEO_TO_GIF_SIZE_KB, intValue) }
                    },
                    keyboardType = KeyboardType.Number
                )
                DropDownPreference(
                    title = stringResource(R.string.title_video_to_gif_quality),
                    summary = null,
                    selected = stringResource(qualityResMap[videoToGIFQuality] ?: R.string.option_low),
                    content = { onItemSelected ->
                        qualityResMap.forEach { (quality, resId) ->
                            DropdownMenuItem(
                                text = { Text(text = stringResource(id = resId)) },
                                onClick = {
                                    videoToGIFQuality = quality
                                    prefs.edit {
                                        putInt(
                                            Settings.PREF_VIDEO_TO_GIF_QUALITY,
                                            quality.value
                                        )
                                    }
                                    onItemSelected()
                                }
                            )
                        }
                    }
                )
                TextFieldPreference(
                    title = stringResource(R.string.title_video_to_gif_custom_option),
                    summary = stringResource(R.string.desc_video_to_gif_custom_option),
                    enabled = videoToGIFQuality == Settings.VideoToGIFQualityOptions.CUSTOM,
                    value = videoToGIFCustomOption,
                    onValueChange = { input ->
                        if (input.contains('\n')) {
                            focusManager.clearFocus()
                        }
                        val trimmed = input.replace("\n", "")
                        if (trimmed.isEmpty()) {
                            videoToGIFCustomOption = ""
                            prefs.edit { putString(Settings.PREF_VIDEO_TO_GIF_CUSTOM_OPTION, "") }
                            return@TextFieldPreference
                        }
                        if (!trimmed.all { it.isDigit() }) return@TextFieldPreference
                        val intValue = trimmed.toIntOrNull() ?: return@TextFieldPreference
                        if (intValue !in 1..100) return@TextFieldPreference
                        val normalized = intValue.toString()
                        videoToGIFCustomOption = normalized
                        prefs.edit {
                            putString(
                                Settings.PREF_VIDEO_TO_GIF_CUSTOM_OPTION,
                                normalized
                            )
                        }
                    },
                    keyboardType = KeyboardType.Number
                )
            }
        }
    }
}

private fun resolveExtSettingsComponent(context: Context): ComponentName? {
    val cn = ComponentName("org.lyaaz.fuckshare.ext", "org.lyaaz.fuckshare.SettingsActivity")
    return runCatching {
        val resolved = context.packageManager.resolveActivity(Intent().setComponent(cn), 0)
        if (resolved?.activityInfo?.exported == true) cn else null
    }.getOrNull()
}

@Composable
fun MiscellaneousCategory(settings: Settings, prefs: SharedPreferences) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val launcherActivityName = "org.lyaaz.fuckshare.LauncherActivity"
    val viewerActivityName = "org.lyaaz.fuckshare.ViewerActivity"
    val saveAsActivityName = SaveAsActivity::class.java.name
    var toastTimeMS by remember { mutableStateOf(settings.toastTimeMS.toString()) }
    var enableQRCodeToTextAction by remember { mutableStateOf(settings.enableQRCodeToTextAction) }
    var enableTextToLinkAction by remember {
        mutableStateOf(settings.enableTextToLinkAction && AppUtils.hasOverlayPermission(context))
    }
    var enableViewer by remember {
        mutableStateOf(AppUtils.getActivityStatus(context, viewerActivityName))
    }
    var enableSaveAs by remember {
        mutableStateOf(AppUtils.getActivityStatus(context, saveAsActivityName))
    }
    var enableLauncherIcon by remember {
        mutableStateOf(AppUtils.getActivityStatus(context, launcherActivityName))
    }
    var enableManageTargets by remember { mutableStateOf(settings.enableManageTargets) }
    var extSettingsComponent by remember { mutableStateOf(resolveExtSettingsComponent(context)) }
    var showResetConfirmDialog by rememberSaveable { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                enableTextToLinkAction =
                    settings.enableTextToLinkAction && AppUtils.hasOverlayPermission(context)
                enableViewer = AppUtils.getActivityStatus(context, viewerActivityName)
                enableSaveAs = AppUtils.getActivityStatus(context, saveAsActivityName)
                enableLauncherIcon = AppUtils.getActivityStatus(context, launcherActivityName)
                extSettingsComponent = resolveExtSettingsComponent(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permissionRequestLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (AppUtils.hasOverlayPermission(context)) {
            enableTextToLinkAction = true
            prefs.edit { putBoolean(Settings.PREF_ENABLE_TEXT_TO_LINK_ACTION, true) }
            Toast.makeText(context, R.string.toast_permission_granted, Toast.LENGTH_SHORT).show()
            Timber.i("Permission granted")
        } else {
            enableTextToLinkAction = false
            Toast.makeText(context, R.string.toast_permission_denied, Toast.LENGTH_SHORT).show()
            Timber.w("Permission denied")
        }
    }

    PreferenceCategory(title = stringResource(R.string.title_miscellaneous)) {
        extSettingsComponent?.let { component ->
            ActionPreferenceItem(
                title = stringResource(R.string.title_module_setting),
                summary = null,
                onClick = {
                    runCatching {
                        context.startActivity(Intent().setComponent(component))
                    }.onFailure {
                        Timber.w(it, "Failed to open module settings")
                    }
                }
            )
        }
        SwitchPreferenceItem(
            title = stringResource(R.string.title_manage_share_targets),
            summary = null,
            checked = enableManageTargets,
            onCheckedChange = {
                enableManageTargets = it
                prefs.edit { putBoolean(Settings.PREF_ENABLE_MANAGE_TARGETS, it) }
            },
            onClick = {
                context.startActivity(Intent(context, ManageTargetsActivity::class.java))
            }
        )
        TextFieldPreference(
            title = stringResource(R.string.title_toast_time),
            summary = stringResource(R.string.desc_toast_time),
            value = toastTimeMS,
            unit = stringResource(R.string.unit_ms),
            onValueChange = { input ->
                if (input.isEmpty()) {
                    toastTimeMS = ""
                    prefs.edit { putInt(Settings.PREF_TOAST_TIME_MS, 0) }
                    return@TextFieldPreference
                }
                if (!input.all { it.isDigit() }) return@TextFieldPreference
                val intValue = input.toIntOrNull() ?: return@TextFieldPreference
                val normalized = intValue.toString()
                toastTimeMS = normalized
                prefs.edit { putInt(Settings.PREF_TOAST_TIME_MS, intValue) }
            },
            keyboardType = KeyboardType.Number
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            SwitchPreferenceItem(
                title = stringResource(R.string.title_enable_qr_code_to_text_action),
                checked = enableQRCodeToTextAction,
                onCheckedChange = {
                    enableQRCodeToTextAction = it
                    prefs.edit { putBoolean(Settings.PREF_ENABLE_QR_CODE_TO_TEXT_ACTION, it) }
                }
            )
            SwitchPreferenceItem(
                title = stringResource(R.string.title_enable_text_to_link_action),
                summary = stringResource(R.string.desc_enable_text_to_link_action),
                checked = enableTextToLinkAction,
                onCheckedChange = {
                    if (it) {
                        if (AppUtils.hasOverlayPermission(context)) {
                            enableTextToLinkAction = true
                            prefs.edit {
                                putBoolean(
                                    Settings.PREF_ENABLE_TEXT_TO_LINK_ACTION,
                                    true
                                )
                            }
                        } else {
                            permissionRequestLauncher.launch(
                                Intent(
                                    android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    "package:${context.packageName}".toUri()
                                )
                            )
                        }
                    } else {
                        enableTextToLinkAction = false
                        prefs.edit {
                            putBoolean(
                                Settings.PREF_ENABLE_TEXT_TO_LINK_ACTION,
                                false
                            )
                        }
                    }
                }
            )
        }
        SwitchPreferenceItem(
            title = stringResource(R.string.title_enable_viewer),
            summary = stringResource(R.string.desc_enable_viewer),
            checked = enableViewer,
            onCheckedChange = {
                AppUtils.setActivityStatus(context, viewerActivityName, it)
                enableViewer = AppUtils.getActivityStatus(context, viewerActivityName)
            }
        )
        SwitchPreferenceItem(
            title = stringResource(R.string.title_enable_save_as),
            summary = stringResource(R.string.desc_enable_save_as),
            checked = enableSaveAs,
            onCheckedChange = {
                AppUtils.setActivityStatus(context, saveAsActivityName, it)
                enableSaveAs = AppUtils.getActivityStatus(context, saveAsActivityName)
            }
        )
        SwitchPreferenceItem(
            title = stringResource(R.string.title_keep_launcher_icon),
            summary = null,
            checked = enableLauncherIcon,
            onCheckedChange = {
                AppUtils.setActivityStatus(context, launcherActivityName, it)
                enableLauncherIcon = AppUtils.getActivityStatus(context, launcherActivityName)
            }
        )
        ActionPreferenceItem(
            title = stringResource(R.string.title_reset_settings),
            summary = null,
            onClick = {
                showResetConfirmDialog = true
            }
        )
    }

    if (showResetConfirmDialog) {
        ResetSettingsConfirmDialog(
            onConfirm = {
                showResetConfirmDialog = false
                prefs.edit { clear() }
                Toast.makeText(context, R.string.toast_settings_reset, Toast.LENGTH_SHORT)
                    .show()
            },
            onDismiss = {
                showResetConfirmDialog = false
            }
        )
    }
}

@Composable
internal fun ResetSettingsConfirmDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = stringResource(R.string.title_reset_settings))
        },
        text = {
            Text(text = stringResource(R.string.desc_reset_settings_confirm))
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) {
                Text(text = stringResource(R.string.action_reset))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.action_cancel))
            }
        }
    )
}
