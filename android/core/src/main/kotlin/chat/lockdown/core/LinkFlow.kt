package chat.lockdown.core

import org.json.JSONException
import org.json.JSONObject

/**
 * One attempt to link two devices through the meeting place of a server, or to join two accounts. The new device has a
 * connection for this alone, the other one uses its own. [Linking] has the exchange itself. Call from the engine's thread.
 */
class LinkFlow(private val engine: Engine, val use: String, val isNew: Boolean, private val typed: LinkCode?, private val server: String, private val now: () -> Long, private val host: Host) {
    interface Host {
        fun changed()
        /** My conversations, so that the person can choose which account stays. */
        fun chats(): Int
        /** The new device closes the connection that was only for this. */
        fun over(done: Boolean) {}
    }
    enum class Step {
        /** Looking for the other device. */ OPEN,
        /** The new device shows six digits. The other one waits for them to be typed. */ DIGITS,
        /** The main device shows six digits of its own. */ REPLY,
        /** The new device shows whose account it is, and asks. */ CONFIRM,
        SAVING, DONE, FAILED
    }
    /** What the screen shows. @property code only where it is shown and not typed @property type may digits be typed here now? */
    data class View(val use: String, val isNew: Boolean, val step: Step, val why: String, val code: String, val qr: String, val waiting: Boolean, val digits: String, val type: Boolean, val wrong: Int, val name: String, val label: String, val more: Int, val chats: Int, val myChats: Int)

    private val family = engine.family
    private val code = typed ?: LinkCode(LinkCode.fresh(), use, server, if (isNew) "" else engine.me.id)
    private val end = Linking(use, server, isNew, engine.me)
    var step = Step.OPEN; private set
    private var why = ""; private var wrong = 0
    private var name = ""; private var label = ""; private var more = 0; private var chats = 0
    private var proved = false; private var keys: ByteArray? = null; private var early: ByteArray? = null; private var right = false
    private var send: ((JSONObject) -> Unit)? = null
    val running get() = step != Step.DONE && step != Step.FAILED

    fun view() = View(use, isNew, step, why, if (typed == null && step == Step.OPEN) code.typed else "", if (typed == null && step == Step.OPEN) code.toText(isNew) else "", send != null,
        end.digits, step == Step.DIGITS && !right && (!isNew || end.needsDigits), wrong, name, label, more, chats, host.chats())

    /** The connection is there. */
    fun opened(send: (JSONObject) -> Unit) {
        if (!running) return
        this.send = send
        send(JSONObject().put("t", "link.open").put("r", code.code).put("w", if (isNew) "new" else "has")); host.changed()
    }
    fun lost(code: String?) { send = null; fail(code?.takeIf { it in ERRORS } ?: "away") }
    fun stop() = fail("stopped")

    private fun fail(why: String) {
        if (!running) return
        send?.invoke(JSONObject().put("t", "link.end").put("why", if (why == "digits" || why == "stopped") why else "failed"))
        send = null; step = Step.FAILED; this.why = why; end.fail()
        if (!isNew && proved) family.linkFailed()
        host.changed(); host.over(false)
    }

    /** One frame from the server. */
    fun take(o: JSONObject) {
        if (!running) return
        when (o.optString("t")) {
            "link.open" -> if (isNew && !end.started && o.optBoolean("met") && o.optString("r") == code.code) put(JSONObject().put("c", end.commit(typed?.account.orEmpty()).b64()))
            "link.end", "error" -> { send = null; val w = o.optString("why").ifEmpty { o.optString("code") }; fail(w.takeIf { it in ERRORS } ?: "link_failed") }
            "link" -> guard { frame(Outside.obj(String(o.optString("data").unb64() ?: throw LinkFault()))) }
        }
        host.changed()
    }
    private fun guard(f: () -> Unit) { try { f() } catch (_: LinkFault) { fail("link_failed") } catch (_: JSONException) { fail("link_failed") } }
    private fun put(o: JSONObject) { send?.invoke(JSONObject().put("t", "link").put("data", o.toString().toByteArray().b64())) }
    private fun say(o: JSONObject) = put(JSONObject().put("b", end.seal(o.toString().toByteArray()).b64()))
    private fun JSONObject.part(k: String) = optString(k).unb64() ?: throw LinkFault()

    private fun frame(f: JSONObject) {
        when {
            f.has("b") -> {
                val b = f.part("b")
                if (isNew && step == Step.DIGITS && !right) { if (keys == null || early != null) throw LinkFault(); early = b; return }
                val o = Outside.obj(String(end.open(b)))
                if (isNew) mainSays(o) else newSays(o)
            }
            isNew && f.has("k") -> { if (keys != null || step != Step.DIGITS) throw LinkFault(); keys = f.part("k"); if (!end.needsDigits) right = true; openKeys() }
            isNew -> { val v = end.reveal(f.part("id"), f.part("r")); step = Step.DIGITS; put(JSONObject().put("e", v.box.b64()).put("id", v.id.b64()).put("r", v.r.b64())) }
            f.has("c") -> { val (id, r) = end.choose(f.part("c")); put(JSONObject().put("id", id.b64()).put("r", r.b64())) }
            else -> {
                val id = f.part("id")
                if (use == Linking.LINK && Bytes.hex(id) == engine.me.id) throw LinkFault()
                end.check(Linking.Reveal(f.part("e"), id, f.part("r"))); step = Step.DIGITS; proved = true
            }
        }
    }
    /** Goes on once the keys are here and the digits are right, in whichever order. */
    private fun openKeys() {
        val k = keys ?: return
        if (!right) return
        end.takeKeys(k); early?.let { mainSays(Outside.obj(String(end.open(it)))) }; early = null
    }

    /** What the other device shows. @return false if it is wrong */
    fun type(digits: String): Boolean {
        if (step != Step.DIGITS || right || isNew && !end.needsDigits) return false
        val ok = try { end.typed(digits) } catch (_: LinkFault) { fail("digits"); return false }
        if (!ok) { wrong++; host.changed(); return false }
        right = true
        guard {
            if (isNew) openKeys() else {
                put(JSONObject().put("k", end.keys().b64()))
                say(JSONObject().put("name", family.host.common()?.name ?: "").put("label", family.host.label()).put("more", family.list?.devices?.size ?: 0).put("chats", host.chats()))
                step = Step.REPLY
            }
        }
        host.changed(); return true
    }

    /** The person on the new device says yes to the account it showed. */
    fun agree() {
        if (!isNew || step != Step.CONFIRM) return
        val d = DeviceEntry.consent(end.other, engine.me, now())
        step = Step.SAVING
        guard { say(JSONObject().put("card", (family.host.card() ?: throw LinkFault()).toJson()).put("dev", d.toJson()).put("label", family.host.label()).apply { if (use == Linking.MERGE) put("merge", Merge.propose(engine.me, end.other, d.ts).toJson()) }) }
        host.changed()
    }

    private fun mainSays(o: JSONObject) {
        val l = DeviceList.from(o.optJSONObject("list"))
        when {
            l == null && step == Step.DIGITS -> {
                name = o.optString("name").takeIf(Card::validName) ?: throw LinkFault()
                label = Family.clean(o.optString("label")); more = o.optInt("more"); chats = o.optInt("chats"); step = Step.CONFIRM
            }
            l != null && step == Step.SAVING && l.account == end.other -> {
                val cards = o.optJSONArray("cards")?.objects()?.take(DeviceList.MOST + 1)?.mapNotNull(::cardFrom) ?: throw LinkFault()
                val names = o.optJSONObject("names")?.let { n -> n.keys().asSequence().take(20).associateWith(n::optString) }.orEmpty() + (l.account to label)
                if (use == Linking.MERGE) family.goes(Merge.from(o.optJSONObject("merge")) ?: throw LinkFault(), l, cards, label) else family.join(l, cards, names)
                say(JSONObject().put("ok", true)); step = Step.DONE; host.over(true)
            }
            else -> throw LinkFault()
        }
    }

    private fun newSays(o: JSONObject) {
        if (o.optBoolean("ok") && step == Step.SAVING) { step = Step.DONE; send?.invoke(JSONObject().put("t", "link.end").put("why", "done")); return host.over(true) }
        val card = o.optJSONObject("card")?.let(::cardFrom); val dev = o.optJSONObject("dev")?.let(DeviceEntry::from); val half = Merge.from(o.optJSONObject("merge"))
        if (step != Step.REPLY || card?.signPub == null || dev == null || dev.id != end.other || (use == Linking.MERGE) != (half != null)) throw LinkFault()
        label = Family.clean(o.optString("label"))
        val m = if (half != null) family.agree(half, dev, card) else null.also { family.add(dev, card, label) }
        proved = false; family.linkWorked(dev.id, label); step = Step.SAVING
        say(JSONObject().put("list", family.list!!.toJson()).put("cards", org.json.JSONArray(family.cardsForNew().map { it.toJson() })).put("names", JSONObject(family.names())).apply { if (m != null) put("merge", m.toJson()) })
    }

    companion object {
        /** What the screen has words for. */
        val ERRORS = setOf("link_busy", "link_full", "not_primary", "slow_down", "bad_request", "blocked", "old_server_link", "away", "time", "left", "closed", "too_much", "digits", "stopped", "link_failed", "rate_limited", "server_full", "old_server", "server_changed", "fingerprint_changed")
    }
}
