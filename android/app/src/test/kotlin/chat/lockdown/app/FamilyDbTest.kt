package chat.lockdown.app

import chat.lockdown.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What the store does for several devices of one person and for two accounts that become one. */
@RunWith(RobolectricTestRunner::class) @Config(sdk = [36], application = android.app.Application::class)
class FamilyDbTest {
    private val c = RuntimeEnvironment.getApplication()
    private val db = Db { cb -> androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(c).name(null).callback(cb).build()) }
    private fun id() = Identity.generate().id
    private val me = id(); private val a = id(); private val b = id(); private val x = id(); private var t = 1000L
    private fun put(from: String, chat: String, text: String, key: String = "$from:${"%032x".format(t)}") = key.also { db.addMessage(ChatMessage(key, chat, from, from == me, text, t++, Status.DELIVERED, "")) }
    private fun all(chat: String) = db.messages(chat).map { it.text }

    @Test fun keepsWhatFamilyGives() {
        db.putFamily("held", "2", "b"); db.putFamily("held", "1", "a"); db.putFamily("own", "1", "c"); db.putFamily("held", "2", null)
        assertEquals(mapOf("1" to "a"), db.family("held")); assertEquals(mapOf("1" to "c"), db.family("own"))
    }

    @Test fun decisionsReplaceEachOther() {
        db.decide(Decision(a, true, "blocked")); assertTrue(db.isBlocked(a) && db.isAccepted(a)); assertEquals(Decision(a, true, "blocked"), db.decision(a))
        db.decide(Decision(a, false, "refused")); assertEquals(listOf(Decision(a, false, "refused")), db.decisions())
        db.decide(Decision(a, false, "")); assertTrue(db.decisions().isEmpty()); assertFalse(db.isPersonal(a))
        // A request of someone blocked elsewhere goes, as it does when blocked here
        put(b, b, "hi"); db.ask(b, 2); db.decide(Decision(b, false, "blocked")); assertTrue(db.requests().isEmpty()); assertEquals(emptyList<String>(), all(b)); assertTrue(db.isPersonal(b))
    }

    @Test fun historyLeavesOutTheRoomAndRequests() {
        put(a, a, "old"); val from = t; put(a, a, "new"); put(a, ROOM_CHAT, "room"); put(b, b, "stranger"); db.ask(b, 1)
        assertEquals(listOf("new"), db.history(from).map { it.text }); assertEquals(listOf("old", "new"), db.history(0).map { it.text }); assertEquals(listOf("stranger"), db.history(0, b).map { it.text })
        db.addMessage(ChatMessage("$a:9", a, a, false, "from long ago", 5, Status.DELIVERED, ""), true); assertEquals(2, db.unread(a))
    }

    /** This phone's account became a device of [x]: what I wrote is from that person now, recordings and waiting files included. */
    @Test fun renames() {
        val k = put(me, a, Engine.VOICE + 1000); db.putMedia(k, byteArrayOf(1)); put(a, a, "answer"); put(me, a, "waits", "out:abc"); put(me, ROOM_CHAT, "room")
        db.rename(me, x)
        val n = x + k.removePrefix(me); assertNull(db.message(k)); assertEquals(x, db.message(n)!!.senderId); assertTrue(db.message(n)!!.mine); assertArrayEquals(byteArrayOf(1), db.media(n)); assertNull(db.media(k))
        assertEquals(x, db.message("out:abc")!!.senderId); assertEquals(3, db.messages(a).size); assertEquals(x, db.messages(ROOM_CHAT).single().senderId); assertEquals(a, db.messages(a)[1].senderId)
    }

    @Test fun twoPeopleBecomeOne() {
        db.accept(a); val k = put(a, a, "from a"); put(b, b, "from b"); put(me, a, "to a"); put(a, ROOM_CHAT, "room"); db.logCall("$a:1", a, false, false, 1, 9); db.putCard(Identity.generate().card("x", 1))
        db.joinPeople(a, b, false)
        assertEquals(listOf("from a", "from b", "to a"), all(b)); assertEquals(emptyList<String>(), all(a)); assertTrue(db.isAccepted(b)); assertFalse(db.isPersonal(a)); assertEquals(b, db.calls().single().peer)
        assertEquals(b, db.message(b + k.removePrefix(a))!!.senderId); assertEquals(b, db.messages(ROOM_CHAT).single().senderId); assertEquals(1, db.chats().size)
    }

    @Test fun aBlockHoldsForBoth() {
        db.accept(b); db.setBlocked(a, true); db.joinPeople(a, b, false); assertTrue(db.isBlocked(b)); assertFalse(db.isAccepted(b))
        // And the other way: joining does not lift one
        db.accept(x); db.setBlocked(me, true); db.joinPeople(x, me, false); assertTrue(db.isBlocked(me))
    }

    /** What waited goes on waiting, and refusing it removes only what waited. */
    @Test fun requestsJoin() {
        put(a, a, "1"); db.ask(a, 10); put(b, b, "2"); db.ask(b, 20); put(a, a, "3"); db.ask(a, 5)
        db.joinPeople(a, b, false); val w = db.requests().single(); assertEquals(b, w.id); assertEquals(3, w.messages); assertEquals(35L, w.bytes); assertEquals(0, db.chats().size)
        db.refuse(b); assertEquals(emptyList<String>(), all(b))
        put(a, a, "4"); db.ask(a, 1); db.joinPeople(a, x, false); assertEquals(x, db.requests().single().id)
        // With a conversation there is nothing to ask any more
        put(a, a, "5"); db.ask(a, 1); db.accept(b); put(b, b, "6"); db.joinPeople(a, b, false); assertEquals(listOf(x), db.requests().map { it.id }); assertEquals(listOf("5", "6"), all(b))
    }

    /** The other account was mine, so what it wrote is mine, and what the two wrote to each other goes. */
    @Test fun myOwnAccountsBecomeOne() {
        put(a, a, "to myself"); put(me, a, "to myself too"); put(a, ROOM_CHAT, "room"); db.accept(a)
        db.joinPeople(a, me, true)
        assertEquals(emptyList<String>(), all(a)); db.messages(ROOM_CHAT).single().let { assertTrue(it.mine); assertEquals(me, it.senderId) }; assertEquals(0, db.unread(ROOM_CHAT)); assertFalse(db.isPersonal(a))
    }

    @Test fun filesForMyOtherDevices() {
        val n = FileNote("a.txt", "text/plain", 3, "ab".repeat(16), Crypto.randomBytes(32).b64(), phone = true)
        put(me, a, n.toText()); assertNotNull(db.fileTo(a, n.blob)); assertNotNull(db.fileTo(null, n.blob)); assertNull(db.fileTo(b, n.blob))
        val r = n.copy(blob = "cd".repeat(16)); put(me, ROOM_CHAT, r.toText()); assertNull(db.fileTo(null, r.blob))
    }
}
