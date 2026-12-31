package chat.lockdown.app

import chat.lockdown.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class) @Config(sdk = [36], application = android.app.Application::class)
class RequestsDbTest {
    private val c = RuntimeEnvironment.getApplication()
    private val db = Db { cb -> androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(c).name(null).callback(cb).build()) }
    private val me = Identity.generate(); private val card = me.card("Me", 1); private val now = System.currentTimeMillis(); private val e = Engine(me, db, { System.currentTimeMillis() })
    private fun from(i: Identity, t: String) = e.receive(Envelope.private(i, card, """{"k":"text","text":"$t"}""".toByteArray(), now, 3600).bytes, 3, "server", null)

    /** What came while everyone could write to me is a conversation. Only the request after it goes away. */
    @Test fun anEarlierConversationOutlivesItsRequest() {
        val a = Identity.generate(); val b = Identity.generate(); val stranger = Identity.generate()
        db.openTo = OpenTo.EVERYONE; repeat(5) { from(a, "a $it"); from(b, "b $it") }
        db.openTo = OpenTo.ASK; from(a, "new a"); from(b, "new b"); from(stranger, "hi"); from(a, "newer a")
        assertEquals(setOf(a.id, b.id, stranger.id), db.requests().map { it.id }.toSet()); assertEquals(7, db.messages(a.id).size)
        db.refuse(a.id); assertEquals((0..4).map { "a $it" }.toSet(), db.messages(a.id).map { it.text }.toSet()); assertEquals(Reach.SHUT, db.reach(a.id))
        db.cleanup(now + 31 * Engine.DAY); assertEquals((0..4).map { "b $it" }.toSet(), db.messages(b.id).map { it.text }.toSet()); assertEquals(0, db.messages(stranger.id).size); assertTrue(db.requests().isEmpty())
    }
}
