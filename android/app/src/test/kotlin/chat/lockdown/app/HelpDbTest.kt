package chat.lockdown.app

import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import chat.lockdown.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Requests for help in the real database. */
@RunWith(RobolectricTestRunner::class) @Config(sdk = [36], application = android.app.Application::class)
class HelpDbTest {
    private val c = RuntimeEnvironment.getApplication()
    private lateinit var raw: SupportSQLiteOpenHelper
    private fun open(name: String?) = Db { cb -> FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(c).name(name).callback(cb).build()).also { raw = it } }
    private fun need(k: HelpKind, v: Int = 1, s: HelpState = HelpState.OPEN) = Need("00000000000000aa", v, k, s, "House 22", "Roof fell", null, 3, "24.71362,46.67530,12")

    @Test fun requestsOutliveARestart() {
        val me = Identity.generate(); val other = Identity.generate(); val far = Identity.generate(); val db = open("restart"); val e = Engine(me, db, { System.currentTimeMillis() })
        db.putCard(me.card("Me", 1)); db.putCard(other.card("Maryam", 1))
        assertNotNull(e.publish(need(HelpKind.RESCUE), "Rescue"))
        val t = System.currentTimeMillis(); e.receive(Envelope.room(other, need(HelpKind.WATER).body("Water")!!, t, Engine.TTL).bytes, 3, "server", null); e.receive(Envelope.room(far, need(HelpKind.MEDICAL).body("Medical")!!, t, Engine.TTL).bytes, 3, "server", null)
        assertEquals(3, db.helps().size); val theirs = db.helps().first { it.from == other.id }
        assertTrue(e.offerHelp(theirs.key, Offering(theirs.need.r, true, 10, "Ladder"))); val before = db.helps()
        raw.close(); val again = open("restart")
        assertEquals(before.map { it.toJson().toString() }.toSet(), again.helps().map { it.toJson().toString() }.toSet())
        val kept = again.helps().first { it.from == other.id }; assertEquals("Ladder", kept.offered?.text); assertEquals("24.71362,46.67530,12", kept.need.position); assertEquals(3, kept.need.people)
        assertEquals("Maryam", again.helpPeople()[other.id]?.name); assertNull(again.helpPeople()[far.id]?.name); assertEquals(Knows.NEW, again.helpPeople()[far.id]?.knows)
        // The room keeps no copy of the words: they must go when the request ends
        assertTrue(again.messages(ROOM_CHAT).none { "Roof" in it.text }); assertEquals(3, again.messages(ROOM_CHAT).count { it.text.startsWith(Engine.HELP) })
        // The end takes place, details and position with it
        val e2 = Engine(me, again, { System.currentTimeMillis() }); e2.receive(Envelope.room(other, need(HelpKind.WATER, 2, HelpState.DONE).copy(place = "", details = "", position = null).body("Water")!!, System.currentTimeMillis(), Engine.TTL).bytes, 3, "server", null)
        assertTrue(again.helps().first { it.from == other.id }.let { it.ended && it.need.place + it.need.details == "" && it.need.position == null }); raw.close()
    }
    /** A database of 0.4.0 keeps all it had. */
    @Test fun fromTheVersionBefore() {
        val db = open("old"); val other = Identity.generate(); db.putCard(other.card("Maryam", 1)); db.accept(other.id); val now = System.currentTimeMillis()
        db.addMessage(ChatMessage("1", other.id, other.id, false, "Hello", now, Status.DELIVERED, "ble")); val env = Envelope.room(other, """{"k":"text","text":"x"}""".toByteArray(), now, Engine.TTL); db.putCarried(Carried(env, 3, true, now + Engine.TTL))
        raw.writableDatabase.apply { execSQL("DROP TABLE family"); execSQL("DROP TABLE help"); execSQL("DROP TABLE help_people"); execSQL("ALTER TABLE carried DROP COLUMN first"); version = 3 }; raw.close()
        val new = open("old"); assertEquals("Hello", new.messages(other.id).single().text); assertEquals(false, new.carried().single().first); assertTrue(new.helps().isEmpty()); assertEquals("Maryam", new.card(other.id)?.name)
        Engine(Identity.generate(), new, { now }).receive(Envelope.room(other, need(HelpKind.FOOD).body("Food")!!, now, Engine.TTL).bytes, 3, "server", null); assertEquals(1, new.helps().size); assertEquals(Knows.ACCEPTED, new.helpPeople()[other.id]?.knows); raw.close()
    }
    /** What is urgent stays when others fill the space this phone gives to strangers' messages. */
    @Test fun urgentOnesKeepTheirPlace() {
        val db = open(null); val i = Identity.generate(); val now = System.currentTimeMillis(); val first = Envelope.room(i, need(HelpKind.RESCUE).body("Rescue")!!, now, Engine.TTL)
        db.putCarried(Carried(first, 3, false, now + Engine.TTL, true)); raw.writableDatabase.beginTransaction()
        repeat(2_100) { db.putCarried(Carried(Envelope.room(i, """{"k":"text","text":"$it"}""".toByteArray(), now, Engine.TTL), 3, false, now + Engine.TTL)) }
        raw.writableDatabase.setTransactionSuccessful(); raw.writableDatabase.endTransaction()
        assertNotNull(db.carried(first.dedupeKey)); assertEquals(2_001, db.carriedForOthers())
    }
}
