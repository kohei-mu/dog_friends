package com.example.dogfriendlog.data

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream

internal enum class ImportMode { MERGE, REPLACE }
internal data class GroupPlan(val dogId: String, val local: Records, val incoming: Records) {
    val name get() = local.dogs.firstOrNull()?.displayName ?: incoming.dogs.firstOrNull()?.displayName ?: "削除済みの犬友"
}
internal data class ImportPreview(
    val base: Snapshot, val groups: List<GroupPlan>, val extracted: Extracted?,
    val mode: ImportMode = ImportMode.MERGE, val pendingId: String? = null,
    val proposedAt: Long = System.currentTimeMillis(),
) {
    val incoming get() = extracted?.records ?: groups.single().incoming
    val futureVisits get() = incoming.encounters.count { it.encounteredAt > proposedAt }
    val similarDogs: Int get() {
        val names = base.records.dogs.groupBy { normalized(it.name.orEmpty()) to normalized(it.breed.orEmpty()) }
        return incoming.dogs.count { dog -> dog.name != null &&
            names[normalized(dog.name) to normalized(dog.breed.orEmpty())].orEmpty().any { it.id != dog.id }
        }
    }
    fun calculate(group: GroupPlan, choices: Map<String, Decision>) =
        Merger(base.sync.replicaId, proposedAt).merge(group.local, group.incoming, choices)
}

internal data class ChangeCounts(val added: Int = 0, val updated: Int = 0, val deleted: Int = 0, val unchanged: Int = 0)
internal data class ImportResult(val changes: Map<Kind, ChangeCounts>, val automatic: Int, val resolved: Int, val deferred: Int)

internal fun countChanges(before: Records, after: Records): Map<Kind, ChangeCounts> {
    val old = before.rows().associateBy { it.key }
    val new = after.rows().associateBy { it.key }
    val keys = old.keys + new.keys
    return Kind.entries.associateWith { kind ->
        val selected = keys.filter { it.kind == kind }
        val added = selected.count { old[it]?.active == null && new[it]?.active != null }
        val deleted = selected.count { old[it]?.active != null && new[it]?.active == null }
        val unchanged = selected.count { key ->
            val a = old[key]
            val b = new[key]
            if (a?.active is Photo && b?.active is Photo) {
                (a.active as Photo).copy(relativePath = "") == (b.active as Photo).copy(relativePath = "")
            } else a == b
        }
        ChangeCounts(added, selected.size - added - deleted - unchanged, deleted, unchanged)
    }
}

internal class BackupService(private val repo: DogRepository, private val cache: File, private val appVersion: String) {
    private val codec = BackupZip(::verifyJpeg)
    private val staging get() = File(cache, "backup-staging").apply { mkdirs() }
    private val shared get() = File(cache, "backup-shares").apply { mkdirs() }

    suspend fun cleanup() = repo.serialized {
        staging.listFiles().orEmpty().forEach { it.deleteRecursively() }
        val cutoff = System.currentTimeMillis() - 86_400_000
        shared.listFiles().orEmpty().filter { it.lastModified() < cutoff }.forEach { it.delete() }
    }

    suspend fun prepare(input: () -> InputStream, mode: ImportMode): ImportPreview = repo.serialized {
        val current = requireNotNull(repo.state.value)
        check(current.pending.isEmpty())
        val cancellation = currentCoroutineContext()
        val extracted = input().use { codec.read(it, File(staging, newId()), cancellation::ensureActive) }
        try {
            val local = current.records.rows().associateBy { it.key }
            val received = extracted.records.rows()
            if (mode == ImportMode.MERGE) received.forEach { row ->
                local[row.key]?.let { require(it.dogId == row.dogId) }
            }
            val incoming = received.groupBy { it.dogId }
            val existing = local.values.groupBy { it.dogId }
            val plans = (if (mode == ImportMode.REPLACE) incoming.keys else existing.keys + incoming.keys).sorted()
                .map { GroupPlan(it, records(existing[it].orEmpty()), records(incoming[it].orEmpty())) }
            ImportPreview(current, plans, extracted, mode).also { preview ->
                if (mode == ImportMode.MERGE) plans.forEach {
                    cancellation.ensureActive()
                    preview.calculate(it, emptyMap())
                }
                cancellation.ensureActive()
            }
        } catch (e: Exception) {
            extracted.discard()
            throw e
        }
    }

    suspend fun cancel(preview: ImportPreview) = repo.serialized { preview.extracted?.discard() }

    suspend fun pending(id: String): ImportPreview = repo.serialized {
        val current = requireNotNull(repo.state.value)
        val saved = current.pending.first { it.dogId == id }
        ImportPreview(current, listOf(GroupPlan(id, saved.local(), saved.incoming())), null, pendingId = id)
    }

    suspend fun discardPending(id: String) = repo.serialized {
        repo.transaction { snapshot -> repo.dao.deletePending(snapshot.pending.first { it.dogId == id }) }
        repo.collectPhotos()
    }

    suspend fun export(open: () -> OutputStream) = repo.serialized {
        val current = requireNotNull(repo.state.value)
        check(current.pending.isEmpty())
        open().use { codec.write(it, current.records, current.sync.replicaId, appVersion, System.currentTimeMillis(), repo.files::file) }
    }

    suspend fun share(): File {
        val target = File(shared, "${newId()}-${backupName()}")
        try { export { target.outputStream() }; return target }
        catch (e: Exception) { target.delete(); throw e }
    }

    suspend fun apply(preview: ImportPreview, choices: Map<String, Decision>, deferred: Set<String>): ImportResult =
        repo.serialized {
            withContext(NonCancellable) {
                if (preview.pendingId != null) require(deferred.isEmpty())
                val localByPhoto = preview.base.records.photos.associateBy { it.id }
                val moved = mutableMapOf<String, String>()
                fun materialize(photo: Photo): Photo {
                    if (preview.extracted == null) return photo
                    val local = localByPhoto[photo.id]
                    if (local?.sha256 == photo.sha256 && repo.files.file(local).let { it.isFile && it.sha256() == photo.sha256 }) return photo.copy(relativePath = local.relativePath)
                    val path = moved.getOrPut(photo.id) {
                        val input = preview.extracted.photo(photo)
                        repo.files.store { output -> input.inputStream().use { it.copyTo(output) } }
                    }
                    return photo.copy(relativePath = path)
                }
                try {
                    val result = repo.transaction { snapshot ->
                        check(snapshot.sync == preview.base.sync) { "プレビュー表示後にデータが変更されました" }
                        check(preview.pendingId != null || snapshot.pending.isEmpty())
                        if (preview.mode == ImportMode.REPLACE) {
                            val incoming = preview.incoming
                            val replacement = incoming.copy(photos = incoming.photos.map(::materialize))
                            replace(snapshot.records, replacement)
                            repo.dao.putSync(snapshot.sync.copy(replicaId = newId()))
                            ImportResult(countChanges(snapshot.records, replacement), preview.groups.size, 0, 0)
                        } else {
                            val remaining = snapshot.records.rows().associateBy { it.key }.toMutableMap()
                            val selectedBefore = mutableListOf<Row>()
                            val selectedAfter = mutableListOf<Row>()
                            var automatic = 0
                            var resolved = 0
                            preview.groups.forEach { group ->
                                val merge = preview.calculate(group, if (group.dogId in deferred) emptyMap() else choices)
                                if (group.dogId in deferred) {
                                    require(merge.conflicts.isNotEmpty())
                                    val remote = group.incoming.copy(photos = group.incoming.photos.map(::materialize))
                                    repo.dao.putPending(PendingGroup(group.dogId, wire.encodeToString(group.local),
                                        wire.encodeToString(remote), preview.proposedAt))
                                } else {
                                    val merged = requireNotNull(merge.result)
                                    val photos = merged.photos.map { photo ->
                                        if (group.local.photos.any { it.relativePath == photo.relativePath && it.id == photo.id }) photo
                                        else materialize(photo)
                                    }
                                    val previous = group.local.rows()
                                    val next = merged.copy(photos = photos).rows()
                                    previous.forEach { remaining.remove(it.key) }
                                    next.forEach { remaining[it.key] = it }
                                    selectedBefore += previous
                                    selectedAfter += next
                                    if (merge.conflicts.isNotEmpty()) resolved++ else if (group.incoming.rows().isNotEmpty()) automatic++
                                }
                            }
                            replace(snapshot.records, records(remaining.values))
                            preview.pendingId?.let { id -> repo.dao.deletePending(snapshot.pending.first { it.dogId == id }) }
                            ImportResult(countChanges(records(selectedBefore), records(selectedAfter)), automatic, resolved, deferred.size)
                        }
                    }
                    preview.extracted?.discard()
                    result
                } finally { repo.collectPhotos() }
            }
        }

    suspend fun erase() = repo.serialized {
        withContext(NonCancellable) {
            repo.transaction { snapshot ->
                replace(snapshot.records, Records())
                repo.dao.clearBirthdays()
                snapshot.pending.forEach { repo.dao.deletePending(it) }
                repo.dao.putSync(snapshot.sync.copy(replicaId = newId()))
            }
            repo.collectPhotos()
            staging.listFiles().orEmpty().forEach { it.deleteRecursively() }
            shared.listFiles().orEmpty().forEach { it.delete() }
        }
    }

    private suspend fun replace(before: Records, after: Records) {
        after.validate()
        val old = before.rows().associateBy { it.key }
        val new = after.rows().associateBy { it.key }
        old.values.forEach { row ->
            val target = new[row.key]?.active
            when (val active = row.active) {
                is Encounter -> if (target !is Encounter || target.dogId != active.dogId) repo.dao.deleteEncounter(active)
                is Photo -> if (target !is Photo || target.dogId != active.dogId) repo.dao.deletePhoto(active)
            }
        }
        old.values.filter { it.active is Dog && new[it.key]?.active == null }.forEach { repo.dao.deleteDog(it.active as Dog) }
        old.values.mapNotNull { it.tombstone }.filter { new[Key(it.recordType, it.recordId)]?.tombstone == null }
            .forEach { repo.dao.deleteTombstone(it) }
        new.values.filter { it != old[it.key] }.sortedBy { it.key.kind }.forEach { row ->
            when (val value = row.active) {
                is Dog -> repo.dao.putDog(value)
                is Encounter -> repo.dao.putEncounter(value)
                is Photo -> repo.dao.putPhoto(value)
                else -> repo.dao.putTombstone(requireNotNull(row.tombstone))
            }
        }
    }
}

internal fun backupName() = "dogfriend-backup-${java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}.zip"
