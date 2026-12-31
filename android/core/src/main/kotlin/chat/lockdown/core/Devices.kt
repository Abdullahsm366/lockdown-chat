package chat.lockdown.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.security.GeneralSecurityException
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * Several devices of one person. The account is the identity of the first device, the main one. It signs a list of the
 * others, and each of them signs that it agrees. No private key is on two devices.
 */

private const val MOST_TIME = 1L shl 53
private fun goodTime(ts: Long) = ts in 1..MOST_TIME
private fun isId(s: String) = ServerInfo.isHex64(s)
private fun signed(id: String, text: String, sig: String) = isId(id) && Crypto.verify(Bytes.unhex(id), text.toByteArray(), sig.unb64() ?: ByteArray(0))
private fun JSONObject.whole(name: String): Long = when (val v = opt(name)) { is Int -> v.toLong(); is Long -> v; else -> 0 }

/** One device in a list. [sig] is its own consent. */
data class DeviceEntry(val id: String, val ts: Long, val sig: String) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("ts", ts).put("sig", sig)
    companion object {
        fun consentText(account: String, id: String, ts: Long) = "LDC1-dev-in\n$account\n$id\n$ts"
        /** What a device signs to become part of an account. */
        fun consent(account: String, me: Identity, ts: Long) = DeviceEntry(me.id, ts, Crypto.sign(me.signSeed, consentText(account, me.id, ts).toByteArray()).b64())
        fun from(o: JSONObject) = DeviceEntry(o.optString("id"), o.whole("ts"), o.optString("sig"))
    }
}

/** The signed list of an account. [rk] is reserved for the fingerprint of a recovery key on paper. */
data class DeviceList(val account: String, val n: Long, val ts: Long, val rk: String, val devices: List<DeviceEntry>, val sig: String) {
    /** Does not depend on the order in which the devices came. */
    fun text(): String = "LDC1-devs\n$account\n$n\n$ts\n$rk\n" + devices.sortedBy { it.id }.joinToString("") { "${it.id},${it.ts}\n" }
    val ids: List<String> get() = devices.map { it.id }

    /** The form first and the signatures last, because they cost the most. */
    fun isValid(): Boolean {
        if (!isId(account) || n !in 1..MOST_TIME || !goodTime(ts) || rk.isNotEmpty() && !isId(rk) || devices.size > MOST) return false
        if (devices.any { !isId(it.id) || it.id == account || !goodTime(it.ts) } || ids.toSet().size != devices.size) return false
        return signed(account, text(), sig) && devices.all { signed(it.id, DeviceEntry.consentText(account, it.id, it.ts), it.sig) }
    }

    /** Is this the account or one of its devices? */
    fun has(id: String) = id == account || devices.any { it.id == id }

    /** Does this take the place of [old]? Both are valid. A list that changes the recovery key does not count, because nothing here can check it yet. */
    fun newerThan(old: DeviceList?): Boolean = when {
        old == null -> true
        account != old.account || old.rk.isNotEmpty() && rk != old.rk -> false
        n != old.n -> n > old.n
        ts != old.ts -> ts > old.ts
        else -> Bytes.hex(Crypto.sha256(text().toByteArray())) < Bytes.hex(Crypto.sha256(old.text().toByteArray()))
    }

    fun toJson(): JSONObject = JSONObject().put("acct", account).put("n", n).put("ts", ts).put("rk", rk).put("devs", JSONArray(devices.map { it.toJson() })).put("sig", sig)

    companion object {
        /** Besides the main device. */
        const val MOST = 4
        fun sign(me: Identity, n: Long, ts: Long, rk: String, devices: List<DeviceEntry>) =
            DeviceList(me.id, n, ts, rk, devices, "").let { it.copy(sig = Crypto.sign(me.signSeed, it.text().toByteArray()).b64()) }

        /** Reads the form only. Call [isValid] before using it. */
        fun from(o: JSONObject?): DeviceList? {
            val devs = o?.optJSONArray("devs") ?: return null
            if (devs.length() > MOST) return null
            return DeviceList(o.optString("acct"), o.whole("n"), o.whole("ts"), o.optString("rk"), (0 until devs.length()).map { DeviceEntry.from(devs.optJSONObject(it) ?: return null) }, o.optString("sig"))
        }
    }
}

/** Two accounts of one person become one: [from] goes and becomes a device of [to]. Both sign it, and either can stop it during the wait. */
data class Merge(val from: String, val to: String, val ts: Long, val sigFrom: String, val sigTo: String) {
    private fun text() = "LDC1-merge\n$from\n$to\n$ts"
    val fromAgrees: Boolean get() = isId(from) && isId(to) && from != to && goodTime(ts) && signed(from, text(), sigFrom)
    fun isValid() = fromAgrees && signed(to, text(), sigTo)
    /** The second signature, by the account that stays. */
    fun agree(me: Identity): Merge? = if (me.id != to || !fromAgrees) null else copy(sigTo = Crypto.sign(me.signSeed, text().toByteArray()).b64())
    fun stop(me: Identity) = MergeStop(from, to, ts, me.id, Crypto.sign(me.signSeed, MergeStop.text(from, to, ts).toByteArray()).b64())
    fun toJson(): JSONObject = JSONObject().put("from", from).put("to", to).put("ts", ts).put("sigFrom", sigFrom).also { if (sigTo.isNotEmpty()) it.put("sigTo", sigTo) }

    companion object {
        /** The first signature, by the account that goes. */
        fun propose(me: Identity, to: String, ts: Long) = Merge(me.id, to, ts, "", "").let { it.copy(sigFrom = Crypto.sign(me.signSeed, it.text().toByteArray()).b64()) }
        fun from(o: JSONObject?) = o?.let { Merge(it.optString("from"), it.optString("to"), it.whole("ts"), it.optString("sigFrom"), it.optString("sigTo")) }
    }
}

data class MergeStop(val from: String, val to: String, val ts: Long, val by: String, val sig: String) {
    fun isValid() = isId(from) && isId(to) && from != to && goodTime(ts) && (by == from || by == to) && signed(by, text(from, to, ts), sig)
    fun stops(m: Merge) = from == m.from && to == m.to && ts == m.ts
    fun toJson(): JSONObject = JSONObject().put("from", from).put("to", to).put("ts", ts).put("by", by).put("sig", sig)

    companion object {
        fun text(from: String, to: String, ts: Long) = "LDC1-merge-stop\n$from\n$to\n$ts"
        fun from(o: JSONObject?) = o?.let { MergeStop(it.optString("from"), it.optString("to"), it.whole("ts"), it.optString("by"), it.optString("sig")) }
    }
}

/** What finds the other device: eight letters, typed or in a QR code. They protect nothing. */
data class LinkCode(val code: String, val use: String = "", val server: String = "", /** The account that shows the code, if it was scanned from the main device. */ val account: String = "") {
    fun toText(isNew: Boolean) = "ldc-link:1?r=$code&s=$server&u=$use&w=" + if (isNew) "new" else "has&a=$account"
    val typed: String get() = code.chunked(4).joinToString("-")

    companion object {
        private const val LETTERS = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
        private const val HEAD = "ldc-link:1?"
        fun fresh(): String = java.security.SecureRandom().let { r -> String(CharArray(8) { LETTERS[r.nextInt(LETTERS.length)] }) }

        /** Reads what a person typed, or the text of a QR code. */
        fun read(s: String): LinkCode? {
            var typed = s.trim(); var use = ""; var server = ""; var account = ""
            if (typed.startsWith(HEAD)) {
                val q = typed.removePrefix(HEAD).split('&').mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
                typed = q["r"].orEmpty(); use = q["u"].orEmpty(); server = q["s"].orEmpty()
                if (use !in Linking.USES || !isId(server)) return null
                if (q["w"] == "has") account = q["a"].orEmpty().also { if (!isId(it)) return null } else if (q["w"] != "new") return null
            }
            val code = typed.filterNot { it == ' ' || it == '-' }.uppercase(java.util.Locale.ROOT)
            return if (code.length == 8 && code.all { it in LETTERS }) LinkCode(code, use, server, account) else null
        }
    }
}

/** The account key on paper: 32 bytes and a check, in groups of four. Whoever has it is the account. */
object Recovery {
    private const val LETTERS = "ABCDEFGHJKMNPQRSTVWXYZ0123456789"
    private fun sum(seed: ByteArray) = Crypto.sha256("LDC1-recovery\n".toByteArray(), seed).copyOf(3)

    fun code(seed: ByteArray): String {
        require(seed.size == 32)
        val raw = seed + sum(seed)
        return raw.asList().chunked(5).joinToString("") { five ->
            val v = five.fold(0L) { a, b -> (a shl 8) or (b.toLong() and 0xff) }
            String(CharArray(8) { LETTERS[((v ushr (35 - 5 * it)) and 31).toInt()] })
        }.chunked(4).joinToString("-")
    }

    /** @return the account key, or null if anything was mistyped. */
    fun read(text: String): ByteArray? {
        val s = text.uppercase(java.util.Locale.ROOT).replace('O', '0').replace('I', '1').replace('L', '1').filter { it in LETTERS }
        if (s.length != 56) return null
        val raw = s.chunked(8).flatMap { g -> val v = g.fold(0L) { a, c -> (a shl 5) or LETTERS.indexOf(c).toLong() }; (4 downTo 0).map { (v ushr (8 * it)).toByte() } }.toByteArray()
        val seed = raw.copyOf(32)
        return seed.takeIf { MessageDigest.isEqual(sum(it), raw.copyOfRange(32, 35)) }
    }
}

/** An attempt to link that is over. */
class LinkFault(message: String = "link_failed") : Exception(message)

/**
 * One side of the exchange that links two devices. N is the new device, P the main one. Each step can be taken once
 * and in order, and any fault ends the attempt.
 */
class Linking(private val use: String, private val server: String, val isNew: Boolean, private val me: Identity) {
    private enum class Step { DEAD, START, COMMITTED, CHOSEN, /** Both have the transcript, and the digits are being typed. */ SHOWN, PROVED, OPEN }
    class Reveal(val box: ByteArray, val id: ByteArray, val r: ByteArray)

    private var step = Step.START
    private var seed: ByteArray? = null
    private var wanted: ByteArray? = null
    private var commit = ByteArray(0)
    private var idP = ByteArray(0); private var rP = ByteArray(0)
    private var reveal: Reveal? = null
    private var t = ByteArray(0)
    private var tries = 0
    private var mine: ByteArray? = null; private var theirs: ByteArray? = null
    private var sent = 0L; private var got = 0L

    init { if (use !in USES || !isId(server)) throw LinkFault() }

    /** The identity on the other side, once it is known. */
    val other: String get() = Bytes.hex(if (isNew) idP else reveal?.id ?: ByteArray(0))
    val started: Boolean get() = step != Step.START
    val dead: Boolean get() = step == Step.DEAD
    /** Has the other side come as far as an attempt that counts? */
    val reached: Boolean get() = step >= Step.SHOWN

    fun fail(): LinkFault { step = Step.DEAD; seed?.fill(0); mine?.fill(0); theirs?.fill(0); seed = null; mine = null; theirs = null; return LinkFault() }
    private fun at(new: Boolean, s: Step) { if (isNew != new || step != s) throw fail() }

    /** The first message, from N. @param scanned the account in a code that P showed, or empty */
    fun commit(scanned: String): ByteArray = commitWith(scanned, Crypto.randomBytes(32), Crypto.randomBytes(32))
    internal fun commitWith(scanned: String, box: ByteArray, r: ByteArray): ByteArray {
        at(true, Step.START)
        if (scanned.isNotEmpty()) wanted = if (isId(scanned)) Bytes.unhex(scanned) else throw fail()
        seed = box
        val v = Reveal(Crypto.boxPublic(box), me.signPub, r)
        reveal = v; commit = commitment(v); step = Step.COMMITTED
        return commit
    }

    /** The second message, from P: its identity and a random value. */
    fun choose(c: ByteArray): Pair<ByteArray, ByteArray> = chooseWith(c, Crypto.randomBytes(32))
    internal fun chooseWith(c: ByteArray, r: ByteArray): Pair<ByteArray, ByteArray> {
        at(false, Step.START)
        if (c.size != 32) throw fail()
        commit = c.copyOf(); idP = me.signPub; rP = r; step = Step.CHOSEN
        return idP to rP
    }

    /** The third message, from N. */
    fun reveal(id: ByteArray, r: ByteArray): Reveal {
        at(true, Step.COMMITTED)
        val v = reveal!!
        if (id.size != 32 || r.size != 32 || wanted?.contentEquals(id) == false || id.contentEquals(v.id)) throw fail()
        idP = id.copyOf(); rP = r.copyOf(); t = transcript(v); step = Step.SHOWN
        return v
    }

    /** P reads the third message. */
    fun check(v: Reveal) {
        at(false, Step.CHOSEN)
        if (v.box.size != Crypto.BOX_PUB || v.id.size != 32 || v.r.size != 32 || v.id.contentEquals(idP) || !MessageDigest.isEqual(commitment(v), commit)) throw fail()
        reveal = v; t = transcript(v); step = Step.SHOWN
    }

    /** What this side shows. N shows it at once, P only after its own check. */
    val digits: String get() = if (isNew && step == Step.SHOWN) six(N_SHOWS) else if (!isNew && step >= Step.PROVED) six(P_SHOWS) else ""
    /** Does the person have to type here what the other side shows? A scanned code already named P. */
    val needsDigits: Boolean get() = !isNew || wanted == null

    /** After three wrong entries the attempt is over. */
    fun typed(text: String): Boolean {
        if (step != Step.SHOWN) throw fail()
        val d = text.mapNotNull { c -> Character.digit(c, 10).takeIf { it >= 0 } }.joinToString("")
        if (MessageDigest.isEqual(d.toByteArray(), six(if (isNew) P_SHOWS else N_SHOWS).toByteArray())) { step = Step.PROVED; return true }
        if (++tries >= 3) throw fail()
        return false
    }

    /** The keys of the channel, from P. */
    fun keys(): ByteArray {
        at(false, Step.PROVED)
        val p = Crypto.randomBytes(32); val n = Crypto.randomBytes(32)
        val plain = JSONObject().put("kP", p.b64()).put("kN", n.b64()).put("sig", Crypto.sign(me.signSeed, keysText(p, n)).b64())
        val out = try { Crypto.sealTo(reveal!!.box, INFO, t, plain.toString().toByteArray()) } catch (_: RuntimeException) { throw fail() }
        open(p, n)
        return out
    }

    /** N reads them. Without a scanned code the digits come first. */
    fun takeKeys(msg: ByteArray) {
        if (isNew && step == Step.SHOWN && wanted != null) step = Step.PROVED
        at(true, Step.PROVED)
        val o = try { Crypto.openWith(seed!!, INFO, t, msg)?.let { Outside.obj(String(it)) } } catch (_: JSONException) { null } ?: throw fail()
        fun part(k: String, size: Int) = o.optString(k).unb64()?.takeIf { it.size == size } ?: throw fail()
        val p = part("kP", 32); val n = part("kN", 32)
        if (!Crypto.verify(idP, keysText(p, n), part("sig", 64))) throw fail()
        open(n, p)
    }

    private fun open(mine: ByteArray, theirs: ByteArray) { this.mine = mine; this.theirs = theirs; seed?.fill(0); seed = null; step = Step.OPEN }

    /** These carry the rest: the account, the consent and the list. The counter travels in front. */
    fun seal(plain: ByteArray): ByteArray {
        if (step != Step.OPEN) throw fail()
        return Bytes.u64(sent) + gcm(Cipher.ENCRYPT_MODE, mine!!, sent++).doFinal(plain)
    }
    fun open(msg: ByteArray): ByteArray {
        if (step != Step.OPEN || msg.size < 24 || Bytes.readU64(msg, 0) != got) throw fail()
        return try { gcm(Cipher.DECRYPT_MODE, theirs!!, got++).doFinal(msg, 8, msg.size - 8) } catch (_: GeneralSecurityException) { throw fail() }
    }
    private fun gcm(mode: Int, key: ByteArray, n: Long) = Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, ByteArray(4) + Bytes.u64(n))); updateAAD(t) }

    private fun commitment(v: Reveal) = hash("LDC1-link-1", use.toByteArray(), server.toByteArray(), v.box, v.id, v.r)
    private fun transcript(v: Reveal) = hash("LDC1-link-2", use.toByteArray(), server.toByteArray(), commit, idP, rP, v.box, v.id, v.r)
    private fun six(label: String) = java.lang.Long.remainderUnsigned(Bytes.readU64(hash(label, t), 0), 1_000_000).toString().padStart(6, '0')
    private fun keysText(p: ByteArray, n: ByteArray) = "LDC1-link\n${Bytes.hex(hash("", t, p, n))}".toByteArray()
    /** Each part after its length, so that no two different lists give the same bytes. */
    private fun hash(label: String, vararg parts: ByteArray) = Crypto.sha256(label.toByteArray(), *parts.flatMap { listOf(Bytes.u32(it.size.toLong()), it) }.toTypedArray())

    companion object {
        const val LINK = "link"; const val MERGE = "merge"
        val USES = listOf(LINK, MERGE, "move")
        private const val N_SHOWS = "LDC1-link-sas"
        private const val P_SHOWS = "LDC1-link-sas2"
        private val INFO = "LDC2-link".toByteArray()
    }
}
