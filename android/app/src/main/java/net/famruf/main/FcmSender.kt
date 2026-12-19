package net.famruf.main

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONObject

/**
 * Caller side of step 0: sends a high-priority FCM data message to the
 * callee's topic through the FCM HTTP v1 API. Blocking; call off the main
 * thread. Step 1 moves this to the server.
 */
object FcmSender {
    private const val SCOPE = "https://www.googleapis.com/auth/firebase.messaging"
    private var cachedToken: String? = null
    private var cachedUntil = 0L

    @Synchronized
    private fun accessToken(): String {
        val now = System.currentTimeMillis()
        cachedToken?.let { if (now < cachedUntil) return it }
        val body = "grant_type=" + URLEncoder.encode("urn:ietf:params:oauth:grant-type:jwt-bearer", "UTF-8") +
            "&assertion=" + URLEncoder.encode(Jwt.googleAssertion(SCOPE), "UTF-8")
        val json = JSONObject(post("https://oauth2.googleapis.com/token", body,
            "application/x-www-form-urlencoded", null))
        val token = json.getString("access_token")
        cachedToken = token
        cachedUntil = now + (json.optLong("expires_in", 3600) - 120) * 1000
        return token
    }

    /** Returns the FCM message name on success; throws on failure. */
    fun send(topic: String, data: Map<String, String>, ttlSeconds: Int = 30): String {
        val dataJson = JSONObject().apply { data.forEach { (k, v) -> put(k, v) } }
        val message = JSONObject()
            .put("topic", topic)
            .put("data", dataJson)
            .put("android", JSONObject().put("priority", "HIGH").put("ttl", "${ttlSeconds}s"))
        val url = "https://fcm.googleapis.com/v1/projects/${BuildConfig.FIREBASE_PROJECT_ID}/messages:send"
        val resp = post(url, JSONObject().put("message", message).toString(),
            "application/json; charset=UTF-8", accessToken())
        return JSONObject(resp).optString("name")
    }

    private fun post(url: String, body: String, contentType: String, bearer: String?): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", contentType)
            if (bearer != null) conn.setRequestProperty("Authorization", "Bearer $bearer")
            conn.outputStream.use { it.write(body.toByteArray()) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw RuntimeException("HTTP $code: ${text.take(300)}")
            return text
        } finally {
            conn.disconnect()
        }
    }
}
