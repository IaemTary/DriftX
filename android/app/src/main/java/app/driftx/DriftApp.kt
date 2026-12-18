package app.driftx

import android.app.Activity
import android.app.Application
import android.os.Bundle

class DriftApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Drift.init(this)
        History.init(this)
        Updater.init(this)
        Updater.check(false)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { inFront = true; Updater.onForeground(); Drift.onForeground() }
            override fun onActivityPaused(a: Activity) { inFront = false }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    companion object {
        @Volatile var inFront = false
    }
}
