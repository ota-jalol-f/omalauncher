package dev.omalauncher.dbus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class ServicesTest {
    private fun <T> LinkedBlockingQueue<T>.next(): T? = poll(5, TimeUnit.SECONDS)

    private fun single(
        name: String,
        properties: Map<String, Variant> = emptyMap(),
        call: (Message) -> Reply? = { null },
    ) = object : BusObject {
        override val interfaces = mapOf(name to BusInterface("", { properties }, call = call))
    }

    @Test fun aNotificationIsShownReplacedAndAnswered() {
        TestBus().use { t ->
            val shown = LinkedBlockingQueue<LinuxNotification>()
            val hidden = LinkedBlockingQueue<Int>()
            val service =
                Notifications(
                    t.connect(),
                    object : NotificationHost {
                        override fun show(n: LinuxNotification) {
                            shown += n
                        }

                        override fun hide(id: Int) {
                            hidden += id
                        }
                    },
                )
            service.start()
            val app = t.connect()
            val signals = LinkedBlockingQueue<Message>()
            app.listen("type='signal',interface='org.freedesktop.Notifications'") { signals += it }

            fun notify(
                replaces: Int,
                title: String,
            ) = app.call(
                "org.freedesktop.Notifications", "/org/freedesktop/Notifications", "org.freedesktop.Notifications", "Notify", "susssasa{sv}i",
                "Mail", replaces, "mail", title, "<b>Hi</b> &amp; bye<br/>there", listOf("default", "Open", "reply", "Reply"), mapOf("urgency" to Variant("y", 2)), -1,
            )[0]
            assertEquals(1L, notify(0, "One"))
            assertEquals(1L, notify(1, "Two"))
            shown.next()
            val n = shown.next()!!
            assertEquals("Two", n.title)
            assertEquals("Hi & bye\nthere", n.text)
            assertEquals(listOf("default" to "Open", "reply" to "Reply"), n.actions)
            assertTrue(n.urgent)
            service.invoke(1, "reply", stays = false)
            assertEquals(listOf(1L, "reply"), signals.next()?.body)
            assertEquals(listOf(1L, 2L), signals.next()?.body)
            assertEquals(1, hidden.next())
        }
    }

    @Test fun aTrayIconComesWithItsMenuAndGoesWithItsProgram() {
        TestBus().use { t ->
            val seen = LinkedBlockingQueue<List<TrayItem>>()
            val tray = Tray(t.connect()) { seen += it }
            tray.start()
            val app = t.connect()
            val clicked = LinkedBlockingQueue<List<Any>>()
            app.export("/StatusNotifierItem", single("org.kde.StatusNotifierItem", mapOf("Title" to Variant("s", "Chat"), "IconName" to Variant("s", "chat"), "Menu" to Variant("o", "/Menu"), "Status" to Variant("s", "Active"))))
            app.export(
                "/Menu",
                single("com.canonical.dbusmenu") { m ->
                    when (m.member) {
                        "AboutToShow" -> Reply.of("b", false)
                        "GetLayout" -> {
                            val quit = Variant("(ia{sv}av)", listOf(2, mapOf("label" to Variant("s", "_Quit")), emptyList<Variant>()))
                            val line = Variant("(ia{sv}av)", listOf(3, mapOf("type" to Variant("s", "separator")), emptyList<Variant>()))
                            val off = Variant("(ia{sv}av)", listOf(4, mapOf("label" to Variant("s", "Gone"), "visible" to Variant("b", false)), emptyList<Variant>()))
                            Reply.of("u(ia{sv}av)", 1, listOf(0, emptyMap<String, Variant>(), listOf(quit, line, off)))
                        }
                        "Event" -> Reply.NOTHING.also { clicked += m.body }
                        else -> null
                    }
                },
            )
            app.call("org.kde.StatusNotifierWatcher", "/StatusNotifierWatcher", "org.kde.StatusNotifierWatcher", "RegisterStatusNotifierItem", "s", app.name)
            val item = seen.next()!!.single()
            assertEquals("Chat", item.title)
            val menus = LinkedBlockingQueue<List<TrayMenuItem>>()
            tray.menu(item) { menus += it }
            val menu = menus.next()!!
            assertEquals(listOf("Quit", ""), menu.map { it.label })
            tray.choose(item, menu[0])
            assertEquals(2, clicked.next()?.get(0))
            app.close()
            assertEquals(emptyList<TrayItem>(), seen.next())
        }
    }

    @Test fun thePlayerThatPlaysIsInFront() {
        TestBus().use { t ->
            val seen = LinkedBlockingQueue<List<Playing?>>()
            Players(t.connect()) { seen += listOf(it) }.start()
            val app = t.connect()
            var status = "Paused"
            val commands = LinkedBlockingQueue<String>()
            app.export(
                "/org/mpris/MediaPlayer2",
                object : BusObject {
                    override val interfaces =
                        mapOf(
                            "org.mpris.MediaPlayer2" to BusInterface("", { mapOf("Identity" to Variant("s", "Radio")) }),
                            "org.mpris.MediaPlayer2.Player" to
                                BusInterface(
                                    "",
                                    {
                                        mapOf(
                                            "PlaybackStatus" to Variant("s", status),
                                            "CanGoNext" to Variant("b", true),
                                            "Metadata" to Variant("a{sv}", mapOf("xesam:title" to Variant("s", "Song"), "xesam:artist" to Variant("as", listOf("A", "B")), "mpris:length" to Variant("x", 3_000_000L))),
                                        )
                                    },
                                    call = { m -> Reply.NOTHING.also { commands += m.member!! } },
                                ),
                        )
                },
            )
            app.request("org.mpris.MediaPlayer2.radio")
            var now = seen.next()!![0]
            while (now == null) now = seen.next()!![0]
            assertEquals("Song", now.title)
            assertEquals("A, B", now.artist)
            assertEquals(3000L, now.lengthMs)
            assertFalse(now.on)
            status = "Playing"
            app.changed("/org/mpris/MediaPlayer2", "org.mpris.MediaPlayer2.Player", mapOf("PlaybackStatus" to Variant("s", "Playing")))
            assertTrue(seen.next()!![0]!!.on)
            app.close()
            assertNull(seen.next()!![0])
        }
    }

    @Test fun aProgramThatCrashesNoLongerKeepsTheScreenOn() {
        TestBus().use { t ->
            val on = LinkedBlockingQueue<Boolean>()
            Inhibitors(t.connect()) { on += it }.start()
            val app = t.connect()
            val cookie = app.call("org.freedesktop.ScreenSaver", "/org/freedesktop/ScreenSaver", "org.freedesktop.ScreenSaver", "Inhibit", "ss", "video", "playing")[0]
            assertEquals(true, on.next())
            app.call("org.freedesktop.ScreenSaver", "/ScreenSaver", "org.freedesktop.ScreenSaver", "UnInhibit", "u", cookie)
            assertEquals(false, on.next())
            app.call("org.freedesktop.PowerManagement", "/org/freedesktop/PowerManagement/Inhibit", "org.freedesktop.PowerManagement.Inhibit", "Inhibit", "ss", "x", "y")
            assertEquals(true, on.next())
            app.close()
            assertEquals(false, on.next())
        }
    }
}
