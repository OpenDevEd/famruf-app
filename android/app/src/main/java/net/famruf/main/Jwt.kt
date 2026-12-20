package net.famruf.main

import android.util.Base64
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

/**
 * Minimal JWT signing for step 0 (no server yet):
 *  - LiveKit access tokens (HS256 with the LiveKit API secret);
 *  - Google OAuth assertions (RS256 with the Firebase service-account key),
 *    exchanged for an access token to call the FCM HTTP v1 API.
 * Step 1 moves both to the server.
 */
object Jwt {
    private fun b64(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    private fun b64(json: JSONObject) = b64(json.toString().toByteArray())

    private fun now() = System.currentTimeMillis() / 1000

    /** [name]: shown to the others in the call (participant list). */
    fun livekitToken(identity: String, room: String, ttlSeconds: Long = 3600, name: String = identity): String {
        val header = JSONObject().put("alg", "HS256").put("typ", "JWT")
        val video = JSONObject()
            .put("room", room)
            .put("roomJoin", true)
            .put("canPublish", true)
            .put("canSubscribe", true)
        val claims = JSONObject()
            .put("iss", BuildConfig.LIVEKIT_API_KEY)
            .put("sub", identity)
            .put("name", name)
            .put("nbf", now() - 10)
            .put("exp", now() + ttlSeconds)
            .put("video", video)
        val input = b64(header) + "." + b64(claims)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(BuildConfig.LIVEKIT_API_SECRET.toByteArray(), "HmacSHA256"))
        return input + "." + b64(mac.doFinal(input.toByteArray()))
    }

    fun googleAssertion(scope: String): String {
        val header = JSONObject().put("alg", "RS256").put("typ", "JWT")
        val claims = JSONObject()
            .put("iss", BuildConfig.SA_CLIENT_EMAIL)
            .put("scope", scope)
            .put("aud", "https://oauth2.googleapis.com/token")
            .put("iat", now() - 10)
            .put("exp", now() + 3000)
        val input = b64(header) + "." + b64(claims)
        val pem = BuildConfig.SA_PRIVATE_KEY
            .replace("-----BEGIN PRIVATE KEY-----", "")
            .replace("-----END PRIVATE KEY-----", "")
            .replace(Regex("\\s"), "")
        val key = KeyFactory.getInstance("RSA")
            .generatePrivate(PKCS8EncodedKeySpec(Base64.decode(pem, Base64.DEFAULT)))
        val sig = Signature.getInstance("SHA256withRSA").apply {
            initSign(key)
            update(input.toByteArray())
        }
        return input + "." + b64(sig.sign())
    }
}
