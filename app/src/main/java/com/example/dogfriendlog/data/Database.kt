package com.example.dogfriendlog.data

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.Serializable

internal class Converters {
    @TypeConverter fun writeVector(value: Vector): String = wire.encodeToString(value)
    @TypeConverter fun readVector(value: String): Vector = wire.decodeFromString(value)
    @TypeConverter fun writeFields(value: Map<String, Vector>): String = wire.encodeToString(value)
    @TypeConverter fun readFields(value: String): Map<String, Vector> = wire.decodeFromString(value)
    @TypeConverter fun writeTags(value: List<String>): String = wire.encodeToString(value)
    @TypeConverter fun readTags(value: String): List<String> = wire.decodeFromString(value)
}

@Entity(tableName = "sync_state")
internal data class SyncState(@PrimaryKey val id: Int = 0, val replicaId: String, val generation: Long = 0)

internal data class PendingGroup(val dogId: String, val local: Records, val incoming: Records, val receivedAt: Long)

@Entity(tableName = "pending_groups")
internal data class PendingHeader(@PrimaryKey val dogId: String, val receivedAt: Long)

@Entity(
    tableName = "pending_records",
    primaryKeys = ["dogId", "incoming", "kind", "recordId"],
    foreignKeys = [ForeignKey(
        entity = PendingHeader::class, parentColumns = ["dogId"], childColumns = ["dogId"], onDelete = ForeignKey.CASCADE,
    )],
)
internal data class PendingRecord(
    val dogId: String,
    val incoming: Boolean,
    val kind: Kind,
    val recordId: String,
    val deleted: Boolean,
    val payload: String,
) {
    fun row(): Row {
        val key = Key(kind, recordId)
        if (deleted) return Row(key, dogId, tombstone = wire.decodeFromString<Tombstone>(payload))
        val value = when (kind) {
            Kind.DOG -> wire.decodeFromString<Dog>(payload)
            Kind.ENCOUNTER -> wire.decodeFromString<Encounter>(payload)
            Kind.PHOTO -> wire.decodeFromString<Photo>(payload)
        }
        return Row(key, dogId, active = value)
    }
}

private fun PendingGroup.entries(): List<PendingRecord> {
    fun entries(records: Records, incoming: Boolean) = records.rows().map { row ->
        val payload = when (val active = row.active) {
            is Dog -> wire.encodeToString(active)
            is Encounter -> wire.encodeToString(active)
            is Photo -> wire.encodeToString(active)
            else -> wire.encodeToString(requireNotNull(row.tombstone))
        }
        PendingRecord(dogId, incoming, row.key.kind, row.key.id, row.deleted, payload)
    }
    return entries(local, false) + entries(incoming, true)
}

internal suspend fun RecordsDao.putPending(group: PendingGroup) {
    putPendingHeader(PendingHeader(group.dogId, group.receivedAt))
    putPendingRecords(group.entries())
}

internal suspend fun RecordsDao.pending(): List<PendingGroup> {
    val stored = pendingRecords().groupBy { it.dogId }
    return pendingHeaders().map { header ->
        val (incoming, local) = stored[header.dogId].orEmpty().partition { it.incoming }
        PendingGroup(header.dogId, records(local.map { it.row() }), records(incoming.map { it.row() }), header.receivedAt)
    }
}

@Serializable
internal data class Records(
    val dogs: List<Dog> = emptyList(),
    val encounters: List<Encounter> = emptyList(),
    val photos: List<Photo> = emptyList(),
    val tombstones: List<Tombstone> = emptyList(),
)

@Entity(tableName = "birthday_delivery", primaryKeys = ["dogId", "day"],
    foreignKeys = [ForeignKey(entity = Dog::class, parentColumns = ["id"], childColumns = ["dogId"], onDelete = ForeignKey.CASCADE)])
internal data class BirthdayDelivery(val dogId: String, val day: String)

internal val migration1To2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS birthday_delivery (dogId TEXT NOT NULL, day TEXT NOT NULL, PRIMARY KEY(dogId, day), FOREIGN KEY(dogId) REFERENCES dogs(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
    }
}

internal val migration2To3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE pending_groups RENAME TO pending_groups_v2")
        db.execSQL("CREATE TABLE pending_groups (dogId TEXT NOT NULL PRIMARY KEY, receivedAt INTEGER NOT NULL)")
        db.execSQL("""
            CREATE TABLE pending_records (
                dogId TEXT NOT NULL, incoming INTEGER NOT NULL, kind TEXT NOT NULL,
                recordId TEXT NOT NULL, deleted INTEGER NOT NULL, payload TEXT NOT NULL,
                PRIMARY KEY(dogId, incoming, kind, recordId),
                FOREIGN KEY(dogId) REFERENCES pending_groups(dogId) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.query("SELECT dogId, localJson, incomingJson, receivedAt FROM pending_groups_v2").use { cursor ->
            while (cursor.moveToNext()) {
                val group = PendingGroup(cursor.getString(0), wire.decodeFromString(cursor.getString(1)),
                    wire.decodeFromString(cursor.getString(2)), cursor.getLong(3))
                db.execSQL("INSERT INTO pending_groups (dogId, receivedAt) VALUES (?, ?)", arrayOf<Any>(group.dogId, group.receivedAt))
                group.entries().forEach { row ->
                    db.execSQL(
                        "INSERT INTO pending_records (dogId, incoming, kind, recordId, deleted, payload) VALUES (?, ?, ?, ?, ?, ?)",
                        arrayOf<Any>(row.dogId, if (row.incoming) 1 else 0, row.kind.name, row.recordId, if (row.deleted) 1 else 0, row.payload),
                    )
                }
            }
        }
        db.execSQL("DROP TABLE pending_groups_v2")
    }
}

@Dao
internal interface RecordsDao {
    @Query("SELECT * FROM dogs ORDER BY id") suspend fun dogs(): List<Dog>
    @Query("SELECT * FROM encounters ORDER BY id") suspend fun encounters(): List<Encounter>
    @Query("SELECT * FROM dog_photos ORDER BY id") suspend fun photos(): List<Photo>
    @Query("SELECT * FROM tombstones ORDER BY recordType, recordId") suspend fun tombstones(): List<Tombstone>
    @Query("SELECT * FROM pending_groups ORDER BY receivedAt, dogId") suspend fun pendingHeaders(): List<PendingHeader>
    @Query("SELECT * FROM pending_records") suspend fun pendingRecords(): List<PendingRecord>
    @Query("SELECT * FROM sync_state WHERE id = 0") suspend fun sync(): SyncState?
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun claimBirthday(row: BirthdayDelivery): Long
    @Query("DELETE FROM birthday_delivery") suspend fun clearBirthdays()
    @Upsert suspend fun putDog(row: Dog)
    @Upsert suspend fun putEncounter(row: Encounter)
    @Upsert suspend fun putPhoto(row: Photo)
    @Upsert suspend fun putTombstone(row: Tombstone)
    @Upsert suspend fun putSync(row: SyncState)
    @Insert suspend fun putPendingHeader(row: PendingHeader)
    @Insert suspend fun putPendingRecords(rows: List<PendingRecord>)
    @Delete suspend fun deleteDog(row: Dog)
    @Delete suspend fun deleteEncounter(row: Encounter)
    @Delete suspend fun deletePhoto(row: Photo)
    @Delete suspend fun deleteTombstone(row: Tombstone)
    @Query("DELETE FROM pending_groups WHERE dogId = :dogId") suspend fun deletePending(dogId: String)
}

@Database(entities = [Dog::class, Encounter::class, Photo::class, Tombstone::class,
    SyncState::class, PendingHeader::class, PendingRecord::class, BirthdayDelivery::class], version = 3, exportSchema = true)
@TypeConverters(Converters::class)
internal abstract class DogDatabase : RoomDatabase() {
    abstract fun records(): RecordsDao
}
