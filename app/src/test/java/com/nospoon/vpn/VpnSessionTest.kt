package com.nospoon.vpn

import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class VpnSessionTest {
    class FakeVpn : NospoonVpnService() {
        val started = LinkedBlockingQueue<String>()
        override suspend fun runVpnLoop(config: JSONObject) {
            started.add(config.getString("server"))
            awaitCancellation()
        }
    }

    private val controller = Robolectric.buildService(FakeVpn::class.java).create()
    private val service = controller.get()

    private fun start(config: VpnConfig, id: Int) {
        service.onStartCommand(Intent(NospoonVpnService.ACTION_START)
            .putExtra(NospoonVpnService.EXTRA_CONFIG_ID, config.id)
            .putExtra(NospoonVpnService.EXTRA_CONFIG_JSON, config.toJson().toString()), 0, id)
        assertEquals(config.server, service.started.poll(3, TimeUnit.SECONDS))
    }

    @After
    fun destroy() {
        controller.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun replacementSurvivesOldLoopCleanup() {
        start(VpnConfig(server = "A"), 1)
        val old = ReflectionHelpers.getField<CoroutineScope>(service, "scope")
        val replacement = VpnConfig(server = "B")
        start(replacement, 2)
        runBlocking { withTimeout(3000) { old.coroutineContext.job.join() } }
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(shadowOf(service).isStoppedBySelf)
        assertEquals(VpnSession(ConnectionState.Connecting, replacement.id), ConnectionStateRepository.state.value)
        val notifications = service.getSystemService(NotificationManager::class.java)
        assertEquals(1, notifications.activeNotifications.size)
        service.onStartCommand(Intent(NospoonVpnService.ACTION_STOP), 0, 3)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(VpnSession(ConnectionState.Disconnected, null), ConnectionStateRepository.state.value)
        assertTrue(notifications.activeNotifications.isEmpty())
    }

    @Test fun deletingQueuedReplacementStopsItBeforePublication() {
        val a = VpnConfig(name = "Old", server = "A")
        val b = VpnConfig(name = "Next", server = "B")
        VpnConfigRepository(service).apply { save(a); save(b) }
        start(a, 1)
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = screen.get()
            ReflectionHelpers.setField(activity, "pendingConfigId", b.id)
            ReflectionHelpers.callInstanceMethod<Unit>(activity, "startVpnService")
            val queued = shadowOf(activity).nextStartedService
            assertEquals(b.id, queued.getStringExtra(NospoonVpnService.EXTRA_CONFIG_ID))
            assertEquals(b.id, ConnectionStateRepository.selectedId)
            activity.onConfigDeleted(b.id)
            val stop = shadowOf(activity).nextStartedService
            assertEquals(NospoonVpnService.ACTION_STOP, stop?.action)
            service.onStartCommand(queued, 0, 2)
            assertNull(ConnectionStateRepository.selectedId)
            service.onStartCommand(stop, 0, 3)
            assertNull(ConnectionStateRepository.state.value.configId)
        } finally {
            screen.pause().stop().destroy()
        }
    }

    @Test fun recreatedActivityShowsActiveNameAndStopsOnDelete() {
        val config = VpnConfig(name = "Home", server = "A")
        VpnConfigRepository(service).save(config)
        start(config, 1)
        ReflectionHelpers.callInstanceMethod<Unit>(service, "setStatus",
            ReflectionHelpers.ClassParameter.from(ConnectionState::class.java, ConnectionState.Connected))
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            screen.recreate()
            shadowOf(Looper.getMainLooper()).idle()
            val activity = screen.get()
            assertEquals("Home", activity.findViewById<TextView>(R.id.statusDetail).text.toString())
            activity.onConfigClick(config)
            val stop = shadowOf(activity).nextStartedService
            assertEquals(NospoonVpnService.ACTION_STOP, stop?.action)
            service.onStartCommand(stop, 0, 2)
            start(config, 3)
            activity.onConfigDeleted(config.id)
            assertEquals(NospoonVpnService.ACTION_STOP, shadowOf(activity).nextStartedService?.action)
        } finally {
            screen.pause().stop().destroy()
        }
    }
}
