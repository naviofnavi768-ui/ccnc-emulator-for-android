package org.ccncemu.android

import android.app.Application
import android.content.Context
import org.ccncemu.android.vm.VmController

class CcncApplication : Application() {
    val settings by lazy { SettingsStore(this) }
    val controller by lazy { VmController(this, settings) }

    companion object {
        fun of(context: Context) = context.applicationContext as CcncApplication
    }
}
