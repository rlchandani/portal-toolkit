/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Only ids and outcome metadata reach Compose. Sessions and import providers stay in memory. */
class CompanionTargets internal constructor(internal val sessions: List<CompanionSession>) {
    override fun toString() = "CompanionTargets(count=${sessions.size}, credentials=redacted)"
}
enum class GroupWorkStatus {
    QUEUED, CHECKING, SENDING, SUCCEEDED, UNCONFIRMED, FAILED, CANCELLED,
    /** The Portal lets only someone standing at it change this: sending it again can't help. */
    PORTAL_ONLY,
    /** Another Portal has the photo and shares it: this one copies it from there. */
    FOLLOWING,
}
enum class GroupWorkKind { SETTINGS, PHOTOS }
data class GroupWorkItem(
    val targetId: String,
    val targetName: String,
    val name: String,
    val folder: String? = null,
    val status: GroupWorkStatus = GroupWorkStatus.QUEUED,
    val detail: String? = null,
    val bytesSent: Long = 0,
)
data class GroupOperation(
    val id: Long,
    val title: String,
    val kind: GroupWorkKind,
    val items: List<GroupWorkItem>,
    val cancelRequested: Boolean = false,
) {
    /** This phone still has something to send. */
    val sending: Boolean get() = items.any { it.status in setOf(GroupWorkStatus.QUEUED, GroupWorkStatus.CHECKING, GroupWorkStatus.SENDING) }
    val running: Boolean get() = sending || items.any { it.status == GroupWorkStatus.FOLLOWING }
    val retryable: Boolean get() = !running && items.any { it.status == GroupWorkStatus.FAILED }
}

/** Guard the same active-only policy at the UI and transport boundary. */
object CompanionGroupSettings {
    fun humanizedTitle(value: String): String = value
        .replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), " ")
        .replace('_', ' ').replace('-', ' ').trim().ifBlank { "Settings" }
        .replaceFirstChar { it.uppercaseChar() }

    fun activeOnly(domain: String, key: String, control: JSONObject? = null): Boolean {
        val lower = key.lowercase()
        return domain == "mqtt" && control?.optString("type") == "string" || lower in setOf("name", "devicename", "portalname", "roomname", "hostname") ||
            listOf("password", "passwd", "credential", "token", "apikey", "secret", "endpoint", "url", "folderpath",
                "immich", "smb", "dav", "source", "broker", "connection").any { lower.contains(it) } ||
            control?.optBoolean("secret") == true || control?.optString("entry") in setOf("url", "password")
    }
    fun validate(domain: String, patch: JSONObject, schema: JSONObject) {
        val controls = CompanionParser.settings(schema).firstOrNull { it.id == domain }?.controls.orEmpty().associateBy { it.key }
        for (key in patch.keys()) {
            val c = controls[key] ?: throw IllegalArgumentException("Unsupported setting: $domain/$key. Update this Portal and retry.")
            require(!activeOnly(domain, key, c.raw) && !c.readOnly) { "$key is an active-Portal control." }
            val value = patch.get(key)
            val valid = when (c.type) {
                "bool" -> value is Boolean
                "int" -> value is Number && value.toDouble() == value.toInt().toDouble() &&
                    value.toInt() in c.raw.optInt("min", Int.MIN_VALUE)..c.raw.optInt("max", Int.MAX_VALUE)
                "enum" -> value is String && c.raw.optJSONArray("options")?.let { options ->
                    (0 until options.length()).any { options.optJSONObject(it)?.optString("value") == value }
                } == true
                "string" -> value is String
                else -> false
            }
            require(valid) { "Unsupported value for $domain/$key on this Portal." }
        }
    }
}

/** FIFO per Portal across edits/retries, with at most two requests in each fan-out lane. */
internal class CompanionGroupController(
    private val client: CompanionClient,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val isPaired: (CompanionSession) -> Boolean,
    private val publish: (List<GroupOperation>) -> Unit,
    private val progressClock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val memory: SharingMemory = SharingMemory(),
) {
    /** Keep chunk accounting local; copy the public ledger only at a UI-sized interval.
     * Each attempt owns its gate. Closing it freezes the exact terminal byte count and
     * prevents a late transport callback from changing a completed or retried item.
     */
    private class ItemProgress(private val clock: () -> Long, private val publish: (Long) -> Unit) {
        private val lock = Any()
        private var latestBytes = 0L
        private var publishedBytes = 0L
        private var publishedAt = clock()
        private var closed = false

        fun update(bytes: Long) = synchronized(lock) {
            if (closed) return@synchronized
            latestBytes = maxOf(latestBytes, bytes)
            val now = clock()
            if (latestBytes != publishedBytes && now - publishedAt >= 100) {
                publishedAt = now
                publishedBytes = latestBytes
                publish(latestBytes)
            }
        }

        fun finish(confirmedBytes: Long? = null): Long = synchronized(lock) {
            closed = true
            confirmedBytes?.let { latestBytes = it }
            latestBytes
        }
    }

    private class Plan(val targets: CompanionTargets, val domain: String?, val patch: String?,
        val sources: List<PhotoUploadSource>, val onFinished: suspend (CompanionSession) -> Unit,
        val displayTitle: String, val domainTitle: String?) {
        val remaining = targets.sessions.associate { it.device.id to (patch ?: "{}") }.toMutableMap()
        /** Per target: keys only someone at that Portal may change, over all attempts. */
        val portalOnly = mutableMapOf<String, Set<String>>()
        var sharing = SharingPlan.OFF
        /** Per photo that was new to Portals that share: what one got, or may have got. Another may have copied it since. */
        val shared = mutableMapOf<Int, SharedPhoto>()
        override fun toString() = "GroupPlan(credentials=redacted, patch=redacted)"
    }
    /** One sending of photos to Portals that may share them: the first gets each photo, the others wait for its outcome. */
    private class Round(photos: Int) {
        val plan = CompletableDeferred<SharingPlan>()
        private val outcomes = List(photos) { CompletableDeferred<SharedPhoto?>() }
        /** The photo once the first Portal has it for the others to copy; null when they are to be sent it. */
        suspend fun outcome(photo: Int): SharedPhoto? = outcomes[photo].await()
        fun report(photo: Int, stored: SharedPhoto?) { outcomes[photo].complete(stored) }
        fun close() { outcomes.forEach { it.complete(null) } }
    }
    private val album = SharedAlbum(client)
    private val lock = Any()
    private var sequence = 0L
    private val plans = linkedMapOf<Long, Plan>()
    private val operations = linkedMapOf<Long, GroupOperation>()
    private val tails = mutableMapOf<String, CompletableDeferred<Unit>>()
    private val latestEdits = mutableMapOf<Triple<String, String, String>, Long>()
    private val settingsSlots = Semaphore(2)
    private val uploadSlots = Semaphore(2)

    fun settings(targets: CompanionTargets, domain: String, values: JSONObject,
        title: String = CompanionGroupSettings.humanizedTitle(domain),
        domainTitle: String = CompanionGroupSettings.humanizedTitle(domain),
        onFinished: suspend (CompanionSession) -> Unit): Job {
        require(values.length() > 0) { "Choose a setting to change." }
        require(values.keys().asSequence().none { CompanionGroupSettings.activeOnly(domain, it) }) { "Use the active Portal for this control." }
        return start(Plan(targets, domain, JSONObject(values.toString()).toString(), emptyList(), onFinished, title, domainTitle))
    }
    fun photos(targets: CompanionTargets, sources: List<PhotoUploadSource>, onFinished: suspend (CompanionSession) -> Unit): Job =
        start(Plan(targets, null, null, sources.toList(), onFinished, "Send ${sources.size} photo(s)", null))

    private fun start(plan: Plan): Job = synchronized(lock) {
        require(plan.targets.sessions.isNotEmpty()) { "Select at least one Portal under Send changes to in the top menu." }
        require(plan.domain != null || plan.sources.isNotEmpty()) { "Select photos to send." }
        // Keep failures until explicitly dismissed; never lose the only retry ledger.
        require(operations.size < 32) { "Dismiss a finished group operation before starting more." }
        val id = ++sequence
        val items = plan.targets.sessions.flatMap { session ->
            if (plan.domain != null) listOf(GroupWorkItem(session.device.id, session.device.name,
                plan.domainTitle ?: CompanionGroupSettings.humanizedTitle(plan.domain)))
            else plan.sources.map { GroupWorkItem(session.device.id, session.device.name, it.name,
                CompanionPhotos.exactFolder(session.device.photoFolder)) }
        }
        plans[id] = plan
        if (plan.domain != null) for (session in plan.targets.sessions) for (key in JSONObject(plan.patch!!).keys()) {
            latestEdits[Triple(session.device.id, plan.domain, key)] = id
        }
        operations[id] = GroupOperation(id, plan.displayTitle,
            if (plan.domain != null) GroupWorkKind.SETTINGS else GroupWorkKind.PHOTOS, items)
        emit()
        schedule(id, items.indices.toList(), share = true)
    }
    fun retry(id: Long): Job = synchronized(lock) {
        val operation = operations[id] ?: return CompletableDeferred(Unit)
        if (!operation.retryable) return CompletableDeferred(Unit)
        retriedIds.add(id)
        val failed = operation.items.indices.filter { operation.items[it].status == GroupWorkStatus.FAILED }
        operations[id] = operation.copy(cancelRequested = false, items = operation.items.mapIndexed { index, item ->
            if (index in failed) item.copy(status = GroupWorkStatus.QUEUED, detail = null, bytesSent = 0) else item
        })
        emit()
        schedule(id, failed, share = false)
    }
    fun cancel(id: Long) = synchronized(lock) {
        operations[id]?.let { operation ->
            operations[id] = operation.copy(cancelRequested = true, items = operation.items.map { item ->
                when (item.status) {
                    GroupWorkStatus.QUEUED -> item.copy(status = GroupWorkStatus.CANCELLED, detail = "Cancelled before sending.")
                    GroupWorkStatus.FOLLOWING -> item.copy(status = GroupWorkStatus.CANCELLED, detail = MAY_STILL_COME)
                    else -> item
                }
            })
            emit()
        }
    }
    fun dismiss(id: Long) = synchronized(lock) {
        if (operations[id]?.running == false) { operations.remove(id); plans.remove(id); retriedIds.remove(id); emit() }
    }
    private fun emit() { publish(operations.values.toList()) }
    private fun change(id: Long, index: Int, update: (GroupWorkItem) -> GroupWorkItem) = synchronized(lock) {
        operations[id]?.let { op ->
            operations[id] = op.copy(items = op.items.mapIndexed { i, item -> if (i == index) update(item) else item })
            emit()
        }
    }
    private fun cancelled(id: Long): Boolean = synchronized(lock) { operations[id]?.cancelRequested != false }
    private fun schedule(id: Long, indices: List<Int>, share: Boolean): Job {
        val plan = plans.getValue(id)
        val round = if (share) openRound(plan) else null
        val jobs = plan.targets.sessions.map { session ->
            val chosen = indices.filter { operations.getValue(id).items[it].targetId == session.device.id }
            if (chosen.isEmpty()) return@map CompletableDeferred(Unit)
            val key = session.device.id
            val previous = tails[key]
            val done = CompletableDeferred<Unit>()
            tails[key] = done
            scope.launch {
                var isFirst = false
                try {
                    previous?.await()
                    val sharing = round?.plan?.await() ?: SharingPlan.OFF
                    isFirst = sharing.members.firstOrNull() == key
                    val copies = !isFirst && key in sharing.members
                    for (index in chosen) {
                        val stored = if (copies) round?.outcome(index % plan.sources.size) else null
                        if (stored != null) { follow(id, index, plan, sharing); continue }
                        if (cancelled(id)) { change(id, index) { it.copy(status = GroupWorkStatus.CANCELLED, detail = "Cancelled before sending.") }; continue }
                        val slots = if (plan.domain != null) settingsSlots else uploadSlots
                        slots.withPermit {
                            if (cancelled(id)) { change(id, index) { it.copy(status = GroupWorkStatus.CANCELLED) }; return@withPermit }
                            val sent = execute(id, index, session, plan)
                            if (isFirst) round?.report(index % plan.sources.size, sent?.takeIf { sharing.isNew(it.name) })
                        }
                    }
                    // Refresh only the captured active read ticket, never another selection.
                    val slots = if (plan.domain != null) settingsSlots else uploadSlots
                    slots.withPermit { refresh(plan, session) }
                } finally {
                    if (isFirst) round?.close()
                    done.complete(Unit)
                    synchronized(lock) { if (tails[key] === done) tails.remove(key) }
                }
            }
        }
        return scope.launch {
            jobs.joinAll()
            if (round != null) watchFollowing(id, plan, round.plan.await().members.firstOrNull())
        }
    }

    /** Asks the chosen Portals whether they share their album; null when that is out of the question. Holds [lock]. */
    private fun openRound(plan: Plan): Round? {
        val sessions = plan.targets.sessions
        if (plan.domain != null || sessions.size < 2 || sessions.any { !SharedAlbum.isUsedBy(it.device) }) return null
        val round = Round(plan.sources.size)
        val previous = sessions.mapNotNull { tails[it.device.id] }
        scope.launch {
            try {
                // Earlier photos change what the albums hold.
                previous.forEach { it.await() }
                if (!isWorthSharing(plan)) return@launch
                val looks = coroutineScope {
                    sessions.map { async { it.device.id to if (isPaired(it)) withContext(io) { album.look(it) } else AlbumLook.Unknown } }.awaitAll()
                }.toMap()
                // How large the photos are isn't known yet.
                val sharing = SharedAlbum.plan(looks, plan.sources.size, plan.sources.size * CompanionPhotos.MAX_IMAGE_BYTES)
                synchronized(lock) { plan.sharing = sharing }
                round.plan.complete(sharing)
            } finally { round.plan.complete(SharingPlan.OFF) }
        }
        return round
    }

    private suspend fun isWorthSharing(plan: Plan): Boolean {
        val bytes = withContext(io) { plan.sources.sumOf { runCatching { it.size() }.getOrNull() ?: 0L } }
        return bytes > SharedAlbum.WORTH_SHARING_BYTES && !memory.hasFailed(plan.targets.sessions.map { it.device.id })
    }

    private fun follow(id: Long, index: Int, plan: Plan, sharing: SharingPlan) {
        val from = plan.targets.sessions.firstOrNull { it.device.id == sharing.members.firstOrNull() }?.device?.name ?: "another Portal"
        val stopped = cancelled(id)
        change(id, index) {
            if (stopped) it.copy(status = GroupWorkStatus.CANCELLED, detail = MAY_STILL_COME)
            else it.copy(status = GroupWorkStatus.FOLLOWING, detail = "Copies it from $from, usually within a minute.")
        }
    }

    private fun following(id: Long): List<Int> = synchronized(lock) {
        operations[id]?.items.orEmpty().withIndex().filter { it.value.status == GroupWorkStatus.FOLLOWING }.map { it.index }
    }

    /** Until every photo that follows is on its Portal; what doesn't come is sent by this phone after all. */
    private suspend fun watchFollowing(id: Long, plan: Plan, first: String?) {
        var quietMs = 0L
        while (following(id).isNotEmpty()) {
            val news = plan.targets.sessions.map { takeArrived(id, plan, it) }
            if (following(id).isEmpty()) return
            quietMs = if (true in news) 0 else quietMs + SharedAlbum.POLL_MS
            if (quietMs > SharedAlbum.PATIENCE_MS) {
                dropDeleted(id, plan)
                val late = following(id)
                sendInstead(id)?.join()
                rememberFailure(id, late, plan.targets.sessions.firstOrNull { it.device.id == first } ?: return)
                return
            }
            delay(SharedAlbum.POLL_MS)
        }
    }

    /** A photo deleted on a Portal that had it isn't sent to the others: they would give it back. */
    private suspend fun dropDeleted(id: Long, plan: Plan) {
        for (session in plan.targets.sessions) {
            val had = synchronized(lock) {
                val late = following(id).map { it % plan.sources.size }.toSet()
                operations[id]?.items.orEmpty().withIndex()
                    .filter { (index, item) -> item.targetId == session.device.id && item.status == GroupWorkStatus.SUCCEEDED && index % plan.sources.size in late }
                    .mapNotNull { (index, _) -> plan.shared[index % plan.sources.size]?.let { index % plan.sources.size to it } }.toMap()
            }
            if (had.isEmpty() || !isPaired(session)) continue
            val gone = withContext(io) { album.gone(session, had.values) }
            for (index in following(id)) if (had[index % plan.sources.size] in gone) change(id, index) {
                if (it.status != GroupWorkStatus.FOLLOWING) it
                else it.copy(status = GroupWorkStatus.CANCELLED, detail = "Not sent. It was deleted on ${session.device.name}.")
            }
        }
    }

    /** As in the share sheet: only when the phone reaches both Portals. */
    private suspend fun rememberFailure(id: Long, late: List<Int>, first: CompanionSession) {
        if (late.isEmpty() || !isPaired(first) || !withContext(io) { album.answers(first) }) return
        val items = synchronized(lock) { operations[id]?.items.orEmpty() }
        late.mapNotNull { items.getOrNull(it) }
            .filter { it.status == GroupWorkStatus.SUCCEEDED || it.status == GroupWorkStatus.UNCONFIRMED }
            .map { it.targetId }.distinct().forEach { memory.remember(setOf(first.device.id, it)) }
    }

    private suspend fun takeArrived(id: Long, plan: Plan, session: CompanionSession): Boolean {
        val expected = synchronized(lock) {
            following(id).filter { operations.getValue(id).items[it].targetId == session.device.id }
                .mapNotNull { index -> plan.shared[index % plan.sources.size]?.let { index to it } }.toMap()
        }
        if (expected.isEmpty() || !isPaired(session)) return false
        val found = withContext(io) { album.find(session, expected.values) }.orEmpty()
        val arrived = expected.filterValues { it in found }.keys
        if (arrived.isEmpty()) return false
        for (index in arrived) change(id, index) {
            if (it.status == GroupWorkStatus.FOLLOWING) it.copy(status = GroupWorkStatus.SUCCEEDED, detail = "Copied from another Portal.") else it
        }
        refresh(plan, session)
        return true
    }

    private fun sendInstead(id: Long): Job? = synchronized(lock) {
        val late = following(id)
        val operation = operations[id]
        if (operation == null || late.isEmpty()) return null
        operations[id] = operation.copy(items = operation.items.mapIndexed { index, item ->
            if (index in late) item.copy(status = GroupWorkStatus.QUEUED, detail = null) else item
        })
        emit()
        schedule(id, late, share = false)
    }

    private suspend fun refresh(plan: Plan, session: CompanionSession) {
        try { plan.onFinished(session) } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* outcome is retained; reads can be refreshed */ }
    }

    /** Sends the photo unless [shared] says that another Portal has it and it came from there already. */
    private suspend fun deliver(session: CompanionSession, upload: CompanionUpload, shared: SharedPhoto?, progress: (Long) -> Unit) {
        suspend fun hasCome() = shared != null && album.find(session, shared) != null
        if (hasCome()) return
        try {
            client.uploadPhoto(session, CompanionPhotos.exactFolder(session.device.photoFolder), upload, progress)
        } catch (refused: CompanionException) {
            if (refused.error.code != "collision" || !hasCome()) throw refused
        }
    }

    /** The photo as this Portal stored it; null for settings and for whatever didn't arrive for certain. */
    private suspend fun execute(id: Long, index: Int, session: CompanionSession, plan: Plan): SharedPhoto? {
        var offered: SharedPhoto? = null
        fun remember() {
            val photo = offered ?: return
            synchronized(lock) { if (plan.sharing.on && plan.sharing.isNew(photo.name)) plan.shared.put(index % plan.sources.size, photo) }
        }
        var posted = false
        var uploadProgress: ItemProgress? = null
        var confirmedUploadBytes: Long? = null
        var cleanupFailed = false
        try {
            change(id, index) { it.copy(status = GroupWorkStatus.CHECKING) }
            require(isPaired(session)) { "Pairing changed or was removed. Pair this Portal again." }
            val identity = try { withContext(io) { client.get(session, "companion") } }
                catch (error: CompanionException) { if (error.error.status == 404) null else throw error }
            val serverId = identity?.optString("deviceId").orEmpty()
            require(serverId.isBlank() || session.device.id.startsWith("legacy:") || serverId == session.device.id) {
                "This address belongs to a different Portal. Pair it again."
            }
            if (cancelled(id)) { change(id, index) { it.copy(status = GroupWorkStatus.CANCELLED, detail = "Cancelled before sending.") }; return null }
            if (plan.domain != null) {
                val patch = JSONObject(synchronized(lock) { plan.remaining.getValue(session.device.id) })
                val superseded = synchronized(lock) { patch.keys().asSequence().any { key ->
                    (latestEdits[Triple(session.device.id, plan.domain, key)] ?: id) > id
                } }
                // Only retries of an old edit are stale; queued original edits retain their FIFO order.
                if (superseded && synchronized(lock) { retriedIds.contains(id) })
                    throw IllegalArgumentException("A newer edit replaces this setting. Apply the desired value again.")
                val schema = withContext(io) { client.settingsForValidation(session, plan.domain) }
                CompanionGroupSettings.validate(plan.domain, patch, schema)
                if (cancelled(id)) { change(id, index) { it.copy(status = GroupWorkStatus.CANCELLED, detail = "Cancelled before sending.") }; return null }
                require(isPaired(session)) { "Pairing changed or was removed. Pair this Portal again." }
                change(id, index) { it.copy(status = GroupWorkStatus.SENDING) }
                posted = true
                val response = withContext(io) { client.post(session, "settings", JSONObject().put("domain", plan.domain).put("values", patch)) }
                val applied = response.optJSONArray("applied")
                val missing = patch.keys().asSequence().filter { key -> applied == null || (0 until applied.length()).none { applied.optString(it) == key } }.toList()
                val refused = PortalOnlySettings.refused(response)
                val rejected = missing.filterNot { it in refused }
                val remaining = JSONObject().apply { rejected.forEach { key -> put(key, patch.get(key)) } }
                val locked = synchronized(lock) {
                    plan.remaining[session.device.id] = remaining.toString()
                    (plan.portalOnly[session.device.id].orEmpty() + missing.filter { it in refused }).also { plan.portalOnly[session.device.id] = it }
                }
                val portalOnly = if (locked.isEmpty()) null else PortalOnlySettings.message(session.device.name, JSONObject(plan.patch ?: "{}"), locked,
                    CompanionParser.settings(schema).firstOrNull { it.id == plan.domain }?.controls.orEmpty(), restSaved = rejected.isEmpty())
                require(rejected.isEmpty()) { "Portal rejected: ${rejected.joinToString()}. Some keys may have applied; refresh before retrying." +
                    portalOnly?.let { " $it" }.orEmpty() }
                if (portalOnly != null) {
                    change(id, index) { it.copy(status = GroupWorkStatus.PORTAL_ONLY, detail = portalOnly) }
                    return null
                }
            } else {
                val sourceIndex = index % plan.sources.size
                var upload: CompanionUpload? = null
                try {
                    upload = withContext(io) { plan.sources[sourceIndex].prepare() }
                    if (cancelled(id)) { change(id, index) { it.copy(status = GroupWorkStatus.CANCELLED, detail = "Cancelled before sending.") }; return null }
                    require(isPaired(session)) { "Pairing changed or was removed. Pair this Portal again." }
                    change(id, index) { it.copy(status = GroupWorkStatus.SENDING) }
                    posted = true
                    val shared = synchronized(lock) { plan.shared[sourceIndex] }
                    val itemProgress = ItemProgress(progressClock) { bytes ->
                        change(id, index) { it.copy(bytesSent = bytes) }
                    }
                    uploadProgress = itemProgress
                    offered = SharedPhoto(upload.name, upload.length)
                    withContext(io) { deliver(session, upload, shared, itemProgress::update) }
                    confirmedUploadBytes = upload.length
                } finally {
                    withContext(io + NonCancellable) {
                        try { upload?.dispose?.invoke() }
                        catch (_: Exception) { cleanupFailed = true }
                    }
                }
            }
            val finalBytes = uploadProgress?.finish(confirmedUploadBytes)
            change(id, index) { it.copy(status = GroupWorkStatus.SUCCEEDED,
                detail = "Confirmed by Portal." + if (cleanupFailed) " Local import cleanup needs attention." else "",
                bytesSent = finalBytes ?: it.bytesSent) }
            remember()
            return offered
        } catch (cancelled: CancellationException) {
            val finalBytes = uploadProgress?.finish(confirmedUploadBytes)
            change(id, index) { it.copy(status = GroupWorkStatus.CANCELLED, bytesSent = finalBytes ?: it.bytesSent,
                detail = if (posted) "Interrupted after sending began. Already posted work is not undone; refresh this Portal." else "Cancelled before sending.") }
            throw cancelled
        } catch (error: Exception) {
            val finalBytes = uploadProgress?.finish(confirmedUploadBytes)
            val unconfirmed = error is CompanionException &&
                (plan.domain == null && error.error.code == "upload_unconfirmed" ||
                    plan.domain != null && error.error.code == "settings_unconfirmed")
            if (unconfirmed) remember()
            val detail = when (error) {
                is CompanionException -> when {
                    unconfirmed -> error.error.message
                    PortalTrouble.of(error) == PortalTrouble.PAIRING_ENDED -> "This phone's pairing ended. Pair this Portal again."
                    error.error.status == 404 -> "Unsupported on this Portal. Update Hearthpane and retry."
                    else -> "Portal rejected the request (${error.error.code})."
                }
                is IllegalArgumentException -> error.message ?: "Unsupported request."
                else -> if (posted && plan.domain == null) "Connection lost. Upload completion is unconfirmed; refresh before retrying."
                    else "Offline or unreachable. Check this Portal and retry."
            }
            change(id, index) { it.copy(status = if (unconfirmed) GroupWorkStatus.UNCONFIRMED else GroupWorkStatus.FAILED,
                detail = detail + if (cleanupFailed) " Local import cleanup needs attention." else "",
                bytesSent = finalBytes ?: it.bytesSent) }
        }
        return null
    }
    private val retriedIds = mutableSetOf<Long>()

    private companion object {
        const val MAY_STILL_COME = "Not sent by this phone. It may still come from another Portal."
    }
}
