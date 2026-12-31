package chat.lockdown.links.glue

import chat.lockdown.core.*

class MemStore : Store {
    val seen = HashMap<String, Long>(); val tags = HashSet<String>(); val cards = HashMap<String, Card>()
    val carry = LinkedHashMap<String, Carried>(); val msgs = LinkedHashMap<String, ChatMessage>(); val blocked = HashSet<String>(); val ackMap = LinkedHashMap<String, Ack>()
    override fun acks() = ackMap.values.toList()
    override fun putAck(a: Ack, untilMs: Long) = ackMap.putIfAbsent(a.key, a) == null
    override fun isSeen(key: String) = key in seen
    override fun isSeenTag(tag: String) = tag in tags
    override fun markSeen(key: String, untilMs: Long) { seen[key] = untilMs; tags += Bytes.hex(PeerSession.tagOf(key)) }
    override fun card(id: String) = cards[id]
    override fun putCard(card: Card) { cards[card.id] = card }
    override fun isBlocked(id: String) = id in blocked
    override fun carried() = carry.values.toList()
    override fun putCarried(c: Carried) { carry[c.env.dedupeKey] = c }
    override fun dropCarried(key: String) { carry -= key }
    override fun addMessage(m: ChatMessage) { msgs[m.key] = m }
    override fun message(key: String) = msgs[key]
    override fun setStatus(key: String, status: Status, via: String) { msgs[key] = msgs[key]!!.copy(status = status, via = via) }
    private val owed = ArrayList<Pair<String, String>>()
    override fun owe(senderId: String, envelopeId: String) { owed += senderId to envelopeId }
    override fun takeOwed(senderId: String) = owed.filter { it.first == senderId }.map { it.second }.also { owed.removeAll { it.first == senderId } }
    override fun putMedia(key: String, data: ByteArray) {}
    override fun <T> atomically(block: () -> T) = block()
}
