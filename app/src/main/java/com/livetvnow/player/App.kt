package com.livetvnow.player

import android.app.Activity
import android.app.Application
import android.os.Bundle

/**
 * Runs once when Android starts the app, before any screen. If Android restarts the app straight into a screen
 * (e.g. after it was closed in the background), the theme is already loaded, so colours never come back wrong.
 */
class App : Application() {
    // How many of the app's own activities are currently started (on screen or just behind a dialog). 0 means the
    // whole app has left the foreground, even though Android may keep the process alive in the background.
    private var started = 0

    override fun onCreate() {
        super.onCreate()
        // Locks connection details saved by older versions (once), before anything reads them.
        try { Vault.upgrade(this) } catch (e: Exception) { }
        try { Ui.load(this) } catch (e: Exception) { }
        GuideShift.enabled = try { Prefs.guideShift(this) } catch (e: Exception) { true }
        // Tracks whichever screen is on top, so a portal message (e.g. "expiring soon") can pop up wherever the
        // customer happens to be, the same way it would show up on a real box.
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) { Store.topActivity = activity }
            override fun onActivityPaused(activity: Activity) { if (Store.topActivity === activity) Store.topActivity = null }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            // A parental unlock is only meant to last until you leave the app, but Android doesn't always kill the
            // process when you back out or switch away, so the flag alone could otherwise still be set next time
            // the box is turned on. The moment every one of the app's screens has left the foreground, it's dropped.
            override fun onActivityStarted(activity: Activity) { started++ }
            override fun onActivityStopped(activity: Activity) {
                started--
                if (started <= 0) { started = 0; Parental.unlocked = false }
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
}
