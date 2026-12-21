package dev.nikarh.bthandoff.core

import dev.nikarh.bthandoff.proto.Frame
import dev.nikarh.bthandoff.proto.Household
import dev.nikarh.bthandoff.proto.NameAssembler
import dev.nikarh.bthandoff.proto.NameParts
import dev.nikarh.bthandoff.proto.Type
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AgentTest {
    private val household = Household(ByteArray(32) { it.toByte() })
    private val mac = "80:99:E7:1B:AF:A4"
    private val dev = household.deviceId(mac)
    private val me = 0x01010101
    private val other = 0x02020202
    private val base = 1_700_000_000L

    private class FakeControl(
        override val refusesNatively: Boolean,
    ) : Control {
        override val tier = "fake"
        override val canInput = true
        val calls = mutableListOf<String>()
        var onConnect: (String) -> Unit = {}

        override suspend fun connect(mac: String): Boolean {
            calls += "connect"
            onConnect(mac)
            return true
        }

        override suspend fun disconnect(mac: String): Boolean {
            calls += "disconnect"
            return true
        }

        override suspend fun refuse(
            mac: String,
            on: Boolean,
        ) {
            calls += "refuse $on"
        }
    }

    private inner class Rig(
        scope: TestScope,
        refusesNatively: Boolean = true,
        relay: Boolean = false,
    ) {
        val sent = mutableListOf<Frame>()
        val routes = mutableListOf<Route>()
        val moved = mutableListOf<String>()
        val control = FakeControl(refusesNatively)
        val now = { base + scope.testScheduler.currentTime / 1000 }
        val agent =
            Agent(
                household,
                me,
                "phone",
                control,
                scope.backgroundScope,
                now,
                { f, route ->
                    sent += f
                    routes += route
                },
                { d, to -> moved += "${d.name} -> $to" },
                mapOf(other to "laptop"),
                { _, _ -> },
                relay = relay,
            ).also { it.setDevices(listOf(LocalDevice(mac, "WH-1000XM4", Kind.AUDIO))) }
        var seq = 0

        fun from(
            type: Type,
            device: Int = dev,
            sender: Int = other,
            viaRelay: Boolean = false,
        ) = agent.receive(household.encode(Frame(type, sender, now(), seq++, device)), viaRelay)

        fun types() = sent.map { it.type }
    }

    @Test
    fun takeFreeDevice() =
        runTest {
            val r = Rig(this)
            r.control.onConnect = { r.agent.onConnection(it, true) }
            val result = r.agent.take(mac)
            runCurrent()
            assertTrue(result.await())
            assertEquals(listOf(Type.CLAIM, Type.HELD), r.types())
            assertEquals(listOf("connect"), r.control.calls)
            assertEquals(
                Where.Here,
                r.agent.state.value
                    .single()
                    .where,
            )
        }

    @Test
    fun takeWaitsForTheHolderToLetGo() =
        runTest {
            val r = Rig(this)
            r.from(Type.HELD)
            assertEquals(
                Where.On("laptop"),
                r.agent.state.value
                    .single()
                    .where,
            )
            r.control.onConnect = { r.agent.onConnection(it, true) }
            val result = r.agent.take(mac)
            runCurrent()
            assertEquals(emptyList<String>(), r.control.calls)
            advanceTimeBy(1_000)
            r.from(Type.RELEASED)
            runCurrent()
            assertEquals(listOf("connect"), r.control.calls)
            assertTrue(result.await())
            assertEquals(1_000L, testScheduler.currentTime)
        }

    @Test
    fun takeGoesOnWhenTheHolderIsSilent() =
        runTest {
            val r = Rig(this)
            r.from(Type.HELD)
            r.control.onConnect = { r.agent.onConnection(it, true) }
            val result = r.agent.take(mac)
            assertTrue(result.await())
            assertEquals(Agent.RELEASE_WAIT_MS, testScheduler.currentTime)
        }

    @Test
    fun takeRetries() =
        runTest {
            val r = Rig(this)
            var n = 0
            r.control.onConnect = { if (++n == 3) r.agent.onConnection(it, true) }
            assertTrue(r.agent.take(mac).await())
            assertEquals(3, r.control.calls.size)
        }

    @Test
    fun giveAwayOnClaim() =
        runTest {
            val r = Rig(this)
            r.agent.onConnection(mac, true)
            r.sent.clear()
            r.from(Type.CLAIM)
            runCurrent()
            assertEquals(listOf("refuse true", "disconnect"), r.control.calls)
            assertEquals(listOf(Type.RELEASED), r.types())
            assertEquals(listOf("WH-1000XM4 -> laptop"), r.moved)
            r.agent.onConnection(mac, false)
            assertEquals(listOf(Type.RELEASED), r.types())
            r.from(Type.HELD)
            runCurrent()
            assertEquals(listOf("refuse true", "disconnect", "refuse false"), r.control.calls)
            assertEquals(
                Where.On("laptop"),
                r.agent.state.value
                    .single()
                    .where,
            )
        }

    @Test
    fun refuseWindowEnds() =
        runTest {
            val r = Rig(this)
            r.agent.onConnection(mac, true)
            r.from(Type.CLAIM)
            advanceTimeBy(Agent.REFUSE_WINDOW_MS + 1)
            assertEquals(listOf("refuse true", "disconnect", "refuse false"), r.control.calls)
        }

    @Test
    fun withoutNativeRefusalTheDeviceIsKickedWhenItComesBack() =
        runTest {
            val r = Rig(this, refusesNatively = false)
            r.agent.onConnection(mac, true)
            r.from(Type.CLAIM)
            runCurrent()
            r.agent.onConnection(mac, false)
            r.sent.clear()
            r.agent.onConnection(mac, true)
            runCurrent()
            assertEquals(listOf("refuse true", "disconnect", "disconnect"), r.control.calls)
            assertEquals(emptyList<Type>(), r.types())
        }

    @Test
    fun claimForADeviceNotHeldIsIgnored() =
        runTest {
            val r = Rig(this)
            r.from(Type.CLAIM)
            runCurrent()
            assertEquals(emptyList<String>(), r.control.calls)
        }

    @Test
    fun whereIsAnswered() =
        runTest {
            val r = Rig(this)
            r.agent.onConnection(mac, true)
            r.sent.clear()
            r.from(Type.WHERE, device = 0)
            r.from(Type.WHERE, device = dev)
            r.from(Type.WHERE, device = 42)
            assertEquals(listOf(Type.HELD, Type.HELD), r.types())
        }

    @Test
    fun staleHoldersAreForgotten() =
        runTest {
            val r = Rig(this)
            r.from(Type.HELD)
            advanceTimeBy(5_000)
            r.agent.where()
            advanceTimeBy(Agent.STALE_AFTER_WHERE_MS + 1)
            assertEquals(
                Where.Free,
                r.agent.state.value
                    .single()
                    .where,
            )
        }

    @Test
    fun unknownSendersGetAHello() =
        runTest {
            val r = Rig(this)
            val stranger = 0x03030303
            r.from(Type.WHERE, sender = stranger)
            r.from(Type.WHERE, sender = stranger)
            assertEquals(listOf(Type.HELLO, Type.NAME), r.types())
            assertEquals("phone", r.sent.first().name)
            r.agent.receive(household.encode(Frame(Type.HELLO, stranger, r.now(), 99, 0, "tablet")))
            r.from(Type.HELD, sender = stranger)
            assertEquals(
                Where.On("tablet"),
                r.agent.state.value
                    .single()
                    .where,
            )
        }

    @Test
    fun everyHelloGetsAHelloBackOnceAMinute() =
        runTest {
            val r = Rig(this)
            val later = 0x04040404
            r.agent.receive(household.encode(Frame(Type.HELLO, later, r.now(), 1, 0, "tablet")))
            assertEquals(listOf(Type.HELLO, Type.NAME), r.types())
            r.agent.receive(household.encode(Frame(Type.HELLO, later, r.now(), 2, 0, "tablet")))
            assertEquals(listOf(Type.HELLO, Type.NAME), r.types())
            advanceTimeBy(61_000)
            // The same name again: still answered, its sender may not have heard us.
            r.agent.receive(household.encode(Frame(Type.HELLO, later, r.now(), 3, 0, "tablet")))
            assertEquals(listOf(Type.HELLO, Type.NAME, Type.HELLO, Type.NAME), r.types())
        }

    @Test
    fun aNameOverBleIsLearnedAndAnswered() =
        runTest {
            val r = Rig(this)
            val phone = 0x05050505
            val t = r.now()
            val parts = NameParts.of("OnePlus 8T")
            for ((i, p) in parts.withIndex()) {
                assertEquals(emptyList<Type>(), r.types())
                r.agent.receive(household.encode(Frame(Type.NAME, phone, t, 10 + i, p.first, part = p.second)))
            }
            assertEquals(listOf(Type.HELLO, Type.NAME), r.types())
            r.from(Type.HELD, sender = phone)
            assertEquals(
                Where.On("OnePlus 8T"),
                r.agent.state.value
                    .single()
                    .where,
            )
        }

    @Test
    fun helloGoesWithItsNamePartsAndARenameIsSentAtOnce() =
        runTest {
            val r = Rig(this)
            r.agent.start()
            val hello = r.sent.first()
            assertEquals(Type.HELLO, hello.type)
            val parts = r.sent.drop(1).takeWhile { it.type == Type.NAME }
            assertEquals(1, parts.size)
            assertTrue(parts.all { it.time == hello.time })
            assertEquals(parts.map { it.device to it.part }, NameParts.of("phone"))
            r.sent.clear()
            r.agent.setName("OnePlus 8T")
            assertEquals(listOf(Type.HELLO, Type.NAME, Type.NAME), r.types())
            assertEquals("OnePlus 8T", r.sent.first().name)
            val names = NameAssembler(r.now)
            assertEquals("OnePlus 8T", r.sent.drop(1).firstNotNullOfOrNull { names.add(it) })
        }

    @Test
    fun theRelayIsForHostsNotHeardLocally() =
        runTest {
            val r = Rig(this, relay = true)
            r.agent.where()
            // The laptop is known by name but wasn't heard: the relay too.
            assertEquals(listOf(Route.EVERYWHERE), r.routes)
            r.from(Type.HELD, device = 42, viaRelay = true)
            r.agent.where()
            assertEquals(Route.EVERYWHERE, r.routes.last())
            r.from(Type.HELD, device = 43)
            r.agent.where()
            assertEquals(Route.LOCAL, r.routes.last())
            advanceTimeBy(Agent.HEARD_LOCALLY_S * 1000)
            r.agent.where()
            assertEquals(Route.EVERYWHERE, r.routes.last())
        }

    @Test
    fun withoutARelayNothingGoesThere() =
        runTest {
            val r = Rig(this)
            r.agent.where()
            assertEquals(listOf(Route.LOCAL), r.routes)
        }

    @Test
    fun anUnansweredClaimGoesThroughTheRelay() =
        runTest {
            val r = Rig(this, relay = true)
            r.from(Type.HELD)
            r.sent.clear()
            r.routes.clear()
            r.control.onConnect = { r.agent.onConnection(it, true) }
            val result = r.agent.take(mac)
            runCurrent()
            assertEquals(listOf(Route.LOCAL), r.routes)
            advanceTimeBy(Agent.ESCALATE_MS + 1)
            assertEquals(listOf(Type.CLAIM, Type.CLAIM), r.types())
            assertEquals(listOf(Route.LOCAL, Route.RELAY), r.routes)
            // A new frame, not a copy of the first.
            assertTrue(r.sent[0].seq != r.sent[1].seq)
            r.from(Type.RELEASED, viaRelay = true)
            runCurrent()
            assertTrue(result.await())
            assertEquals(listOf("connect"), r.control.calls)
        }

    @Test
    fun anAnsweredClaimStaysLocal() =
        runTest {
            val r = Rig(this, relay = true)
            r.from(Type.HELD)
            r.routes.clear()
            r.control.onConnect = { r.agent.onConnection(it, true) }
            val result = r.agent.take(mac)
            runCurrent()
            advanceTimeBy(300)
            r.from(Type.RELEASED)
            assertTrue(result.await())
            assertEquals(listOf(Route.LOCAL, Route.LOCAL), r.routes)
        }
}
