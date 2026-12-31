package chat.lockdown.core

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * A new version of this app, as its maker signed it. Phones and servers only pass it on, so what counts is the
 * signature and not who it came from. [json] is the signed text as it arrived, to hand to the next server.
 */
class AppRelease private constructor(val version: String, val code: Long, val edition: String, val notes: String, val size: Long, val sha256: String, val json: String) {
    /** Reads the whole file. */
    fun matches(f: File): Boolean = f.length() == size && sha256 == f.inputStream().use { s ->
        val h = MessageDigest.getInstance("SHA-256"); val b = ByteArray(64 * 1024)
        while (true) { val n = s.read(b); if (n < 0) break; h.update(b, 0, n) }
        Bytes.hex(h.digest())
    }

    companion object {
        /** Keys whose updates are accepted. To move to a new key, publish a version signed with the old one that lists both. */
        val KEYS = listOf("8da71ae0c869f39ba70ebf3eeb4e2f889a23eab100c1d2d41da3c26c63d9f85f")
        private const val MAX_TEXT = 200_000
        private const val MAX_SIZE = 200L shl 20
        private val VERSION = Regex("[0-9]{1,3}(\\.[0-9]{1,3}){2}")

        /** Null unless one of [keys] signed it and it describes this app. */
        fun open(json: String, keys: List<String> = KEYS): AppRelease? = try {
            val o = Outside.obj(json.takeIf { it.length <= MAX_TEXT } ?: "")
            val raw = o.getString("release").unb64() ?: return null
            val sig = o.getString("sig").unb64() ?: return null
            val signed = "LDC1-release\n".toByteArray() + raw
            if (keys.none { Crypto.verify(Bytes.unhex(it), signed, sig) }) null else {
                val r = Outside.obj(raw.toString(Charsets.UTF_8)); val files = r.getJSONArray("files"); val f = files.getJSONObject(0)
                AppRelease(r.getString("version"), r.getLong("code"), r.getString("edition"), r.optString("notes"), f.getLong("size"), f.getString("sha256"), json)
                    .takeIf { r.getString("product") == "android" && files.length() == 1 && VERSION.matches(it.version) && it.code > 0 && it.size in 1..MAX_SIZE && ServerInfo.isHex64(it.sha256) }
            }
        } catch (_: JSONException) { null }
    }
}

/** Updates on the server of one session. Every call blocks, so use a thread of your own. */
class ReleaseHttp(client: OkHttpClient, private val base: HttpUrl) {
    /** Sets this phone's unfinished upload apart from everybody else's. No server learns what another one was told. */
    private val sender = Bytes.hex(Crypto.sha256(SEED + "${base.host}:${base.port}".toByteArray()))
    private val http = client.newBuilder().addInterceptor { it.proceed(it.request().newBuilder().header("LDC-Sender", sender).build()) }.build()
    val files = BlobHttp(http, base, "v1/release/file")
    private fun url(path: String) = base.newBuilder().addPathSegments(path).build()

    /** The newest version that the server has, or null when it has none. */
    fun latest(): String? = http.newCall(Request.Builder().url(url("v1/release/android")).build()).execute().use { r ->
        if (r.code == 404) null else if (!r.isSuccessful) throw BlobHttp.Refused(r.code) else text(r)
    }

    private fun text(r: Response): String {
        r.body.source().request(MAX + 1)
        if (r.body.source().buffer.size > MAX) throw IOException("too long")
        return r.body.string()
    }

    /** Offers a version to the server. Gives how much of the file it has already, or null when it does not need it. */
    fun offer(a: AppRelease): Long? = http.newCall(Request.Builder().url(url("v1/release")).post(a.json.toRequestBody("application/json".toMediaType())).build()).execute().use { r ->
        if (r.code == 409 || r.code == 404 || r.code == 405) return null
        if (!r.isSuccessful) throw BlobHttp.Refused(r.code)
        try { Outside.obj(text(r)).getJSONArray("need").let { n -> if (n.length() == 0) null else n.getJSONObject(0).getLong("have").coerceIn(0, a.size - 1) } }
        catch (e: JSONException) { throw IOException(e) }
    }
    private companion object {
        const val MAX = 200_000L
        /** New each time the app starts. */
        val SEED = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
    }
}
