package com.nyx.nyxchat.data.tor

import com.nyx.nyxchat.data.attachments.transfer.InMemoryAutoDownloadPreferences
import com.nyx.nyxchat.domain.tor.LevelNotChosenException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * [TorController]: the state machine of the Tor client, the bridge setup it hands to navia-tor, and
 * what it leaves behind when a start fails, is cancelled, stopped or wiped. The native client and
 * the pluggable transports are fakes ([FakeTorEngine], [FakeBridgeTransports]).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TorControllerTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val engine = FakeTorEngine()
    private val transports = FakeBridgeTransports()

    private val network = FakeTorNetwork()
    private val bridgeStore = TorBridgeStore(InMemoryAutoDownloadPreferences())
    private val ownScope = TestScope()

    // The supervisor runs in a scope of its own, which only a test that cares about the route clock advances
    /** A start that goes to the bridge at once: the memory says direct is blocked, and a wake pass does not try direct first. */
    private suspend fun TorController.startOnBridge(choice: TorBridgeChoice = TorBridgeChoice()): TorStatus {
        bridgeStore.rememberBridgeNeeded(true)
        return start({ choice }, TorHold.WAKE)
    }

    private fun controller(
        hosts: OnionHosts = OnionFixtures.hosts,
        scope: CoroutineScope = ownScope.backgroundScope,
        clock: () -> Long = { 0L },
        levelChosen: Boolean = true,
    ): TorController = TorController(engine, transports, TorDirectories.under(folder.root), hosts, TorRoutePolicy(bridgeStore), network, scope, clock, { levelChosen })

    private fun writeStateFiles() {
        val directories = TorDirectories.under(folder.root)
        File(directories.state, "consensus").also { it.parentFile.mkdirs() }.writeText("state")
        File(directories.cache, "microdescs").also { it.parentFile.mkdirs() }.writeText("cache")
    }

    // what building it does

    @Test
    fun `building the controller starts nothing and touches neither the engine nor the disk`() {
        val controller = controller()

        assertEquals(TorStatus.Off, controller.status.value)
        assertEquals(emptyList<String>(), engine.calls)
        assertEquals(0, transports.started.size)
        assertFalse(TorDirectories.under(folder.root).root.exists())
    }

    // start, bootstrap, ready

    @Test
    fun `with no privacy level chosen only a wake pass starts, and a refused start leaves nothing`() = runTest {
        val controller = controller(levelChosen = false)

        listOf(TorHold.WHISTLES, TorHold.MAIN, null).forEach { hold ->
            assertThrows(LevelNotChosenException::class.java) { runBlocking { controller.start({ TorBridgeChoice() }, hold) } }
        }
        assertEquals(emptyList<String>(), engine.calls)
        assertEquals(TorStatus.Off, controller.status.value)

        controller.start({ TorBridgeChoice() }, TorHold.WAKE)

        assertEquals(1, engine.started.size)
    }

    @Test
    fun `start gives the client its directories and the baked onion hosts, then follows it from bootstrapping to ready`() = runTest {
        val controller = controller()

        val afterStart = controller.start({ TorBridgeChoice() })

        assertEquals(TorStatus.Bootstrapping(0), afterStart)
        val config = engine.started.single()
        assertEquals(File(folder.root, "tor/state").path, config.stateDir)
        assertEquals(File(folder.root, "tor/cache").path, config.cacheDir)
        assertEquals(listOf(OnionFixtures.LIVE, OnionFixtures.SPARE), config.onionHosts)
        assertEquals(emptyList<String>(), config.bridgeLines)
        assertEquals(emptyList<PtEndpoint>(), config.ptEndpoints)

        engine.emit(TorStatus.Bootstrapping(45))
        assertEquals(TorStatus.Bootstrapping(45), controller.status.value)
        engine.emit(TorStatus.Ready)
        assertEquals(TorStatus.Ready, controller.status.value)
    }

    @Test
    fun `the listener is set before the client starts, and its first Off does not replace bootstrapping`() = runTest {
        val controller = controller()

        controller.start({ TorBridgeChoice() })

        assertEquals(listOf("listener:set", "start"), engine.calls)
        assertEquals(TorStatus.Bootstrapping(0), controller.status.value)
    }

    @Test
    fun `a stall shows as failed and a recovery shows as ready again`() = runTest {
        val controller = controller()
        controller.start({ TorBridgeChoice() })

        engine.emit(TorStatus.Failed("offline"))
        assertEquals(TorStatus.Failed("offline"), controller.status.value)
        engine.emit(TorStatus.Bootstrapping(10))
        engine.emit(TorStatus.Ready)

        assertEquals(TorStatus.Ready, controller.status.value)
    }

    @Test
    fun `start again with the same bridges does nothing`() = runTest {
        val controller = controller()
        controller.start({ TorBridgeChoice() })
        engine.emit(TorStatus.Ready)
        engine.calls.clear()

        val status = controller.start({ TorBridgeChoice() })

        assertEquals(TorStatus.Ready, status)
        assertEquals(emptyList<String>(), engine.calls)
    }

    @Test
    fun `a build with no onion host never starts the engine`() = runTest {
        val controller = controller(OnionHosts.NONE)

        val status = controller.start({ TorBridgeChoice() })

        assertEquals(TorStatus.Failed("no_onion_hosts"), status)
        assertEquals(emptyList<String>(), engine.calls)
    }

    // failures

    @Test
    fun `a start the engine refuses is failed with its code and leaves no listener`() = runTest {
        val controller = controller()
        engine.startFailure = TorEngineException("client_init")

        val status = controller.start({ TorBridgeChoice() })

        assertEquals(TorStatus.Failed("client_init"), status)
        assertEquals(TorStatus.Failed("client_init"), controller.status.value)
        assertNull(engine.listener)
        assertThrows(TorNotRunningException::class.java) { runBlockingOpenPort(controller) }
    }

    @Test
    fun `after a failed start the next start runs`() = runTest {
        val controller = controller()
        engine.startFailure = TorEngineException("client_init")
        controller.start({ TorBridgeChoice() })
        engine.startFailure = null

        val status = controller.start({ TorBridgeChoice() })

        assertEquals(TorStatus.Bootstrapping(0), status)
        assertEquals(1, engine.started.size)
    }

    @Test
    fun `a failed start with a transport running stops the transport`() = runTest {
        val controller = controller()
        engine.startFailure = TorEngineException("invalid_bridge_line")

        controller.startOnBridge()

        assertEquals(listOf("snowflake"), transports.started)
        assertEquals(1, transports.stopAllCalls)
    }

    @Test
    fun `a transport that does not start fails the start before the engine is touched`() = runTest {
        val controller = controller()
        transports.failure = BridgeTransportException("listen_failed")

        val status = controller.startOnBridge()

        assertEquals(TorStatus.Failed("listen_failed"), status)
        assertFalse("the engine was started", engine.calls.contains("start"))
        assertNull(engine.listener)
    }

    @Test
    fun `a start cancelled while the client starts leaves nothing running`() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        engine.startGate = CompletableDeferred()
        val job = launch { controller.startOnBridge() }

        job.cancel()
        job.join()

        assertEquals(TorStatus.Off, controller.status.value)
        assertNull(engine.listener)
        assertEquals(1, transports.stopAllCalls)
        assertThrows(TorNotRunningException::class.java) { runBlockingOpenPort(controller) }

        // and the controller is usable again
        engine.startGate = null
        assertEquals(TorStatus.Bootstrapping(0), controller.start({ TorBridgeChoice() }))
    }

    // bridges

    @Test
    fun `snowflake hands the built-in lines and the transport's port to the client, the transport first`() = runTest {
        val controller = controller()

        controller.startOnBridge()

        assertEquals(listOf("snowflake"), transports.started)
        val config = engine.started.single()
        assertEquals(engine.builtinLines, config.bridgeLines)
        assertEquals(listOf(PtEndpoint("snowflake", 51000)), config.ptEndpoints)
    }

    @Test
    fun `webtunnel hands the pasted lines and the transport's port to the client`() = runTest {
        val controller = controller()
        val setting = TorBridgeSetting.Webtunnel.parse("\n  ${OnionFixtures.WEBTUNNEL_LINE}  \n")

        controller.startOnBridge(TorBridgeChoice(webtunnel = setting))

        assertEquals(listOf("webtunnel"), transports.started)
        val config = engine.started.single()
        assertEquals(listOf(OnionFixtures.WEBTUNNEL_LINE), config.bridgeLines)
        assertEquals(listOf(PtEndpoint("webtunnel", 51000)), config.ptEndpoints)
    }

    @Test
    fun `no bridges starts no transport`() = runTest {
        val controller = controller()

        controller.start({ TorBridgeChoice() })

        assertEquals(emptyList<String>(), transports.started)
    }

    @Test
    fun `a new choice that the running route does not fit stops the client and starts it again`() = runTest {
        val controller = controller()
        controller.startOnBridge()
        val firstPort = controller.openPort("directory")

        controller.reroute(TorBridgeChoice(webtunnel = TorBridgeSetting.Webtunnel.parse(OnionFixtures.WEBTUNNEL_LINE)))

        assertEquals(2, engine.started.size)
        assertEquals(listOf("webtunnel"), engine.started.last().ptEndpoints.map { it.transport })
        assertEquals(listOf("listener:set", "start", "openPort", "listener:null", "stop", "listener:set", "start"), engine.calls)
        assertFalse("a port of the ended session is still current", controller.isCurrent(firstPort))
    }

    // stop

    @Test
    fun `stop ends the session, removes the listener, closes the transports and ignores a late event`() = runTest {
        val controller = controller()
        controller.startOnBridge()
        val late = engine.listener!!

        controller.stop()

        assertEquals(TorStatus.Off, controller.status.value)
        assertTrue(engine.calls.contains("stop"))
        assertNull(engine.listener)
        assertEquals(1, transports.stopAllCalls)
        late(TorStatus.Ready)
        assertEquals(TorStatus.Off, controller.status.value)
    }

    @Test
    fun `stop keeps the state files`() = runTest {
        val controller = controller()
        controller.start({ TorBridgeChoice() })
        writeStateFiles()

        controller.stop()

        assertTrue(File(folder.root, "tor/state/consensus").exists())
    }

    @Test
    fun `stop with nothing running does nothing`() = runTest {
        val controller = controller()

        controller.stop()

        assertEquals(emptyList<String>(), engine.calls)
        assertEquals(0, transports.stopAllCalls)
    }

    // holds

    @Test
    fun `releasing the last hold stops the client`() = runTest {
        val controller = controller()
        controller.hold(TorHold.SETTINGS)
        controller.start({ TorBridgeChoice() })

        controller.release(TorHold.SETTINGS)

        assertEquals(TorStatus.Off, controller.status.value)
        assertEquals(listOf("listener:set", "start", "listener:null", "stop"), engine.calls)
    }

    @Test
    fun `releasing the screen's hold leaves a client a whistle holds running`() = runTest {
        val controller = controller()
        controller.hold(TorHold.WHISTLES)
        controller.hold(TorHold.SETTINGS)
        controller.start({ TorBridgeChoice() })
        engine.emit(TorStatus.Ready)
        engine.calls.clear()

        controller.release(TorHold.SETTINGS)

        assertEquals(TorStatus.Ready, controller.status.value)
        assertEquals(emptyList<String>(), engine.calls)
    }

    @Test
    fun `releasing the screen's hold leaves a client the directory holds running, and the whistles' release then stops it`() = runTest {
        val controller = controller()
        controller.hold(TorHold.DIRECTORY)
        controller.hold(TorHold.SETTINGS)
        controller.start({ TorBridgeChoice() })
        engine.calls.clear()

        controller.release(TorHold.SETTINGS)
        assertEquals(emptyList<String>(), engine.calls)

        controller.release(TorHold.DIRECTORY)
        assertEquals(listOf("listener:null", "stop"), engine.calls)
    }

    @Test
    fun `ending the session keeps the client the wake stream holds, and drops every other hold`() = runTest {
        val controller = controller()
        controller.hold(TorHold.MAILBOXES)
        controller.hold(TorHold.WHISTLES)
        controller.hold(TorHold.MAIN)
        controller.hold(TorHold.WAKE_STREAM)
        controller.start({ TorBridgeChoice() })
        engine.emit(TorStatus.Ready)
        engine.calls.clear()

        controller.endSession()

        assertEquals(TorStatus.Ready, controller.status.value)
        assertEquals(emptyList<String>(), engine.calls)

        controller.release(TorHold.WAKE_STREAM)
        assertEquals(TorStatus.Off, controller.status.value)
    }

    @Test
    fun `ending the session stops the client when nothing of the closed app holds it`() = runTest {
        val controller = controller()
        controller.hold(TorHold.MAILBOXES)
        controller.start({ TorBridgeChoice() })

        controller.endSession()

        assertEquals(TorStatus.Off, controller.status.value)
    }

    @Test
    fun `releasing a hold that was not held stops nothing, even with no other hold`() = runTest {
        val controller = controller()
        controller.hold(TorHold.WHISTLES)
        controller.start({ TorBridgeChoice() })
        controller.release(TorHold.WHISTLES)
        controller.start({ TorBridgeChoice() })
        engine.calls.clear()

        controller.release(TorHold.SETTINGS)

        assertEquals(emptyList<String>(), engine.calls)
        assertEquals(TorStatus.Bootstrapping(0), controller.status.value)
    }

    @Test
    fun `a hold is kept through a restart for new bridges`() = runTest {
        val controller = controller()
        controller.startOnBridge()
        controller.hold(TorHold.SETTINGS)
        controller.release(TorHold.WAKE)
        controller.reroute(TorBridgeChoice(webtunnel = TorBridgeSetting.Webtunnel.parse(OnionFixtures.WEBTUNNEL_LINE)))
        engine.calls.clear()

        controller.release(TorHold.SETTINGS)

        assertEquals(listOf("listener:null", "stop"), engine.calls)
    }

    @Test
    fun `stop and wipe drop every hold, so a later release of one stops nothing`() = runTest {
        val controller = controller()
        controller.hold(TorHold.WHISTLES)
        controller.hold(TorHold.SETTINGS)
        controller.start({ TorBridgeChoice() })
        controller.stop()
        controller.start({ TorBridgeChoice() })
        engine.calls.clear()

        controller.release(TorHold.SETTINGS)
        controller.release(TorHold.WHISTLES)

        assertEquals("The session ended the holds; a client started after it has none to release", emptyList<String>(), engine.calls)
    }

    @Test
    fun `a wipe that lands before a start does not leave a client running with no holder`() = runTest {
        val controller = controller()
        controller.hold(TorHold.SETTINGS)
        controller.wipe()

        controller.start({ TorBridgeChoice() }, hold = TorHold.SETTINGS)
        engine.calls.clear()
        controller.release(TorHold.SETTINGS)

        assertEquals(TorStatus.Off, controller.status.value)
        assertEquals(listOf("listener:null", "stop"), engine.calls)
    }

    @Test
    fun `a screen that releases twice leaves the whistles' client running`() = runTest {
        val controller = controller()
        controller.hold(TorHold.SETTINGS)
        controller.hold(TorHold.WHISTLES)
        controller.start({ TorBridgeChoice() })

        controller.release(TorHold.SETTINGS)
        controller.release(TorHold.SETTINGS)

        assertEquals(TorStatus.Bootstrapping(0), controller.status.value)
    }

    // wipe

    @Test
    fun `wipe ends a running session and deletes the state and cache`() = runTest {
        val controller = controller()
        controller.startOnBridge()
        writeStateFiles()

        controller.wipe()

        assertEquals(TorStatus.Off, controller.status.value)
        assertTrue(engine.calls.contains("wipe"))
        assertFalse(engine.calls.contains("stop"))
        assertEquals(1, transports.stopAllCalls)
        assertFalse("the Tor directory is still there", TorDirectories.under(folder.root).root.exists())
    }

    @Test
    fun `wipe in a process that never started Tor wipes the directories it finds`() = runTest {
        val controller = controller()
        writeStateFiles()

        controller.wipe()

        assertEquals(listOf("wipePaths"), engine.calls)
        assertFalse(TorDirectories.under(folder.root).root.exists())
    }

    @Test
    fun `wipe with no Tor directory and no session loads nothing`() = runTest {
        val controller = controller()

        controller.wipe()

        assertEquals(emptyList<String>(), engine.calls)
        assertEquals(TorStatus.Off, controller.status.value)
    }

    @Test
    fun `wipe deletes the directories itself when the engine fails to`() = runTest {
        val controller = controller()
        controller.start({ TorBridgeChoice() })
        writeStateFiles()
        engine.wipeFailure = TorEngineException("state_io")

        controller.wipe()

        assertEquals(TorStatus.Off, controller.status.value)
        assertFalse(TorDirectories.under(folder.root).root.exists())
    }

    @Test
    fun `wipe called twice is the same as once`() = runTest {
        val controller = controller()
        controller.start({ TorBridgeChoice() })
        writeStateFiles()

        controller.wipe()
        controller.wipe()

        assertEquals(TorStatus.Off, controller.status.value)
        assertEquals(listOf("listener:set", "start", "listener:null", "wipe"), engine.calls)
    }

    @Test
    fun `a wipe whose caller is cancelled still finishes`() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.start({ TorBridgeChoice() })
        writeStateFiles()
        engine.wipeGate = CompletableDeferred()
        val job = launch { controller.wipe() }

        job.cancel()
        engine.wipeGate!!.complete(Unit)
        job.join()

        assertEquals(TorStatus.Off, controller.status.value)
        assertFalse(TorDirectories.under(folder.root).root.exists())
    }

    @Test
    fun `a wipe that arrives while the client is starting waits for the start and then wipes it`() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        engine.startGate = CompletableDeferred()
        val starting = launch { controller.start({ TorBridgeChoice() }) }
        val wiping = launch { controller.wipe() }
        assertFalse("the wipe ran inside the start", engine.calls.contains("wipe"))

        engine.startGate!!.complete(Unit)
        advanceUntilIdle()
        starting.join()
        wiping.join()

        assertEquals(listOf("listener:set", "start", "listener:null", "wipe"), engine.calls)
        assertEquals(TorStatus.Off, controller.status.value)
    }

    // dormant

    @Test
    fun `dormant reaches a running client`() = runTest {
        val controller = controller()
        controller.start({ TorBridgeChoice() })

        controller.setDormant(true)
        controller.setDormant(false)

        assertEquals(listOf("dormant:true", "dormant:false"), engine.calls.filter { it.startsWith("dormant") })
    }

    @Test
    fun `dormant with nothing running calls nothing, and is applied by the next start`() = runTest {
        val controller = controller()
        controller.setDormant(true)
        assertEquals(emptyList<String>(), engine.calls)

        controller.start({ TorBridgeChoice() })

        assertEquals(listOf("listener:set", "start", "dormant:true"), engine.calls)
    }

    @Test
    fun `waking with nothing running keeps the next start awake`() = runTest {
        val controller = controller()
        controller.setDormant(true)
        controller.setDormant(false)

        controller.start({ TorBridgeChoice() })

        assertEquals(listOf("listener:set", "start"), engine.calls)
    }

    // dormant, and the main account's hold (Use Tor for all chats)

    @Test
    fun `going to the background with the main account holding Tor does not put it to sleep`() = runTest {
        val controller = controller()
        controller.hold(TorHold.MAIN)
        controller.start({ TorBridgeChoice() })
        engine.calls.clear()

        controller.setDormant(true)

        assertEquals("the client stays awake", listOf("dormant:false"), engine.calls.filter { it.startsWith("dormant") })
    }

    @Test
    fun `a wake pass starts awake although the background left Tor dormant`() = runTest {
        val controller = controller()
        controller.setDormant(true)

        controller.start({ TorBridgeChoice() }, hold = TorHold.WAKE)

        assertEquals("the closed app's read never goes through a sleeping client", listOf("listener:set", "start"), engine.calls)
    }

    @Test
    fun `a wake stream starts awake although the background left Tor dormant, and a stream held later wakes it`() = runTest {
        val controller = controller()
        controller.setDormant(true)
        controller.start({ TorBridgeChoice() }, hold = TorHold.WAKE_STREAM)
        assertEquals(listOf("listener:set", "start"), engine.calls)

        controller.release(TorHold.WAKE_STREAM)
        controller.hold(TorHold.WHISTLES)
        controller.start({ TorBridgeChoice() })
        engine.calls.clear()
        controller.hold(TorHold.WAKE_STREAM)

        assertEquals(listOf("dormant:false"), engine.calls.filter { it.startsWith("dormant") })
    }

    @Test
    fun `whistles alone still put Tor to sleep in the background`() = runTest {
        val controller = controller()
        controller.hold(TorHold.WHISTLES)
        controller.start({ TorBridgeChoice() })
        engine.calls.clear()

        controller.setDormant(true)

        assertEquals(listOf("dormant:true"), engine.calls.filter { it.startsWith("dormant") })
    }

    @Test
    fun `the main account's hold wakes a client the background put to sleep, and its release lets it sleep again`() = runTest {
        val controller = controller()
        controller.hold(TorHold.WHISTLES)
        controller.start({ TorBridgeChoice() })
        controller.setDormant(true)
        engine.calls.clear()

        controller.hold(TorHold.MAIN)
        assertEquals(listOf("dormant:false"), engine.calls.filter { it.startsWith("dormant") })

        engine.calls.clear()
        controller.release(TorHold.MAIN)
        assertEquals("the whistles still hold it, so it sleeps as the background asked", listOf("dormant:true"), engine.calls.filter { it.startsWith("dormant") })
    }

    @Test
    fun `a client started in the background with the main account holding it starts awake`() = runTest {
        val controller = controller()
        controller.setDormant(true)
        controller.hold(TorHold.MAIN)

        controller.start({ TorBridgeChoice() })

        assertEquals("never put to sleep while the main account holds it", listOf("listener:set", "start"), engine.calls)
    }

    @Test
    fun `releasing the last hold, the main account's, stops the client`() = runTest {
        val controller = controller()
        controller.hold(TorHold.MAIN)
        controller.start({ TorBridgeChoice() })

        controller.release(TorHold.MAIN)

        assertTrue("stop" in engine.calls)
    }

    @Test
    fun `the main account's hold does not keep Tor on once the session is stopped`() = runTest {
        val controller = controller()
        controller.hold(TorHold.MAIN)
        controller.start({ TorBridgeChoice() })

        controller.stop()
        engine.calls.clear()
        controller.release(TorHold.MAIN)

        assertEquals("a hold that stop dropped is not released twice", emptyList<String>(), engine.calls)
    }

    // ports

    @Test
    fun `a port needs a running session`() = runTest {
        val controller = controller()

        assertThrows(TorNotRunningException::class.java) { runBlockingOpenPort(controller) }
    }

    @Test
    fun `a port is the engine's, stays current while the session runs, and ends with it`() = runTest {
        val controller = controller()
        controller.start({ TorBridgeChoice() })

        val port = controller.openPort("whistle-1")

        assertEquals(41000, port.number)
        assertTrue(controller.isCurrent(port))
        controller.stop()
        assertFalse(controller.isCurrent(port))
        controller.start({ TorBridgeChoice() })
        assertFalse("a port of the first session is current in the second", controller.isCurrent(port))
    }

    @Test
    fun `a port that was opening when the session ended is refused`() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.start({ TorBridgeChoice() })
        engine.openPortGate = CompletableDeferred()
        var failure: Throwable? = null
        val opening = launch {
            try {
                controller.openPort("whistle-1")
            } catch (e: TorNotRunningException) {
                failure = e
            }
        }

        controller.stop()
        engine.openPortGate!!.complete(Unit)
        opening.join()

        assertTrue("the port of an ended session was handed out", failure is TorNotRunningException)
    }

    @Test
    fun `a whistle DID, longer than the native limit, opens a port under a short derived key, and the DID never reaches the engine`() = runTest {
        val controller = controller()
        controller.start({ TorBridgeChoice() })
        val did = "did:peer:2.Ez6LS" + "x".repeat(400)

        val port = controller.openPort(did)

        assertEquals(41000, port.number)
        val nativeKey = engine.openedPorts.keys.single()
        assertEquals(64, nativeKey.length)
        assertTrue(nativeKey.all { it in "0123456789abcdef" })
        assertFalse(nativeKey.contains("did:peer"))
        assertEquals("the same key is the same port", 41000, controller.openPort(did).number)
        assertEquals("another key is another port", 41001, controller.openPort("$did-2").number)
    }

    @Test
    fun `the derived key is the hex SHA-256 of the caller's key`() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", nativeIsolationKey(""))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", nativeIsolationKey("abc"))
    }

    @Test
    fun `a blank key is refused before it reaches the engine`() = runTest {
        val controller = controller()
        controller.start({ TorBridgeChoice() })

        assertThrows(IllegalArgumentException::class.java) { runBlockingOpenPort(controller, " ") }

        assertFalse(engine.calls.contains("openPort"))
    }

    @Test
    fun `the 65th key is refused by the engine as too_many_ports, and closing one makes room`() = runTest {
        val controller = controller()
        controller.start({ TorBridgeChoice() })
        repeat(FakeTorEngine.MAX_PORTS) { controller.openPort("whistle-$it") }

        val refused = assertThrows(TorEngineException::class.java) { runBlockingOpenPort(controller, "whistle-extra") }
        controller.closePort("whistle-0")
        controller.openPort("whistle-extra")

        assertEquals("too_many_ports", refused.code)
        assertEquals(FakeTorEngine.MAX_PORTS, engine.openedPorts.size)
    }

    @Test
    fun `closing a port by the caller's key closes the derived one`() = runTest {
        val controller = controller()
        controller.start({ TorBridgeChoice() })
        val did = "did:peer:" + "y".repeat(300)
        controller.openPort(did)

        controller.closePort(did)

        assertTrue(engine.openedPorts.isEmpty())
    }

    @Test
    fun `closing a port reaches the engine only while a session runs`() = runTest {
        val controller = controller()
        controller.closePort("x")
        assertEquals(emptyList<String>(), engine.calls)
        controller.start({ TorBridgeChoice() })

        controller.closePort("x")

        assertTrue(engine.calls.contains("closePort"))
    }

    @Test
    fun `the log line of the config and the plan names counts, never a host or a line`() {
        val config = TorStartConfig("/s", "/c", listOf(OnionFixtures.LIVE), listOf(OnionFixtures.WEBTUNNEL_LINE), listOf(PtEndpoint("webtunnel", 1)))

        assertFalse(config.toString().contains(OnionFixtures.LIVE))
        assertFalse(config.toString().contains("192.0.2.5"))
        assertFalse(OnionFixtures.hosts.toString().contains(OnionFixtures.LIVE))
        assertFalse(TorBridgeSetting.Webtunnel.parse(OnionFixtures.WEBTUNNEL_LINE).toString().contains("192.0.2.5"))
    }

    // the route: direct first, a bridge when direct is blocked

    private val lines = TorBridgeSetting.Webtunnel.parse(OnionFixtures.WEBTUNNEL_LINE)

    private suspend fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private val TestScope.started get() = engine.started.map { it.bridgeLines.isEmpty() }

    @Test
    fun `a direct start that stalls with the network up moves to Snowflake and keeps every hold`() = runTest {
        val controller = controller(scope = backgroundScope)
        controller.start({ TorBridgeChoice() }, TorHold.WHISTLES)
        runCurrent()
        advance(41_000)

        assertEquals(listOf(true, false), started)
        assertEquals(TorBridgeSetting.Snowflake, controller.route.value.via)
        controller.release(TorHold.WHISTLES)
        assertEquals("the hold survived the switch and its release stops the client", TorStatus.Off, controller.status.value)
    }

    @Test
    fun `with webtunnel lines the bridge rung is webtunnel and Snowflake never starts`() = runTest {
        val controller = controller(scope = backgroundScope)
        controller.start({ TorBridgeChoice(webtunnel = lines) }, TorHold.WHISTLES)
        runCurrent()
        advance(41_000)

        assertEquals(listOf(OnionFixtures.WEBTUNNEL_LINE), engine.started.last().bridgeLines)
        assertFalse("snowflake" in transports.started)
    }

    @Test
    fun `lines saved after a caller picked the saved choice but before the launch are the ones the launch uses`() = runTest {
        val controller = controller(scope = backgroundScope)
        val reader = bridgeStore::choice

        // Nothing runs, so the reroute of the save is a no-op and the start is the only thing that can pick the lines up
        val choice = TorBridgeChoice(webtunnel = lines)
        bridgeStore.save(choice)
        controller.reroute(choice)
        controller.start(reader, TorHold.MAILBOXES)
        runCurrent()
        advance(41_000)

        assertEquals(listOf(OnionFixtures.WEBTUNNEL_LINE), engine.started.last().bridgeLines)
        assertFalse("snowflake" in transports.started)
    }

    @Test
    fun `a round in which every route fails starts again with doubled patience and says unreachable`() = runTest {
        val controller = controller(scope = backgroundScope)
        controller.start({ TorBridgeChoice() }, TorHold.WHISTLES)
        runCurrent()
        advance(161_000)

        assertEquals(listOf(true, false, true), started)
        assertTrue(controller.route.value.unreachable)

        advance(78_000)
        assertEquals("the second direct attempt gets 80 s", 3, engine.started.size)
        advance(3_000)
        assertEquals(4, engine.started.size)
    }

    @Test
    fun `a round that lost the network after a route was judged does not say unreachable, and the next one does`() = runTest {
        val controller = controller(scope = backgroundScope)
        controller.start({ TorBridgeChoice() }, TorHold.WHISTLES)
        runCurrent()
        advance(41_000)
        network.onlineFlow.value = false
        runCurrent()
        network.onlineFlow.value = true
        runCurrent()
        advance(121_000)

        assertEquals("the round is over", listOf(true, false, true), started)
        assertFalse(controller.route.value.unreachable)

        // The next round has twice the patience
        advance(330_000)
        assertTrue("a round with the network all along", controller.route.value.unreachable)
    }

    @Test
    fun `start with the same choice while an automatic bridge runs changes nothing`() = runTest {
        val controller = controller(scope = backgroundScope)
        controller.start({ TorBridgeChoice() }, TorHold.WHISTLES)
        runCurrent()
        advance(41_000)

        controller.start({ TorBridgeChoice() }, TorHold.MAILBOXES)
        runCurrent()

        assertEquals(2, engine.started.size)
        assertEquals(TorBridgeSetting.Snowflake, controller.route.value.via)
    }

    @Test
    fun `a network change starts again from direct, and one that comes while asleep waits for the wake`() = runTest {
        val controller = controller(scope = backgroundScope, clock = { testScheduler.currentTime })
        controller.start({ TorBridgeChoice() }, TorHold.WHISTLES)
        runCurrent()
        advance(41_000)
        engine.emit(TorStatus.Ready)
        runCurrent()
        assertTrue("direct was blocked and a bridge worked", bridgeStore.bridgeNeeded())

        advance(11 * 60_000)
        network.changeFlow.emit(Unit)
        advance(3_000)
        assertEquals(listOf(true, false, true), started)

        controller.setDormant(true)
        network.changeFlow.emit(Unit)
        advance(3_000)
        assertEquals("asleep: nothing yet", 3, engine.started.size)
        controller.setDormant(false)
        runCurrent()
        assertEquals(4, engine.started.size)
    }

    @Test
    fun `a cold start tries direct again although a bridge worked before, and a later session goes to the bridge first`() = runTest {
        bridgeStore.rememberBridgeNeeded(true)
        val controller = controller(scope = backgroundScope)

        controller.start({ TorBridgeChoice() }, TorHold.WHISTLES)
        controller.stop()
        controller.start({ TorBridgeChoice() }, TorHold.WHISTLES)

        assertEquals(listOf(true, false), started)
    }

    @Test
    fun `an answered ring goes to the remembered bridge first, and leaves direct its try at the next session`() = runTest {
        bridgeStore.rememberBridgeNeeded(true)
        val controller = controller(scope = backgroundScope)

        controller.start({ TorBridgeChoice() }, TorHold.RING)
        controller.release(TorHold.RING)
        controller.start({ TorBridgeChoice() }, TorHold.MAIN)

        assertEquals(listOf(false, true), started)
    }

    @Test
    fun `the dial behind an answered ring goes on with the client the ring started, awake after a background`() = runTest {
        val controller = controller()
        controller.setDormant(true)
        controller.start({ TorBridgeChoice() }, TorHold.RING)
        controller.start({ TorBridgeChoice() }, TorHold.MAIN)

        controller.release(TorHold.RING)

        assertEquals(listOf("listener:set", "start"), engine.calls.filterNot { it == "dormant:false" })
        controller.release(TorHold.MAIN)
        assertEquals(TorStatus.Off, controller.status.value)
    }

    @Test
    fun `a session held only by the wake pass starts on the remembered bridge`() = runTest {
        bridgeStore.rememberBridgeNeeded(true)
        val controller = controller(scope = backgroundScope)

        controller.start({ TorBridgeChoice() }, TorHold.WAKE)

        assertEquals(listOf(false), started)
    }

    @Test
    fun `a switch of route never publishes Off`() = runTest {
        val controller = controller(scope = backgroundScope)
        val seen = mutableListOf<TorStatus>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.status.collect { seen += it } }
        controller.start({ TorBridgeChoice() }, TorHold.WHISTLES)
        runCurrent()
        advance(41_000)

        assertEquals(2, engine.started.size)
        assertFalse(TorStatus.Off in seen.drop(1))
    }

    @Test
    fun `wipe forgets what a bridge taught`() = runTest {
        bridgeStore.rememberBridgeNeeded(true)

        controller().wipe()

        assertFalse(bridgeStore.bridgeNeeded())
    }

    @Test
    fun `new lines restart a client that runs direct`() = runTest {
        val controller = controller(scope = backgroundScope)
        controller.start({ TorBridgeChoice() }, TorHold.WHISTLES)
        runCurrent()

        controller.reroute(TorBridgeChoice(webtunnel = lines))

        assertEquals(2, engine.started.size)
        assertEquals(listOf(OnionFixtures.WEBTUNNEL_LINE), engine.started.last().bridgeLines)
    }

    @Test
    fun `a holder that read the choice too early does not undo a newer one`() = runTest {
        val controller = controller(scope = backgroundScope)
        controller.start({ TorBridgeChoice() }, TorHold.WHISTLES)
        runCurrent()
        advance(41_000)
        bridgeStore.rememberBridgeNeeded(true)

        controller.reroute(TorBridgeChoice(webtunnel = lines))
        controller.start({ TorBridgeChoice() }, TorHold.MAILBOXES)
        runCurrent()

        assertEquals(listOf(OnionFixtures.WEBTUNNEL_LINE), engine.started.last().bridgeLines)
        assertEquals(3, engine.started.size)
    }

    @Test
    fun `a relaunch never shows a failed status next to an empty route`() = runTest {
        val controller = controller(scope = backgroundScope)
        val seen = mutableListOf<Pair<TorStatus, TorRoute>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { kotlinx.coroutines.flow.combine(controller.status, controller.route) { a, b -> a to b }.collect { seen += it } }
        controller.start({ TorBridgeChoice() }, TorHold.WHISTLES)
        runCurrent()
        engine.emit(TorStatus.Failed("blocked"))
        advance(26_000)

        assertEquals(2, engine.started.size)
        assertFalse(seen.any { (status, route) -> status is TorStatus.Failed && route.via == null })
    }

    @Test
    fun `a network change within 10 minutes of a direct verdict goes to the bridge first`() = runTest {
        bridgeStore.rememberBridgeNeeded(true)
        val controller = controller(scope = backgroundScope, clock = { testScheduler.currentTime })
        controller.start({ TorBridgeChoice() }, TorHold.WHISTLES)
        runCurrent()
        advance(41_000)
        assertEquals(listOf(true, false), started)

        network.changeFlow.emit(Unit)
        advance(3_000)
        assertEquals("direct was judged blocked a minute ago: the bridge first", listOf(true, false, false), started)

        engine.emit(TorStatus.Ready)
        advance(11 * 60_000)
        network.changeFlow.emit(Unit)
        advance(3_000)
        assertEquals("later, direct is tried again", true, started.last())
    }

    @Test
    fun `a route that had been ready is given longer, and losing it teaches nothing about a bridge`() = runTest {
        bridgeStore.rememberBridgeNeeded(true)
        val controller = controller(scope = backgroundScope, clock = { testScheduler.currentTime })
        controller.start({ TorBridgeChoice() }, TorHold.WHISTLES)
        runCurrent()
        engine.emit(TorStatus.Ready)
        runCurrent()
        engine.emit(TorStatus.Failed("offline"))

        advance(59_000)
        assertEquals("still direct", listOf(true), started)
        advance(2_000)
        assertEquals(listOf(true, false), started)

        engine.emit(TorStatus.Ready)
        runCurrent()
        assertFalse(bridgeStore.bridgeNeeded())

        // The verdict's time is recorded, but a network change reads it only while a bridge is remembered
        network.changeFlow.emit(Unit)
        advance(3_000)
        assertEquals("direct first again", true, started.last())
    }

    @Test
    fun `a choice change while a round runs starts the round over`() = runTest {
        val controller = controller(scope = backgroundScope)
        controller.start({ TorBridgeChoice() }, TorHold.WHISTLES)
        runCurrent()
        advance(161_000)
        assertTrue(controller.route.value.unreachable)

        controller.reroute(TorBridgeChoice(webtunnel = lines))

        assertFalse(controller.route.value.unreachable)
        assertEquals(listOf(OnionFixtures.WEBTUNNEL_LINE), engine.started.last().bridgeLines)
        advance(41_000)
        assertFalse(controller.route.value.unreachable)
    }

    @Test
    fun `a network change that waited for the wake pass starts on the bridge`() = runTest {
        bridgeStore.rememberBridgeNeeded(true)
        val controller = controller(scope = backgroundScope)
        controller.start({ TorBridgeChoice() }, TorHold.WHISTLES)
        runCurrent()
        controller.setDormant(true)
        network.changeFlow.emit(Unit)
        advance(3_000)
        assertEquals(1, engine.started.size)

        controller.hold(TorHold.WAKE)
        runCurrent()

        assertEquals(listOf(true, false), started)
    }

    @Test
    fun `unreadable saved lines never launch Snowflake, the bridge rung fails with its own code`() = runTest {
        val controller = controller(scope = backgroundScope)

        val status = controller.startOnBridge(TorBridgeChoice(unreadableLines = true))

        assertEquals(TorStatus.Failed("invalid_bridge_line"), status)
        assertEquals(emptyList<String>(), transports.started)
        assertEquals(0, engine.started.size)
    }

    @Test
    fun `a round that fails to launch passes its patience and unreachable flag to the next start`() = runTest {
        val controller = controller(scope = backgroundScope)
        controller.start({ TorBridgeChoice() }, TorHold.WHISTLES)
        runCurrent()
        advance(161_000)
        transports.failure = BridgeTransportException("pt_start_failed")
        advance(80_000)
        assertEquals("the verdict's relaunch did not launch", TorStatus.Failed("pt_start_failed"), controller.status.value)
        transports.failure = null
        val before = engine.started.size

        controller.start({ TorBridgeChoice() }, TorHold.WHISTLES)
        runCurrent()

        assertTrue(controller.route.value.unreachable)
        advance(70_000)
        assertEquals("the doubled window still holds", before + 1, engine.started.size)
    }

    @Test
    fun `the route clock rests while the phone is offline`() = runTest {
        network.onlineFlow.value = false
        val controller = controller(scope = backgroundScope)
        controller.start({ TorBridgeChoice() }, TorHold.WHISTLES)
        runCurrent()

        advanceUntilIdle()

        assertEquals("nothing ticks, so time does not move", 0L, testScheduler.currentTime)
    }

    private fun runBlockingOpenPort(controller: TorController, key: String = "k") = kotlinx.coroutines.runBlocking { controller.openPort(key) }
}
