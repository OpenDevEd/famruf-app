package net.famruf.main

import android.content.Context

/** Build-time configuration and the few stored preferences of step 0. */
object Config {
    val livekitConfigured: Boolean
        get() = BuildConfig.LIVEKIT_URL.isNotEmpty() &&
            BuildConfig.LIVEKIT_API_KEY.isNotEmpty() &&
            BuildConfig.LIVEKIT_API_SECRET.isNotEmpty()

    val firebaseConfigured: Boolean
        get() = BuildConfig.FIREBASE_APP_ID.isNotEmpty() &&
            BuildConfig.FIREBASE_API_KEY.isNotEmpty() &&
            BuildConfig.FIREBASE_PROJECT_ID.isNotEmpty()

    val fcmSendConfigured: Boolean
        get() = BuildConfig.SA_CLIENT_EMAIL.isNotEmpty() && BuildConfig.SA_PRIVATE_KEY.isNotEmpty()

    enum class Role { NONE, CALLEE, CALLER }

    private const val PREFS = "famruf"
    private const val KEY_ROLE = "role"
    private const val KEY_PAIRING = "pairing"
    private const val KEY_FALL = "fall_detection"
    private const val KEY_NAME = "name"
    const val DEFAULT_PAIRING = "test"

    fun role(ctx: Context): Role =
        runCatching { Role.valueOf(prefs(ctx).getString(KEY_ROLE, Role.NONE.name)!!) }
            .getOrDefault(Role.NONE)

    fun setRole(ctx: Context, role: Role) = prefs(ctx).edit().putString(KEY_ROLE, role.name).apply()

    fun pairing(ctx: Context): String = prefs(ctx).getString(KEY_PAIRING, DEFAULT_PAIRING)!!

    fun setPairing(ctx: Context, code: String) = prefs(ctx).edit().putString(KEY_PAIRING, code).apply()

    /** FCM topic the callee listens on; allowed characters [a-zA-Z0-9-_.~%]. */
    fun topic(ctx: Context): String =
        "step0-" + pairing(ctx).replace(Regex("[^a-zA-Z0-9_.~-]"), "_")

    /** Topic B's phone (role CALLER) listens on for alarms from A's phone. */
    fun alarmTopic(ctx: Context): String = topic(ctx) + "-b"

    /** Fall detection on A's phone: off until switched on (consent). */
    fun fallDetection(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_FALL, false)

    fun setFallDetection(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_FALL, on).apply()

    /** Name of the person who carries this phone, spoken in alarms („Oma ist gestürzt“). Empty: unnamed. */
    /** Random id of this install, to tell the family phones apart. */
    fun deviceId(ctx: Context): String = prefs(ctx).getString("device_id", null)
        ?: java.util.UUID.randomUUID().toString().also { prefs(ctx).edit().putString("device_id", it).apply() }

    fun name(ctx: Context): String = prefs(ctx).getString(KEY_NAME, "")!!

    fun setName(ctx: Context, name: String) = prefs(ctx).edit().putString(KEY_NAME, name).apply()

    /** Omatelefon: family phones may ask for its location (A's choice; off by default). */
    fun locationSharing(ctx: Context): Boolean = prefs(ctx).getBoolean("location_sharing", false)

    fun setLocationSharing(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("location_sharing", on).apply()

    fun recordTraces(ctx: Context): Boolean = prefs(ctx).getBoolean("record_traces", false)

    fun setRecordTraces(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("record_traces", on).apply()

    fun activitySharing(ctx: Context): Boolean = prefs(ctx).getBoolean("activity_sharing", false)

    fun setActivitySharing(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("activity_sharing", on).apply()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
