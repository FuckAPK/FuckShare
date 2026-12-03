package org.lyaaz.fuckshare.shortcut

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.content.edit
import org.lyaaz.fuckshare.R
import org.lyaaz.fuckshare.ResetSettingsConfirmDialog
import org.lyaaz.fuckshare.utils.AppUtils
import org.lyaaz.fuckshare.utils.AppUtils.disableCloseTransition
import org.lyaaz.fuckshare.utils.AppUtils.disableTransitions
import timber.log.Timber
import org.lyaaz.ui.theme.AppTheme as Theme

class ResetSettingsActivity : ComponentActivity() {
    private var handled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableTransitions()
        setContent {
            Theme {
                ResetSettingsConfirmDialog(
                    onConfirm = {
                        if (handled) return@ResetSettingsConfirmDialog
                        handled = true
                        val prefs = AppUtils.getPrefs(applicationContext)
                        prefs.edit { clear() }
                        Toast.makeText(
                            applicationContext,
                            R.string.toast_settings_reset,
                            Toast.LENGTH_SHORT
                        ).show()
                        Timber.i("Settings reset by shortcut")
                        finish()
                    },
                    onDismiss = {
                        if (handled) return@ResetSettingsConfirmDialog
                        handled = true
                        finish()
                    }
                )
            }
        }
    }

    override fun finish() {
        super.finish()
        disableCloseTransition()
    }
}
