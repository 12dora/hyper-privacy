package io.github.hyperprivacy

import android.app.Application
import io.github.hyperprivacy.rootless.RootlessBoot
import io.github.hyperprivacy.ui.UiHints
import io.github.hyperprivacy.ui.theme.AppearanceStore

class HyperPrivacyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ModuleConnection.init()
        AppearanceStore.init(this)
        UiHints.init(this)
        // Rootless mode: re-applies the firewall cuts when Shizuku starts (they do not survive a reboot).
        RootlessBoot.init(this)
    }
}
