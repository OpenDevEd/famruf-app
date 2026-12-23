package net.famruf.main

import android.app.Application
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions

class FamrufApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Always light: the screens use fixed light backgrounds, and dark text on them (0.0.33).
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO)
        DiagLog.init(this)
        CrashReporter.install(this)
        Events.checkVersion(this)
        initFirebase()
        CallNotifier.createChannel(this)
        FallAlarm.createChannels(this)
        Activities.sync(this)
    }

    /**
     * Firebase is initialised by hand from BuildConfig, so that no
     * google-services.json has to sit in the source tree.
     */
    private fun initFirebase() {
        if (!Config.firebaseConfigured) {
            DiagLog.w("Firebase not configured in this build")
            return
        }
        if (FirebaseApp.getApps(this).isNotEmpty()) return
        val options = FirebaseOptions.Builder()
            .setApplicationId(BuildConfig.FIREBASE_APP_ID)
            .setApiKey(BuildConfig.FIREBASE_API_KEY)
            .setProjectId(BuildConfig.FIREBASE_PROJECT_ID)
            .setGcmSenderId(BuildConfig.FIREBASE_SENDER_ID)
            .build()
        FirebaseApp.initializeApp(this, options)
        DiagLog.i("Firebase initialised (project ${BuildConfig.FIREBASE_PROJECT_ID})")
    }
}
