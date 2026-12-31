package chat.lockdown.app

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import chat.lockdown.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Private keys are stored encrypted by a key that never leaves the Android Keystore. */
object Keys {
    private const val ALIAS = "identity-wrap"
    private const val ROW = "identity"

    fun loadOrCreate(db: Db): Identity {
        val o = db[ROW]?.let { JSONObject(String(unwrap(ALIAS, requireNotNull(it.unb64())))) }
        if (o != null) {
            val a = o.getJSONArray("box")
            return Identity(o.getString("sign").unb64()!!, List(a.length()) { i -> a.getJSONObject(i).let { BoxKey(it.getString("seed").unb64()!!, it.getLong("created"), it.getLong("retired")) } })
        }
        return Identity(Crypto.randomBytes(32), listOf(BoxKey(Crypto.randomBytes(32), System.currentTimeMillis()))).also { save(db, it) }
    }

    /** Called after every rotation: replaces the whole list, so an erased key is gone from it. */
    fun save(db: Db, me: Identity) {
        val box = JSONArray(me.boxKeys.map { JSONObject().put("seed", it.seed.b64()).put("created", it.createdMs).put("retired", it.retiredMs) })
        val raw = JSONObject().put("sign", me.signSeed.b64()).put("box", box).toString().toByteArray()
        db[ROW] = wrap(ALIAS, raw).b64()
    }

    /** Encrypts [raw] with the Keystore's key [alias], which is made on first use. */
    fun wrap(alias: String, raw: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.ENCRYPT_MODE, existing(alias) ?: create(alias)); iv + doFinal(raw) }
    fun unwrap(alias: String, b: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, existing(alias) ?: throw java.security.KeyException("no $alias"), GCMParameterSpec(128, b, 0, 12)) }.doFinal(b, 12, b.size - 12)
    fun exists(alias: String) = keystore().containsAlias(alias)

    private fun keystore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun existing(alias: String) = keystore().getKey(alias, null) as? SecretKey
    private fun create(alias: String): SecretKey {
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            generateKey()
        }
    }
}
