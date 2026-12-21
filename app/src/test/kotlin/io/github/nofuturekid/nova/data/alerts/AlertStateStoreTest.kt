package io.github.nofuturekid.nova.data.alerts

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.nofuturekid.nova.data.local.ApiKeyStore
import io.github.nofuturekid.nova.data.local.SettingsStore
import io.github.nofuturekid.nova.data.model.Server
import io.github.nofuturekid.nova.data.repository.ServerRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * WHY: the memory of what was already reported is worthless if it is lost or shared.
 * Lost at process death, every check after the system killed the app would be a silent
 * "first check" and real alerts would vanish, or (if it fell back to "nothing seen") the
 * whole backlog would be re-posted. Shared between servers, one server's baseline would
 * hide another's alerts. Kept after the server is deleted, it would sit on the phone for
 * good.
 *
 * Runs the real [SettingsAlertStateStore] on a real DataStore over a file in a temporary folder.
 * The app's own DataStore is one object per process and keeps its data in memory, so a second
 * [SettingsStore] over it would never read the file. Here a "process" is a DataStore with its own
 * scope; [restart] cancels that scope, waits for it, and opens a new DataStore over the same file,
 * so what a test reads back after a restart came from the file and from nowhere else.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class AlertStateStoreTest {
    @get:Rule val stallWatch = StallWatch()
    @get:Rule val folder = TemporaryFolder()

    private lateinit var ctx: Context
    private lateinit var file: File
    private lateinit var settings: SettingsStore
    private var process: Job? = null

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        file = File(folder.root, "alert-state.preferences_pb")
    }

    @After fun tearDown() {
        runBlocking { process?.cancelAndJoin() }
    }

    /**
     * Ends the running "process" (DataStore allows one instance per file, so the old one must be
     * gone first) and starts a new one over the same file. The first call just starts one.
     */
    private suspend fun restart(): SettingsAlertStateStore {
        process?.cancelAndJoin()
        val job = Job()
        process = job
        settings = SettingsStore(PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file })
        return SettingsAlertStateStore(settings)
    }

    private val busy = ServerAlertState(true, listOf("n1", "n2"), true, setOf("array-stopped"))

    @Test fun a_server_without_state_is_not_baselined() = runBlocking {
        assertEquals(ServerAlertState(), restart().get("unknown"))
    }

    @Test fun state_survives_a_restart() = runBlocking {
        restart().put("srv-1", busy)
        assertEquals(busy, restart().get("srv-1"))
    }

    @Test fun servers_do_not_share_state() = runBlocking {
        val store = restart()
        val other = ServerAlertState(true, listOf("x"), false, emptySet())
        store.put("srv-1", busy)
        store.put("srv-2", other)
        assertEquals(busy, restart().get("srv-1"))
        assertEquals(other, restart().get("srv-2"))
    }

    @Test fun put_replaces_a_servers_state_instead_of_adding_to_it() = runBlocking {
        val store = restart()
        store.put("srv-1", busy)
        store.put("srv-1", ServerAlertState(true, listOf("n3"), true, emptySet()))
        assertEquals(listOf("n3"), restart().get("srv-1").seenNotificationIds)
    }

    @Test fun remove_forgets_only_that_server() = runBlocking {
        val store = restart()
        store.put("srv-1", busy)
        store.put("srv-2", busy)
        store.remove("srv-1")
        assertEquals(ServerAlertState(), restart().get("srv-1"))
        assertEquals(busy, restart().get("srv-2"))
    }

    @Test fun clear_forgets_every_server() = runBlocking {
        val store = restart()
        store.put("srv-1", busy)
        store.put("srv-2", busy)
        store.clear()
        assertEquals(ServerAlertState(), restart().get("srv-1"))
        assertEquals(ServerAlertState(), restart().get("srv-2"))
    }

    @Test fun deleting_a_server_entry_removes_its_alert_state() = runBlocking {
        // WHY: a deleted server must not leave its list of notification ids on the phone, and a
        // server added again must be baselined afresh instead of inheriting old memory.
        val store = restart()
        val repo = ServerRepository(
            settings, ApiKeyStore(ctx),
            AlertScheduler(ctx, settings, store, AlertNotifier(ctx)),
        )

        // A blank key keeps the Android Keystore out of the test.
        val kept = repo.upsert(server("Tower"), apiKey = "")
        val deleted = repo.upsert(server("Backup"), apiKey = "")
        store.put(kept.id, busy)
        store.put(deleted.id, busy)

        repo.delete(deleted.id)

        assertEquals(ServerAlertState(), restart().get(deleted.id))
        assertEquals(busy, restart().get(kept.id))
    }

    @Test fun state_for_a_saved_server_is_written() = runBlocking {
        val tower = server("Tower").copy(id = "srv-1")
        restart()
        settings.setServers(listOf(tower))

        assertTrue(SettingsAlertStateStore(settings).putIfServerSaved(tower.id, busy))

        assertEquals(busy, restart().get(tower.id))
    }

    @Test fun state_for_a_server_that_is_no_longer_saved_is_not_written() = runBlocking {
        // WHY: a delete that wins the race must not be undone by a check that was already running.
        // The delete removes the server and its state; the late write must then find nobody to
        // write for, or the state would sit on the phone for good with nobody to remove it.
        val tower = server("Tower").copy(id = "srv-1")
        val store = restart()
        settings.setServers(listOf(tower))
        settings.setServers(emptyList())
        store.remove(tower.id)

        assertFalse(store.putIfServerSaved(tower.id, busy))
        assertFalse("an id that was never saved is no different", store.putIfServerSaved("never-saved", busy))

        val afterRestart = restart()
        assertEquals(ServerAlertState(), afterRestart.get(tower.id))
        assertEquals(ServerAlertState(), afterRestart.get("never-saved"))
        assertEquals(emptyMap<String, ServerAlertState>(), settings.alertStates.first())
    }

    private fun server(name: String) = Server(
        id = "", name = name, hostname = "${name.lowercase()}.example",
        localUrl = "https://${name.lowercase()}.example", remoteUrl = "",
    )
}
