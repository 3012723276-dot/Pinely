package dev.yuxinqiao.kumone.data.soda

import dev.yuxinqiao.kumone.data.RunLog
import dev.yuxinqiao.kumone.data.Track
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/**
 * Play reporting back to Soda, three channels (iOS Beta35 shape):
 *
 * 1. Recently played: POST /luna/me/recently-played `{track_ids:[id]}`
 *    at play start, PC identity, verified by native readback with a
 *    bounded-retry outbox. This is history, NOT play count/duration.
 * 2. Listening duration: applog events (audio_play at start;
 *    audio_over + audio_finish + player_metrics with played ms at
 *    finish). Identity rides in the envelope (user_id + PC device_id).
 * 3. Play count: POST /luna/pc/action `{actions:[{action_type:"play"}]}`.
 *    The official client signs this and Pinely has no PC signer; the
 *    endpoint answers 200 even anonymously, so a 200 here only means
 *    SENT, never counted — pc/action 计数未证实，是否计入时长/次数以
 *    汽水音乐 App 为准.
 *
 * All functions block on network and swallow failures (reporting must
 * never break playback); call on an IO dispatcher.
 */
internal class SodaReporter(
    private val store: SodaSessionStore,
    private val http: SodaHttp,
) {
    private data class OutboxEntry(
        val id: String,
        /** Owning account slot id: entries only ever flush with
         *  that account's own cookie. */
        val accountId: String,
        val trackId: String,
        val seconds: Int,
        var attempts: Int = 0,
    )

    /** Account snapshot captured at play start (id + cookie), so
     *  finish reporting belongs to the account that started the
     *  song even after a mid-song switch. */
    private data class Snapshot(val accountId: String, val cookie: String)

    private val startSnapshots =
        LinkedHashMap<String, Snapshot>()

    /**
     * One serial lane for start legs and finish: bare parallel
     * threads let finish overtake start (audio_over before
     * audio_play, recently-played writes out of order).
     */
    private val lane = java.util.concurrent.Executors
        .newSingleThreadExecutor { runnable ->
            Thread(runnable, "soda-reporter").apply { isDaemon = true }
        }

    private fun captureSnapshot(): Snapshot? =
        store.activeAccount()?.let { Snapshot(it.id, it.cookie) }

    private val lock = Any()
    private val flushing = java.util.concurrent.atomic.AtomicBoolean(false)
    /** accountId|trackId -> verified-landing time (not just last). */
    private val lastReports = LinkedHashMap<String, Long>()
    private var cachedUserId: Pair<String, String>? = null // accountId -> userId

    fun reportPlayStart(track: Track) {
        if (track.id.isEmpty()) return
        val snapshot = captureSnapshot() ?: return
        synchronized(lock) {
            startSnapshots[track.id] = snapshot
            while (startSnapshots.size > 50) {
                startSnapshots.remove(startSnapshots.keys.first())
            }
        }
        // Three legs in order on the serial lane, all carrying the
        // start snapshot; finish queues behind them.
        lane.execute {
            runCatching { enqueue(track.id, seconds = 0, snapshot) }
            runCatching {
                sendApplog(
                    events = listOf(
                        applogEvent("audio_play", track.id, JSONObject()),
                    ),
                    isPlaying = true,
                    snapshot = snapshot,
                )
            }
            runCatching { reportPlayAction(track.id, snapshot) }
        }
    }

    fun reportPlayFinish(track: Track, seconds: Int, finished: Boolean = true) {
        if (track.id.isEmpty()) return
        val snapshot = synchronized(lock) {
            startSnapshots.remove(track.id)
        } ?: captureSnapshot() ?: return
        lane.execute { reportPlayFinishLocked(track, seconds, finished, snapshot) }
    }

    private fun reportPlayFinishLocked(
        track: Track,
        seconds: Int,
        finished: Boolean,
        snapshot: Snapshot,
    ) {
        if (seconds < 5) {
            // Still flush the start write so it does not strand.
            flushOutbox()
            return
        }
        val playedMs = seconds * 1000L
        val totalSeconds = track.durationMs / 1000.0
        val pct = if (totalSeconds > 0) {
            minOf(1.0, playedMs / (totalSeconds * 1000.0))
        } else {
            0.0
        }
        if (!finished) {
            // User skipped: only audio_over(next), never the finish
            // trio (iOS v0.1.9 — skipping no longer counts as finishing).
            sendApplog(
                events = listOf(
                    applogEvent(
                        "audio_over", track.id,
                        JSONObject()
                            .put("duration", playedMs)
                            .put("duration_pct", pct)
                            .put("audio_over_status", "next"),
                    ),
                ),
                isPlaying = false,
                snapshot = snapshot,
            )
        } else sendApplog(
            events = listOf(
                applogEvent(
                    "audio_over", track.id,
                    JSONObject()
                        .put("duration", playedMs)
                        .put("duration_pct", pct)
                        .put("audio_over_status", "finished"),
                ),
                applogEvent(
                    "audio_finish", track.id,
                    JSONObject()
                        .put("duration", playedMs)
                        .put("duration_pct", pct)
                        .put("audio_finish_status", "finished")
                        .put("foreground_dur", playedMs)
                        .put("background_dur", 0)
                        .put("is_lyrics_move", 0)
                        .put("is_progress_bar_move", 0),
                ),
                applogEvent(
                    "player_metrics", track.id,
                    JSONObject()
                        .put("type", "finish")
                        .put("engine_version", "v4")
                        .put("cost", playedMs)
                        .put("duration", totalSeconds)
                        .put("extra_data", ""),
                ),
            ),
            isPlaying = false,
            snapshot = snapshot,
        )
        // Recently-played: start already wrote this play; only backfill
        // when the start write never happened (e.g. resumed session).
        val recentStart = synchronized(lock) {
            val at = lastReports["${snapshot.accountId}|${track.id}"]
            at != null &&
                System.currentTimeMillis() - at < 3600_000L
        }
        if (recentStart) {
            flushOutbox()
        } else {
            enqueue(track.id, seconds, snapshot)
        }
    }

    // ---- applog (listening duration) ----

    /** One applog event; params travel as a JSON string. */
    private fun applogEvent(name: String, trackId: String, params: JSONObject): JSONObject {
        val merged = JSONObject()
            .put("group_type", "track")
            .put("group_id", trackId)
            .put("media_type", "track")
        val keys = params.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            merged.put(key, params.opt(key))
        }
        return JSONObject()
            .put("event", name)
            .put("params", merged.toString())
            .put("time", System.currentTimeMillis() / 1000)
    }

    /** Applog envelope carrying account + device identity. */
    private fun applogBody(
        deviceId: String,
        userId: String,
        isPlaying: Boolean,
        events: List<JSONObject>,
    ): JSONObject {
        val custom = JSONObject()
            .put("pc_channel", "official")
            .put("is_playing", if (isPlaying) 1 else 0)
            .put("background_type", "foreground")
        val loggedIn = userId.isNotEmpty()
        return JSONObject()
            .put("caller", "luna.desktop.client")
            .put(
                "user",
                JSONObject()
                    .put("user_unique_id", deviceId)
                    .put("user_type", 12)
                    .put("user_id", userId)
                    .put("user_is_auth", loggedIn)
                    .put("user_is_login", loggedIn)
                    .put("device_id", deviceId),
            )
            .put(
                "header",
                JSONObject()
                    .put("app_id", "386088")
                    .put("app_channel", "official")
                    .put("channel", "official")
                    .put("pc_channel", "official")
                    .put("app_version", SodaHttp.PC_CLIENT_VERSION)
                    .put("os_name", "windows")
                    .put("os_version", "Windows 10")
                    .put("ab_version", "")
                    .put("resolution", "")
                    .put("custom", custom.toString()),
            )
            .put("events", JSONArray(events))
    }

    private fun sendApplog(
        events: List<JSONObject>,
        isPlaying: Boolean,
        snapshot: Snapshot,
    ) {
        try {
            val deviceId = store.storedPcDevice()?.id ?: store.applogFallbackDeviceId()
            val userId = sodaUserId(snapshot)
            if (userId.isEmpty()) {
                RunLog.logThrottled(
                    RunLog.Level.WARN, "qishui", "applog-no-user-id",
                    "汽水 applog 无 user_id，听歌时长可能不计入",
                )
            }
            val body = applogBody(deviceId, userId, isPlaying, events)
            val payload = body.toString().toByteArray(Charsets.UTF_8)
            val stub = MessageDigest.getInstance("MD5").digest(payload)
                .joinToString("") { "%02X".format(it) }
            http.request(
                url = "https://mcs.zijieapi.com/v1/json",
                method = "POST",
                body = payload,
                contentType = "application/json",
                userAgent = null,
                attachCookie = false,
                extraHeaders = mapOf("X-SS-STUB" to stub),
                timeoutMs = 10_000,
            )
        } catch (_: Exception) {
            // Reporting failure is silent; playback already happened.
        }
    }

    /** Account user_id for applog identity, from pc/me, cached per account. */
    private fun sodaUserId(snapshot: Snapshot): String {
        synchronized(lock) {
            cachedUserId?.let {
                if (it.first == snapshot.accountId) return it.second
            }
        }
        val url = http.apiUrl("pc/me", SodaHttp.baseQuery())
        val userId = try {
            SodaParsers.parseUserId(
                http.get(url, explicitCookie = snapshot.cookie),
            ) ?: return ""
        } catch (_: Exception) {
            return ""
        }
        if (userId.isEmpty()) return ""
        synchronized(lock) {
            cachedUserId = snapshot.accountId to userId
        }
        return userId
    }

    // ---- pc/action (play count; sent, counting unproven) ----

    /** Play-count action body (official shape). */
    private fun playActionBody(trackId: String): JSONObject =
        JSONObject().put(
            "actions",
            JSONArray().put(
                JSONObject()
                    .put("action_type", "play")
                    .put("item_type", "track")
                    .put("item_id", trackId)
                    .put("scene_name", "")
                    .put("queue_type", "")
                    .put("sub_queue_type", "")
                    .put("is_collected", false)
                    .put("need_report_feed", false)
                    .put("feed_request_id", "")
                    .put("is_listen_video", false),
            ),
        )

    private fun reportPlayAction(trackId: String, snapshot: Snapshot) {
        if (trackId.isEmpty()) return
        try {
            // No signer: a 200 proves nothing (anonymous gets the same),
            // so this is "sent", never "counted". 红线: no third-party
            // signer is ever attached here.
            http.postJsonPc(
                "pc/action", playActionBody(trackId), snapshot.cookie,
            )
        } catch (_: Exception) {
            // Silent, as above.
        }
    }

    // ---- recently-played outbox ----

    /** Measured body shape is exactly `{track_ids:[id]}`. */
    private fun recentlyPlayedBody(trackId: String): JSONObject =
        JSONObject().put("track_ids", JSONArray().put(trackId))

    private fun enqueue(trackId: String, seconds: Int, snapshot: Snapshot) {
        if (trackId.isEmpty()) return
        synchronized(lock) {
            // Dedupe per account: the same track queued by two
            // accounts is two different plays.
            val entries = loadOutbox().filter {
                !(it.trackId == trackId &&
                    it.accountId == snapshot.accountId)
            }.toMutableList()
            entries += OutboxEntry(
                UUID.randomUUID().toString(),
                snapshot.accountId, trackId, seconds,
            )
            while (entries.size > 500) entries.removeAt(0)
            saveOutbox(entries)
        }
        flushOutbox()
    }

    /**
     * Sends queued recently-played writes and verifies each landed by
     * native readback (same PC identity). Entries drop after
     * [MAX_ATTEMPTS] failures instead of retrying forever.
     */
    fun flushOutbox() {
        // Single-flight: concurrent flushes used to double-write.
        if (!flushing.compareAndSet(false, true)) return
        try {
            // Loop so entries enqueued during a flush are not
            // stranded until the next report.
            var rounds = 0
            do {
                val before = synchronized(lock) { loadOutbox().map { it.id }.toSet() }
                flushOutboxLocked()
                val after = synchronized(lock) { loadOutbox() }
                rounds++
            } while (rounds < 3 && after.any { it.id !in before && it.attempts == 0 })
        } finally {
            flushing.set(false)
        }
    }

    private fun flushOutboxLocked() {
        val entries = synchronized(lock) { loadOutbox() }
        if (entries.isEmpty()) return
        val done = HashSet<String>()
        val bumped = HashMap<String, Int>()
        // Two phases: write everything first, then one readback
        // per account. The old per-account readback cache was
        // filled after the first write and reused for later
        // entries, whose tracks were not in that stale list yet.
        val written = mutableListOf<Pair<OutboxEntry, String>>()
        for (entry in entries) {
            // Owning slot deleted: keep queued, never send under
            // whichever account is active now.
            val cookie = store.account(entry.accountId)?.cookie
                ?: continue
            try {
                val data = http.postJsonPc(
                    "me/recently-played",
                    recentlyPlayedBody(entry.trackId), cookie,
                )
                val code = SodaParsers.statusCode(data)
                if (code != null && code != 0) {
                    bumped[entry.id] = entry.attempts + 1
                    continue
                }
                written += entry to cookie
            } catch (_: Exception) {
                bumped[entry.id] = entry.attempts + 1
            }
        }
        val readbackByAccount = HashMap<String, List<String>>()
        for ((entry, cookie) in written) {
            val readback = readbackByAccount.getOrPut(entry.accountId) {
                recentPlayedTrackIdsNative(cookie)
            }
            if (entry.trackId in readback) {
                done += entry.id
            } else {
                bumped[entry.id] = entry.attempts + 1
            }
        }
        if (done.isEmpty() && bumped.isEmpty()) return
        synchronized(lock) {
            // Only a readback-verified landing counts as reported.
            val now = System.currentTimeMillis()
            entries.filter { it.id in done }.forEach {
                lastReports["${it.accountId}|${it.trackId}"] = now
            }
            while (lastReports.size > 500) {
                lastReports.remove(lastReports.keys.first())
            }
            val remaining = loadOutbox()
                .filter { it.id !in done }
                .map { entry ->
                    bumped[entry.id]?.let { entry.copy(attempts = it) } ?: entry
                }
                .filter { it.attempts < MAX_ATTEMPTS }
            saveOutbox(remaining)
        }
    }

    private fun recentPlayedTrackIdsNative(cookie: String): List<String> {
        val url = http.apiUrl(
            "me/recently-played",
            http.pcClientQuery() + listOf("cursor" to "0", "count" to "100"),
        )
        return try {
            SodaParsers.parseRecentPlays(
                http.get(
                    url, SodaHttp.LUNA_PC_USER_AGENT,
                    explicitCookie = cookie,
                ),
            ).map { it.track.id }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun loadOutbox(): List<OutboxEntry> {
        val raw = store.loadOutboxJson() ?: return emptyList()
        val salvaged = dev.yuxinqiao.kumone.data.DurableStore
            .salvageJsonArray(raw)
        var dropped = salvaged.dropped
        var legacyDropped = 0
        val entries = salvaged.objects.mapNotNull { obj ->
            runCatching {
                val trackId = obj.optString("trackID")
                val accountId = obj.optString("accountID")
                if (trackId.isEmpty()) return@runCatching null
                if (accountId.isEmpty()) {
                    // Pre-account-scoping entry: owner unknowable,
                    // sending under the current account would be
                    // exactly the 串号 this fixes. Recently-played
                    // only, so drop it (raw backed up) not guess.
                    legacyDropped++
                    return@runCatching null
                }
                OutboxEntry(
                    id = obj.optString("id")
                        .ifEmpty { UUID.randomUUID().toString() },
                    accountId = accountId,
                    trackId = trackId,
                    seconds = obj.optInt("seconds", 0),
                    attempts = obj.optInt("attempts", 0),
                )
            }.getOrNull().also { if (it == null) dropped++ }
        }
        if (salvaged.corrupt || dropped > 0) {
            store.backupCorruptOutbox(raw)
            if (legacyDropped > 0) {
                RunLog.warn(
                    "qishui",
                    "汽水上报队列有${legacyDropped}条无账号归属的旧条目，" +
                        "已丢弃未发送（原数据已备份）",
                )
            }
        }
        return entries
    }

    private fun saveOutbox(entries: List<OutboxEntry>) {
        if (entries.isEmpty()) {
            store.saveOutboxJson(null)
            return
        }
        val array = JSONArray()
        for (entry in entries) {
            array.put(
                JSONObject()
                    .put("id", entry.id)
                    .put("accountID", entry.accountId)
                    .put("trackID", entry.trackId)
                    .put("seconds", entry.seconds)
                    .put("attempts", entry.attempts),
            )
        }
        store.saveOutboxJson(array.toString())
    }

    companion object {
        const val MAX_ATTEMPTS = 3
    }
}
