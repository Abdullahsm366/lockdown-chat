package chat.lockdown.app

import android.app.Activity
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import chat.lockdown.core.AppLock
import chat.lockdown.core.Crypto
import chat.lockdown.core.b64
import chat.lockdown.core.unb64
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.Executors

/** @param touch the finger or face opens it too. @param canTouch this phone has one that Android counts as strong. @param renewed one was added or removed on the phone, so the number is needed once. */
data class LockView(val on: Boolean = false, val locked: Boolean = false, val afterMs: Long = 0, val touch: Boolean = false, val canTouch: Boolean = false, val renewed: Boolean = false,
    /** What was done from the locked page since the owner last looked. */ val used: Set<Used> = emptySet(), val talk: Boolean = false)
/** What someone did while the app was locked: a request for rescue went out, and for it sending was turned on or hidden mode ended. */
enum class Used { SENT, TURNED_ON, SHOWN }

/** The app's lock on this phone: the number, and the finger or face the phone knows. */
class Gate(private val ctx: Context, private val db: Db) {
    private val lock = AppLock({ db[it] }, { k, v -> db[k] = v }, SystemClock::elapsedRealtime, { Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT, 0).toString() })
    private val work = Executors.newSingleThreadExecutor()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var renewed = false
    /** Set on the main thread, so that the lock is there before the next picture is drawn. */
    var view by mutableStateOf(look()); private set
    val on get() = lock.on

    private fun look() = LockView(lock.on, lock.locked, lock.afterMs, lock.on && !db[TOUCH].isNullOrEmpty(), canTouch(), renewed, used(), db[TALK] == "1")
    fun refresh() { view = look() }
    fun away() { lock.away(); refresh() }
    fun back() { lock.back(); refresh() }
    fun waitMs() = lock.waitMs()

    private fun then(go: () -> Unit) { main.post { refresh(); go() } }
    fun open(pin: String, done: (AppLock.Tried) -> Unit) = work.execute {
        val r = lock.open(pin)
        // Whoever knows the number accepts the fingers and faces that are on the phone now
        if (r == AppLock.Tried.OPEN && !db[TOUCH].isNullOrEmpty() && Build.VERSION.SDK_INT >= 29 && (renewed || key() == null || signer() == null)) { db[TOUCH] = make().orEmpty(); renewed = false }
        then { done(r) }
    }
    fun set(pin: String?, done: () -> Unit) = work.execute { if (pin == null) { db[TOUCH] = ""; drop(); renewed = false }; lock.set(pin); then(done) }
    private fun used() = db[USED].orEmpty().split(' ').mapNotNull { n -> Used.entries.firstOrNull { it.name == n } }.toSet()
    /** Adds to what the owner will be told. Null after telling. */
    fun used(u: Used?) { db[USED] = if (u == null) "" else (used() + u).joinToString(" ") { it.name }; refresh() }
    /** Whether voices of push-to-talk may play by themselves while it is locked. */
    fun talk(yes: Boolean) { db[TALK] = if (yes) "1" else "0"; refresh() }
    val hushed get() = lock.locked && db[TALK] != "1"
    fun after(ms: Long) { lock.after(ms); refresh() }
    fun touch(yes: Boolean) = work.execute { if (yes && Build.VERSION.SDK_INT >= 29 && lock.on) db[TOUCH] = make().orEmpty() else { db[TOUCH] = ""; drop() }; renewed = false; then {} }

    // ---- Finger and face ----

    private fun canTouch() = when {
        Build.VERSION.SDK_INT >= 30 -> ctx.getSystemService(BiometricManager::class.java)?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
        // Whether it is a strong one shows only when the key is made
        Build.VERSION.SDK_INT == 29 -> @Suppress("DEPRECATION") (ctx.getSystemService(BiometricManager::class.java)?.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS)
        else -> false
    }

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun key() = try { store().getKey(ALIAS, null) as? PrivateKey } catch (e: java.security.GeneralSecurityException) { Faults.note("lock.key", "no key for the finger", e); null }
    private fun drop() { try { store().deleteEntry(ALIAS) } catch (e: java.security.KeyStoreException) { Faults.note("lock.drop", "the key of the lock stays", e) } }

    /** A key that signs only after a strong finger or face, and that the phone destroys when another one is added. Returns its public half. */
    @RequiresApi(29) private fun make(): String? = try {
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
            initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN).setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256)
                .setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true)
                .apply { if (Build.VERSION.SDK_INT >= 30) setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG) }.build())
            generateKeyPair().public.encoded.b64()
        }
    } catch (e: java.security.GeneralSecurityException) { Faults.note("lock.make", "no finger or face for the lock", e); null } catch (e: java.security.ProviderException) { Faults.note("lock.make", "no finger or face for the lock", e); null }

    /** Null when the fingers or faces of the phone changed since the key was made. */
    private fun signer(): Signature? = try { key()?.let { k -> Signature.getInstance(SIGN).apply { initSign(k) } } }
        catch (e: java.security.InvalidKeyException) { Log.i("lockdown", "the fingers or faces changed", e); null }

    private var asking: CancellationSignal? = null
    /** Shows the phone's own question. Nothing happens when it cannot, and the number always works. */
    fun ask(a: Activity) {
        if (Build.VERSION.SDK_INT < 29 || asking != null || !view.locked || !view.touch || !view.canTouch) return
        val s = signer(); if (s == null) { renewed = true; return refresh() }
        val t = Lang.wrap(a); val stop = CancellationSignal(); asking = stop
        BiometricPrompt.Builder(a).setTitle(t.getString(R.string.lock_touch_t)).setConfirmationRequired(false)
            .apply { if (Build.VERSION.SDK_INT >= 30) setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG) }
            .setNegativeButton(t.getString(R.string.lock_use_pin), a.mainExecutor) { _, _ -> asking = null }.build()
            .authenticate(BiometricPrompt.CryptoObject(s), stop, a.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) { asking = null; if (r.cryptoObject?.signature?.let(::proves) == true) { lock.opened(); refresh() } }
                override fun onAuthenticationError(code: Int, text: CharSequence?) { asking = null }
            })
    }
    fun stopAsking() { asking?.cancel(); asking = null }
    /** The word of the phone is not enough: its key must have signed what was made up just now. */
    private fun proves(s: Signature): Boolean = try {
        val b = Crypto.randomBytes(32); s.update(b); val sig = s.sign()
        val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(db[TOUCH]?.unb64() ?: return false))
        Signature.getInstance(SIGN).run { initVerify(pub); update(b); verify(sig) }
    } catch (e: java.security.GeneralSecurityException) { Faults.note("lock.open", "the finger or face did not open", e); false }

    private companion object { const val ALIAS = "lock-touch"; const val TOUCH = "lock.touch"; const val USED = "lock.used"; const val TALK = "lock.talk"; const val SIGN = "SHA256withECDSA" }
}
