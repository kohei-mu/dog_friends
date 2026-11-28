package com.example.dogfriendlog.data

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDate

internal data class Snapshot(val records: Records, val sync: SyncState, val pending: List<PendingGroup> = emptyList()) {
    fun editable(id: String) = pending.none { it.dogId == id }
}

internal class DogRepository(
    private val db: DogDatabase,
    internal val files: PhotoFiles,
    private val now: () -> Long = System::currentTimeMillis,
    private val today: () -> LocalDate = LocalDate::now,
    private val clearNotice: (String) -> Unit = {},
) {
    internal val dao = db.records()
    private val mutex = Mutex()
    private val current = MutableStateFlow<Snapshot?>(null)
    val state = current.asStateFlow()

    internal suspend fun <T> serialized(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock { block() }
    }

    suspend fun load() = serialized { transaction { }; collectPhotos() }

    internal suspend fun <T> transaction(block: suspend (Snapshot) -> T): T = withContext(NonCancellable) {
        val (result, snapshots) = db.withTransaction {
            val before = read()
            val result = block(before)
            val updated = read()
            val changed = before.records != updated.records || before.pending != updated.pending ||
                before.sync.replicaId != updated.sync.replicaId
            val after = if (changed) {
                val state = updated.sync.copy(generation = Math.addExact(before.sync.generation, 1))
                dao.putSync(state)
                updated.copy(sync = state)
            } else updated
            result to (before to after)
        }
        val (before, after) = snapshots
        current.value = after
        val currentIds = after.records.dogs.mapTo(mutableSetOf()) { it.id }
        before.records.dogs.filterNot { it.id in currentIds }.forEach { runCatching { clearNotice(it.id) } }
        result
    }

    private suspend fun read(): Snapshot {
        val sync = dao.sync() ?: SyncState(replicaId = newId()).also { dao.putSync(it) }
        return Snapshot(Records(dao.dogs(), dao.encounters(), dao.photos(), dao.tombstones()), sync, dao.pending())
    }

    suspend fun saveDog(draft: Dog, initial: Encounter? = null, inputs: List<android.net.Uri> = emptyList()): String = serialized {
        require(isId(draft.id) && inputs.size <= 10)
        draft.validate(today())
        try {
            val photos = inputs.map(files::import)
            transaction { snapshot ->
                require(snapshot.editable(draft.id)) { "同期保留中です" }
                val previous = snapshot.records.dogs.find { it.id == draft.id }
                val time = now()
                val fields = draft.fields()
                val oldFields = previous?.fields().orEmpty()
                val changed = Dog.groups.filter { fields[it] != oldFields[it] }
                if (changed.isNotEmpty()) {
                    check(previous != null || snapshot.records.tombstones.none { it.recordType == Kind.DOG && it.recordId == draft.id })
                    val version = previous?.versionVector.orEmpty().next(snapshot.sync.replicaId)
                    dao.putDog(draft.copy(createdAt = previous?.createdAt ?: time, updatedAt = time, versionVector = version,
                        fieldVersions = previous?.fieldVersions.orEmpty() + changed.associateWith { version }))
                }
                if (initial != null && previous == null) {
                    require(initial.dogId == draft.id)
                    saveEncounter(snapshot, initial, time)
                }
                insertPhotos(snapshot, draft.id, photos)
                draft.id
            }
        } finally {
            if (inputs.isNotEmpty()) collectPhotos()
        }
    }

    suspend fun deliverBirthdays(day: LocalDate, send: suspend (Dog) -> Unit) = serialized {
        val dogs = dao.dogs().filter { nextBirthday(it, day) == day }
        dogs.forEach { dog ->
            val marker = BirthdayDelivery(dog.id, day.toString())
            if (dao.claimBirthday(marker) != -1L) send(dog)
        }
    }

    internal fun collectPhotos() {
        val snapshot = current.value ?: return
        val photos = snapshot.records.photos + snapshot.pending.flatMap { it.local().photos + it.incoming().photos }
        files.collect(photos.mapTo(mutableSetOf()) { it.relativePath })
    }

    suspend fun addPhotos(dogId: String, inputs: List<android.net.Uri>) = serialized {
        require(inputs.size <= 10)
        try {
            val imports = inputs.map { files.import(it) }
            transaction { snapshot ->
                require(snapshot.editable(dogId))
                insertPhotos(snapshot, dogId, imports)
            }
        } finally { collectPhotos() }
    }

    private suspend fun insertPhotos(snapshot: Snapshot, dogId: String, paths: List<String>) {
        if (paths.isEmpty()) return
        val last = snapshot.records.photos.filter { it.dogId == dogId }.maxOfOrNull { it.sortOrder } ?: -1
        val time = now()
        paths.forEachIndexed { index, path ->
            dao.putPhoto(Photo(newId(), dogId, path, Math.addExact(last, index + 1),
                java.io.File(files.root, path).sha256(), time, time, emptyMap<String, Long>().next(snapshot.sync.replicaId)))
        }
    }

    suspend fun representative(id: String) = serialized {
        transaction { snapshot ->
            val row = snapshot.records.photos.first { it.id == id }
            require(snapshot.editable(row.dogId))
            val others = snapshot.records.photos.filter { it.dogId == row.dogId && it.id != id }
                .sortedWith(compareBy<Photo> { it.sortOrder }.thenBy { it.id })
            val time = now()
            (listOf(row) + others).forEachIndexed { index, photo ->
                if (photo.sortOrder != index) dao.putPhoto(photo.copy(sortOrder = index, updatedAt = time,
                    versionVector = photo.versionVector.next(snapshot.sync.replicaId)))
            }
        }
    }

    suspend fun deletePhoto(id: String) = serialized {
        transaction { snapshot ->
            val row = snapshot.records.photos.find { it.id == id } ?: return@transaction
            require(snapshot.editable(row.dogId))
            dao.putTombstone(row.deleted(Kind.PHOTO, row.dogId, snapshot.sync.replicaId, now()))
            dao.deletePhoto(row)
        }
        collectPhotos()
    }

    suspend fun deleteDog(id: String) = serialized {
        transaction { snapshot ->
            require(snapshot.editable(id)) { "同期保留中です" }
            val dog = snapshot.records.dogs.find { it.id == id } ?: return@transaction
            val time = now()
            val replica = snapshot.sync.replicaId
            snapshot.records.encounters.filter { it.dogId == id }.forEach {
                dao.putTombstone(it.deleted(Kind.ENCOUNTER, id, replica, time))
                dao.deleteEncounter(it)
            }
            snapshot.records.photos.filter { it.dogId == id }.forEach {
                dao.putTombstone(it.deleted(Kind.PHOTO, id, replica, time))
                dao.deletePhoto(it)
            }
            dao.putTombstone(dog.deleted(Kind.DOG, null, replica, time))
            dao.deleteDog(dog)
        }
        collectPhotos()
    }

    suspend fun encounter(dogId: String): String = saveEncounter(Encounter(newId(), dogId, now()))

    suspend fun saveEncounter(draft: Encounter): String = serialized {
        transaction { snapshot ->
            require(snapshot.editable(draft.dogId)) { "同期保留中です" }
            saveEncounter(snapshot, draft, now())
            draft.id
        }
    }

    private suspend fun saveEncounter(snapshot: Snapshot, draft: Encounter, time: Long) {
        val previous = snapshot.records.encounters.find { it.id == draft.id }
        require(previous == null || previous.dogId == draft.dogId)
        require(previous != null || snapshot.records.tombstones.none {
            it.recordType == Kind.ENCOUNTER && it.recordId == draft.id
        })
        draft.validate(time)
        val logical = draft.copy(createdAt = previous?.createdAt ?: time,
            updatedAt = previous?.updatedAt ?: time, versionVector = previous?.versionVector.orEmpty())
        if (logical != previous) dao.putEncounter(logical.copy(updatedAt = time,
            versionVector = logical.versionVector.next(snapshot.sync.replicaId)))
    }

    suspend fun deleteEncounter(id: String) = serialized {
        transaction { snapshot ->
            val row = snapshot.records.encounters.find { it.id == id } ?: return@transaction
            require(snapshot.editable(row.dogId)) { "同期保留中です" }
            dao.putTombstone(row.deleted(Kind.ENCOUNTER, row.dogId, snapshot.sync.replicaId, now()))
            dao.deleteEncounter(row)
        }
    }
}

internal fun Active.deleted(kind: Kind, dogId: String?, replica: String, time: Long) =
    Tombstone(kind, id, dogId, versionVector.next(replica), time)
