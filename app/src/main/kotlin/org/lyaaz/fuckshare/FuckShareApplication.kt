package org.lyaaz.fuckshare

import android.app.Application
import org.lyaaz.fuckshare.utils.AppUtils

class FuckShareApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppUtils.timberPlantTree(this)
    }
}
