package com.example.dogfriendlog

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.dogfriendlog.data.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BackupSyncTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var root: File
    private lateinit var one: Device
    private lateinit var two: Device
    private val devices = mutableListOf<Device>()

    @Before fun setup() = runBlocking {
        root = File(context.cacheDir, newId()).apply { mkdirs() }
        one = Device("one", 4_000).also { it.open() }
        two = Device("two", 3_000).also { it.open() }
        assertNotEquals(one.replica, two.replica)
    }

    @After fun cleanup() {
        devices.forEach { it.db.close(); context.deleteDatabase(it.dbName) }
        root.deleteRecursively()
    }

    private inner class Device(name: String, var time: Long) {
        val folder = File(root, name).apply { mkdirs() }
        val dbName = "${root.name}-$name.db"
        lateinit var db: DogDatabase
        lateinit var repo: DogRepository
        lateinit var backup: BackupService
        init { devices += this }
        suspend fun open() {
            db = Room.databaseBuilder(context, DogDatabase::class.java, dbName).addMigrations(migration1To2, migration2To3).allowMainThreadQueries().build()
            repo = DogRepository(db, PhotoFiles(context, folder), now = { time })
            backup = BackupService(repo, folder, "test")
            repo.load()
            backup.cleanup()
        }
        val data get() = requireNotNull(repo.state.value)
        val replica get() = data.sync.replicaId
        val saved get() = data.records
        suspend fun put(name: String? = null): Dog {
            val id = newId()
            repo.saveDog(Dog(id, name = name))
            return saved.dogs.first { it.id == id }
        }
        suspend fun zip(): ByteArray = ByteArrayOutputStream().also { out -> backup.export { out } }.toByteArray()
        suspend fun prepare(zip: ByteArray, mode: ImportMode = ImportMode.MERGE) = backup.prepare({ ByteArrayInputStream(zip) }, mode)
        suspend fun apply(zip: ByteArray, mode: ImportMode = ImportMode.MERGE) =
            backup.apply(prepare(zip, mode), emptyMap(), emptySet())
        suspend fun photo(id: String, color: Int) {
            val file = File(folder, "${newId()}.jpg")
            val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(color)
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it)) }
            bitmap.recycle()
            repo.addPhotos(id, listOf(Uri.fromFile(file)))
            file.delete()
        }
    }

    @Test fun transferBothWaysKeepsIndependentSameNameDogsPhotosAndEncounters() = runBlocking {
        val dog = one.put("むぎ")
        val independent = two.put("むぎ")
        val preview = two.prepare(one.zip())
        assertEquals(1, preview.similarDogs)
        two.backup.apply(preview, emptyMap(), emptySet())
        one.apply(two.zip())
        assertEquals(setOf(dog.id, independent.id), one.saved.dogs.map { it.id }.toSet())
        one.repo.encounter(dog.id)
        two.repo.encounter(dog.id)
        one.photo(dog.id, 0xffbbaabb.toInt())
        two.photo(dog.id, 0xff11aa11.toInt())
        val incoming = one.zip()
        two.apply(incoming)
        assertEquals(2, two.saved.encounters.size)
        assertEquals(2, two.saved.photos.size)
        val joined = two.zip()
        one.apply(joined)
        assertEquals(logical(one.saved), logical(two.saved))
        val snapshot = two.data
        two.apply(incoming)
        two.apply(joined)
        assertEquals(snapshot, two.data)
    }

    @Test fun causalEditingAndDeletesNeverReviveAfterRoundTrips() = runBlocking {
        val dog = one.put("むぎ")
        val visit = one.repo.encounter(dog.id)
        one.photo(dog.id, 0xff321032.toInt())
        val id = one.saved.photos.single().id
        val old = one.zip()
        two.apply(old)
        one.time = 2_000
        one.repo.saveDog(dog.copy(name = "こむぎ"))
        two.apply(one.zip())
        assertEquals("こむぎ", two.saved.dogs.single().name)
        two.apply(old)
        assertEquals("こむぎ", two.saved.dogs.single().name)
        two.repo.deleteEncounter(visit)
        two.repo.deletePhoto(id)
        one.apply(two.zip())
        assertEquals(emptyList<Photo>(), one.saved.photos)
        assertEquals(emptyList<Encounter>(), one.saved.encounters)
        one.repo.deleteDog(dog.id)
        repeat(3) {
            one.apply(old)
            two.apply(one.zip())
            one.apply(two.zip())
        }
        assertEquals(one.saved, two.saved)
        assertEquals(setOf(Kind.DOG, Kind.ENCOUNTER, Kind.PHOTO), one.saved.tombstones.map { it.recordType }.toSet())
        assertTrue(File(one.folder, "photos").list().orEmpty().isEmpty())
        assertTrue(File(two.folder, "photos").list().orEmpty().isEmpty())
    }

    @Test fun concurrentChangesAndPersistentDeferralProtectLocalAndReceivedPhotos() = runBlocking {
        val dog = one.put("むぎ")
        two.apply(one.zip())
        one.repo.saveDog(dog.copy(name = "こむぎ", memo = "広場"))
        two.repo.saveDog(dog.copy(name = "ぽち", memo = "ベンチ"))
        one.photo(dog.id, 0xff193337.toInt())
        val independent = one.put("はる")
        val raw = one.zip()
        val preview = two.prepare(raw)
        val group = preview.groups.single { it.dogId == dog.id }
        assertEquals(setOf("name", "memo"), preview.calculate(group, emptyMap()).conflicts.map { it.field }.toSet())
        val outcome = two.backup.apply(preview, emptyMap(), setOf(dog.id))
        assertEquals(1, outcome.deferred)
        assertEquals("ぽち", two.saved.dogs.first { it.id == dog.id }.name)
        assertTrue(two.saved.dogs.any { it.id == independent.id })
        assertTrue(runCatching { two.zip() }.isFailure)
        assertTrue(runCatching { two.prepare(raw, ImportMode.REPLACE) }.isFailure)
        assertTrue(runCatching { two.repo.saveDog(dog.copy(name = "編集禁止")) }.isFailure)
        two.repo.saveDog(independent.copy(memo = "編集可能"))
        two.db.close()
        two.open()
        val staged = two.data.pending.single().incoming.photos.single()
        assertTrue(two.repo.files.file(staged).isFile)
        val reopened = two.backup.pending(dog.id)
        val decisions = reopened.calculate(reopened.groups.single(), emptyMap()).conflicts.associate {
            it.id to if (it.field == "name") Decision(Pick.INCOMING) else Decision(Pick.BOTH)
        }
        two.backup.apply(reopened, decisions, emptySet())
        assertTrue(two.data.pending.isEmpty())
        assertEquals(staged.relativePath, two.saved.photos.single().relativePath)
        assertEquals("ベンチ\n広場", two.saved.dogs.first { it.id == dog.id }.memo)
        one.apply(two.zip())
        assertEquals(logical(one.saved), logical(two.saved))
    }

    @Test fun discardPendingRecoversUnreferencedImageAndKeepsVersion() = runBlocking {
        val dog = one.put("むぎ")
        two.apply(one.zip())
        one.repo.saveDog(dog.copy(name = "こむぎ"))
        two.repo.saveDog(dog.copy(name = "ぽち"))
        one.photo(dog.id, -1)
        val before = two.saved
        val preview = two.prepare(one.zip())
        two.backup.apply(preview, emptyMap(), setOf(dog.id))
        val candidate = two.data.pending.single().incoming.photos.single()
        assertTrue(two.repo.files.file(candidate).exists())
        two.backup.discardPending(dog.id)
        assertEquals(before, two.saved)
        assertFalse(two.repo.files.file(candidate).exists())
    }

    @Test fun previewGenerationCancelAndDatabaseFailureLeaveDataAndFilesIntact() = runBlocking {
        one.put("むぎ").also { one.photo(it.id, -1) }
        val zip = one.zip()
        val stale = two.prepare(zip)
        val keep = two.put("保持する犬")
        assertTrue(runCatching { two.backup.apply(stale, emptyMap(), emptySet()) }.isFailure)
        two.backup.cancel(stale)
        assertFalse(stale.extracted!!.folder.exists())
        val before = two.data
        val plan = two.prepare(zip)
        two.db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_photo BEFORE INSERT ON dog_photos BEGIN SELECT RAISE(ABORT, 'test'); END")
        assertTrue(runCatching { two.backup.apply(plan, emptyMap(), emptySet()) }.isFailure)
        assertEquals(before, two.data)
        assertEquals(listOf(keep.id), two.repo.dao.dogs().map { it.id })
        assertEquals(emptyList<Photo>(), two.saved.photos)
        assertTrue(File(two.folder, "photos").list().orEmpty().isEmpty())
        two.db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_photo")
        two.backup.apply(plan, emptyMap(), emptySet())
        assertEquals(1, two.saved.photos.size)
    }

    @Test fun replaceAndEraseRotateReplicaEvenWhenOlderLocalVersionIsRestored() = runBlocking {
        val dog = one.put("むぎ")
        val initialId = one.replica
        val old = one.zip()
        one.repo.saveDog(dog.copy(name = "こむぎ"))
        one.apply(old, ImportMode.REPLACE)
        assertNotEquals(initialId, one.replica)
        val activeId = one.replica
        one.repo.saveDog(dog.copy(name = "はる"))
        assertEquals(mapOf(initialId to 1L, activeId to 1L), one.saved.dogs.single().versionVector)
        one.backup.erase()
        assertNotEquals(activeId, one.replica)
        assertEquals(Records(), one.saved)
        assertTrue(one.data.pending.isEmpty())
    }

    @Test fun invalidZipVariantsNeverChangeExistingData() = runBlocking {
        one.put("むぎ").also { one.photo(it.id, -1) }
        val raw = one.zip()
        val preserve = two.put("保持")
        val state = two.data
        val bad = listOf(
            byteArrayOf(1, 2, 3),
            raw.copyOf(raw.size - 10),
            rewrite(raw) { name, bytes -> if (name == "manifest.json") "../manifest.json" to bytes else name to bytes },
            rewrite(raw) { name, bytes -> name to if (name == "manifest.json") bytes.decodeToString().replace("\"formatVersion\":3", "\"formatVersion\":4").encodeToByteArray() else bytes },
            rewrite(raw) { name, bytes -> name to if (name == "manifest.json") bytes.decodeToString().replace("\"formatVersion\":3", "\"formatVersion\":3,\"formatVersion\":3").encodeToByteArray() else bytes },
            rewrite(raw) { name, bytes -> name to if (name.endsWith(".jpg")) bytes.copyOf().apply { this[lastIndex] = 0 } else bytes },
            rewrite(raw) { name, bytes -> name to if (name == "records.json") bytes.decodeToString().replace("\"dogId\":\"${one.saved.dogs.single().id}\"", "\"dogId\":\"${newId()}\"").encodeToByteArray() else bytes },
            rewrite(raw) { name, bytes -> name to if (name == "records.json") bytes.decodeToString().replace("\"${one.replica}\":1", "\"${one.replica}\":0").encodeToByteArray() else bytes },
        )
        bad.forEach {
            assertTrue(runCatching { two.prepare(it) }.isFailure)
            assertEquals(state, two.data)
        }
        assertEquals(preserve, two.saved.dogs.single())
    }

    @Test fun parentDeleteVersusNewChildIsResolvedAtomicallyAcrossDevices() = runBlocking {
        val dog = one.put("むぎ")
        val oldVisit = one.repo.encounter(dog.id)
        two.apply(one.zip())
        one.repo.deleteDog(dog.id)
        val newVisit = two.repo.encounter(dog.id)
        val deleting = one.zip()
        val editing = two.zip()

        val keepPlan = two.prepare(deleting)
        val item = keepPlan.calculate(keepPlan.groups.single(), emptyMap()).conflicts.single()
        assertEquals(ChildImpact(retained = 1, deleted = 1, conflicts = 0), item.childrenIfKept)
        two.backup.apply(keepPlan, mapOf(item.id to Decision(Pick.KEEP)), emptySet())
        assertEquals(listOf(newVisit), two.saved.encounters.map { it.id })
        assertTrue(two.saved.tombstones.any { it.recordId == oldVisit })
        one.apply(two.zip())
        assertEquals(one.saved, two.saved)

        two.apply(editing, ImportMode.REPLACE)
        val removePlan = two.prepare(deleting)
        two.backup.apply(removePlan, mapOf(item.id to Decision(Pick.DELETE)), emptySet())
        assertEquals(setOf(dog.id, oldVisit, newVisit), two.saved.tombstones.map { it.recordId }.toSet())
        val deleted = two.saved
        two.apply(editing)
        assertEquals(deleted, two.saved)
    }

    @Test fun childEditUsesRecordChoiceAndClockSkewDoesNotChooseWinner() = runBlocking {
        val dog = one.put("むぎ")
        one.repo.encounter(dog.id)
        val original = one.saved.encounters.single()
        two.apply(one.zip())
        one.time = 1_000
        two.time = 12_000
        one.repo.saveEncounter(original.copy(encounteredAt = 500, memo = "自分の変更"))
        two.repo.saveEncounter(original.copy(memo = "相手の変更"))
        val plan = two.prepare(one.zip())
        val item = plan.calculate(plan.groups.single(), emptyMap()).conflicts.single()
        assertEquals(Kind.ENCOUNTER, item.key.kind)
        two.backup.apply(plan, mapOf(item.id to Decision(Pick.INCOMING)), emptySet())
        assertEquals("自分の変更", two.saved.encounters.single().memo)
        one.apply(two.zip())
        assertEquals(one.saved, two.saved)
    }

    @Test fun birthdayDeliveryIsDeduplicatedAcrossDatabaseReopenAndMerge() = runBlocking {
        val day = LocalDate.of(2026, 2, 28)
        val dog = one.put("むぎ")
        one.repo.saveDog(dog.copy(birthMonth = 2, birthDay = 29))
        val sent = mutableListOf<String>()
        one.repo.deliverBirthdays(day) { sent += it.id }
        one.db.close()
        one.open()
        one.repo.deliverBirthdays(day) { sent += it.id }
        two.apply(one.zip())
        one.apply(two.zip())
        one.repo.deliverBirthdays(day) { sent += it.id }
        assertEquals(listOf(dog.id), sent)
        one.repo.deliverBirthdays(LocalDate.of(2028, 2, 29)) { sent += it.id }
        assertEquals(listOf(dog.id, dog.id), sent)
    }

    @Test fun migrateVersionOnePreservesProfileAndCreatesBirthdayTable() = runBlocking {
        val dog = one.put("既存の犬")
        val sqlite = one.db.openHelper.writableDatabase
        installLegacyPendingTable(sqlite)
        sqlite.execSQL("DROP TABLE birthday_delivery")
        sqlite.execSQL("UPDATE room_master_table SET identity_hash = 'before-upgrade' WHERE id = 42")
        sqlite.version = 1
        one.db.close()
        one.open()
        assertEquals(dog, one.saved.dogs.single())
        assertNotEquals(-1L, one.repo.dao.claimBirthday(BirthdayDelivery(dog.id, "2026-11-28")))
    }

    @Test fun largeConflictGroupResumesAfterReopen() = runBlocking {
        val dog = one.put("むぎ")
        val history = List(450) {
            Encounter(newId(), dog.id, one.time, memo = "m".repeat(5_000),
                createdAt = one.time, updatedAt = one.time, versionVector = dog.versionVector)
        }
        one.repo.serialized { one.repo.transaction { history.forEach { one.repo.dao.putEncounter(it) } } }
        two.apply(one.zip())
        one.repo.saveDog(dog.copy(name = "こむぎ"))
        two.repo.saveDog(dog.copy(name = "ぽち"))
        val before = two.saved
        val plan = two.prepare(one.zip())
        val result = two.backup.apply(plan, emptyMap(), setOf(dog.id))
        assertEquals(1, result.deferred)
        assertEquals(before, two.saved)
        two.db.close()
        two.open()
        val reopened = two.backup.pending(dog.id)
        val group = reopened.groups.single()
        assertEquals(450, group.local.encounters.size)
        assertEquals(group.local.encounters, group.incoming.encounters)
        val conflict = reopened.calculate(group, emptyMap()).conflicts.single()
        two.backup.apply(reopened, mapOf(conflict.id to Decision(Pick.INCOMING)), emptySet())
        assertEquals("こむぎ", two.saved.dogs.single().name)
        assertEquals(before.encounters, two.saved.encounters)
        assertTrue(two.data.pending.isEmpty())
        assertTrue(two.repo.dao.pendingRecords().isEmpty())
    }

    @Test fun migrateVersionTwoPreservesBothPendingCandidatesAndTheirPhoto() = runBlocking {
        val dog = one.put("むぎ")
        two.apply(one.zip())
        one.repo.saveDog(dog.copy(name = "こむぎ"))
        two.repo.saveDog(dog.copy(name = "ぽち"))
        one.photo(dog.id, -1)
        val plan = two.prepare(one.zip())
        two.backup.apply(plan, emptyMap(), setOf(dog.id))
        val saved = two.data.pending.single()
        val photo = saved.incoming.photos.single()
        val sqlite = two.db.openHelper.writableDatabase
        installLegacyPendingTable(sqlite)
        sqlite.execSQL("INSERT INTO pending_groups VALUES (?, ?, ?, ?)", arrayOf<Any>(
            saved.dogId, wire.encodeToString(saved.local), wire.encodeToString(saved.incoming), saved.receivedAt,
        ))
        sqlite.version = 2
        two.db.close()
        two.open()
        assertEquals(saved, two.data.pending.single())
        assertTrue(two.repo.files.file(photo).isFile)
        two.backup.discardPending(dog.id)
        assertTrue(two.repo.dao.pendingRecords().isEmpty())
        assertFalse(two.repo.files.file(photo).exists())
    }

    private fun installLegacyPendingTable(sqlite: SupportSQLiteDatabase) {
        sqlite.execSQL("DROP TABLE pending_records")
        sqlite.execSQL("DROP TABLE pending_groups")
        sqlite.execSQL("""
            CREATE TABLE pending_groups (dogId TEXT NOT NULL PRIMARY KEY, localJson TEXT NOT NULL,
                incomingJson TEXT NOT NULL, receivedAt INTEGER NOT NULL)
        """.trimIndent())
    }

    @Test fun initialVisitAndRetryShareTheSameTransactionAndId() = runBlocking {
        val blank = Dog(newId())
        val invalidVisit = Encounter(newId(), blank.id, one.time + 1)
        assertTrue(runCatching { one.repo.saveDog(blank, invalidVisit) }.isFailure)
        assertTrue(one.saved.dogs.isEmpty())
        val validVisit = invalidVisit.copy(encounteredAt = one.time)
        one.repo.saveDog(blank, validVisit)
        val revision = one.data.sync.generation
        one.repo.saveDog(blank, validVisit)
        assertEquals("名前不明の犬", one.saved.dogs.single().displayName)
        assertEquals(listOf(validVisit.id), one.saved.encounters.map { it.id })
        assertEquals(revision, one.data.sync.generation)
    }

    private fun logical(input: Records) = input.copy(photos = input.photos.map { it.copy(relativePath = "") })

    private fun rewrite(bytes: ByteArray, transform: (String, ByteArray) -> Pair<String, ByteArray>): ByteArray {
        val result = ByteArrayOutputStream()
        ZipInputStream(bytes.inputStream()).use { zip ->
            ZipOutputStream(result).use { output ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val (name, contents) = transform(entry.name, zip.readBytes())
                    output.putNextEntry(ZipEntry(name))
                    output.write(contents)
                    output.closeEntry()
                }
            }
        }
        return result.toByteArray()
    }
}
