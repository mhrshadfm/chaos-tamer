package com.mhrshadfm.chaostamer

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class DispatchOutcome(
    val responseJson: String,
    val stateChanged: Boolean = false,
    val updatedStateJson: String? = null,
    val updatedTheme: String? = null,
    val controlCommand: Pair<String, String>? = null,
    val navigateProfileUrl: Pair<String, Boolean>? = null,
    val stopAllContentAutomation: Boolean = false,
)

class ChaosTamerStateStore(
    private val storageFile: File,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = ReentrantLock()

    // Set when the in-memory state has changes that were intentionally not written yet (live
    // runner/scraper progress patches arrive every second; fsync-ing the whole state for each of
    // them stalled the UI thread and wore flash). Flushed by flushIfDirty() at most every ~2s.
    @Volatile
    private var dirty = false
    private var stateObj: JSONObject

    companion object {
        const val ROLLING_24H_MS = 86_400_000L
        private val USERNAME_REGEX = Regex("^[a-z0-9._]{1,30}$")

        private val VALID_STATUSES = setOf(
            "following",
            "queued_unfollow",
            "unfollowed_migrate",
            "unfollowed_dropped",
            "migrated_following",
            "migrated_requested",
        )
        private val VALID_INTENTS = setOf("migrate", "drop")
        private val VALID_MODES = setOf("old_prune", "new_warmup")
        private val VALID_THEMES = setOf("dark", "light")
        private val VALID_CONTROL_ACTIONS = setOf("start", "pause", "resume", "stop")

        private val STATUS_PROGRESSION_RANK = mapOf(
            // queued_unfollow ranks like following: the queue is a per-device workflow state, so
            // merging an old backup must not re-queue accounts the user has since un-queued.
            "following" to 0,
            "queued_unfollow" to 0,
            "unfollowed_dropped" to 2,
            "unfollowed_migrate" to 2,
            "migrated_requested" to 3,
            "migrated_following" to 4,
        )

        /**
         * Strict allowlist of message types permitted from the Instagram WebView content script.
         * Privileged panel operations (RESET_ALL_DATA, IMPORT_BACKUP, UPDATE_SAFETY_LIMITS, etc.)
         * are rejected if sent from the content bridge.
         */
        val CONTENT_ALLOWED_MESSAGE_TYPES = setOf(
            "GET_STATE",
            "UPSERT_ACCOUNTS_BATCH",
            "SET_ACCOUNT_STATUS",
            "PASSIVE_UNFOLLOW_DETECTED",
            "PASSIVE_FOLLOW_DETECTED",
            "AUTO_UNFOLLOW_COMMITTED",
            "TRIP_CIRCUIT_BREAKER",
            "SCRAPER_STATE_PATCH",
            "RUNNER_STATE_PATCH",
        )

        fun normalizeUsername(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            return raw.trim().removePrefix("@").trim().lowercase(Locale.US)
        }

        fun buildProfileUrl(username: String): String {
            return "https://www.instagram.com/${normalizeUsername(username)}/"
        }

        fun createDefaultState(): JSONObject {
            return JSONObject().apply {
                put("schemaVersion", 1)
                put("theme", "dark")
                put("includeFollowingInMigrate", false)
                put("accounts", JSONObject())
                put(
                    "safety",
                    JSONObject().apply {
                        put("accountMode", "old_prune")
                        put("unfollowTimestamps", JSONArray())
                        put("followTimestamps", JSONArray())
                        put(
                            "limits",
                            JSONObject().apply {
                                put("old_prune", JSONObject().put("maxPerHour", 15).put("maxPerDay", 80))
                                put("new_warmup", JSONObject().put("maxPerHour", 10).put("maxPerDay", 35))
                            },
                        )
                        put(
                            "automationConfig",
                            JSONObject().apply {
                                put("minDelaySec", 28)
                                put("maxDelaySec", 58)
                                put("batchSizeBeforeBreak", 12)
                                put("breakMinMinutes", 5)
                                put("breakMaxMinutes", 8)
                                put("profileFallback", false)
                                put("autoResumeAfterCooldown", true)
                            },
                        )
                    },
                )
                put("scraper", createDefaultScraperState(0))
                put("runner", createDefaultRunnerState())
            }
        }

        fun createDefaultScraperState(extractedCount: Int = 0): JSONObject {
            return JSONObject().apply {
                put("scrollState", "idle")
                put("extractedCount", extractedCount)
                put("sessionNewCount", 0)
                put("stepCount", 0)
                put("retryCount", 0)
                put("statusText", "Ready to scan your Instagram Following modal.")
            }
        }

        fun createDefaultRunnerState(): JSONObject {
            return JSONObject().apply {
                put("state", "idle")
                put("countdownSec", 0)
                put("sessionUnfollowedCount", 0)
                put("statusText", "Idle — queue accounts to start safe auto-unfollow.")
            }
        }
    }

    init {
        stateObj = loadOrInitFromDisk()
    }

    private fun loadOrInitFromDisk(): JSONObject {
        if (storageFile.exists() && storageFile.isFile) {
            val saved = try {
                val parsed = JSONObject(storageFile.readText(StandardCharsets.UTF_8))
                if (parsed.optInt("schemaVersion", -1) == 1 && parsed.optJSONObject("accounts") != null) {
                    parsed.also { normalizeColdBootRuntimeFlags(it) }
                } else {
                    null
                }
            } catch (_: Exception) {
                null // Recover cleanly from corrupted JSON file (a copy is kept below)
            }
            if (saved != null) {
                // Outside the try above: a failed write says nothing about the file that was just read.
                persistOrRetryLater(saved)
                return saved
            }
            // Unreadable or unsupported state: keep it aside instead of silently overwriting the
            // user's only copy with defaults.
            try {
                val quarantine = File(storageFile.parentFile, "${storageFile.name}.unreadable-${clockMs()}")
                storageFile.renameTo(quarantine)
            } catch (_: Exception) {
                // Best effort only
            }
        }
        val initial = createDefaultState()
        persistOrRetryLater(initial)
        return initial
    }

    private fun normalizeColdBootRuntimeFlags(root: JSONObject) {
        val now = clockMs()
        val accounts = root.optJSONObject("accounts") ?: JSONObject().also { root.put("accounts", it) }
        val safety = root.optJSONObject("safety") ?: createDefaultState().getJSONObject("safety").also {
            root.put("safety", it)
        }

        safety.put("unfollowTimestamps", pruneTimestamps(safety.optJSONArray("unfollowTimestamps"), now))
        safety.put("followTimestamps", pruneTimestamps(safety.optJSONArray("followTimestamps"), now))

        val scraper = root.optJSONObject("scraper") ?: createDefaultScraperState(accounts.length())
        val scrollState = scraper.optString("scrollState", "idle")
        if (scrollState == "scanning" || scrollState == "reading_pause") {
            scraper.put("scrollState", "idle")
            scraper.put("statusText", "Ready to scan your Instagram Following modal.")
        }
        scraper.put("extractedCount", accounts.length())
        root.put("scraper", scraper)

        val emergencyReason = safety.optString("emergencyStopReason", "").trim()
        val runner = root.optJSONObject("runner") ?: createDefaultRunnerState()
        if (emergencyReason.isNotEmpty()) {
            runner.put("state", "circuit_tripped")
            runner.put("countdownSec", 0)
            runner.put("statusText", emergencyReason)
        } else {
            val rState = runner.optString("state", "idle")
            if (rState != "idle") {
                runner.put("state", "idle")
                runner.put("countdownSec", 0)
                runner.remove("currentTarget")
                runner.put("statusText", "Idle — queue accounts to start safe auto-unfollow.")
            }
        }
        root.put("runner", runner)
    }

    /**
     * Writes deferred live-progress changes to disk, if any. Never throws: a failed write leaves
     * the state dirty so the next flush retries.
     */
    fun flushIfDirty(): Boolean = lock.withLock {
        if (!dirty) return@withLock false
        persistOrRetryLater(stateObj)
    }

    /**
     * Disk full / IO error: keeps the in-memory state and retries on the next flush instead of
     * crashing the UI thread. Returns whether the state was written.
     */
    private fun persistOrRetryLater(root: JSONObject): Boolean {
        return try {
            persistUnlocked(root)
            true
        } catch (_: Exception) {
            dirty = true
            false
        }
    }

    private fun persistUnlocked(root: JSONObject) {
        dirty = false
        storageFile.parentFile?.mkdirs()
        val tmpFile = File(storageFile.parentFile, "${storageFile.name}.tmp")
        val bytes = root.toString().toByteArray(StandardCharsets.UTF_8)
        FileOutputStream(tmpFile).use { fos ->
            fos.write(bytes)
            fos.fd.sync()
        }
        try {
            Files.move(
                tmpFile.toPath(),
                storageFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: Exception) {
            Files.move(
                tmpFile.toPath(),
                storageFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    private fun cloneJson(obj: JSONObject): JSONObject = JSONObject(obj.toString())

    private fun pruneTimestamps(arr: JSONArray?, now: Long): JSONArray {
        if (arr == null) return JSONArray()
        val cutoff = now - ROLLING_24H_MS
        val valid = ArrayList<Long>(arr.length())
        for (i in 0 until arr.length()) {
            val ts = arr.optDouble(i, Double.NaN)
            if (!ts.isNaN() && ts.isFinite()) {
                val tsLong = ts.toLong()
                // A future timestamp means the clock moved backwards (or a backup came from a device
                // with a fast clock). Clamp it to now: dropping it forgot real actions and loosened the
                // caps (and diverged from the extension's limiter).
                if (tsLong > cutoff) {
                    valid.add(if (tsLong > now) now else tsLong)
                }
            }
        }
        valid.sort()
        val out = JSONArray()
        for (ts in valid) {
            out.put(ts)
        }
        return out
    }

    private fun appendAndPruneTimestamp(arr: JSONArray?, now: Long): JSONArray {
        val copy = JSONArray()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                copy.put(arr.opt(i))
            }
        }
        copy.put(now)
        return pruneTimestamps(copy, now)
    }

    fun getStateJson(): String = lock.withLock {
        stateObj.toString()
    }

    fun getCurrentTheme(): String = lock.withLock {
        stateObj.optString("theme", "dark")
    }

    fun isAutomationActive(): Boolean = lock.withLock {
        val scrollState = stateObj.optJSONObject("scraper")?.optString("scrollState", "idle") ?: "idle"
        val runnerState = stateObj.optJSONObject("runner")?.optString("state", "idle") ?: "idle"
        scrollState == "scanning" ||
            scrollState == "reading_pause" ||
            runnerState == "running" ||
            runnerState == "micro_break" ||
            runnerState == "cooldown_paused"
    }

    fun pruneExpiredTimestamps(): DispatchOutcome = lock.withLock {
        val now = clockMs()
        val safety = stateObj.getJSONObject("safety")
        val oldUnf = safety.optJSONArray("unfollowTimestamps") ?: JSONArray()
        val oldFol = safety.optJSONArray("followTimestamps") ?: JSONArray()
        val nextUnf = pruneTimestamps(oldUnf, now)
        val nextFol = pruneTimestamps(oldFol, now)

        // Compare contents, not just lengths: clamping a future timestamp changes a value in place.
        val changed = nextUnf.toString() != oldUnf.toString() || nextFol.toString() != oldFol.toString()
        if (changed) {
            safety.put("unfollowTimestamps", nextUnf)
            safety.put("followTimestamps", nextFol)
            persistOrRetryLater(stateObj)
        }
        val snap = stateObj.toString()
        DispatchOutcome(
            responseJson = JSONObject().put("ok", true).put("state", JSONObject(snap)).toString(),
            stateChanged = changed,
            updatedStateJson = if (changed) snap else null,
        )
    }

    /**
     * The Instagram page hosting the content script went away (navigated off Instagram, failed to
     * load, renderer crashed) without reporting a final state. Marks an active scan / run as
     * resumable "paused" instead of leaving it stuck on "running".
     */
    fun pauseAutomationAfterContentLoss(reason: String): DispatchOutcome = lock.withLock {
        val scraper = stateObj.optJSONObject("scraper")
        val runner = stateObj.optJSONObject("runner")
        var changed = false

        if (scraper != null) {
            val scrollState = scraper.optString("scrollState", "idle")
            if (scrollState == "scanning" || scrollState == "reading_pause") {
                scraper.put("scrollState", "paused")
                scraper.put("statusText", reason)
                changed = true
            }
        }
        if (runner != null) {
            val runnerState = runner.optString("state", "idle")
            if (runnerState == "running" || runnerState == "micro_break" || runnerState == "cooldown_paused") {
                runner.put("state", "paused")
                runner.put("countdownSec", 0)
                runner.put("statusText", reason)
                changed = true
            }
        }

        if (changed) {
            persistOrRetryLater(stateObj)
        }
        val snap = stateObj.toString()
        DispatchOutcome(
            responseJson = "{\"ok\":true,\"state\":$snap}",
            stateChanged = changed,
            updatedStateJson = if (changed) snap else null,
        )
    }

    fun stopAllAutomationForSessionSwitch(): DispatchOutcome = lock.withLock {
        val scraper = stateObj.optJSONObject("scraper")
        val runner = stateObj.optJSONObject("runner")
        var changed = false

        if (scraper != null) {
            val scrollState = scraper.optString("scrollState", "idle")
            if (scrollState != "idle") {
                scraper.put("scrollState", "idle")
                scraper.put("statusText", "Ready to scan your Instagram Following modal.")
                changed = true
            }
        }

        if (runner != null) {
            val runnerState = runner.optString("state", "idle")
            if (runnerState != "idle" && runnerState != "circuit_tripped") {
                runner.put("state", "idle")
                runner.remove("currentTarget")
                runner.put("countdownSec", 0)
                runner.put("statusText", "Idle — queue accounts to start safe auto-unfollow.")
                changed = true
            }
        }

        if (changed) {
            persistOrRetryLater(stateObj)
        }
        val snap = stateObj.toString()
        DispatchOutcome(
            responseJson = JSONObject().put("ok", true).put("state", JSONObject(snap)).toString(),
            stateChanged = changed,
            updatedStateJson = if (changed) snap else null,
            stopAllContentAutomation = true,
        )
    }

    fun dispatchPanelMessage(rawMessageJson: String): DispatchOutcome {
        return dispatchInternal(rawMessageJson, fromContentScript = false)
    }

    fun dispatchContentMessage(rawMessageJson: String): DispatchOutcome {
        return dispatchInternal(rawMessageJson, fromContentScript = true)
    }

    private fun errorOutcome(message: String, includeState: Boolean = true): DispatchOutcome {
        val resp = JSONObject().put("ok", false).put("error", message)
        if (includeState) {
            resp.put("state", cloneJson(stateObj))
        }
        return DispatchOutcome(responseJson = resp.toString(), stateChanged = false)
    }

    private fun okOutcome(
        changed: Boolean,
        updatedTheme: String? = null,
        importedCount: Int? = null,
        controlCommand: Pair<String, String>? = null,
        navigateProfileUrl: Pair<String, Boolean>? = null,
        stopAllContentAutomation: Boolean = false,
        persistNow: Boolean = true,
    ): DispatchOutcome {
        if (changed) {
            if (persistNow) {
                persistOrRetryLater(stateObj)
            } else {
                dirty = true
            }
        }
        val stateSnapshotStr = stateObj.toString()
        // Build the response by concatenation: the snapshot is already valid JSON, re-parsing it
        // into a JSONObject just to serialize it again doubled the per-message cost.
        val responseJson = buildString(stateSnapshotStr.length + 48) {
            append("{\"ok\":true")
            if (importedCount != null) {
                append(",\"importedCount\":").append(importedCount)
            }
            append(",\"state\":").append(stateSnapshotStr).append('}')
        }
        return DispatchOutcome(
            responseJson = responseJson,
            stateChanged = changed,
            updatedStateJson = if (changed) stateSnapshotStr else null,
            updatedTheme = updatedTheme,
            controlCommand = controlCommand,
            navigateProfileUrl = navigateProfileUrl,
            stopAllContentAutomation = stopAllContentAutomation,
        )
    }

    private fun dispatchInternal(rawMessageJson: String, fromContentScript: Boolean): DispatchOutcome {
        val msg = try {
            JSONObject(rawMessageJson)
        } catch (_: Exception) {
            return DispatchOutcome(
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("error", "Malformed JSON message payload.")
                    .toString(),
            )
        }

        val type = msg.optString("type", "")
        if (type.isEmpty()) {
            return DispatchOutcome(
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("error", "Missing message type.")
                    .toString(),
            )
        }

        if (fromContentScript && !CONTENT_ALLOWED_MESSAGE_TYPES.contains(type)) {
            return DispatchOutcome(
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("error", "Message type \"$type\" is not permitted from content context.")
                    .toString(),
            )
        }

        return lock.withLock {
            val now = clockMs()
            val accounts = stateObj.getJSONObject("accounts")
            val safety = stateObj.getJSONObject("safety")
            val scraper = stateObj.getJSONObject("scraper")
            val runner = stateObj.getJSONObject("runner")

            when (type) {
                "GET_STATE" -> okOutcome(changed = false)

                "UPSERT_ACCOUNTS_BATCH" -> {
                    val arr = msg.optJSONArray("accounts") ?: JSONArray()
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val username = normalizeUsername(item.optString("username", ""))
                        if (username.isEmpty() || !USERNAME_REGEX.matches(username)) continue

                        val displayName = item.optString("displayName", "").trim()
                        val avatarUrl = item.optString("avatarUrl", "")
                        val isVerified = item.optBoolean("isVerified", false)

                        val existing = accounts.optJSONObject(username)
                        if (existing != null) {
                            if (displayName.isNotEmpty()) {
                                existing.put("displayName", displayName)
                            }
                            if (avatarUrl.isNotEmpty()) {
                                existing.put("avatarUrl", avatarUrl)
                            }
                            existing.put("isVerified", isVerified)
                        } else {
                            val record = JSONObject().apply {
                                put("username", username)
                                put("displayName", displayName.ifEmpty { username })
                                put("avatarUrl", avatarUrl)
                                put("profileUrl", buildProfileUrl(username))
                                put("isVerified", isVerified)
                                put("status", "following")
                                put("intent", "migrate")
                                put("extractedAt", now)
                            }
                            accounts.put(username, record)
                        }
                    }
                    scraper.put("extractedCount", accounts.length())
                    okOutcome(changed = true)
                }

                "SET_INTENT_BULK" -> {
                    val intent = msg.optString("intent", "")
                    if (!VALID_INTENTS.contains(intent)) {
                        return@withLock errorOutcome("Invalid account intent \"$intent\".")
                    }
                    val names = msg.optJSONArray("usernames") ?: JSONArray()
                    for (i in 0 until names.length()) {
                        val rec = accounts.optJSONObject(normalizeUsername(names.optString(i, ""))) ?: continue
                        rec.put("intent", intent)
                        val curStatus = rec.optString("status", "")
                        if (curStatus == "unfollowed_migrate" && intent == "drop") {
                            rec.put("status", "unfollowed_dropped")
                        } else if (curStatus == "unfollowed_dropped" && intent == "migrate") {
                            rec.put("status", "unfollowed_migrate")
                        }
                    }
                    okOutcome(changed = true)
                }

                "QUEUE_ACCOUNTS_BULK" -> {
                    val names = msg.optJSONArray("usernames") ?: JSONArray()
                    for (i in 0 until names.length()) {
                        val rec = accounts.optJSONObject(normalizeUsername(names.optString(i, ""))) ?: continue
                        if (rec.optString("status") == "following") {
                            rec.put("status", "queued_unfollow")
                        }
                    }
                    okOutcome(changed = true)
                }

                "UNQUEUE_ACCOUNTS_BULK" -> {
                    val names = msg.optJSONArray("usernames") ?: JSONArray()
                    for (i in 0 until names.length()) {
                        val rec = accounts.optJSONObject(normalizeUsername(names.optString(i, ""))) ?: continue
                        if (rec.optString("status") == "queued_unfollow") {
                            rec.put("status", "following")
                        }
                    }
                    okOutcome(changed = true)
                }

                "SET_ACCOUNT_STATUS" -> {
                    val username = normalizeUsername(msg.optString("username", ""))
                    val nextStatus = msg.optString("status", "")
                    val recordTs = msg.optBoolean("recordTimestamp", false)
                    if (!VALID_STATUSES.contains(nextStatus)) {
                        return@withLock errorOutcome("Invalid status \"$nextStatus\".")
                    }
                    val rec = accounts.optJSONObject(username)
                        ?: return@withLock errorOutcome("Account @$username not found.")

                    val prevStatus = rec.optString("status", "")
                    val wasMigrated = prevStatus == "migrated_following" || prevStatus == "migrated_requested"
                    val isMigrated = nextStatus == "migrated_following" || nextStatus == "migrated_requested"
                    if (wasMigrated && !isMigrated && rec.has("migratedAt")) {
                        // Undoing a "Done/Followed" mark gives back the warm-up slot it consumed, so
                        // toggling Done on/off no longer inflates the follow gauge.
                        val undoneTs = rec.optLong("migratedAt", Long.MIN_VALUE)
                        val current = safety.optJSONArray("followTimestamps") ?: JSONArray()
                        val kept = JSONArray()
                        var removed = false
                        for (i in 0 until current.length()) {
                            if (!removed && current.optLong(i, Long.MAX_VALUE) == undoneTs) {
                                removed = true
                                continue
                            }
                            kept.put(current.opt(i))
                        }
                        safety.put("followTimestamps", kept)
                    }

                    rec.put("status", nextStatus)
                    when (nextStatus) {
                        "unfollowed_migrate" -> {
                            rec.put("intent", "migrate")
                            if (!rec.has("unfollowedAt")) rec.put("unfollowedAt", now)
                            rec.remove("migratedAt")
                            if (recordTs) {
                                safety.put(
                                    "unfollowTimestamps",
                                    appendAndPruneTimestamp(safety.optJSONArray("unfollowTimestamps"), now),
                                )
                            }
                        }
                        "unfollowed_dropped" -> {
                            rec.put("intent", "drop")
                            if (!rec.has("unfollowedAt")) rec.put("unfollowedAt", now)
                            rec.remove("migratedAt")
                            if (recordTs) {
                                safety.put(
                                    "unfollowTimestamps",
                                    appendAndPruneTimestamp(safety.optJSONArray("unfollowTimestamps"), now),
                                )
                            }
                        }
                        "migrated_following", "migrated_requested" -> {
                            rec.put("intent", "migrate")
                            rec.put("migratedAt", now)
                            if (recordTs) {
                                safety.put(
                                    "followTimestamps",
                                    appendAndPruneTimestamp(safety.optJSONArray("followTimestamps"), now),
                                )
                            }
                        }
                        "following" -> {
                            rec.remove("unfollowedAt")
                            rec.remove("migratedAt")
                        }
                    }
                    okOutcome(changed = true)
                }

                "PASSIVE_UNFOLLOW_DETECTED", "AUTO_UNFOLLOW_COMMITTED" -> {
                    val username = normalizeUsername(msg.optString("username", ""))
                    if (username.isEmpty() || !USERNAME_REGEX.matches(username)) {
                        return@withLock errorOutcome("Missing username for unfollow event.")
                    }
                    val existing = accounts.optJSONObject(username)
                    if (existing != null) {
                        val nextStatus = if (existing.optString("intent", "migrate") == "migrate") {
                            "unfollowed_migrate"
                        } else {
                            "unfollowed_dropped"
                        }
                        existing.put("status", nextStatus)
                        existing.put("unfollowedAt", now)
                    } else {
                        accounts.put(
                            username,
                            JSONObject().apply {
                                put("username", username)
                                put("displayName", username)
                                put("avatarUrl", "")
                                put("profileUrl", buildProfileUrl(username))
                                put("isVerified", false)
                                put("status", "unfollowed_dropped")
                                put("intent", "drop")
                                put("extractedAt", now)
                                put("unfollowedAt", now)
                            },
                        )
                    }
                    safety.put(
                        "unfollowTimestamps",
                        appendAndPruneTimestamp(safety.optJSONArray("unfollowTimestamps"), now),
                    )
                    scraper.put("extractedCount", accounts.length())
                    okOutcome(changed = true)
                }

                "PASSIVE_FOLLOW_DETECTED" -> {
                    val username = normalizeUsername(msg.optString("username", ""))
                    if (username.isEmpty() || !USERNAME_REGEX.matches(username)) {
                        return@withLock errorOutcome("Missing username for follow event.")
                    }
                    val requested = msg.optBoolean("requested", false)
                    val nextStatus = if (requested) "migrated_requested" else "migrated_following"
                    val existing = accounts.optJSONObject(username)
                    if (existing != null) {
                        existing.put("status", nextStatus)
                        existing.put("intent", "migrate")
                        existing.put("migratedAt", now)
                    } else {
                        accounts.put(
                            username,
                            JSONObject().apply {
                                put("username", username)
                                put("displayName", username)
                                put("avatarUrl", "")
                                put("profileUrl", buildProfileUrl(username))
                                put("isVerified", false)
                                put("status", nextStatus)
                                put("intent", "migrate")
                                put("extractedAt", now)
                                put("migratedAt", now)
                            },
                        )
                    }
                    safety.put(
                        "followTimestamps",
                        appendAndPruneTimestamp(safety.optJSONArray("followTimestamps"), now),
                    )
                    scraper.put("extractedCount", accounts.length())
                    okOutcome(changed = true)
                }

                "SET_ACCOUNT_MODE" -> {
                    val mode = msg.optString("mode", "")
                    if (!VALID_MODES.contains(mode)) {
                        return@withLock errorOutcome("Invalid account mode \"$mode\".")
                    }
                    safety.put("accountMode", mode)
                    okOutcome(changed = true)
                }

                "SET_THEME" -> {
                    val theme = msg.optString("theme", "")
                    if (!VALID_THEMES.contains(theme)) {
                        return@withLock errorOutcome("Invalid theme \"$theme\".")
                    }
                    stateObj.put("theme", theme)
                    okOutcome(changed = true, updatedTheme = theme)
                }

                "SET_INCLUDE_FOLLOWING_MIGRATE" -> {
                    stateObj.put("includeFollowingInMigrate", msg.optBoolean("include", false))
                    okOutcome(changed = true)
                }

                "UPDATE_SAFETY_LIMITS" -> {
                    val curLimits = safety.getJSONObject("limits")
                    val patchLimits = msg.optJSONObject("limits")
                    curLimits.put(
                        "old_prune",
                        sanitizeModeLimit(curLimits.getJSONObject("old_prune"), patchLimits?.optJSONObject("old_prune")),
                    )
                    curLimits.put(
                        "new_warmup",
                        sanitizeModeLimit(curLimits.getJSONObject("new_warmup"), patchLimits?.optJSONObject("new_warmup")),
                    )
                    safety.put(
                        "automationConfig",
                        sanitizeAutomationConfig(
                            safety.getJSONObject("automationConfig"),
                            msg.optJSONObject("automationConfig"),
                        ),
                    )
                    okOutcome(changed = true)
                }

                "TRIP_CIRCUIT_BREAKER" -> {
                    val reason = msg.optString("reason", "Emergency circuit breaker triggered.").trim()
                        .ifEmpty { "Emergency circuit breaker triggered." }
                    safety.put("emergencyStopReason", reason)
                    runner.put("state", "circuit_tripped")
                    runner.put("countdownSec", 0)
                    runner.put("statusText", reason)

                    val curScroll = scraper.optString("scrollState", "idle")
                    if (curScroll == "scanning" || curScroll == "reading_pause") {
                        scraper.put("scrollState", "paused")
                        scraper.put("statusText", "Paused due to emergency circuit breaker.")
                    }
                    okOutcome(changed = true, stopAllContentAutomation = true)
                }

                "CLEAR_CIRCUIT_BREAKER" -> {
                    safety.remove("emergencyStopReason")
                    if (runner.optString("state") == "circuit_tripped") {
                        val prevSession = runner.optInt("sessionUnfollowedCount", 0)
                        val resetRunner = createDefaultRunnerState()
                        resetRunner.put("sessionUnfollowedCount", prevSession)
                        stateObj.put("runner", resetRunner)
                    }
                    okOutcome(changed = true)
                }

                "SCRAPER_COMMAND" -> {
                    val action = msg.optString("action", "")
                    if (!VALID_CONTROL_ACTIONS.contains(action)) {
                        return@withLock errorOutcome("Invalid scraper action \"$action\".")
                    }
                    if ((action == "start" || action == "resume") && safety.optString("emergencyStopReason", "").isNotBlank()) {
                        return@withLock errorOutcome(
                            "Emergency circuit breaker is active. Acknowledge and clear the lock first.",
                        )
                    }
                    if (action == "stop") {
                        scraper.put("scrollState", "idle")
                        scraper.put("statusText", "Stopped.")
                        return@withLock okOutcome(
                            changed = true,
                            controlCommand = "CONTENT_SCRAPER_CONTROL" to "stop",
                        )
                    }
                    if (action == "pause") {
                        val curScroll = scraper.optString("scrollState", "idle")
                        val pausedChanged = if (curScroll == "scanning" || curScroll == "reading_pause") {
                            scraper.put("scrollState", "paused")
                            scraper.put("statusText", "Paused. Tap Resume to continue scanning.")
                            true
                        } else {
                            false
                        }
                        return@withLock okOutcome(
                            changed = pausedChanged,
                            controlCommand = "CONTENT_SCRAPER_CONTROL" to "pause",
                        )
                    }
                    okOutcome(
                        changed = false,
                        controlCommand = "CONTENT_SCRAPER_CONTROL" to action,
                    )
                }

                "SCRAPER_STATE_PATCH" -> {
                    val patch = msg.optJSONObject("patch") ?: JSONObject()
                    applyJsonPatch(scraper, patch)
                    okOutcome(changed = true, persistNow = false)
                }

                "RUNNER_COMMAND" -> {
                    val action = msg.optString("action", "")
                    if (!VALID_CONTROL_ACTIONS.contains(action)) {
                        return@withLock errorOutcome("Invalid runner action \"$action\".")
                    }
                    if ((action == "start" || action == "resume") && safety.optString("emergencyStopReason", "").isNotBlank()) {
                        return@withLock errorOutcome(
                            "Emergency circuit breaker is active. Acknowledge and clear the lock first.",
                        )
                    }
                    if (action == "stop") {
                        runner.put("state", "idle")
                        runner.remove("currentTarget")
                        runner.put("countdownSec", 0)
                        runner.put("statusText", "Stopped.")
                        return@withLock okOutcome(
                            changed = true,
                            controlCommand = "CONTENT_RUNNER_CONTROL" to "stop",
                        )
                    }
                    if (action == "pause") {
                        val curRunner = runner.optString("state", "idle")
                        val pausedChanged = if (
                            curRunner == "running" ||
                            curRunner == "micro_break" ||
                            curRunner == "cooldown_paused"
                        ) {
                            runner.put("state", "paused")
                            runner.put("countdownSec", 0)
                            runner.put("statusText", "Paused. Tap Resume when ready.")
                            true
                        } else {
                            false
                        }
                        return@withLock okOutcome(
                            changed = pausedChanged,
                            controlCommand = "CONTENT_RUNNER_CONTROL" to "pause",
                        )
                    }
                    okOutcome(
                        changed = false,
                        controlCommand = "CONTENT_RUNNER_CONTROL" to action,
                    )
                }

                "RUNNER_STATE_PATCH" -> {
                    val patch = msg.optJSONObject("patch") ?: JSONObject()
                    applyJsonPatch(runner, patch)
                    // Keep the runner latched as circuit_tripped while the breaker is active so a late
                    // "stopped"/"paused" patch from the content engine cannot hide the emergency stop.
                    val latchedReason = safety.optString("emergencyStopReason", "").trim()
                    if (latchedReason.isNotEmpty() && runner.optString("state", "") != "circuit_tripped") {
                        runner.put("state", "circuit_tripped")
                        runner.put("countdownSec", 0)
                        runner.put("statusText", latchedReason)
                        runner.remove("currentTarget")
                    }
                    if (runner.optString("state", "") == "idle") {
                        runner.remove("currentTarget")
                    }
                    okOutcome(changed = true, persistNow = false)
                }

                "OPEN_PROFILE_TAB" -> {
                    val username = normalizeUsername(msg.optString("username", ""))
                    if (username.isEmpty() || !USERNAME_REGEX.matches(username)) {
                        return@withLock errorOutcome("Invalid Instagram username.")
                    }
                    val background = msg.optBoolean("background", false)
                    stateObj.put("activeVisitedUsername", username)
                    okOutcome(
                        changed = true,
                        navigateProfileUrl = buildProfileUrl(username) to background,
                    )
                }

                "IMPORT_BACKUP" -> {
                    val mode = msg.optString("mode", "merge")
                    if (mode != "merge" && mode != "replace") {
                        return@withLock errorOutcome("Invalid import mode \"$mode\".")
                    }
                    val rawData = msg.opt("data")
                    val validated = validateAndNormalizeBackup(rawData, now)
                        ?: return@withLock errorOutcome("Invalid backup payload.")
                    if (!validated.first) {
                        return@withLock errorOutcome(validated.second as String)
                    }

                    val incoming = validated.second as JSONObject
                    val incomingAccounts = incoming.getJSONObject("accounts")
                    val importedCount = incomingAccounts.length()

                    val runnerState = runner.optString("state", "idle")
                    val scrollState = scraper.optString("scrollState", "idle")
                    if (runnerState == "running" || runnerState == "micro_break" || runnerState == "cooldown_paused" ||
                        scrollState == "scanning" || scrollState == "reading_pause"
                    ) {
                        return@withLock errorOutcome(
                            "Stop the running scan / Safe Auto-Unfollow before importing a backup.",
                        )
                    }

                    // Rolling rate-limit history describes what THIS Instagram account really did in the
                    // last 24h, so it is always unioned (even for Replace), and a latched emergency stop
                    // is never cleared by an import.
                    val incSafety = incoming.getJSONObject("safety")
                    val mergedUnfollowTs = mergeAndPruneTimestamps(
                        safety.optJSONArray("unfollowTimestamps"),
                        incSafety.optJSONArray("unfollowTimestamps"),
                        now,
                    )
                    val mergedFollowTs = mergeAndPruneTimestamps(
                        safety.optJSONArray("followTimestamps"),
                        incSafety.optJSONArray("followTimestamps"),
                        now,
                    )
                    val latchedReason = safety.optString("emergencyStopReason", "").trim()

                    if (mode == "replace") {
                        incSafety.put("unfollowTimestamps", mergedUnfollowTs)
                        incSafety.put("followTimestamps", mergedFollowTs)
                        if (latchedReason.isNotEmpty()) {
                            incSafety.put("emergencyStopReason", latchedReason)
                            incoming.put(
                                "runner",
                                createDefaultRunnerState().apply {
                                    put("state", "circuit_tripped")
                                    put("statusText", latchedReason)
                                },
                            )
                        }
                        stateObj = incoming
                        val nextTheme = stateObj.optString("theme", "dark")
                        return@withLock okOutcome(
                            changed = true,
                            updatedTheme = nextTheme,
                            importedCount = importedCount,
                            stopAllContentAutomation = true,
                        )
                    }

                    // Merge mode using STATUS_PROGRESSION_RANK
                    val incomingKeys = incomingAccounts.keys()
                    while (incomingKeys.hasNext()) {
                        val uKey = incomingKeys.next()
                        val incRec = incomingAccounts.getJSONObject(uKey)
                        val curRec = accounts.optJSONObject(uKey)
                        if (curRec == null) {
                            accounts.put(uKey, cloneJson(incRec))
                            continue
                        }

                        val curRank = STATUS_PROGRESSION_RANK[curRec.optString("status")] ?: 0
                        val incRank = STATUS_PROGRESSION_RANK[incRec.optString("status")] ?: 0
                        // Strictly further along wins; on a tie the CURRENT (local) record is kept so an
                        // old backup can't revert recent Migrate/Drop decisions.
                        val takeIncoming = incRank > curRank
                        val chosen = if (takeIncoming) incRec else curRec
                        val other = if (takeIncoming) curRec else incRec
                        val chosenStatus = chosen.optString("status")
                        val chosenIntent = chosen.optString("intent")

                        val merged = JSONObject().apply {
                            put("username", uKey)
                            put(
                                "displayName",
                                curRec.optString("displayName").ifEmpty { incRec.optString("displayName") },
                            )
                            put(
                                "avatarUrl",
                                curRec.optString("avatarUrl").ifEmpty { incRec.optString("avatarUrl") },
                            )
                            put("profileUrl", buildProfileUrl(uKey))
                            put("isVerified", incRec.optBoolean("isVerified") || curRec.optBoolean("isVerified"))
                            put("status", chosenStatus)
                            put("intent", chosenIntent)
                            put(
                                "extractedAt",
                                min(
                                    curRec.optLong("extractedAt", now),
                                    incRec.optLong("extractedAt", now),
                                ),
                            )
                            if (chosen.has("unfollowedAt")) {
                                put("unfollowedAt", chosen.getLong("unfollowedAt"))
                            } else if (other.has("unfollowedAt")) {
                                put("unfollowedAt", other.getLong("unfollowedAt"))
                            }
                            if (chosen.has("migratedAt")) {
                                put("migratedAt", chosen.getLong("migratedAt"))
                            } else if (other.has("migratedAt")) {
                                put("migratedAt", other.getLong("migratedAt"))
                            }
                        }
                        accounts.put(uKey, merged)
                    }

                    safety.put("unfollowTimestamps", mergedUnfollowTs)
                    safety.put("followTimestamps", mergedFollowTs)
                    stateObj.put("scraper", createDefaultScraperState(accounts.length()))
                    if (runner.optString("state", "idle") != "circuit_tripped") {
                        stateObj.put("runner", createDefaultRunnerState())
                    }

                    okOutcome(
                        changed = true,
                        importedCount = importedCount,
                        stopAllContentAutomation = true,
                    )
                }

                "RESET_ALL_DATA" -> {
                    val preservedTheme = stateObj.optString("theme", "dark")
                    val fresh = createDefaultState()
                    fresh.put("theme", preservedTheme)
                    // Like an import, a reset never clears a latched emergency stop.
                    val latchedReason = safety.optString("emergencyStopReason", "")
                    if (latchedReason.isNotBlank()) {
                        fresh.getJSONObject("safety").put("emergencyStopReason", latchedReason)
                        fresh.getJSONObject("runner")
                            .put("state", "circuit_tripped")
                            .put("statusText", latchedReason)
                    }
                    stateObj = fresh
                    okOutcome(changed = true, stopAllContentAutomation = true)
                }

                else -> errorOutcome("Unsupported message type \"$type\".")
            }
        }
    }

    private fun applyJsonPatch(target: JSONObject, patch: JSONObject) {
        val keys = patch.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = patch.opt(key)
            if (value == null || value === JSONObject.NULL) {
                target.remove(key)
            } else {
                target.put(key, value)
            }
        }
    }

    /**
     * Multiset union: each timestamp appears max(countA, countB) times. Re-importing a backup from
     * this same device doesn't double-count, while two distinct actions in the same millisecond are
     * both kept (a plain set collapsed them and under-counted the caps).
     */
    private fun mergeAndPruneTimestamps(a: JSONArray?, b: JSONArray?, now: Long): JSONArray {
        fun countsOf(arr: JSONArray?): LinkedHashMap<Long, Int> {
            val counts = LinkedHashMap<Long, Int>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val ts = arr.optLong(i, -1L)
                    if (ts > 0L) counts[ts] = (counts[ts] ?: 0) + 1
                }
            }
            return counts
        }
        val countsA = countsOf(a)
        val countsB = countsOf(b)
        val combined = JSONArray()
        for (ts in (countsA.keys + countsB.keys)) {
            val n = max(countsA[ts] ?: 0, countsB[ts] ?: 0)
            repeat(n) { combined.put(ts) }
        }
        return pruneTimestamps(combined, now)
    }

    private fun sanitizePositiveInt(raw: Any?, fallback: Int): Int {
        if (raw is Number) {
            val d = raw.toDouble()
            if (d.isFinite()) {
                return max(1, d.roundToInt())
            }
        }
        return fallback
    }

    private fun sanitizeModeLimit(current: JSONObject, patch: JSONObject?): JSONObject {
        val curHour = current.optInt("maxPerHour", 15)
        val curDay = current.optInt("maxPerDay", 80)
        if (patch == null) {
            return JSONObject().put("maxPerHour", curHour).put("maxPerDay", curDay)
        }
        val nextHour = sanitizePositiveInt(patch.opt("maxPerHour"), curHour)
        val nextDay = sanitizePositiveInt(patch.opt("maxPerDay"), curDay)
        return JSONObject().put("maxPerHour", nextHour).put("maxPerDay", nextDay)
    }

    private fun sanitizeAutomationConfig(current: JSONObject, patch: JSONObject?): JSONObject {
        val curMinDelay = current.optInt("minDelaySec", 28)
        val curMaxDelay = current.optInt("maxDelaySec", 58)
        val curBatch = current.optInt("batchSizeBeforeBreak", 12)
        val curBreakMin = current.optInt("breakMinMinutes", 5)
        val curBreakMax = current.optInt("breakMaxMinutes", 8)
        val curFallback = current.optBoolean("profileFallback", false)
        val curAutoResume = current.optBoolean("autoResumeAfterCooldown", true)

        if (patch == null) {
            return cloneJson(current)
        }

        val minDelay = sanitizePositiveInt(patch.opt("minDelaySec"), curMinDelay)
        val maxDelay = max(minDelay, sanitizePositiveInt(patch.opt("maxDelaySec"), curMaxDelay))
        val batch = sanitizePositiveInt(patch.opt("batchSizeBeforeBreak"), curBatch)
        val breakMin = sanitizePositiveInt(patch.opt("breakMinMinutes"), curBreakMin)
        val breakMax = max(breakMin, sanitizePositiveInt(patch.opt("breakMaxMinutes"), curBreakMax))
        val fallback = if (patch.has("profileFallback") && patch.opt("profileFallback") is Boolean) {
            patch.getBoolean("profileFallback")
        } else {
            curFallback
        }
        val autoResume = if (patch.has("autoResumeAfterCooldown") && patch.opt("autoResumeAfterCooldown") is Boolean) {
            patch.getBoolean("autoResumeAfterCooldown")
        } else {
            curAutoResume
        }

        return JSONObject().apply {
            put("minDelaySec", minDelay)
            put("maxDelaySec", maxDelay)
            put("batchSizeBeforeBreak", batch)
            put("breakMinMinutes", breakMin)
            put("breakMaxMinutes", breakMax)
            put("profileFallback", fallback)
            put("autoResumeAfterCooldown", autoResume)
        }
    }

    private fun validateAndNormalizeBackup(rawData: Any?, now: Long): Pair<Boolean, Any>? {
        if (rawData == null || rawData === JSONObject.NULL) {
            return false to "Backup input is empty."
        }
        val parsedObj: JSONObject = when (rawData) {
            is JSONObject -> rawData
            is String -> {
                val trimmed = rawData.trim()
                if (trimmed.isEmpty()) return false to "Backup input is empty."
                try {
                    JSONObject(trimmed)
                } catch (_: Exception) {
                    return false to "Invalid JSON syntax in backup payload."
                }
            }
            else -> return false to "Backup root must be a JSON object."
        }

        val candidate = if (parsedObj.optJSONObject("state") != null && parsedObj.optJSONObject("accounts") == null) {
            parsedObj.getJSONObject("state")
        } else {
            parsedObj
        }

        if (candidate.has("schemaVersion") && candidate.opt("schemaVersion") !== JSONObject.NULL) {
            val sv = candidate.opt("schemaVersion")
            if (sv !is Number || sv.toDouble() != 1.0) {
                return false to "Unsupported schemaVersion \"$sv\" (expected 1)."
            }
        }

        val rawAccounts = candidate.optJSONObject("accounts")
            ?: return false to "Backup is missing a valid \"accounts\" object."

        val normalizedAccounts = JSONObject()
        val accKeys = rawAccounts.keys()
        while (accKeys.hasNext()) {
            val key = accKeys.next()
            val rawRec = rawAccounts.optJSONObject(key)
                ?: return false to "Account entry \"$key\" must be an object."

            val rawUsername = if (rawRec.has("username") && rawRec.opt("username") is String) {
                rawRec.getString("username")
            } else {
                key
            }
            val username = normalizeUsername(rawUsername)
            if (username.isEmpty() || !USERNAME_REGEX.matches(username)) {
                return false to "Account entry \"$key\" has an invalid Instagram username."
            }

            val status = rawRec.optString("status", "")
            if (!VALID_STATUSES.contains(status)) {
                return false to "Account \"@$username\" has an invalid status \"$status\"."
            }

            val intent = if (rawRec.has("intent") && rawRec.opt("intent") !== JSONObject.NULL) {
                rawRec.optString("intent", "")
            } else {
                "migrate"
            }
            if (!VALID_INTENTS.contains(intent)) {
                return false to "Account \"@$username\" has an invalid intent \"$intent\"."
            }

            val displayName = rawRec.optString("displayName", "").trim().ifEmpty { username }
            val avatarUrl = if (rawRec.opt("avatarUrl") is String) rawRec.getString("avatarUrl") else ""
            // Always rebuilt from the validated username (any imported "profileUrl" is ignored): an
            // imported backup must never be able to point profile navigation at a non-Instagram URL.
            val profileUrl = buildProfileUrl(username)
            val isVerified = rawRec.optBoolean("isVerified", false)

            val extractedAt = if (rawRec.has("extractedAt") && rawRec.opt("extractedAt") is Number) {
                val ts = (rawRec.get("extractedAt") as Number).toDouble()
                if (!ts.isFinite() || ts < 0) {
                    return false to "Account \"@$username\" has an invalid extractedAt value."
                }
                if (ts > 0) ts.toLong() else now
            } else {
                now
            }

            val normRec = JSONObject().apply {
                put("username", username)
                put("displayName", displayName)
                put("avatarUrl", avatarUrl)
                put("profileUrl", profileUrl)
                put("isVerified", isVerified)
                put("status", status)
                put("intent", intent)
                put("extractedAt", extractedAt)
            }

            if (rawRec.has("unfollowedAt") && rawRec.opt("unfollowedAt") !== JSONObject.NULL) {
                val uVal = rawRec.opt("unfollowedAt")
                if (uVal !is Number || !uVal.toDouble().isFinite() || uVal.toDouble() < 0) {
                    return false to "Account \"@$username\" has an invalid unfollowedAt timestamp."
                }
                normRec.put("unfollowedAt", uVal.toLong())
            }

            if (rawRec.has("migratedAt") && rawRec.opt("migratedAt") !== JSONObject.NULL) {
                val mVal = rawRec.opt("migratedAt")
                if (mVal !is Number || !mVal.toDouble().isFinite() || mVal.toDouble() < 0) {
                    return false to "Account \"@$username\" has an invalid migratedAt timestamp."
                }
                normRec.put("migratedAt", mVal.toLong())
            }

            normalizedAccounts.put(username, normRec)
        }

        val defaultState = createDefaultState()
        val normSafety = defaultState.getJSONObject("safety")
        val rawSafety = candidate.optJSONObject("safety")
        if (rawSafety != null) {
            val mode = rawSafety.optString("accountMode", "old_prune")
            if (!VALID_MODES.contains(mode)) {
                return false to "Invalid safety.accountMode (expected old_prune or new_warmup)."
            }
            normSafety.put("accountMode", mode)
            normSafety.put("unfollowTimestamps", pruneTimestamps(rawSafety.optJSONArray("unfollowTimestamps"), now))
            normSafety.put("followTimestamps", pruneTimestamps(rawSafety.optJSONArray("followTimestamps"), now))

            val rawLimits = rawSafety.optJSONObject("limits")
            if (rawLimits != null) {
                val normLimits = normSafety.getJSONObject("limits")
                normLimits.put(
                    "old_prune",
                    sanitizeModeLimit(normLimits.getJSONObject("old_prune"), rawLimits.optJSONObject("old_prune")),
                )
                normLimits.put(
                    "new_warmup",
                    sanitizeModeLimit(normLimits.getJSONObject("new_warmup"), rawLimits.optJSONObject("new_warmup")),
                )
            }

            val rawAuto = rawSafety.optJSONObject("automationConfig")
            if (rawAuto != null) {
                normSafety.put(
                    "automationConfig",
                    sanitizeAutomationConfig(normSafety.getJSONObject("automationConfig"), rawAuto),
                )
            }

            val stopReason = rawSafety.optString("emergencyStopReason", "").trim()
            if (stopReason.isNotEmpty()) {
                normSafety.put("emergencyStopReason", stopReason)
            }
        }

        val theme = candidate.optString("theme", "dark")
        if (!VALID_THEMES.contains(theme)) {
            return false to "Invalid theme in backup (expected \"dark\" or \"light\")."
        }

        val includeFollowing = candidate.optBoolean("includeFollowingInMigrate", false)
        val activeVisited = normalizeUsername(candidate.optString("activeVisitedUsername", ""))

        val normalizedState = JSONObject().apply {
            put("schemaVersion", 1)
            put("theme", theme)
            if (activeVisited.isNotEmpty()) {
                put("activeVisitedUsername", activeVisited)
            }
            put("includeFollowingInMigrate", includeFollowing)
            put("accounts", normalizedAccounts)
            put("safety", normSafety)
            put("scraper", createDefaultScraperState(normalizedAccounts.length()))
            val runnerState = createDefaultRunnerState()
            if (normSafety.has("emergencyStopReason")) {
                runnerState.put("state", "circuit_tripped")
                runnerState.put("statusText", normSafety.getString("emergencyStopReason"))
            }
            put("runner", runnerState)
        }

        return true to normalizedState
    }
}
