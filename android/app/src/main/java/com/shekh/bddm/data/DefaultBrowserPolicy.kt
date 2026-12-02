package com.shekh.bddm.data

/** Item 150: how the "Set as default browser" button should act on this phone. */
object DefaultBrowserPolicy {
    enum class Step {
        /** BDDM already is the default browser: the button only opens the default apps list. */
        AlreadyDefault,
        /** Android 10+: ask for the browser role (system dialog). */
        RequestRole,
        /** Older Android, or no role available: open Settings > Default apps. */
        OpenDefaultAppsSettings,
    }

    fun plan(sdk: Int, roleAvailable: Boolean, isDefault: Boolean): Step = when {
        isDefault -> Step.AlreadyDefault
        sdk >= 29 && roleAvailable -> Step.RequestRole
        else -> Step.OpenDefaultAppsSettings
    }

    fun statusText(isDefault: Boolean): String =
        if (isDefault) "BDDM is your default browser. Links from other apps open in a new BDDM tab."
        else "Open links from Messenger, WhatsApp and other apps in BDDM. Files and videos still ask before downloading."

    fun buttonText(isDefault: Boolean): String =
        if (isDefault) "Default apps settings" else "Set as default browser"
}
