package com.mhrshadfm.chaostamer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

class ChaosTamerStateStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newStore(
        fileName: String = "chaos_state.json",
        clock: () -> Long = { 1_700_000_000_000L },
    ): Pair<ChaosTamerStateStore, File> {
        val file = File(tempFolder.root, fileName)
        return ChaosTamerStateStore(file, clock) to file
    }

    @Test
    fun initializesDefaultStateAndPersistsToDisk() {
        val (store, file) = newStore()
        assertTrue(file.exists())

        val state = JSONObject(store.getStateJson())
        assertEquals(1, state.getInt("schemaVersion"))
        assertEquals("dark", state.getString("theme"))
        assertEquals(0, state.getJSONObject("accounts").length())
        assertEquals("old_prune", state.getJSONObject("safety").getString("accountMode"))
        assertEquals("idle", state.getJSONObject("scraper").getString("scrollState"))
        assertEquals("idle", state.getJSONObject("runner").getString("state"))
        assertFalse(store.isAutomationActive())
    }

    @Test
    fun upsertsNormalizesDeduplicatesAndTransitionsBulkIntentsAndQueues() {
        val now = AtomicLong(1_700_000_000_000L)
        val (store, _) = newStore(clock = { now.get() })

        val upsertMsg = JSONObject()
            .put("type", "UPSERT_ACCOUNTS_BATCH")
            .put(
                "accounts",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("username", " @NatGeo ")
                            .put("displayName", "National Geographic")
                            .put("avatarUrl", "https://cdn.example/natgeo.jpg")
                            .put("isVerified", true),
                    )
                    .put(
                        JSONObject()
                            .put("username", "design.daily")
                            .put("displayName", "")
                            .put("avatarUrl", "")
                            .put("isVerified", false),
                    )
                    .put(
                        JSONObject()
                            .put("username", "../invalid_path")
                            .put("displayName", "Bad"),
                    )
                    .put(
                        JSONObject()
                            .put("username", "")
                            .put("displayName", "Empty"),
                    ),
            )

        val upsertRes = JSONObject(store.dispatchContentMessage(upsertMsg.toString()).responseJson)
        assertTrue(upsertRes.getBoolean("ok"))
        val accountsAfterUpsert = upsertRes.getJSONObject("state").getJSONObject("accounts")
        assertEquals(2, accountsAfterUpsert.length())
        assertEquals("National Geographic", accountsAfterUpsert.getJSONObject("natgeo").getString("displayName"))
        assertEquals("design.daily", accountsAfterUpsert.getJSONObject("design.daily").getString("displayName"))
        assertEquals("following", accountsAfterUpsert.getJSONObject("natgeo").getString("status"))
        assertEquals("migrate", accountsAfterUpsert.getJSONObject("natgeo").getString("intent"))
        assertEquals(2, upsertRes.getJSONObject("state").getJSONObject("scraper").getInt("extractedCount"))

        // Queue both accounts, then unqueue one
        store.dispatchPanelMessage(
            JSONObject()
                .put("type", "QUEUE_ACCOUNTS_BULK")
                .put("usernames", JSONArray().put("natgeo").put("design.daily"))
                .toString(),
        )
        store.dispatchPanelMessage(
            JSONObject()
                .put("type", "UNQUEUE_ACCOUNTS_BULK")
                .put("usernames", JSONArray().put("natgeo"))
                .toString(),
        )

        // Re-upsert should NOT overwrite queued_unfollow status or custom intent
        store.dispatchPanelMessage(
            JSONObject()
                .put("type", "SET_INTENT_BULK")
                .put("usernames", JSONArray().put("design.daily"))
                .put("intent", "drop")
                .toString(),
        )
        store.dispatchContentMessage(
            JSONObject()
                .put("type", "UPSERT_ACCOUNTS_BATCH")
                .put(
                    "accounts",
                    JSONArray().put(
                        JSONObject()
                            .put("username", "design.daily")
                            .put("displayName", "Design Daily Studio")
                            .put("avatarUrl", "")
                            .put("isVerified", true),
                    ),
                )
                .toString(),
        )

        // Commit auto-unfollow on design.daily -> should land in unfollowed_dropped because intent == drop
        now.addAndGet(5_000L)
        val commitRes = JSONObject(
            store.dispatchContentMessage(
                JSONObject()
                    .put("type", "AUTO_UNFOLLOW_COMMITTED")
                    .put("username", "design.daily")
                    .toString(),
            ).responseJson,
        )
        val recAfterUnfollow = commitRes.getJSONObject("state")
            .getJSONObject("accounts")
            .getJSONObject("design.daily")
        assertEquals("unfollowed_dropped", recAfterUnfollow.getString("status"))
        assertEquals("Design Daily Studio", recAfterUnfollow.getString("displayName"))
        assertEquals(1, commitRes.getJSONObject("state").getJSONObject("safety").getJSONArray("unfollowTimestamps").length())

        // Toggling intent on unfollowed_dropped -> migrate flips status to unfollowed_migrate
        val flipIntentRes = JSONObject(
            store.dispatchPanelMessage(
                JSONObject()
                    .put("type", "SET_INTENT_BULK")
                    .put("usernames", JSONArray().put("design.daily"))
                    .put("intent", "migrate")
                    .toString(),
            ).responseJson,
        )
        assertEquals(
            "unfollowed_migrate",
            flipIntentRes.getJSONObject("state")
                .getJSONObject("accounts")
                .getJSONObject("design.daily")
                .getString("status"),
        )
    }

    @Test
    fun prunesRolling24hTimestampsAndTracksPassiveFollows() {
        val now = AtomicLong(1_700_000_000_000L)
        val (store, _) = newStore(clock = { now.get() })

        store.dispatchContentMessage(
            JSONObject()
                .put("type", "PASSIVE_FOLLOW_DETECTED")
                .put("username", "private_friend")
                .put("requested", true)
                .toString(),
        )

        now.addAndGet(3_600_000L) // +1 hour
        store.dispatchContentMessage(
            JSONObject()
                .put("type", "PASSIVE_FOLLOW_DETECTED")
                .put("username", "public_creator")
                .put("requested", false)
                .toString(),
        )

        val midState = JSONObject(store.getStateJson())
        assertEquals(
            "migrated_requested",
            midState.getJSONObject("accounts").getJSONObject("private_friend").getString("status"),
        )
        assertEquals(
            "migrated_following",
            midState.getJSONObject("accounts").getJSONObject("public_creator").getString("status"),
        )
        assertEquals(2, midState.getJSONObject("safety").getJSONArray("followTimestamps").length())

        // Advance past 24h from first timestamp, but within 24h of second timestamp
        now.addAndGet(ChaosTamerStateStore.ROLLING_24H_MS - 1_800_000L)
        val pruneOutcome = store.pruneExpiredTimestamps()
        assertTrue(pruneOutcome.stateChanged)
        val afterPrune = JSONObject(pruneOutcome.updatedStateJson!!)
        assertEquals(1, afterPrune.getJSONObject("safety").getJSONArray("followTimestamps").length())
    }

    @Test
    fun enforcesContentScriptPrivilegeBoundary() {
        val (store, _) = newStore()

        val forbiddenFromContent = listOf(
            JSONObject().put("type", "RESET_ALL_DATA"),
            JSONObject().put("type", "IMPORT_BACKUP").put("mode", "replace").put("data", "{}"),
            JSONObject().put("type", "UPDATE_SAFETY_LIMITS"),
            JSONObject().put("type", "SCRAPER_COMMAND").put("action", "start"),
            JSONObject().put("type", "RUNNER_COMMAND").put("action", "start"),
            JSONObject().put("type", "OPEN_PROFILE_TAB").put("username", "natgeo"),
            JSONObject().put("type", "SET_THEME").put("theme", "light"),
        )

        for (payload in forbiddenFromContent) {
            val outcome = store.dispatchContentMessage(payload.toString())
            val resp = JSONObject(outcome.responseJson)
            assertFalse("Content script must NOT be permitted to call ${payload.getString("type")}", resp.getBoolean("ok"))
            assertFalse(outcome.stateChanged)
        }
    }

    @Test
    fun clampsSafetyLimitsAndEnforcesCircuitBreakerLock() {
        val (store, _) = newStore()

        val limitOutcome = store.dispatchPanelMessage(
            JSONObject()
                .put("type", "UPDATE_SAFETY_LIMITS")
                .put(
                    "limits",
                    JSONObject().put(
                        "old_prune",
                        JSONObject().put("maxPerHour", -10).put("maxPerDay", 0),
                    ),
                )
                .put(
                    "automationConfig",
                    JSONObject()
                        .put("minDelaySec", 65)
                        .put("maxDelaySec", 20) // min > max -> max should clamp to 65
                        .put("batchSizeBeforeBreak", 0)
                        .put("breakMinMinutes", 9)
                        .put("breakMaxMinutes", 3), // min > max -> max should clamp to 9
                )
                .toString(),
        )
        val safety = JSONObject(limitOutcome.responseJson).getJSONObject("state").getJSONObject("safety")
        assertEquals(1, safety.getJSONObject("limits").getJSONObject("old_prune").getInt("maxPerHour"))
        assertEquals(1, safety.getJSONObject("limits").getJSONObject("old_prune").getInt("maxPerDay"))
        assertEquals(65, safety.getJSONObject("automationConfig").getInt("minDelaySec"))
        assertEquals(65, safety.getJSONObject("automationConfig").getInt("maxDelaySec"))
        assertEquals(1, safety.getJSONObject("automationConfig").getInt("batchSizeBeforeBreak"))
        assertEquals(9, safety.getJSONObject("automationConfig").getInt("breakMaxMinutes"))

        // Simulate active scanning, then trip circuit breaker
        store.dispatchContentMessage(
            JSONObject()
                .put("type", "SCRAPER_STATE_PATCH")
                .put("patch", JSONObject().put("scrollState", "scanning"))
                .toString(),
        )
        assertTrue(store.isAutomationActive())

        val tripOutcome = store.dispatchContentMessage(
            JSONObject()
                .put("type", "TRIP_CIRCUIT_BREAKER")
                .put("reason", "Instagram Action Blocked dialog detected.")
                .toString(),
        )
        assertTrue(tripOutcome.stopAllContentAutomation)
        assertFalse(store.isAutomationActive())

        val trippedState = JSONObject(store.getStateJson())
        assertEquals("paused", trippedState.getJSONObject("scraper").getString("scrollState"))
        assertEquals("circuit_tripped", trippedState.getJSONObject("runner").getString("state"))

        // A reset empties the list but keeps the emergency stop
        store.dispatchPanelMessage(JSONObject().put("type", "RESET_ALL_DATA").toString())
        val afterReset = JSONObject(store.getStateJson())
        assertEquals("circuit_tripped", afterReset.getJSONObject("runner").getString("state"))
        assertEquals(
            "Instagram Action Blocked dialog detected.",
            afterReset.getJSONObject("safety").getString("emergencyStopReason"),
        )

        // Starting scraper or runner while circuit breaker is active must fail
        val blockedStart = JSONObject(
            store.dispatchPanelMessage(
                JSONObject().put("type", "RUNNER_COMMAND").put("action", "start").toString(),
            ).responseJson,
        )
        assertFalse(blockedStart.getBoolean("ok"))

        // Clearing circuit breaker unlocks commands
        store.dispatchPanelMessage(JSONObject().put("type", "CLEAR_CIRCUIT_BREAKER").toString())
        val unlockedStart = store.dispatchPanelMessage(
            JSONObject().put("type", "RUNNER_COMMAND").put("action", "start").toString(),
        )
        assertTrue(JSONObject(unlockedStart.responseJson).getBoolean("ok"))
        assertEquals("CONTENT_RUNNER_CONTROL" to "start", unlockedStart.controlCommand)
    }

    @Test
    fun importsBackupWithMergeStatusProgressionReplaceAndRejectsInvalidPayloads() {
        val now = 1_700_000_000_000L
        val (store, _) = newStore(clock = { now })

        // Seed local store:
        // - alice: migrated_following (rank 4)
        // - bob: following (rank 0)
        val initialBackup = JSONObject().put(
            "state",
            JSONObject()
                .put("schemaVersion", 1)
                .put("theme", "dark")
                .put(
                    "accounts",
                    JSONObject()
                        .put(
                            "alice",
                            JSONObject()
                                .put("username", "alice")
                                .put("displayName", "Alice Local")
                                .put("status", "migrated_following")
                                .put("intent", "migrate")
                                .put("extractedAt", now - 50_000L)
                                .put("migratedAt", now - 10_000L),
                        )
                        .put(
                            "bob",
                            JSONObject()
                                .put("username", "bob")
                                .put("displayName", "Bob Local")
                                .put("status", "following")
                                .put("intent", "migrate")
                                .put("extractedAt", now - 20_000L),
                        ),
                ),
        )
        val replaceRes = store.dispatchPanelMessage(
            JSONObject()
                .put("type", "IMPORT_BACKUP")
                .put("mode", "replace")
                .put("data", initialBackup.toString())
                .toString(),
        )
        assertTrue(JSONObject(replaceRes.responseJson).getBoolean("ok"))
        assertEquals(2, JSONObject(replaceRes.responseJson).getInt("importedCount"))

        // Incoming merge backup:
        // - alice: following (rank 0 < rank 4 -> must NOT downgrade alice's migrated_following status!)
        // - bob: unfollowed_migrate (rank 2 > rank 0 -> MUST upgrade bob to unfollowed_migrate!)
        // - charlie: new account
        val mergeEnvelope = JSONObject()
            .put("app", "Chaos Tamer")
            .put("schemaVersion", 1)
            .put(
                "state",
                JSONObject()
                    .put("schemaVersion", 1)
                    .put("theme", "light")
                    .put(
                        "accounts",
                        JSONObject()
                            .put(
                                "alice",
                                JSONObject()
                                    .put("username", "alice")
                                    .put("displayName", "Alice Updated Name")
                                    .put("status", "following")
                                    .put("intent", "drop")
                                    .put("extractedAt", now - 80_000L),
                            )
                            .put(
                                "bob",
                                JSONObject()
                                    .put("username", "bob")
                                    .put("displayName", "Bob")
                                    .put("status", "unfollowed_migrate")
                                    .put("intent", "migrate")
                                    .put("extractedAt", now - 10_000L)
                                    .put("unfollowedAt", now - 5_000L),
                            )
                            .put(
                                "charlie",
                                JSONObject()
                                    .put("username", "charlie")
                                    .put("displayName", "Charlie")
                                    .put("status", "queued_unfollow")
                                    .put("intent", "drop")
                                    .put("extractedAt", now - 1_000L),
                            ),
                    ),
            )

        val mergeOutcome = store.dispatchPanelMessage(
            JSONObject()
                .put("type", "IMPORT_BACKUP")
                .put("mode", "merge")
                .put("data", mergeEnvelope)
                .toString(),
        )
        val mergedAccounts = JSONObject(mergeOutcome.responseJson)
            .getJSONObject("state")
            .getJSONObject("accounts")

        assertEquals(3, mergedAccounts.length())
        assertEquals("migrated_following", mergedAccounts.getJSONObject("alice").getString("status"))
        assertEquals("migrate", mergedAccounts.getJSONObject("alice").getString("intent"))
        assertEquals(now - 80_000L, mergedAccounts.getJSONObject("alice").getLong("extractedAt"))
        assertEquals("unfollowed_migrate", mergedAccounts.getJSONObject("bob").getString("status"))
        assertEquals("queued_unfollow", mergedAccounts.getJSONObject("charlie").getString("status"))

        // Reject invalid payloads
        val badPayloads = listOf(
            "",
            "{not valid json",
            JSONObject().put("schemaVersion", 2).put("accounts", JSONObject()).toString(),
            JSONObject().put("schemaVersion", "1").put("accounts", JSONObject()).toString(),
            JSONObject()
                .put("schemaVersion", 1)
                .put(
                    "accounts",
                    JSONObject().put("bad", JSONObject().put("username", "bad").put("status", "unknown_status")),
                )
                .toString(),
        )
        for (bad in badPayloads) {
            val res = JSONObject(
                store.dispatchPanelMessage(
                    JSONObject()
                        .put("type", "IMPORT_BACKUP")
                        .put("mode", "replace")
                        .put("data", bad)
                        .toString(),
                ).responseJson,
            )
            assertFalse("Expected invalid backup to be rejected: $bad", res.getBoolean("ok"))
        }
    }

    @Test
    fun recoversFromCorruptedDiskAndNormalizesActiveColdBootFlags() {
        val file = File(tempFolder.root, "cold_boot.json")
        val dirtyState = ChaosTamerStateStore.createDefaultState().apply {
            getJSONObject("accounts").put(
                "persisted_user",
                JSONObject()
                    .put("username", "persisted_user")
                    .put("displayName", "Persisted")
                    .put("profileUrl", "https://www.instagram.com/persisted_user/")
                    .put("avatarUrl", "")
                    .put("isVerified", false)
                    .put("status", "following")
                    .put("intent", "migrate")
                    .put("extractedAt", 1_700_000_000_000L),
            )
            getJSONObject("scraper").put("scrollState", "scanning")
            getJSONObject("runner").put("state", "running").put("currentTarget", "persisted_user")
        }
        file.writeText(dirtyState.toString())

        val reloaded = ChaosTamerStateStore(file) { 1_700_000_010_000L }
        val reloadedJson = JSONObject(reloaded.getStateJson())
        assertEquals(1, reloadedJson.getJSONObject("accounts").length())
        assertEquals("idle", reloadedJson.getJSONObject("scraper").getString("scrollState"))
        assertEquals("idle", reloadedJson.getJSONObject("runner").getString("state"))
        assertNull(reloadedJson.getJSONObject("runner").opt("currentTarget"))

        // Corrupted file recovery
        val corruptFile = File(tempFolder.root, "corrupt.json")
        corruptFile.writeText("{truncated_json: [1, 2,")
        val recovered = ChaosTamerStateStore(corruptFile)
        val recoveredJson = JSONObject(recovered.getStateJson())
        assertEquals(1, recoveredJson.getInt("schemaVersion"))
        assertEquals(0, recoveredJson.getJSONObject("accounts").length())
    }

    @Test
    fun handlesConcurrentMultiThreadedMutationsSafely() {
        val (store, _) = newStore()
        val pool = Executors.newFixedThreadPool(8)
        try {
            val tasks = (1..40).map { idx ->
                Callable {
                    val outcome = store.dispatchContentMessage(
                        JSONObject()
                            .put("type", "UPSERT_ACCOUNTS_BATCH")
                            .put(
                                "accounts",
                                JSONArray().put(
                                    JSONObject()
                                        .put("username", "concurrent_user_$idx")
                                        .put("displayName", "User $idx")
                                        .put("avatarUrl", "")
                                        .put("isVerified", idx % 2 == 0),
                                ),
                            )
                            .toString(),
                    )
                    assertNotNull(outcome.updatedStateJson)
                }
            }
            val futures = pool.invokeAll(tasks)
            for (f in futures) {
                f.get()
            }
        } finally {
            pool.shutdownNow()
        }

        val finalState = JSONObject(store.getStateJson())
        assertEquals(40, finalState.getJSONObject("accounts").length())
        assertEquals(40, finalState.getJSONObject("scraper").getInt("extractedCount"))
    }

    @Test
    fun persistsPauseCommandsClearsCurrentTargetOnIdleAndResetsSessionAutomationWithoutDataLoss() {
        val (store, _) = newStore()

        // Seed account and active runner + scraper states
        store.dispatchContentMessage(
            JSONObject()
                .put("type", "UPSERT_ACCOUNTS_BATCH")
                .put(
                    "accounts",
                    JSONArray().put(
                        JSONObject()
                            .put("username", "target_user")
                            .put("displayName", "Target User")
                            .put("avatarUrl", "")
                            .put("isVerified", false),
                    ),
                )
                .toString(),
        )
        store.dispatchContentMessage(
            JSONObject()
                .put("type", "SCRAPER_STATE_PATCH")
                .put("patch", JSONObject().put("scrollState", "scanning"))
                .toString(),
        )
        store.dispatchContentMessage(
            JSONObject()
                .put("type", "RUNNER_STATE_PATCH")
                .put(
                    "patch",
                    JSONObject()
                        .put("state", "running")
                        .put("currentTarget", "target_user")
                        .put("countdownSec", 19),
                )
                .toString(),
        )

        // Pausing mid-navigation immediately persists paused state in store
        val pauseRunnerOutcome = store.dispatchPanelMessage(
            JSONObject().put("type", "RUNNER_COMMAND").put("action", "pause").toString(),
        )
        assertTrue(pauseRunnerOutcome.stateChanged)
        assertEquals("CONTENT_RUNNER_CONTROL" to "pause", pauseRunnerOutcome.controlCommand)
        val afterPauseRunner = JSONObject(store.getStateJson()).getJSONObject("runner")
        assertEquals("paused", afterPauseRunner.getString("state"))
        assertEquals(0, afterPauseRunner.getInt("countdownSec"))

        // Transitioning runner to idle clears currentTarget even if omitted or JSONObject.NULL
        store.dispatchContentMessage(
            JSONObject()
                .put("type", "RUNNER_STATE_PATCH")
                .put("patch", JSONObject().put("state", "idle").put("currentTarget", JSONObject.NULL))
                .toString(),
        )
        assertNull(JSONObject(store.getStateJson()).getJSONObject("runner").opt("currentTarget"))

        // Session switch resets active automation while preserving extracted accounts
        store.dispatchContentMessage(
            JSONObject()
                .put("type", "RUNNER_STATE_PATCH")
                .put("patch", JSONObject().put("state", "running").put("currentTarget", "target_user"))
                .toString(),
        )
        val switchOutcome = store.stopAllAutomationForSessionSwitch()
        assertTrue(switchOutcome.stateChanged)
        assertTrue(switchOutcome.stopAllContentAutomation)
        val postSwitch = JSONObject(store.getStateJson())
        assertEquals(1, postSwitch.getJSONObject("accounts").length())
        assertEquals("idle", postSwitch.getJSONObject("scraper").getString("scrollState"))
        assertEquals("idle", postSwitch.getJSONObject("runner").getString("state"))
        assertNull(postSwitch.getJSONObject("runner").opt("currentTarget"))
    }
}
