package chat.lockdown.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** What I decided about a person. [bar] is empty, "refused" or "blocked". */
data class Decision(val id: String, val accepted: Boolean, val bar: String)

/** What the devices of one account agree on besides people. */
data class Common(val name: String, val openTo: OpenTo, val hidden: Boolean, val at: Long)

/** One of my own devices, as the screens show it. */
data class MyDevice(val id: String, val name: String, val main: Boolean, val here: Boolean, val sinceMs: Long)

/** Two accounts of mine that will be one. @property goes this phone's account is the one that goes. @property twice two statements stand, so neither is carried out. */
data class Joining(val from: String, val to: String, val goes: Boolean, val fromName: String, val toName: String, val notBeforeMs: Long, val twice: Boolean)

/**
 * One person on several devices. [Identity.id] is this phone and [account] the person others know. On the main device,
 * and without a list, both are the same. Being one of my devices is not enough to be believed: a stolen one must not
 * put words into the mouth of others. See DEVICES in the protocol. Call from the engine's thread.
 */
class Family internal constructor(private val engine: Engine, private val me: Identity, private val store: Store, private val now: () -> Long) {
    interface Host {
        /** My present card. Null before there is one. */
        fun card(): Card? = null
        fun later(ms: Long, block: () -> Unit) {}
        /** What this phone calls itself among my devices. */
        fun label(): String = "Phone"
        fun common(): Common? = null
        /** Another device of mine changed these. Hidden mode is only ever turned on from afar. */
        fun apply(c: Common) {}
        /** Ask the server for the list of a person. */
        fun askList(account: String) {}
        fun putList(list: DeviceList, cards: List<Card>) {}
        fun putMerge(m: Merge) {}
        fun putStop(s: MergeStop) {}
        fun changed() {}
        /** A device was added to my account. */
        fun added(name: String) {}
        /** This phone was removed. [erase]: the main device said so itself, and the account here goes. */
        fun removed(erase: Boolean) {}
        /** This phone became a device of an account with this name. */
        fun joined(name: String) {}
        /** The connection must begin again, as another person or with another list. */
        fun reconnect() {}
        /** Old messages or a recording wait on the server, see [Family.histories] and [Family.clips]. */
        fun fetch() {}
        /** Give this device what I have. */
        fun sendHistory(to: String) {}
        /** A new message that came through another device. */
        fun copied(m: ChatMessage) {}
    }
    var host: Host = object : Host {}

    class Blob(val blob: String, val key: String, val size: Long, val from: String, val tries: Int = 0) {
        fun toJson(): JSONObject = JSONObject().put("blob", blob).put("key", key).put("size", size).put("from", from).put("tries", tries)
        companion object {
            private val ID = Regex("[0-9a-f]{32}")
            fun from(o: JSONObject, from: String = o.optString("from")) = Blob(o.optString("blob"), o.optString("key"), o.optLong("size"), from, o.optInt("tries")).takeIf { ID.matches(it.blob) && it.key.unb64()?.size == 32 && it.size in 1..FILE_MAX }
        }
    }
    private class Others(val list: DeviceList, val cards: Map<String, Card>)
    private class Held(val env: ByteArray, val from: String, val account: String, val at: Long)
    private class Copy(val to: String, val m: String, val at: Long)
    /** What was said about one account that goes. */
    private class Statements(val open: List<Pair<Merge, Long>>, val stops: List<MergeStop>, val done: String) {
        /** Those that nobody stopped. */
        val standing get() = open.filter { (m, _) -> stops.none { it.stops(m) } }
        fun toJson(): JSONObject = JSONObject().put("open", JSONArray(open.map { (m, at) -> m.toJson().put("first", at) })).put("stops", JSONArray(stops.map { it.toJson() })).put("done", done)
        companion object {
            fun from(o: JSONObject) = Statements(o.getJSONArray("open").objects().map { Merge.from(it)!! to it.getLong("first") }, o.getJSONArray("stops").objects().map { MergeStop.from(it)!! }, o.optString("done"))
        }
    }

    // ---- What is kept ----

    /** The list of my own account. Null: there never was one. */
    var list: DeviceList? = null; private set
    private val myCards = HashMap<String, Card>()
    /** When the main device added each one, by its own clock. */
    private val since = HashMap<String, Long>()
    private val asked = HashMap<String, Long>()
    private val fresh = HashMap<String, Long>()
    private val names = HashMap<String, String>()
    /** This phone was removed from its account. */
    var gone = false; private set
    private var told = 0L
    private var historyUntil = 0L
    private val waitingHistory = ArrayList<Blob>()

    private val others = HashMap<String, Others>()
    private val owner = HashMap<String, String>()
    private val held = LinkedHashMap<String, Held>()
    private val copies = HashMap<String, Copy>()
    private val merges = HashMap<String, Statements>()
    private val decidedAt = HashMap<String, Long>()
    private val sounds = LinkedHashMap<String, Blob>()

    init {
        store.family(OWN)[OWN]?.let { JSONObject(it) }?.let { o ->
            list = DeviceList.from(o.optJSONObject("list")); gone = o.optBoolean("gone"); told = o.optLong("told"); historyUntil = o.optLong("histTill")
            o.getJSONArray("cards").objects().mapNotNull(::cardFrom).forEach { myCards[it.id] = it }
            fun numbers(k: String, to: HashMap<String, Long>) = o.getJSONObject(k).let { n -> n.keys().forEach { to[it] = n.getLong(it) } }
            numbers("since", since); numbers("asked", asked); numbers("new", fresh)
            o.getJSONObject("names").let { n -> n.keys().forEach { names[it] = n.getString(it) } }
            o.getJSONArray("hist").objects().mapNotNull { Blob.from(it) }.forEach { waitingHistory += it }
        }
        store.family(MERGES).forEach { (k, v) -> merges[k] = Statements.from(JSONObject(v)) }
        store.family(LISTS).forEach { (k, v) -> val o = JSONObject(v); others[k] = Others(DeviceList.from(o.getJSONObject("list"))!!, o.getJSONArray("cards").objects().mapNotNull(::cardFrom).associateBy { it.id }) }
        others.forEach { (a, o) -> nameOwners(a, o.list) }
        store.family(HELD).forEach { (k, v) -> val o = JSONObject(v); held[k] = Held(o.getString("env").unb64()!!, o.getString("from"), o.getString("acct"), o.getLong("at")) }
        store.family(COPIES).forEach { (k, v) -> val o = JSONObject(v); copies[k] = Copy(o.getString("to"), o.getString("m"), o.getLong("at")) }
        store.family(DECIDED).forEach { (k, v) -> decidedAt[k] = v.toLong() }
        store.family(SOUNDS).forEach { (k, v) -> Blob.from(JSONObject(v))?.let { sounds[k] = it } }
    }

    private fun saveOwn() {
        val o = JSONObject().put("gone", gone).put("told", told).put("histTill", historyUntil).put("cards", JSONArray(myCards.values.map { it.toJson() }))
            .put("since", JSONObject(since.toMap())).put("asked", JSONObject(asked.toMap())).put("new", JSONObject(fresh.toMap())).put("names", JSONObject(names.toMap())).put("hist", JSONArray(waitingHistory.map { it.toJson() }))
        list?.let { o.put("list", it.toJson()) }
        store.putFamily(OWN, OWN, o.toString())
    }

    // ---- Who is who ----

    /** The person that others know me as. */
    val account: String get() = list?.account ?: me.id
    /** Is this phone a device of an account whose key is elsewhere? */
    val linked: Boolean get() = account != me.id
    fun isMine(id: String) = id == me.id || list?.let { it.has(id) && counts(it.account, id) } == true
    /** My devices besides this one, the main one first. */
    fun rest(): List<String> = list?.takeIf { !gone }?.let { l -> (listOf(l.account) + counting(l)).filter { it != me.id } } ?: emptyList()
    /** The person behind a device, or the same id. */
    fun person(id: String): String = if (isMine(id)) account else owner[id] ?: id
    /** Is this a further device of someone, and so nobody of their own? */
    fun isDevice(id: String) = id in owner || id != me.id && list?.let { l -> l.has(id) && counts(l.account, id) && (id != l.account || linked) } == true
    fun card(id: String): Card? = owner[id]?.let { others[it]?.cards?.get(id) } ?: myCards[id] ?: store.card(id)
    /** The devices of a person besides the main one. */
    fun devicesOf(account: String): List<String> = others[account]?.let { counting(it.list) } ?: emptyList()
    private fun counting(l: DeviceList) = l.ids.filter { counts(l.account, it) }

    /** Does a device in the list of [account] speak for it already? A person of their own does so only once a merge was carried out. */
    private fun counts(account: String, id: String): Boolean {
        if (id == account || account == this.account && id == me.id) return true
        merges[id]?.let { return it.done == account }
        return account == this.account || !store.isPersonal(id)
    }

    private fun nameOwners(account: String, l: DeviceList) {
        owner.entries.removeAll { (d, a) -> a == account && !l.has(d) }
        for (d in l.devices) {
            if (!counts(account, d.id)) continue
            val a = owner[d.id]
            // If two accounts name one device, its later consent counts
            if (a != null && a != account && (others[a]?.list?.devices?.firstOrNull { it.id == d.id }?.ts ?: 0) >= d.ts) continue
            owner[d.id] = account
        }
    }

    /** @property wait a newer list has to come first. @property ok false: it claims an account that does not name it. */
    class Whose(val id: String, val wait: Boolean = false, val ok: Boolean = true)

    /** Finds the person behind [from], and learns what the message brings about them. */
    internal fun whose(from: String, content: JSONObject?): Whose {
        val a = content?.optJSONObject("as")
        val list = DeviceList.from(content?.optJSONObject("devs"))
        if (list != null && list.has(from)) learn(list, listOfNotNull(content!!.optJSONObject("card")?.let(::cardFrom)))
        // Receipts say only which envelope arrived
        val acct = a?.optString("acct").orEmpty()
        if (a == null || acct.isEmpty()) return Whose(owner[from] ?: from)
        val n = a.optLong("n"); val m = a.optString("m")
        if (!ServerInfo.isHex64(acct) || m.isNotEmpty() && !MSG.matches(m) || n < 1 && acct != from || n > 1L shl 53) return Whose(from, ok = false)
        if (n == 0L) return Whose(owner[from] ?: from)
        val l = if (acct == account) this.list else others[acct]?.list
        if (l == null || l.n < n) { ask(acct); return Whose(acct, wait = acct != from) }
        // Its device may have counted the days of a merge ahead of me. Until then it is who it was
        if (l.has(from) && !counts(acct, from)) return Whose(from)
        return Whose(acct, ok = l.has(from) && (from == acct || acct == account || owner[from] == acct))
    }

    private val askedList = HashMap<String, Long>()
    private fun ask(account: String) {
        if (askedList[account]?.let { now() - it in 0 until 60_000 } == true) return
        if (askedList.size > 1000) askedList.clear()
        askedList[account] = now(); host.askList(account)
    }

    /** Which list of mine a device of someone knows, so that it does not travel with every message. */
    private val knows = HashMap<String, Long>()
    internal fun knownBy(device: String, content: JSONObject?) {
        val to = content?.optJSONObject("as")?.optLong("to") ?: return; val l = list ?: return
        if (to > (knows[device] ?: 0) && to <= l.n) { if (knows.size > 10_000) knows.clear(); knows[device] = to }
    }

    /** Keeps a message until the list of its account comes. Nothing of it is shown. @return false if there is no place */
    internal fun hold(env: Envelope, account: String): Boolean {
        if (held.values.count { it.from == env.senderId } >= HELD_EACH || held.size >= HELD_MOST) { store.countLost(); return false }
        val h = Held(env.bytes, env.senderId, account, now())
        held[env.dedupeKey] = h
        store.putFamily(HELD, env.dedupeKey, JSONObject().put("env", h.env.b64()).put("from", h.from).put("acct", account).put("at", h.at).toString())
        return true
    }
    private fun release(account: String) {
        val out = held.filterValues { it.account == account }.entries.sortedBy { it.value.at }
        out.forEach { held -= it.key; store.putFamily(HELD, it.key, null) }
        out.forEach { (_, h) -> Envelope.stored(h.env)?.let(engine::again) }
    }

    // ---- Lists ----

    /** Takes the list of an account and the cards of its devices, from wherever they come. */
    fun learn(l: DeviceList, cards: List<Card>): Boolean {
        val mine = l.account == account
        val old = others[l.account]
        val have = if (mine) list else old?.list
        val newer = l.newerThan(have)
        if (!newer && (have!!.n != l.n || cards.none { c -> c.signPub != null && l.has(c.id) && (card(c.id)?.ts ?: 0) < c.ts })) return false
        if (cards.size > DeviceList.MOST + 1 || newer && !l.isValid()) return false
        val use = if (newer) l else have!!
        if (mine) {
            // Only the main device makes them, so this account was in use elsewhere
            if (newer && l.account == me.id) told = l.n
            notice(use); list = use
            myCards.keys.retainAll { use.has(it) }; takeCards(myCards, use, cards)
            if (!use.has(me.id) && !gone) { gone = true; saveOwn(); host.removed(false) }
            saveOwn(); host.changed()
            return true
        }
        // The card of the account itself is that of the person
        cards.firstOrNull { it.signPub != null && it.id == l.account }?.let { engine.learnCard(it) }
        if (old == null && others.size >= LISTS_MOST && !store.isPersonal(l.account)) return false
        val kept = HashMap(old?.cards.orEmpty()).apply { keys.retainAll { use.has(it) } }
        takeCards(kept, use, cards.filter { it.signPub != null && it.id != l.account })
        others[l.account] = Others(use, kept)
        nameOwners(l.account, use)
        // A device is not a person of its own
        for (id in use.ids) if (owner[id] == l.account) store.card(id)?.let { c -> if ((kept[id]?.ts ?: 0) < c.ts) kept[id] = c; store.dropCard(id) }
        saveOther(l.account); host.changed(); release(l.account)
        if (devicesOf(l.account).any { card(it) == null }) ask(l.account)
        return true
    }
    private fun takeCards(to: HashMap<String, Card>, l: DeviceList, cards: List<Card>) = cards.forEach { c -> if (c.signPub != null && l.has(c.id) && (to[c.id]?.ts ?: 0) < c.ts && c.isValid()) to[c.id] = c }
    private fun saveOther(account: String) = store.putFamily(LISTS, account, others[account]?.let { o -> JSONObject().put("list", o.list.toJson()).put("cards", JSONArray(o.cards.values.map { it.toJson() })).toString() })
    /** The newest card of a device, which nobody sees as a person. */
    internal fun learnDevice(c: Card) { (if (list?.has(c.id) == true) list else others[owner[c.id]]?.list)?.let { learn(it, listOf(c)) } }

    /** Every device of mine shows a new one for at least a day, because a minute with an open phone would be enough to read along for good. */
    private fun notice(l: DeviceList) {
        val new = l.ids.filter { list?.has(it) != true }
        new.forEach { fresh[it] = now() }
        fresh.keys.retainAll { l.has(it) }
        if (new.isNotEmpty() && list != null) host.added(names[new.first()].orEmpty())
    }

    private fun sign(devices: List<DeviceEntry>) {
        check(!linked)
        val old = list
        // There may have been lists before the recovery, and only a larger number counts
        val l = DeviceList.sign(me, old?.let { it.n + 1 } ?: if (recovered) now() / 1000 else 1, maxOf(now(), (old?.ts ?: 0) + 1), old?.rk.orEmpty(), devices)
        notice(l); list = l
        myCards.keys.retainAll { l.has(it) }; since.keys.retainAll { l.has(it) }
        saveOwn(); publish(); host.changed()
    }
    private var saying = 0L
    private fun publish() { val l = list ?: return; if (!gone && now() >= quietUntil) { saying = now(); host.putList(l, allCards()) } }
    /** What a login says about this account. Null: nothing yet. */
    fun forLogin(): JSONObject? = list?.takeIf { !gone }?.let { l -> JSONObject().put("list", l.toJson()).put("cards", JSONArray(allCards().map { it.toJson() })) }
    private fun allCards(): List<Card> = listOfNotNull(host.card()) + rest().mapNotNull { myCards[it] }

    /** After a recovery an older list may be on some server. Until one is found, or the person links a device, none is made. */
    var recovered = store.family(OWN)["back"] == "1"; set(v) { field = v; store.putFamily(OWN, "back", if (v) "1" else null) }

    /** A server is connected that knows lists. */
    fun connected() {
        // The accounts first: a list may name one that goes
        tellMerges(); if (!dropStopped()) publish()
        if (list == null) host.askList(me.id)
    }
    /** The server has no list of mine. An empty one says that this app understands devices. */
    fun unknown() { if (list == null && !recovered) sign(emptyList()) }
    fun taken(n: Long, ok: Boolean) { val l = list ?: return; if (linked) return; val was = told; told = if (ok) maxOf(told, minOf(n, l.n)) else 0; if (told != was) { saveOwn(); host.changed() } }
    /** Servers still go by an older list, so a device that was removed may still get messages. */
    val untold: Boolean get() = list?.let { !linked && it.n > told && (it.n > 1 || it.devices.isNotEmpty()) && now() - it.ts > 6000 } == true

    // ---- My devices ----

    val canLink: Boolean get() = !linked && !gone
    val full: Boolean get() = (list?.devices?.size ?: 0) >= DeviceList.MOST
    fun mine(): List<MyDevice> = list?.let { l -> (listOf(l.account) + counting(l)).map { MyDevice(it, if (it == me.id) host.label() else names[it].orEmpty(), it == l.account, it == me.id, since[it] ?: 0) } } ?: emptyList()
    /** Devices added lately, until the person closes the notice, which takes a day. */
    fun news(): List<Pair<MyDevice, Boolean>> = mine().filter { it.id in fresh && !(it.here && linked) }.map { it to (now() - fresh.getValue(it.id) > Engine.DAY) }
    fun closeNews() { if (fresh.values.removeAll { now() - it > Engine.DAY }) { saveOwn(); host.changed() } }
    internal fun names(): Map<String, String> = names.filterKeys { it != me.id && isMine(it) } + (me.id to host.label())
    internal fun call(id: String, name: String) { clean(name).takeIf { it.isNotEmpty() }?.let { names[id] = it; saveOwn() } }

    /** Puts a device that signed its consent into the list, and gives it what it needs to begin. */
    internal fun add(d: DeviceEntry, c: Card, name: String = "") {
        if (list?.has(d.id) == true) return // It may come back after its last word was lost
        if (!c.isValid() || c.id != d.id || full || store.isPersonal(d.id)) throw LinkFault()
        if (!DeviceList(me.id, 1, now(), "", listOf(d), "").let { it.copy(sig = Crypto.sign(me.signSeed, it.text().toByteArray()).b64()) }.isValid()) throw LinkFault()
        clean(name).takeIf { it.isNotEmpty() }?.let { names[d.id] = it }
        sign(list?.devices.orEmpty() + d)
        myCards[d.id] = c; since[d.id] = now(); saveOwn(); store.dropCard(d.id); publish()
        store.decisions().filter { !engine.help.isGuest(it.id) }.chunked(PEOPLE_EACH).forEach { toMine(listOf(d.id), people(it)) }
        host.common()?.let { toMine(listOf(d.id), common(it.copy(at = maxOf(it.at, 1)))) }
    }

    /** Why no attempt can begin on this side, or null. */
    fun cannotLink(use: String, isNew: Boolean, hidden: Boolean): String? = when {
        gone -> "removed"
        isNew && use == Linking.LINK -> null
        linked -> "not_primary"
        list == null -> "wait_list"
        use == Linking.MERGE && hidden -> "merge_hidden"
        use == Linking.MERGE && joinings().isNotEmpty() -> "merge_open"
        isNew -> if (list!!.devices.isNotEmpty()) "merge_devices" else null
        full -> "too_many"
        now() < waitUntil -> "link_wait"
        else -> null
    }
    private var fails = store.family(OWN)["fails"]?.toInt() ?: 0
    /** Someone who tries the digits gets fewer and fewer chances. */
    var waitUntil = store.family(OWN)["wait"]?.toLong() ?: 0; private set
    internal fun linkFailed() { fails++; if (fails >= FREE) waitUntil = now() + (PAUSE shl minOf(fails - FREE, 10)); store.putFamily(OWN, "fails", "$fails"); store.putFamily(OWN, "wait", "$waitUntil") }
    internal fun linkWorked(id: String, name: String) {
        fails = 0; waitUntil = 0; store.putFamily(OWN, "fails", null); store.putFamily(OWN, "wait", null); recovered = false
        clean(name).takeIf { it.isNotEmpty() }?.let { names[id] = it; saveOwn() }
        tellMine(JSONObject().put("op", "dev").put("names", JSONObject(names())))
    }
    /** The cards of my devices, with those of accounts that are in the list but do not count yet. */
    internal fun cardsForNew(): List<Card> = allCards() + list!!.ids.filter { !isMine(it) }.mapNotNull(::card)
    /** Notes on the account that goes that both signed. Nothing changes here until the wait is over. */
    internal fun goes(m: Merge, l: DeviceList, cards: List<Card>, label: String) {
        if (m.from != me.id || m.to != l.account || !l.has(me.id) || !m.isValid()) throw LinkFault()
        cards.firstOrNull { it.signPub != null && it.id == l.account }?.let { engine.learnCard(it) }
        learn(m); learn(l, cards) // The server may have been faster
        if (merges[me.id] == null || theirs(l.account)?.has(me.id) != true) throw LinkFault()
        clean(label).takeIf { it.isNotEmpty() }?.let { names[l.account] = it; saveOwn() }
        host.changed()
    }

    private var quietUntil = 0L
    /** Senders stop at once when they see the new list. What the device already has stays on it. */
    fun remove(id: String) {
        val l = list ?: return
        if (linked || id == me.id || !l.has(id)) return
        toMine(listOf(id), JSONObject().put("op", "out"))
        // The server cuts it off as soon as it has the list, so the farewell goes first
        quietUntil = now() + FAREWELL; host.later(FAREWELL + 50) { quietUntil = 0; publish() }
        sign(l.devices.filter { it.id != id })
    }

    /** Makes this phone part of an account, by the list that its main device signed. */
    internal fun join(l: DeviceList, cards: List<Card>, names: Map<String, String> = emptyMap()) {
        val main = cards.firstOrNull { it.signPub != null && it.id == l.account && it.isValid() }
        if (list?.devices?.isNotEmpty() == true || linked || !l.isValid() || !l.has(me.id) || l.account == me.id || main == null) throw LinkFault()
        list = l; myCards.clear(); takeCards(myCards, l, cards); since.clear(); asked.clear(); fresh.clear(); told = 0; gone = false
        this.names.clear(); names.forEach { (id, n) -> if (l.has(id)) clean(n).takeIf { it.isNotEmpty() }?.let { this.names[id] = it } }
        historyUntil = now() + HISTORY; recovered = false
        others.remove(l.account); saveOther(l.account); owner.entries.removeAll { it.value == l.account }
        saveOwn(); host.joined(main.name)
    }

    // ---- Sending ----

    fun theirs(account: String): DeviceList? = others[account]?.list
    /** The further devices that get a message for [account], and the number of the list that names them, or 0 if their main device has to pass it on. */
    internal fun targets(account: String): Pair<List<Card>, Long> {
        val l = theirs(account)?.takeIf { now() - it.ts < LIST_OLD } ?: return emptyList<Card>() to 0
        val ids = counting(l); val cards = ids.mapNotNull(::card)
        if (cards.size < ids.size) ask(account)
        return cards to if (cards.size == ids.size) l.n else 0
    }
    /** Says for whom this phone speaks, and brings my list to someone who may not have it. A person with one device says nothing of it. */
    internal fun mark(body: JSONObject, device: String, to: Long = 0, m: String? = null): JSONObject {
        val l = list?.takeIf { it.devices.isNotEmpty() || it.n > 1 }
        if (l == null && to == 0L && m == null) return body
        val out = JSONObject(body.toString())
        out.put("as", JSONObject().put("acct", l?.account ?: me.id).put("n", l?.n ?: 0).apply { if (to > 0) put("to", to); if (m != null) put("m", m) })
        if (l != null && device != ROOM_CHAT && (knows[device] ?: 0) < l.n) host.card()?.let { out.put("devs", l.toJson()).put("card", it.toJson()) }
        return out
    }
    /** What a receipt says of lists: mine if they have an older one, and which of theirs I have. */
    internal fun markReceipt(body: JSONObject, account: String, knows: Long): JSONObject {
        list?.let { l -> if (knows < l.n && (l.devices.isNotEmpty() || l.n > 1)) host.card()?.let { body.put("devs", l.toJson()).put("card", it.toJson()) } }
        theirs(account)?.let { body.put("as", JSONObject().put("to", it.n)) }
        return body
    }
    internal fun copied(copy: String, to: String, m: String) { copies[copy] = Copy(to, m, now()); store.putFamily(COPIES, copy, JSONObject().put("to", to).put("m", m).put("at", now()).toString()) }
    /** The message that this envelope of mine is a copy of. */
    internal fun original(id: String): String? = copies[id]?.m
    fun isCopy(id: String) = id in copies
    /** Radios are too slow for what goes to further devices. */
    fun tooSlowFor(e: Envelope) = e.senderId == me.id && e.type != Envelope.ROOM && (isCopy(e.idHex) || isMine(e.recipientId))

    internal fun toMine(to: List<String>, body: JSONObject) { body.put("k", "self"); to.forEach { d -> card(d)?.let { engine.toDevice(it, body) } } }
    internal fun tellMine(body: JSONObject) = toMine(rest(), body)

    /** Tells my devices what I decided about someone. */
    fun decided(id: String) {
        if (isMine(id) || rest().isEmpty() || engine.help.isGuest(id)) return
        stamp(id, now()); tellMine(people(listOf(store.decision(id))))
    }
    private fun stamp(id: String, at: Long) { decidedAt[id] = at; store.putFamily(DECIDED, id, "$at") }
    private fun people(l: List<Decision>) = JSONObject().put("op", "people").put("list", JSONArray(l.map { d -> JSONObject().put("id", d.id).put("ts", maxOf(decidedAt[d.id] ?: 1, 1)).apply { if (d.accepted) put("ok", true); if (d.bar.isNotEmpty()) put("bar", d.bar) } }))
    fun shareCommon() { host.common()?.let { if (rest().isNotEmpty()) tellMine(common(it)) } }
    private fun common(c: Common) = JSONObject().put("op", "set").put("ts", c.at).put("name", c.name).put("who", c.openTo.name.lowercase(java.util.Locale.ROOT)).put("hidden", c.hidden)
    fun read(chat: String) { if (rest().isNotEmpty()) tellMine(JSONObject().put("op", "read").put("to", chat)) }

    private val received = HashMap<String, ArrayList<String>>()
    /** Tells my other devices together what arrived within a moment. */
    internal fun got(who: String, m: String) {
        if (rest().isEmpty()) return
        received[who]?.let { it += m; return }
        received[who] = arrayListOf(m)
        host.later(3000) { received.remove(who)?.let { tellMine(JSONObject().put("op", "got").put("to", who).put("ids", JSONArray(it))) } }
    }

    /** The sender did not write to all my devices, so I do. */
    internal fun passOn(m: ChatMessage, content: JSONObject, knew: Long) {
        val l = list ?: return
        val main = !linked && knew != l.n
        // Mail that people still send to the account that went into another
        if (rest().isEmpty() || !main && !(linked && merges[me.id]?.done == account && knew == 0L)) return
        tellMine(incoming(m, bare(content)))
    }
    private fun incoming(m: ChatMessage, body: JSONObject) = JSONObject().put("op", "in").put("from", m.senderId).put("m", m.key.substringAfter(':')).put("ts", m.timeMs).put("body", body)
    internal fun bare(o: JSONObject) = JSONObject(o.toString()).apply { listOf("as", "devs", "card", "cards").forEach(::remove) }
    /** What waited as a request until now. */
    internal fun passRequest(id: String) { if (!linked && rest().isNotEmpty()) store.history(now() - GAP_MOST, id).filter { !it.mine }.forEach { m -> body(m)?.let { tellMine(incoming(m, it)) } } }

    /** Writes a stored message again as it was said. */
    fun body(m: ChatMessage): JSONObject? {
        if (m.key.startsWith("out:") || m.status == Status.UNREADABLE) return null
        val ms = Engine.voiceMs(m.text)
        return when {
            ms != null -> JSONObject().put("k", "voice").put("id", m.key.substringAfter(':')).put("ms", ms).let { o -> store.media(m.key)?.let { o.put("data", it.b64()) } ?: sounds[m.key]?.let { o.put("blob", it.blob).put("key", it.key).put("size", it.size) } }
            m.text.startsWith(Engine.FILE) -> FileNote.fromText(m.text)?.let { n -> (if (n.src.isNotEmpty()) n.copy(blob = n.src, src = "") else n).toJson() }
            m.text.startsWith(Engine.WIFI) -> WifiShare.fromText(m.text)?.toJson()?.put("k", "wifi")
            m.text.startsWith("\u0001") -> null
            else -> JSONObject().put("k", "text").put("text", m.text)
        }
    }

    // ---- What my other devices say ----

    private class Question(val since: Long, val until: Long)
    private val questions = HashMap<String, Question>()

    internal fun fromMine(from: String, o: JSONObject) {
        val l = list
        if (gone || l == null || !isMine(from) || from == me.id) return
        val main = account; val fromMain = from == main; val here = me.id == main
        when (o.optString("op")) {
            "in" -> {
                val merged = merges[from]?.done == main
                if (here && !merged) {
                    // Only what I asked for, and only from the time I asked about
                    val q = questions[from]
                    if (q == null || q.until < now() || o.optLong("ts") < q.since) return
                }
                if (!here && !fromMain && !merged) return
                take(o, false, if (here || !fromMain) DEVICE else "")
            }
            "sent" -> take(o, true, "")
            "send" -> {
                val to = o.optString("to"); val m = o.optString("m"); val body = o.optJSONObject("body")
                if (!here || !ServerInfo.isHex64(to) || !MSG.matches(m) || isMine(to) || store.message("$main:$m") != null || body == null || store.isBlocked(to) || body.optString("k") !in SENDABLE) return
                engine.sayFor(to, bare(body), m)
            }
            "got" -> {
                val ids = o.optJSONArray("ids") ?: return
                for (i in 0 until minOf(ids.length(), 500)) store.message("$main:${ids.optString(i)}")?.takeIf { it.mine && it.chatId == o.optString("to") && it.status != Status.DELIVERED }?.let { store.setStatus(it.key, Status.DELIVERED, it.via.takeIf { v -> v != MAIN }.orEmpty()) }
            }
            "gap" -> answerGap(from, o.optLong("ts"))
            "read" -> o.optString("to").let { if (it == ROOM_CHAT || ServerInfo.isHex64(it)) store.markRead(it) }
            "people" -> o.optJSONArray("list")?.let { a -> a.objects().take(PEOPLE_EACH).forEach(::takeDecision) }
            "set" -> {
                val at = fromNow(o.optLong("ts")); val c = host.common() ?: return
                if (at <= c.at) return
                host.apply(Common(o.optString("name").takeIf(Card::validName) ?: c.name, OpenTo.entries.firstOrNull { it.name.equals(o.optString("who"), true) } ?: c.openTo, c.hidden || o.optBoolean("hidden"), at))
            }
            "hist" -> if (fromMain || here && merges[from]?.done == main) {
                if (now() <= historyUntil && waitingHistory.size < HISTORY_PARTS) Blob.from(o, from)?.let { waitingHistory += it; saveOwn(); host.fetch() }
            }
            "dev" -> { val n = o.optJSONObject("names") ?: return
                n.keys().forEach { id -> if (id != me.id && isMine(id) && (fromMain || id == from)) clean(n.optString(id)).takeIf { it.isNotEmpty() }?.let { names[id] = it } }; saveOwn() }
            "out" -> if (fromMain) { gone = true; saveOwn(); host.removed(true) }
        }
        host.changed()
    }

    /** A time far ahead of my clock counts as now, or a stolen device could decide something that nothing undoes. */
    private fun fromNow(ts: Long) = if (ts > now() + AHEAD) now() else ts

    private fun takeDecision(o: JSONObject) {
        val id = o.optString("id"); val bar = o.optString("bar")
        if (!ServerInfo.isHex64(id) || isMine(id) || bar !in listOf("", "blocked", "refused")) return
        val at = fromNow(o.optLong("ts")); val was = decidedAt[id] ?: 0
        if (at < was || at == was && bar != "blocked") return
        val before = store.decision(id)
        // What this phone decided before it was linked has no time. A block of mine then holds until I lift it here
        if (was == 0L && before.bar == "blocked" && bar.isEmpty()) return
        stamp(id, at)
        if (bar.isEmpty() && o.optBoolean("ok")) engine.accept(id, share = false)
        store.decide(Decision(id, o.optBoolean("ok"), bar))
    }

    /** A message that another device of mine sent or received. */
    private fun take(o: JSONObject, mine: Boolean, note: String) {
        val chat = o.optString(if (mine) "to" else "from"); val m = o.optString("m"); val ts = o.optLong("ts"); val body = o.optJSONObject("body") ?: return
        if (!ServerInfo.isHex64(chat) || !MSG.matches(m) || ts <= 0 || isMine(chat)) return
        val key = "${if (mine) account else chat}:$m"
        store.message(key)?.let { old -> if (mine && old.chatId == chat && old.status == Status.SAVED && old.via == MAIN) store.setStatus(key, Status.ON_WAY, ""); return }
        val said = engine.said(body, if (mine) account else chat, true) ?: return
        val msg = ChatMessage(key, chat, if (mine) account else chat, mine, said.text, minOf(ts, now()), if (mine) Status.ON_WAY else Status.DELIVERED, note)
        store.addMessage(msg); keep(key, said)
        if (mine) { if (store.reach(chat) != Reach.SHUT) engine.accept(chat, share = false) } else if (store.reach(chat) == Reach.OPEN) host.copied(msg)
    }
    /** The sound of a voice message, here or still on a server. */
    internal fun keep(key: String, said: Engine.Said) {
        said.sound?.let { store.putMedia(key, it) }
        said.clip?.let { sounds[key] = it; store.putFamily(SOUNDS, key, it.toJson().toString()); host.fetch() }
    }

    private fun renameSounds(from: String, to: String) = sounds.filterKeys { it.startsWith(from) }.forEach { (k, b) -> sounds -= k; store.putFamily(SOUNDS, k, null); val n = to + k.removePrefix(from); sounds[n] = b; store.putFamily(SOUNDS, n, b.toJson().toString()) }

    /** Recordings that still have to be fetched, by the key of their message. */
    fun clips(): Map<String, Blob> = sounds.toMap()
    /** @param sound null: it did not come */
    fun clip(key: String, sound: ByteArray?) {
        val b = sounds[key] ?: return
        if (sound != null && store.message(key) != null) store.putMedia(key, sound)
        if (sound != null || b.tries >= 5 || store.message(key) == null) { sounds -= key; store.putFamily(SOUNDS, key, null) }
        else Blob(b.blob, b.key, b.size, b.from, b.tries + 1).let { sounds[key] = it; store.putFamily(SOUNDS, key, it.toJson().toString()) }
        host.changed()
    }

    // ---- What a device missed ----

    /** Asks for what this phone missed: a linked one asks the main one, and the main one asks the others. */
    fun missed(since: Long) {
        val to = rest().let { if (linked) it.take(1) else it }
        val from = maxOf(since, now() - GAP_MOST)
        to.forEach { questions[it] = Question(from, now() + Engine.DAY) }
        if (to.isNotEmpty()) toMine(to, JSONObject().put("op", "gap").put("ts", from))
    }
    /** Nothing from before a device was linked: that takes a decision on the main one. */
    private fun answerGap(to: String, since: Long) {
        if (linked && to != account || now() - (asked[to] ?: 0) in 0 until 3_600_000) return
        asked[to] = now(); saveOwn()
        var from = maxOf(since, now() - GAP_MOST)
        if (!linked) from = maxOf(from, this.since[to] ?: return)
        store.history(from).filter { it.via != DEVICE }.takeLast(GAP_MESSAGES).forEach { m -> body(m)?.let { b -> toMine(listOf(to), if (m.mine) JSONObject().put("op", "sent").put("to", m.chatId).put("m", m.key.substringAfter(':')).put("ts", m.timeMs).put("body", b) else incoming(m, b)) } }
    }

    // ---- Old messages ----

    /** May this device still get what was written before it was linked? */
    fun mayGiveHistory(to: String) = isMine(to) && to != me.id && (if (linked) merges[me.id]?.done == to else now() - (since[to] ?: 0) in 0..HISTORY)
    /** Parts of at most [part] bytes, newest first. Each is a JSON list. */
    fun history(sinceMs: Long, part: Int = HISTORY_PART): List<ByteArray> {
        val parts = ArrayList<ByteArray>(); val now = StringBuilder()
        fun end() { if (now.isNotEmpty()) { parts += "[$now]".toByteArray(); now.clear() } }
        for (m in store.history(sinceMs).asReversed()) {
            val b = body(m) ?: continue
            val item = JSONObject().put("op", if (m.mine) "sent" else "in").put("who", m.chatId).put("m", m.key.substringAfter(':')).put("ts", m.timeMs).put("body", b).apply { if (m.mine) put("st", if (m.status == Status.DELIVERED) "got" else "stored") }.toString()
            if (now.isNotEmpty() && now.length + item.length > part) end()
            if (now.isNotEmpty()) now.append(','); now.append(item)
            if (parts.size == HISTORY_PARTS) return parts
        }
        end(); return parts
    }
    fun giveHistory(to: String, blob: String, key: String, size: Int) = toMine(listOf(to), JSONObject().put("op", "hist").put("blob", blob).put("key", key).put("size", size))
    fun histories(): List<Blob> = waitingHistory.toList()
    /** @param raw null: it did not come */
    fun takeHistory(b: Blob, raw: ByteArray?) {
        val i = waitingHistory.indexOfFirst { it.blob == b.blob }; if (i < 0) return
        if (raw != null) try { store.atomically { Outside.list(String(raw)).objects().forEach(::old) } } catch (_: JSONException) {}
        if (raw != null || b.tries >= 4) waitingHistory.removeAt(i) else waitingHistory[i] = Blob(b.blob, b.key, b.size, b.from, b.tries + 1)
        saveOwn(); host.changed()
    }
    private fun old(o: JSONObject) {
        val mine = o.optString("op") == "sent"; val who = o.optString("who"); val m = o.optString("m"); val ts = o.optLong("ts")
        val sender = if (mine) account else who
        if (!ServerInfo.isHex64(who) || !MSG.matches(m) || ts <= 0 || isMine(who) || store.message("$sender:$m") != null) return
        val said = engine.said(o.optJSONObject("body") ?: return, sender, true) ?: return
        store.addMessage(ChatMessage("$sender:$m", who, sender, mine, said.text, minOf(ts, now()), if (!mine || o.optString("st") == "got") Status.DELIVERED else Status.ON_WAY, ""), old = true)
        keep("$sender:$m", said)
    }

    // ---- Joining two accounts ----

    fun joinings(): List<Joining> = merges.filterValues { it.done.isEmpty() }.flatMap { (from, s) -> val l = s.standing
        l.filter { from == account || it.first.to == account }.map { (m, at) -> Joining(from, m.to, from == account, nameOf(from), nameOf(m.to), at + MERGE_WAIT, l.size > 1) } }
    private fun nameOf(id: String) = if (isMine(id)) host.common()?.name.orEmpty() else card(id)?.name.orEmpty()

    /** Keeps a statement, from a server or a device of mine. Nothing changes until the wait is over. */
    fun learn(m: Merge): Boolean {
        val s = merges[m.from] ?: Statements(emptyList(), emptyList(), "")
        val mine = m.from == account || m.to == account
        if (m.from !in merges && !mine && (merges.size >= MERGES_MOST || !store.isPersonal(m.from) && !store.isPersonal(m.to))) return false
        if (s.done.isNotEmpty() || s.open.any { it.first.to == m.to && it.first.ts == m.ts } || s.open.size >= 20 || s.standing.size >= 5 || !m.isValid()) return false
        put(m.from, Statements(s.open + (m to now()), s.stops, "")); if (mine) host.changed()
        return true
    }
    fun learn(x: MergeStop): Boolean {
        val s = merges[x.from] ?: Statements(emptyList(), emptyList(), "")
        val mine = x.from == account || x.to == account
        if (x.from !in merges && !mine && (merges.size >= MERGES_MOST || !store.isPersonal(x.from) && !store.isPersonal(x.to))) return false
        if (s.done.isNotEmpty() || s.stops.any { it.to == x.to && it.ts == x.ts && it.by == x.by } || s.stops.size >= 20 && s.open.none { x.stops(it.first) } || !x.isValid()) return false
        put(x.from, Statements(s.open, s.stops + x, "")); if (mine) host.changed()
        return true
    }
    private fun put(from: String, s: Statements) { merges[from] = s; store.putFamily(MERGES, from, s.toJson().toString()) }

    /** Signs the statement that the account that goes signed first, and tells servers before they get the list. */
    internal fun agree(half: Merge, d: DeviceEntry, c: Card): Merge {
        val m = half.agree(me) ?: throw LinkFault()
        // A stop ends the consent too, and finds it by this time
        if (m.from != d.id || m.ts != d.ts || !c.isValid() || c.id != d.id) throw LinkFault()
        if (merges[m.from]?.standing?.any { it.first == m } != true && !learn(m)) throw LinkFault()
        tellMerges(); engine.learnCard(c)
        val devs = list?.devices.orEmpty().filter { it.id != d.id }
        if (devs.size >= DeviceList.MOST) throw LinkFault()
        sign(devs + d)
        myCards[d.id] = c; saveOwn(); publish()
        return m
    }
    /** It does no harm to say them again. */
    private fun tellMerges() = merges.values.filter { it.done.isEmpty() }.forEach { s ->
        s.standing.map { it.first }.filter { it.from == me.id || it.to == me.id }.forEach(host::putMerge); s.stops.filter { it.from == me.id || it.to == me.id }.forEach(host::putStop)
    }
    /** Ends a statement for good. Either account can do that during the wait. */
    fun stop(from: String) {
        if (linked) return
        val s = merges[from]?.takeIf { it.done.isEmpty() } ?: return
        s.standing.map { it.first }.filter { it.from == me.id || it.to == me.id }.forEach { learn(it.stop(me)) }
        tellMerges(); dropStopped()
    }
    /** Takes accounts out of my list whose statement was stopped, on whichever side. A server refuses a list with a person in it whom no statement joins, and then a lost device could not be removed any more. */
    fun dropStopped(): Boolean {
        val l = list ?: return false
        if (linked) return false
        fun stopped(d: DeviceEntry): Boolean { val s = merges[d.id]?.takeIf { it.done.isEmpty() } ?: return false; val own = { m: Merge -> m.to == me.id && m.ts == d.ts }
            return s.open.any { own(it.first) } && s.standing.none { own(it.first) } }
        val left = l.devices.filterNot(::stopped)
        return (left.size < l.devices.size).also { if (it) sign(left) }
    }

    /** Joins the accounts whose wait is over. */
    fun carryOut() {
        for ((from, s) in merges.toMap()) {
            val (m, first) = s.standing.singleOrNull() ?: continue
            val to = m.to
            // No chains and no circles
            if (s.done.isNotEmpty() || now() - first < MERGE_WAIT || merges[to]?.done?.isNotEmpty() == true) continue
            val l = if (to == account) list else theirs(to)
            if (l == null || !l.has(from) || from == me.id && linked) continue
            store.atomically {
                val done = Statements(s.open, s.stops, to)
                if (from == me.id) {
                    val o = others[to]; val main = store.card(to)
                    if (o == null || main == null) return@atomically
                    put(from, done); goInto(to, l, listOf(main) + o.cards.values)
                } else { put(from, done); joinPeople(from, to) }
            }
        }
    }
    /** This phone, which was an account, becomes a device of the other one. */
    private fun goInto(to: String, l: DeviceList, cards: List<Card>) {
        val mine = store.decisions().filter { it.id != to }; val called = names.toMap()
        store.dropChat(to)
        list = null; myCards.clear()
        join(l, cards, called)
        store.rename(me.id, to); renameSounds(me.id, to); store.dropCard(to)
        mine.chunked(PEOPLE_EACH).forEach { toMine(listOf(to), people(it)) }
        host.reconnect(); host.later(5000) { host.sendHistory(to) }
    }
    /** Makes one conversation of two. */
    private fun joinPeople(from: String, to: String) {
        val mine = to == account; val c = card(from)
        store.joinPeople(from, to, mine); renameSounds(from, to)
        if (mine) { if (c != null) myCards[from] = c; since[from] = now(); historyUntil = now() + HISTORY; saveOwn(); host.later(5000) { host.sendHistory(from) } }
        else others[to]?.let { o -> others[to] = Others(o.list, if (c != null) o.cards + (from to c) else o.cards); nameOwners(to, o.list); saveOther(to) }
        others -= from; saveOther(from)
        release(to); host.changed()
    }

    /** From time to time: renews my list and drops what waited too long. */
    fun sweep() {
        carryOut()
        held.filterValues { now() - it.at > 7 * Engine.DAY }.keys.toList().forEach { held -= it; store.putFamily(HELD, it, null) }
        copies.filterValues { now() - it.at > 10 * Engine.DAY }.keys.toList().forEach { copies -= it; store.putFamily(COPIES, it, null) }
        val l = list ?: return
        if (!linked && now() - l.ts > LIST_RENEW) sign(l.devices) else if (untold && now() - saying > PUT_AGAIN) publish()
    }

    companion object {
        /** Stands in the place of a transport: it came through another device of mine. */
        const val DEVICE = "device"
        /** It waits for my main device, because the app of its recipient knows only that one. */
        const val MAIN = "main"
        private const val OWN = "own"; private const val LISTS = "lists"; private const val HELD = "held"; private const val COPIES = "copies"; private const val MERGES = "merges"; private const val DECIDED = "decided"; private const val SOUNDS = "sounds"
        private val MSG = Regex("[0-9a-f]{32}")
        private val SENDABLE = setOf("text", "file", "wifi", "voice")
        private const val FREE = 3; private const val PAUSE = 600_000L
        const val LIST_OLD = 35 * Engine.DAY; const val LIST_RENEW = 30 * Engine.DAY; private const val LISTS_MOST = 5000
        const val HELD_EACH = 20; const val HELD_MOST = 200; const val GAP_MOST = 30 * Engine.DAY; /** Away for longer, a device asks what it missed. */ const val GAP_AFTER = 5 * Engine.DAY; private const val GAP_MESSAGES = 1500
        private const val AHEAD = 600_000L; private const val PEOPLE_EACH = 100; private const val FAREWELL = 2000L; private const val PUT_AGAIN = 600_000L
        const val HISTORY = 7 * Engine.DAY; private const val HISTORY_PART = 4 shl 20; private const val HISTORY_PARTS = 64; private const val FILE_MAX = 25L shl 20
        private const val MERGES_MOST = 2000
        /** About as long as a server waits. It does not matter who is first. */
        const val MERGE_WAIT = 72 * 3_600_000L + 65 * 60_000L
        /** What another device calls itself, on one line. */
        fun clean(s: String): String { val t = s.filterNot { it.isISOControl() || it.category == CharCategory.FORMAT || it.isSurrogate() }.trim(); var n = t.length; while (t.take(n).toByteArray().size > 60) n--; return t.take(n).trim() }
    }
}

internal fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull(::optJSONObject)
