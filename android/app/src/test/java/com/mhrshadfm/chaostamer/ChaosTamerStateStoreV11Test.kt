package com.mhrshadfm.chaostamer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** Regression tests for the v1.1.0 store fixes. */
class ChaosTamerStateStoreV11Test {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val baseNow = 1_700_000_000_000L

    private fun newStore(clock: () -> Long): Pair<ChaosTamerStateStore, File> {
        val file = File(tempFolder.root, "state.json")
        return ChaosTamerStateStore(file, clock) to file
    }

    private fun ChaosTamerStateStore.send(msg: JSONObject, fromContent: Boolean = false): JSONObject {
        val outcome = if (fromContent) dispatchContentMessage(msg.toString()) else dispatchPanelMessage(msg.toString())
        return JSONObject(outcome.responseJson)
    }

    private fun upsert(store: ChaosTamerStateStore, vararg names: String) {
        val arr = JSONArray()
        for (n in names) {
            arr.put(JSONObject().put("username", n).put("displayName", n).put("avatarUrl", "").put("isVerified", false))
        }
        store.send(JSONObject().put("type", "UPSERT_ACCOUNTS_BATCH").put("accounts", arr))
    }

    @Test
    fun latchedBreakerSurvivesLateRunnerPatchAndReplaceImport() {
        val now = AtomicLong(baseNow)
        val (store, _) = newStore { now.get() }
        upsert(store, "alpha")
        repeat(3) { store.send(JSONObject().put("type", "PASSIVE_UNFOLLOW_DETECTED").put("username", "x$it"), true) }
        store.send(JSONObject().put("type", "TRIP_CIRCUIT_BREAKER").put("reason", "restricted"))

        val patched = store.send(
            JSONObject().put("type", "RUNNER_STATE_PATCH").put("patch", JSONObject().put("state", "idle")),
            fromContent = true,
        )
        assertEquals("circuit_tripped", patched.getJSONObject("state").getJSONObject("runner").getString("state"))

        val replaced = store.send(
            JSONObject()
                .put("type", "IMPORT_BACKUP")
                .put("mode", "replace")
                .put(
                    "data",
                    JSONObject()
                        .put("schemaVersion", 1)
                        .put("accounts", JSONObject().put("gamma", JSONObject().put("username", "gamma").put("status", "following"))),
                ),
        )
        assertTrue(replaced.getBoolean("ok"))
        val state = replaced.getJSONObject("state")
        val safety = state.getJSONObject("safety")
        assertEquals(3, safety.getJSONArray("unfollowTimestamps").length())
        assertEquals("restricted", safety.getString("emergencyStopReason"))
        assertEquals("circuit_tripped", state.getJSONObject("runner").getString("state"))
        assertEquals("https://www.instagram.com/gamma/", state.getJSONObject("accounts").getJSONObject("gamma").getString("profileUrl"))
    }

    @Test
    fun mergeTieKeepsLocalIntentAndRebuildsProfileUrl() {
        val (store, _) = newStore { baseNow }
        upsert(store, "alpha")
        store.send(JSONObject().put("type", "SET_INTENT_BULK").put("usernames", JSONArray().put("alpha")).put("intent", "drop"))

        val merged = store.send(
            JSONObject()
                .put("type", "IMPORT_BACKUP")
                .put("mode", "merge")
                .put(
                    "data",
                    JSONObject().put("schemaVersion", 1).put(
                        "accounts",
                        JSONObject().put(
                            "alpha",
                            JSONObject()
                                .put("username", "alpha")
                                .put("status", "queued_unfollow")
                                .put("intent", "migrate")
                                .put("profileUrl", "https://phishing.example/"),
                        ),
                    ),
                ),
        )
        val alpha = merged.getJSONObject("state").getJSONObject("accounts").getJSONObject("alpha")
        assertEquals("drop", alpha.getString("intent"))
        assertEquals("following", alpha.getString("status"))
        assertEquals("https://www.instagram.com/alpha/", alpha.getString("profileUrl"))
    }

    @Test
    fun undoingDoneReturnsWarmupSlotAndFutureTimestampsAreClamped() {
        val now = AtomicLong(baseNow)
        val (store, _) = newStore { now.get() }
        upsert(store, "gamma")
        store.send(
            JSONObject().put("type", "SET_ACCOUNT_STATUS").put("username", "gamma")
                .put("status", "migrated_following").put("recordTimestamp", true),
        )
        var state = JSONObject(store.getStateJson())
        assertEquals(1, state.getJSONObject("safety").getJSONArray("followTimestamps").length())

        store.send(
            JSONObject().put("type", "SET_ACCOUNT_STATUS").put("username", "gamma")
                .put("status", "unfollowed_migrate").put("recordTimestamp", false),
        )
        state = JSONObject(store.getStateJson())
        assertEquals(0, state.getJSONObject("safety").getJSONArray("followTimestamps").length())

        // Clock moves back 5 minutes: the earlier unfollow is now "in the future" and must be kept.
        store.send(JSONObject().put("type", "PASSIVE_UNFOLLOW_DETECTED").put("username", "zed"), true)
        now.set(baseNow - 5 * 60_000L)
        store.pruneExpiredTimestamps()
        state = JSONObject(store.getStateJson())
        val unf = state.getJSONObject("safety").getJSONArray("unfollowTimestamps")
        assertEquals(1, unf.length())
        assertEquals(now.get(), unf.getLong(0))
    }

    @Test
    fun liveProgressPatchesAreDeferredAndFlushed() {
        val (store, file) = newStore { baseNow }
        val before = file.readText()
        store.send(
            JSONObject().put("type", "RUNNER_STATE_PATCH")
                .put("patch", JSONObject().put("state", "running").put("countdownSec", 42)),
            fromContent = true,
        )
        assertEquals("per-second patches must not hit the disk immediately", before, file.readText())
        assertTrue(store.flushIfDirty())
        assertTrue(file.readText().contains("\"countdownSec\":42"))
        assertFalse(store.flushIfDirty())

        val paused = store.pauseAutomationAfterContentLoss("page closed")
        assertTrue(paused.stateChanged)
        val runner = JSONObject(store.getStateJson()).getJSONObject("runner")
        assertEquals("paused", runner.getString("state"))
        assertEquals("page closed", runner.getString("statusText"))
    }

    @Test
    fun importIsRefusedWhileRunnerIsActive() {
        val (store, _) = newStore { baseNow }
        store.send(
            JSONObject().put("type", "RUNNER_STATE_PATCH").put("patch", JSONObject().put("state", "running")),
            fromContent = true,
        )
        val res = store.send(
            JSONObject().put("type", "IMPORT_BACKUP").put("mode", "merge")
                .put("data", JSONObject().put("schemaVersion", 1).put("accounts", JSONObject())),
        )
        assertFalse(res.getBoolean("ok"))
    }
}
