package dev.omalauncher.dbus

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class BusTest {
    private fun back(
        signature: String,
        vararg values: Any,
    ) = decode(encode(Message(Message.SIGNAL, "/a", "a.b", "C", signature = signature, body = values.toList()), 7).inputStream()).body

    @Test fun everyTypeComesBackAsItWent() {
        val values = listOf<Any>(5, true, -3, 40000, -70000, 4000000000L, -5L, 9L, 1.5, "привет", ObjectPath("/x/y"), "a{sv}")
        assertEquals(values, back("ybnqiuxtdsog", *values.toTypedArray()))
    }

    @Test fun nestedContainersKeepTheirAlignment() {
        val hints = mapOf("urgency" to Variant("y", 2), "image" to Variant("(iiay)", listOf(1, 2, listOf(1, 2, 3))), "big" to Variant("t", 1L))
        val heard = back("sa{sv}as(xs)aax", "x", hints, listOf("one", "two"), listOf(5L, "z"), listOf(listOf(1L), emptyList()))
        assertEquals("x", heard[0])
        assertEquals(Variant("y", 2), (heard[1] as Map<*, *>)["urgency"])
        assertEquals(1L, ((heard[1] as Map<*, *>)["big"] as Variant).value)
        assertArrayEquals(byteArrayOf(1, 2, 3), (((heard[1] as Map<*, *>)["image"] as Variant).value as List<*>)[2] as ByteArray)
        assertEquals(listOf(listOf("one", "two"), listOf(5L, "z"), listOf(listOf(1L), emptyList<Any>())), heard.drop(2))
    }

    @Test fun signaturesAreCutIntoWholeTypes() = assertEquals(listOf("a{s(iiay)}", "as", "v", "(a{sv}x)"), types("a{s(iiay)}asv(a{sv}x)"))

    @Test fun programsCallAnObjectOverARealBus() {
        TestBus().use { t ->
            val server = t.connect()
            var volume = 0.5
            val player =
                BusInterface(
                    "<property name=\"Volume\" type=\"d\" access=\"readwrite\"/><method name=\"Add\"><arg type=\"i\" direction=\"in\"/><arg type=\"i\" direction=\"in\"/><arg type=\"i\" direction=\"out\"/></method>",
                    properties = { mapOf("Volume" to Variant("d", volume)) },
                    set = { name, value -> (name == "Volume").also { if (it) volume = value as Double } },
                    call = { m -> if (m.member == "Add") Reply.of("i", (m.body[0] as Int) + (m.body[1] as Int)) else null },
                )
            server.export(
                "/org/test",
                object : BusObject {
                    override val interfaces = mapOf("org.test.Player" to player)
                },
            )
            assertTrue(server.request("org.test"))
            val client = t.connect()
            assertEquals(listOf(5), client.call("org.test", "/org/test", "org.test.Player", "Add", "ii", 2, 3))
            client.call("org.test", "/org/test", Bus.PROPERTIES, "Set", "ssv", "org.test.Player", "Volume", Variant("d", 0.25))
            assertEquals(0.25, client.property("org.test", "/org/test", "org.test.Player", "Volume"))
            assertThrows(BusError::class.java) { client.call("org.test", "/org/test", "org.test.Player", "Subtract") }
            val heard = LinkedBlockingQueue<Message>()
            client.listen("type='signal',interface='org.test.Player'") { if (it.iface == "org.test.Player") heard += it }
            server.emit("/org/test", "org.test.Player", "Seeked", "x", 12L)
            assertEquals(listOf(12L), heard.poll(5, TimeUnit.SECONDS)?.body)
            assertTrue(t.run("busctl", "--address=${t.address}", "call", "org.test", "/org/test", "org.test.Player", "Add", "ii", "20", "22").contains("i 42"))
            assertTrue(t.run("busctl", "--address=${t.address}", "introspect", "org.test", "/org/test").contains(".Volume"))
        }
    }

    @Test fun managedObjectsAreListedAndAnnounced() {
        TestBus().use { t ->
            val server = t.connect()
            fun thing(name: String) =
                object : BusObject {
                    override val interfaces = mapOf("org.test.Thing" to BusInterface("<property name=\"Name\" type=\"s\" access=\"read\"/>", { mapOf("Name" to Variant("s", name)) }))
                }
            server.manage("/org", "/org/test")
            server.export("/org/test", thing("first"))
            server.export("/org/other", thing("outside"))
            assertTrue(server.request("org.test"))
            val client = t.connect()
            val added = LinkedBlockingQueue<Message>()
            client.listen("type='signal',interface='org.freedesktop.DBus.ObjectManager'") { if (it.iface == "org.freedesktop.DBus.ObjectManager") added += it }
            val listed = client.call("org.test", "/org", "org.freedesktop.DBus.ObjectManager", "GetManagedObjects")[0] as Map<*, *>
            assertEquals(setOf(ObjectPath("/org/test")), listed.keys)
            assertEquals(Variant("s", "first"), ((listed[ObjectPath("/org/test")] as Map<*, *>)["org.test.Thing"] as Map<*, *>)["Name"])
            server.export("/org/test/child", thing("second"))
            val signal = added.poll(5, TimeUnit.SECONDS)
            assertEquals("InterfacesAdded", signal?.member)
            assertEquals(ObjectPath("/org/test/child"), signal?.body?.get(0))
            assertTrue(t.run("busctl", "--address=${t.address}", "call", "org.test", "/org", "org.freedesktop.DBus.ObjectManager", "GetManagedObjects").contains("/org/test/child"))
        }
    }
}
