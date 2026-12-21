package dev.omalauncher.dbus

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class ScreenCastTest {
    private class Host(
        private val give: ScreenStream?,
    ) : ScreenHost {
        val stopped = LinkedBlockingQueue<String>()
        val asked = LinkedBlockingQueue<(ScreenStream?) -> Unit>()

        override fun share(
            session: String,
            app: String,
            answer: (ScreenStream?) -> Unit,
        ) {
            asked += answer
        }

        override fun stop(session: String) {
            stopped += session
        }
    }

    private fun Bus.cast(
        member: String,
        signature: String,
        vararg values: Any,
    ) = call(ScreenCast.NAME, ScreenCast.PATH, ScreenCast.IFACE, member, signature, *values)

    @Test fun theUserChoosesAndTheProgramGetsTheStream() {
        TestBus().use { t ->
            val host = Host(ScreenStream(42, 1920, 1080))
            ScreenCast(t.connect(), host).start()
            val app = t.connect()
            val session = ObjectPath("/org/freedesktop/portal/desktop/session/1_1/s1")
            val request = ObjectPath("/org/freedesktop/portal/desktop/request/1_1/r1")
            assertEquals(0L, app.cast("CreateSession", "oosa{sv}", request, session, "chromium", emptyMap<String, Variant>())[0])
            assertEquals(0L, app.cast("SelectSources", "oosa{sv}", request, session, "chromium", mapOf("types" to Variant("u", 1)))[0])
            val answer = LinkedBlockingQueue<List<Any>>()
            thread { answer += app.cast("Start", "oossa{sv}", request, session, "chromium", "", emptyMap<String, Variant>()) }
            val give = host.asked.poll(5, TimeUnit.SECONDS)!!
            Thread.sleep(200)
            assertEquals(0, answer.size)
            give(ScreenStream(42, 1920, 1080))
            val result = answer.poll(5, TimeUnit.SECONDS)!!
            assertEquals(0L, result[0])
            val streams = ((result[1] as Map<*, *>)["streams"] as Variant).value as List<*>
            val first = streams[0] as List<*>
            assertEquals(42L, first[0])
            assertEquals(Variant("(ii)", listOf(1920, 1080)), (first[1] as Map<*, *>)["size"])
            app.call(ScreenCast.NAME, session.value, ScreenCast.SESSION, "Close")
            assertEquals(session.value, host.stopped.poll(5, TimeUnit.SECONDS))
        }
    }

    @Test fun refusingCancels() {
        TestBus().use { t ->
            val host = Host(null)
            ScreenCast(t.connect(), host).start()
            val app = t.connect()
            val session = ObjectPath("/org/freedesktop/portal/desktop/session/1_1/s2")
            val request = ObjectPath("/org/freedesktop/portal/desktop/request/1_1/r2")
            app.cast("CreateSession", "oosa{sv}", request, session, "obs", emptyMap<String, Variant>())
            val answer = LinkedBlockingQueue<List<Any>>()
            thread { answer += app.cast("Start", "oossa{sv}", request, session, "obs", "", emptyMap<String, Variant>()) }
            host.asked.poll(5, TimeUnit.SECONDS)!!(null)
            assertEquals(1L, answer.poll(5, TimeUnit.SECONDS)!![0])
        }
    }
}
