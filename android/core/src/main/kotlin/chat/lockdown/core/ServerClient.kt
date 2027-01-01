package chat.lockdown.core

import okhttp3.*
import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** What is known about a server from a QR code, the network or manual entry. */
data class ServerInfo(
    val host: String, val tlsPort: Int, val serverId: String? = null, val fp: String? = null, val name: String = "",
    val code: String? = null, val wifiSsid: String? = null, val wifiPass: String? = null,
    /** The fingerprint came from a QR code, an earlier visit or a server I trust, not merely from the network. */
    val trusted: Boolean = false,
) {
    companion object {
        private val HEX64 = Regex("[0-9a-f]{64}")
        fun isHex64(s: String?) = s != null && HEX64.matches(s)

        /** http://IP:PORT/#id=..&tls=..&fp=..&c=..&w=..&p=.. */
        fun fromQr(text: String): ServerInfo? = try {
            val u = URI(text.trim())
            val q = (u.rawFragment ?: "").split('&').filter { '=' in it }
                .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            val fp = q["fp"]?.lowercase()
            val port = q["tls"]?.toIntOrNull()
            if (u.scheme !in listOf("http", "https") || u.host == null || port == null || port !in 1..65535 || !isHex64(fp) || !isHex64(q["id"])) null
            else ServerInfo(u.host.trim('[', ']'), port, q["id"], fp, "", q["c"]?.ifBlank { null }, q["w"]?.ifBlank { null }, q["p"]?.ifBlank { null }, trusted = true)
        } catch (_: Exception) { null }
    }
}

/** The owner of a server records who calls whom and from which device, for [days] days. */
data class Record(val v: Int, val days: Int) {
    /** What I agreed to covers this. */
    fun covers(o: Record) = v == o.v && days >= o.days
    fun toJson(): JSONObject = JSONObject().put("v", v).put("days", days)
    companion object {
        /** The only kind this version can explain. */
        const val KNOWN = 1
        fun from(o: JSONObject?) = o?.let { Record(it.optInt("v"), it.optInt("days").coerceIn(1, 3650)) }
    }
}

/** [fp] is its certificate fingerprint, if that server signed it. */
class AreaServer(val id: String, val name: String, val hops: Int, val fp: String? = null)

/** Sync cursors stored per server. */
interface ServerCursors {
    fun cursor(serverId: String, kind: String): Long
    fun setCursor(serverId: String, kind: String, seq: Long)
    /** The certificate fingerprint this phone keeps for that server, if it was there before. */
    fun keptFp(serverId: String): String? = null
}

/** One session with a server. All handling runs on the engine thread through [post]. */
class ServerClient(
    private val engine: Engine, private val store: Store, private val cursors: ServerCursors, private val info: ServerInfo,
    private val myCard: () -> Card, private val now: () -> Long, private val post: (() -> Unit) -> Unit,
    private val later: (Long, () -> Unit) -> Unit, private val listener: Listener, socketFactory: SocketFactory? = null,
    hidden: Boolean = false, /** Told only to a server whose record I agreed to. */ private val device: JSONObject = JSONObject(),
    /** A call is waiting for this connection. */ private val hurry: Boolean = false,
    /** This connection is only for linking this phone to an account. It logs nobody in. */ private val link: LinkFlow? = null,
) : Link {
    interface Listener {
        fun onReady(serverId: String, name: String, fp: String, keepDays: Int)
        fun onPresence(online: Set<String>)
        fun onNotice(code: String)
        /** The server's clock, before anything that depends on time. */
        fun onServerTime(ms: Long) {}
        /** Servers running in the neighbourhood besides this one, and how many were ever known. */
        fun onArea(servers: List<AreaServer>, known: Int) {}
        fun onPath(to: String, links: List<PathLink>) {}
        fun onLive(from: String, data: ByteArray) {}
        fun onNotOnline(to: String?) {}
        /** The server has my report about an error, or says why not. */
        fun onReport(id: String, code: String?) {}
        /** So many computers have this request of mine. A neighbour could claim it falsely. */
        fun onReach(envKey: String, servers: Int) {}
        /** A request of mine went to this server under the server's time, because it refused mine. */
        fun onRedated(ms: Long) {}
        /** Did the person agree to this server's record already? If not, the session ends and [onClosed] says "record". */
        fun agreed(serverId: String, name: String, r: Record): Boolean = false
        /** The owner turned the record on, changed it or turned it off while I am connected. Answer with [agree] or [close]. */
        fun onRecord(r: Record?) {}
        /** This server is too old for hidden mode and would list me. May it? */
        fun mayShow(serverId: String, name: String): Boolean = false
        /** [retry] = false means automatic retry is useless or not allowed. */
        fun onClosed(code: String?, retry: Boolean)
    }

    override val label = VIA
    private var seenFp: String? = null
    private var serverId = ""
    private var serverName = ""
    private var ready = false
    private var closed = false
    private var fatal: String? = null
    private val online = HashSet<String>()
    /** People on the neighbourhood's other servers. */
    private val away = HashSet<String>()
    private var videoIn = 0L
    private var videoOut = 0L
    private var videoConfirmed = 0L
    val videoBacklog get() = videoOut - videoConfirmed
    private val unsent = LinkedHashMap<String, Carried>()
    private val refused = HashSet<String>()
    private var tokens = BURST; private var most = BURST; private var step = 1
    private var pumping = false
    private var ws: WebSocket? = null
    private var hiding = hidden
    /** What the server was told. */
    private var toldHiding = false
    /** When the server last sent anything, by [System.nanoTime]. Set on the socket's thread, so a busy phone does not take itself for a dead link. */
    @Volatile private var heardAt = 0L
    private var probedAt = 0L
    /** Asks the server something, and says whether it left an earlier question unanswered for [limitMs]. */
    fun dead(to: String, limitMs: Long): Boolean {
        if (!ready || closed) return false
        val t = System.nanoTime()
        if (probedAt == 0L || heardAt >= probedAt) { probedAt = t; askPath(to); return false }
        return t - probedAt > limitMs * 1_000_000
    }

    private val trust = object : X509TrustManager {
        override fun checkClientTrusted(c: Array<X509Certificate>, a: String) = throw CertificateException()
        override fun checkServerTrusted(c: Array<X509Certificate>, a: String) {
            val got = Bytes.hex(Crypto.sha256(c.firstOrNull()?.encoded ?: throw CertificateException("no certificate")))
            if (info.fp != null && got != info.fp) { fatal = "fingerprint_changed"; throw CertificateException("fingerprint mismatch") }
            seenFp = got
        }
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }

    private val http: OkHttpClient = OkHttpClient.Builder().apply {
        socketFactory?.let(::socketFactory)
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        sslSocketFactory(ssl.socketFactory, trust)
        hostnameVerifier { _, _ -> true } // Identity is the certificate fingerprint, not its name
        proxy(java.net.Proxy.NO_PROXY)
        connectTimeout(if (hurry) 3 else 8, TimeUnit.SECONDS)
        readTimeout(0, TimeUnit.SECONDS)
        pingInterval(20, TimeUnit.SECONDS)
    }.build()

    fun connect() {
        val url = try { HttpUrl.Builder().scheme("https").host(info.host).port(info.tlsPort).addPathSegments("v1/ws").build() }
            catch (_: IllegalArgumentException) { return post { finish("unreachable") } }
        ws = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) { heardAt = System.nanoTime(); post { if (!closed) handle(text) } }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null); post { finish(null) } }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = post { finish(null) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = post { finish("unreachable") }
        })
        later(HANDSHAKE_MS) { if (!ready) finish("timeout") }
        if (link != null) later(LINK_MS) { finish("closed_by_app") }
    }

    fun close() = finish("closed_by_app")

    private fun finish(reason: String?) {
        if (closed) return
        closed = true
        engine.detach(this)
        ws?.cancel()
        blobs.close()
        releases.files.close()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
        val code = fatal ?: reason
        link?.lost(code); flow?.lost("away"); flow = null
        listener.onClosed(code, code !in NO_RETRY)
    }

    private fun tx(o: JSONObject) { ws?.send(o.toString()) }

    private fun handle(text: String) {
        if (text.length > MAX_FRAME) return finish("bad_server")
        try {
            val o = Outside.obj(text)
            when (o.getString("t")) {
                "hello" -> hello(o)
                "link", "link.open", "link.end" -> (link ?: flow)?.take(o)
                "devs" -> if (ready) devices(o)
                "devs.ok" -> if (ready) engine.family.taken(o.getLong("n"), true)
                "ready" -> if (link != null) { if (ready || o.optInt("link") != 1) finish("bad_server") else { ready = true; link.opened(::tx) } } else { o.optString("name").take(60).let { if (it.isNotEmpty()) serverName = it }; maxBlob = o.optLong("maxBlob", maxBlob); ready(o.optInt("keepDays", 7)) }
                "members" -> if (ready) {
                    val a = o.getJSONArray("list")
                    store.atomically {
                        for (i in 0 until a.length()) cardFrom(a.getJSONObject(i))?.let(engine::learnCard)
                        // Only the last page has it
                        if (o.has("seq")) cursors.setCursor(serverId, MEMBERS, o.getLong("seq"))
                    }
                }
                "presence" -> if (ready) {
                    o.optJSONArray("online")?.let { a -> online.clear(); for (i in 0 until a.length()) online += a.getString(i) }
                    o.optString("id").takeIf { it.isNotEmpty() }?.let { if (o.getBoolean("on")) online += it else online -= it }
                    present()
                }
                "area" -> if (ready) {
                    val a = o.getJSONArray("servers")
                    o.optJSONArray("on")?.let { l -> for (i in 0 until l.length()) away += l.getString(i) }
                    o.optJSONArray("off")?.let { l -> for (i in 0 until l.length()) away -= l.getString(i) }
                    listener.onArea(List(a.length()) { a.getJSONObject(it).run { AreaServer(getString("id"), optString("name").take(60), optInt("hops"), vouched(getString("id"), optString("fp"), optString("fpSig"))) } }, o.optInt("known"))
                    present()
                }
                "path" -> if (ready) {
                    val a = o.optJSONArray("links") ?: org.json.JSONArray()
                    listener.onPath(o.getString("to"), List(minOf(a.length(), 50)) { a.getJSONObject(it).run { PathLink(optString("name").take(60), optInt("ms", -1)) } })
                }
                "live" -> if (ready) o.getString("data").unb64()?.let {
                    if (o.optInt("p") == 2) { videoIn += it.size; tx(JSONObject().put("t", "got").put("n", videoIn)) }
                    listener.onLive(o.getString("from"), it)
                }
                "log" -> if (ready) Record.from(o.optJSONObject("log")).let { if (it != null && it.v != Record.KNOWN) { fatal = "bad_version"; finish(null) } else { record = it; listener.onRecord(it) } }
                "got" -> videoConfirmed = o.getLong("n")
                "env" -> if (ready) {
                    val got = o.getString("env").unb64()?.let { engine.receive(it, Engine.MAX_HOPS, VIA, this) }
                    // Unacknowledged, it stays on the server and comes again
                    if (got != Engine.Outcome.TOO_EARLY) tx(JSONObject().put("t", "ack").put("seq", o.getLong("seq")))
                }
                "room" -> if (ready) {
                    o.getString("env").unb64()?.let { engine.receive(it, Engine.MAX_HOPS, VIA, this); Envelope.keyOf(it)?.let(::uploaded) }
                    cursors.setCursor(serverId, ROOM, o.getLong("seq"))
                }
                // Ahead of everything else. It has no number, and comes again as a room message
                "urgent" -> if (ready) o.getString("env").unb64()?.let { Envelope.keyOf(it)?.let(::uploaded); engine.receive(it, Engine.MAX_HOPS, VIA, this) }
                "reach" -> if (ready) { val key = "${engine.me.id}:${o.getString("id")}"; listener.onReach(dated.entries.firstOrNull { it.value == key }?.key ?: key, o.getInt("servers").coerceIn(0, 100_000)) }
                "relay" -> if (ready) o.getString("env").unb64()?.let {
                    // Already stored on this server, so it is not sent back
                    Envelope.keyOf(it)?.let(::uploaded)
                    engine.receive(it, Engine.MAX_HOPS, VIA, this)
                }
                "stored" -> envFor(o)?.let { k ->
                    unsent.remove(k); uploaded(k); inFlight -= k
                    val own = dated.entries.firstOrNull { it.value == k }?.key?.also(::uploaded) ?: k
                    engine.handedOver(own, VIA)
                }
                "blob.ticket" -> tickets.remove(o.getString("req"))?.invoke(o.optString("id").ifEmpty { null }, o.optString("error").ifEmpty { null })
                "report.ok" -> if (ready) listener.onReport(o.getString("id"), null)
                "report.no" -> if (ready) listener.onReport(o.getString("id"), o.optString("code"))
                "error" -> error(o)
            }
        } catch (_: JSONException) { finish("bad_server") }
    }

    /** A neighbour's fingerprint counts only if that neighbour signed it with its own identity. */
    private fun vouched(id: String, fp: String, sig: String): String? =
        fp.takeIf { ServerInfo.isHex64(it) && ServerInfo.isHex64(id) && Crypto.verify(Bytes.unhex(id), "LDC1-fp\n$fp".toByteArray(), sig.unb64() ?: ByteArray(0)) }

    /** Does this server know that a person can have several devices? */
    var knowsDevices = false; private set
    private fun devices(o: JSONObject) {
        val f = engine.family; val a = o.optJSONArray("list") ?: return
        store.atomically {
            a.objects().forEach { x ->
                // Before the list, which may already name the account that goes
                x.optJSONArray("merges")?.objects()?.take(60)?.forEach { m -> Merge.from(m.optJSONObject("merge"))?.let(f::learn); MergeStop.from(m.optJSONObject("stop"))?.let(f::learn) }
                DeviceList.from(x.optJSONObject("list"))?.let { l -> f.learn(l, x.optJSONArray("cards")?.objects()?.take(DeviceList.MOST + 1)?.mapNotNull(::cardFrom).orEmpty()) }
            }
            if (o.has("seq")) cursors.setCursor(serverId, DEVICES, o.getLong("seq"))
        }
        f.dropStopped(); f.carryOut()
        if (o.optString("id") == engine.me.id && a.length() == 0) f.unknown()
    }
    fun askList(account: String) { if (ready && !closed && knowsDevices) tx(JSONObject().put("t", "devs.get").put("id", account)) }
    fun putList(l: DeviceList, cards: List<Card>) { if (ready && !closed && knowsDevices) tx(JSONObject().put("t", "devs.put").put("list", l.toJson()).put("cards", org.json.JSONArray(cards.map { it.toJson() }))) }
    fun putMerge(m: Merge) { if (ready && !closed && knowsDevices) tx(JSONObject().put("t", "merge.put").put("merge", m.toJson())) }
    fun putStop(s: MergeStop) { if (ready && !closed && knowsDevices) tx(JSONObject().put("t", "merge.stop").put("stop", s.toJson())) }
    /** An attempt to link another device to this account. */
    private var flow: LinkFlow? = null
    fun link(f: LinkFlow) { if (ready && !closed && knowsDevices) { flow = f; f.opened(::tx) } else f.lost(if (knowsDevices) "away" else "old_server_link") }

    private fun present() = listener.onPresence(online + away - engine.me.id)

    /** Call traffic: never stored or repeated. [priority] 0 signals, 1 audio, 2 video. */
    fun live(to: String, priority: Int, data: ByteArray): Boolean {
        if (!ready || closed) return false
        if (priority == 2) videoOut += data.size
        tx(JSONObject().put("t", "live").put("to", to).put("p", priority).put("data", data.b64()))
        return true
    }
    val id get() = serverId
    var maxBlob = 25L * 1024 * 1024; private set
    private val plain by lazy { http.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).readTimeout(330, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build() }
    private val base by lazy { HttpUrl.Builder().scheme("https").host(info.host).port(info.tlsPort).build() }
    val blobs by lazy { BlobHttp(plain, base) }
    val releases by lazy { ReleaseHttp(plain, base) }
    private val tickets = HashMap<String, (String?, String?) -> Unit>()
    private var asked = 0
    /** Asks for room for a file. [done] gets its name on the server, or an error, or neither if no answer came. */
    fun ticket(size: Long, done: (id: String?, error: String?) -> Unit) {
        if (!ready || closed) return done(null, null)
        val req = "f${asked++}"
        tickets[req] = done
        tx(JSONObject().put("t", "blob.new").put("req", req).put("size", size))
        later(15_000) { tickets.remove(req)?.invoke(null, null) }
    }
    /** The record as the server announced it, or null without one. */
    var record: Record? = null; private set
    var canHide = false; private set
    var knowsRequests = false; private set
    /** Null: this server takes no reports about errors. Otherwise whether its owner passes them on to the project's website. */
    var reports: Boolean? = null; private set
    fun report(r: JSONObject, site: Boolean) { if (ready && !closed && reports != null) tx(JSONObject().put("t", "report").put("site", site).put("report", r)) }
    fun agree(r: Record) { if (ready && !closed) tx(JSONObject().put("t", "log.ok").put("log", r.toJson()).put("device", device)) }
    /** Before the session is ready this is only remembered, and told as soon as it is. */
    fun hide(on: Boolean) { hiding = on; tellHiding(); if (!on) pump() }
    private fun tellHiding() { if (ready && !closed && canHide && toldHiding != hiding) { toldHiding = hiding; tx(JSONObject().put("t", "hide").put("on", hiding)) } }
    fun askPath(to: String) { if (ready && !closed) tx(JSONObject().put("t", "path").put("to", to)) }

    private fun hello(o: JSONObject) {
        val id = o.getString("serverId"); val nonce = o.getString("nonce")
        if (serverId.isNotEmpty() || !ServerInfo.isHex64(id) || !ServerInfo.isHex64(nonce)) return finish("bad_server")
        if (info.serverId != null && info.serverId != id) { fatal = "server_changed"; return finish(null) }
        val seen = seenFp ?: return finish("bad_server")
        // The name is only a claim. A server I know, under another certificate, is taken only from its own QR code or a server that vouches for it
        if (cursors.keptFp(id).let { it != null && it != seen } && !(info.trusted && info.fp == seen)) { fatal = "fingerprint_changed"; return finish(null) }
        // Older servers take a signature that someone in the middle could use, so only when the certificate is known to be theirs
        if (o.optInt("auth") < 2 && !(info.trusted && info.fp != null)) { fatal = "old_server"; return finish(null) }
        o.optLong("now").takeIf { it > 0 }?.let { serverNow = it; helloAt = System.nanoTime(); listener.onServerTime(it) }
        val name = o.optString("name").take(60)
        val r = Record.from(o.optJSONObject("log"))
        if (r != null && r.v != Record.KNOWN) { fatal = "bad_version"; return finish(null) }
        if (r != null && !listener.agreed(id, name, r)) { fatal = "record"; return finish(null) }
        knowsDevices = o.optInt("dev") >= 1
        if (link != null) {
            if (!knowsDevices || o.optInt("auth") < 2) { fatal = "old_server_link"; return finish(null) }
            serverId = id; serverName = name
            return tx(JSONObject().put("t", "auth").put("v", 1).put("card", myCard().toJson()).put("link", 1).put("fp", seen).put("sig", engine.me.authSignature(id, nonce, seen)))
        }
        val hides = o.optInt("hide") >= 1; canHide = hides
        if (hiding && !hides && !listener.mayShow(id, name)) { fatal = "no_hide"; return finish(null) }
        serverId = id
        serverName = name
        knowsRequests = o.optInt("req") >= 1
        reports = o.optJSONObject("rep")?.takeIf { it.optInt("v") == 1 }?.optBoolean("site")
        record = r
        tx(JSONObject().put("t", "auth").put("v", 1).put("card", myCard().toJson()).put("fp", seen).put("sig", if (o.optInt("auth") >= 2) engine.me.authSignature(id, nonce, seen) else engine.me.authSignature(id, nonce))
            .put("joinProof", info.code?.let { engine.me.joinProof(it, nonce) } ?: "")
            .put("roomAfter", cursors.cursor(id, ROOM)).put("membersAfter", cursors.cursor(id, MEMBERS))
            .apply { if (r != null) put("log", r.toJson()).put("device", device); if (hiding && hides) { put("hide", true); toldHiding = true }
                // Servers before 0.8.0 use this name for a text and refuse the login
                if (knowsRequests) put("req", 1)
                if (knowsDevices) { put("dev", 1).put("devsAfter", cursors.cursor(id, DEVICES)); engine.family.forLogin()?.let { put("devs", it) } } })
    }

    private fun ready(keepDays: Int) {
        if (serverId.isEmpty() || ready) return finish("bad_server")
        ready = true
        tellHiding()
        engine.attach(this)
        if (knowsDevices && engine.family.rest().isNotEmpty()) { most = BURST_MANY; tokens = most; step = 4 }
        listener.onReady(serverId, serverName, seenFp ?: info.fp ?: "", keepDays)
        if (knowsDevices) engine.family.connected()
        engine.live().filter { cursors.cursor(serverId, UP + it.env.dedupeKey) == 0L }.forEach { unsent[it.env.dedupeKey] = it }
        store.acks().filter { cursors.cursor(serverId, UP + it.key) == 0L }.forEach(::offerAck)
        grantsChanged()
        refill()
        pump()
    }

    override fun offerAck(a: Ack) {
        if (!ready || closed) return
        tx(JSONObject().put("t", "ack.for").put("key", a.key).put("sig", a.sig))
        uploaded(a.key)
    }

    private var hadGrants = false
    override fun grantsChanged() {
        if (!ready || closed) return
        val g = engine.grants()
        if (g.isEmpty() && !hadGrants) return
        hadGrants = g.isNotEmpty()
        tx(JSONObject().put("t", "proxy").put("list", org.json.JSONArray(g.map { JSONObject().put("card", it.card.toJson()).put("until", it.untilMs).put("sig", it.sig) })))
    }

    override fun offer(c: Carried) { unsent[c.env.dedupeKey] = c; pump() }

    /** Sends slower than the server's limit; an envelope waits here until its stored reply. */
    private val inFlight = HashSet<String>()
    /** My requests this server refused because of their time, and the copies it got instead under its own time. */
    private val dated = HashMap<String, String>()
    private var serverNow = 0L; private var helloAt = 0L
    private fun redate(key: String): Boolean {
        if (serverNow <= 0 || key in dated || key in dated.values) return false
        val ms = serverNow + (System.nanoTime() - helloAt) / 1_000_000
        val e = engine.redate(key, ms) ?: return false
        dated[key] = e.dedupeKey; unsent.remove(key); listener.onRedated(ms)
        offer(Carried(e, Engine.MAX_HOPS, true, Long.MAX_VALUE, true)); return true
    }
    override fun drop(e: Envelope) { unsent.remove(e.dedupeKey); dated[e.dedupeKey]?.let(unsent::remove) }

    private fun pump() {
        if (!ready || closed) return
        for ((k, c) in unsent.entries.sortedByDescending { it.value.first }) {
            if (tokens <= 0) return
            // What I wrote to the public room carries my name, so it waits until I am visible again. The end of a request that everyone saw takes my name away
            if (hiding && c.mine && c.env.type == Envelope.ROOM && engine.help.ofEnvelope(k)?.ended != true) continue
            if (k in refused || !inFlight.add(k)) continue
            tokens--
            tx(JSONObject().put("t", "send").put("env", c.env.bytes.b64()))
        }
    }

    private fun refill() { later(REFILL_MS) { if (!closed) { tokens = minOf(most, tokens + step); pump(); refill() } } }

    private fun uploaded(key: String) = cursors.setCursor(serverId, UP + key, now())

    /** The server replies with id and to only, so match them with what we sent. */
    private fun envFor(o: JSONObject): String? {
        val id = o.optString("id"); val to = o.optString("to")
        return unsent.values.firstOrNull { it.env.idHex == id && (to.isEmpty() || it.env.recipientId == to || it.env.type == Envelope.ROOM) }?.env?.dedupeKey
    }

    private fun error(o: JSONObject) {
        val code = o.getString("code")
        val key = envFor(o)
        // An error about someone I relay for, not about my own connection
        if (o.has("who")) return listener.onNotice("proxy_$code")
        if (link != null) { link.take(o); return finish(code) }
        if (code in LISTS) { engine.family.taken(0, false); return listener.onNotice(code) }
        flow?.takeIf { key == null && it.step == LinkFlow.Step.OPEN && code in LinkFlow.ERRORS }?.let { flow = null; return it.take(o) }
        if (code == "not_online") return listener.onNotOnline(o.optString("to").ifEmpty { null })
        if (code in FATAL) { fatal = code; return finish(null) }
        if (key != null) when (code) {
            "expired", "bad_time" -> if (!redate(key)) { if (code == "bad_time") refused += key else { unsent.remove(key); uploaded(key); engine.expired(key) } }
            "slow_down", "queue_full" -> later(RETRY_MS) { inFlight -= key; pump() }
            "bad_envelope" -> { unsent.remove(key); uploaded(key) }
            else -> { refused += key; engine.refused(key) } // stays saved, to arrive another way
        }
        listener.onNotice(code)
    }

    companion object {
        const val VIA = "server"
        const val ROOM = "room"; const val MEMBERS = "members"; const val DEVICES = "devs"; const val UP = "up:"
        /** A page of device lists is the longest thing a server says. */
        private const val MAX_FRAME = 4 * 1024 * 1024
        private const val BURST = 60
        /** Every message goes to several devices then, and the server allows as much more. */
        private const val BURST_MANY = 500
        private const val REFILL_MS = 1200L
        private const val RETRY_MS = 5000L
        private const val LINK_MS = 15 * 60_000L
        private const val HANDSHAKE_MS = 20_000L
        val FATAL = setOf("bad_request", "bad_version", "bad_card", "bad_signature", "bad_code", "join_closed", "blocked", "rate_limited", "server_full", "server_error", "replaced", "device_removed")
        private val LISTS = setOf("is_account", "bad_devs", "old_devs")
        val NO_RETRY = setOf("device_removed", "old_server_link", "record", "no_hide", "old_server", "bad_version", "bad_card", "bad_signature", "bad_code", "join_closed", "blocked", "replaced", "fingerprint_changed", "server_changed", "closed_by_app")
    }
}
