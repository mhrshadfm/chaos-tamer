package com.mhrshadfm.chaostamer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** What happens to the saved list when the phone has no free space left. */
class ChaosTamerStateStoreFullDiskTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private var now = 1_700_000_000_000L
    private lateinit var file: File

    @Before
    fun setUp() {
        file = File(tempFolder.root, "state.json")
    }

    private fun openStore() = ChaosTamerStateStore(file) { now }

    /** A folder in the place of the temporary file makes every write fail, like a full disk does. */
    private fun setDiskFull(full: Boolean) {
        val blocker = File(tempFolder.root, "state.json.tmp")
        if (full) assertTrue(blocker.mkdir()) else assertTrue(blocker.delete())
    }

    private fun ChaosTamerStateStore.state() = JSONObject(getStateJson())

    private fun ChaosTamerStateStore.unfollow(username: String) {
        dispatchContentMessage(
            JSONObject().put("type", "PASSIVE_UNFOLLOW_DETECTED").put("username", username).toString(),
        )
    }

    private fun assertListIsComplete(state: JSONObject) {
        assertEquals("unfollowed_dropped", state.getJSONObject("accounts").getJSONObject("natgeo").getString("status"))
        assertEquals(1, state.getJSONObject("safety").getJSONArray("unfollowTimestamps").length())
    }

    @Test
    fun startingWithAFullDiskKeepsTheListAndTheLimits() {
        openStore().unfollow("natgeo")

        setDiskFull(true)
        val store = openStore()
        assertListIsComplete(store.state())
        assertEquals(listOf("state.json", "state.json.tmp"), tempFolder.root.list()?.sorted())

        // Changes made meanwhile are saved as soon as there is space again.
        store.unfollow("nasa")
        assertFalse(store.flushIfDirty())
        setDiskFull(false)
        assertTrue(store.flushIfDirty())
        assertTrue(openStore().state().getJSONObject("accounts").has("nasa"))
    }

    @Test
    fun firstStartWithAFullDiskDoesNotCrash() {
        setDiskFull(true)
        assertEquals(0, openStore().state().getJSONObject("accounts").length())
    }

    @Test
    fun switchingTheAccountWithAFullDiskStillStopsTheRun() {
        val store = openStore()
        store.dispatchContentMessage(
            JSONObject().put("type", "RUNNER_STATE_PATCH").put("patch", JSONObject().put("state", "running")).toString(),
        )
        setDiskFull(true)
        assertTrue(store.stopAllAutomationForSessionSwitch().stopAllContentAutomation)
        assertEquals("idle", store.state().getJSONObject("runner").getString("state"))
    }

    @Test
    fun expiredActionsArePrunedWithAFullDisk() {
        val store = openStore()
        store.unfollow("natgeo")
        setDiskFull(true)
        now += 25 * 3_600_000L
        assertTrue(store.pruneExpiredTimestamps().stateChanged)
        assertEquals(JSONArray().toString(), store.state().getJSONObject("safety").getJSONArray("unfollowTimestamps").toString())
        setDiskFull(false)
        assertTrue(store.flushIfDirty())
    }
}
