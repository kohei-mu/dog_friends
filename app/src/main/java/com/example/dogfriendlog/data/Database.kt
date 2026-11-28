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

@Entity(tableName = "pending_groups")
internal data class PendingGroup(
    @PrimaryKey val dogId: String, val localJson: String, val incomingJson: String, val receivedAt: Long,
) {
    fun local(): Records = wire.decodeFromString(localJson)
    fun incoming(): Records = wire.decodeFromString(incomingJson)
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

@Dao
internal interface RecordsDao {
    @Query("SELECT * FROM dogs ORDER BY id") suspend fun dogs(): List<Dog>
    @Query("SELECT * FROM encounters ORDER BY id") suspend fun encounters(): List<Encounter>
    @Query("SELECT * FROM dog_photos ORDER BY id") suspend fun photos(): List<Photo>
    @Query("SELECT * FROM tombstones ORDER BY recordType, recordId") suspend fun tombstones(): List<Tombstone>
    @Query("SELECT * FROM pending_groups ORDER BY receivedAt, dogId") suspend fun pending(): List<PendingGroup>
    @Query("SELECT * FROM sync_state WHERE id = 0") suspend fun sync(): SyncState?
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun claimBirthday(row: BirthdayDelivery): Long
    @Query("DELETE FROM birthday_delivery") suspend fun clearBirthdays()
    @Upsert suspend fun putDog(row: Dog)
    @Upsert suspend fun putEncounter(row: Encounter)
    @Upsert suspend fun putPhoto(row: Photo)
    @Upsert suspend fun putTombstone(row: Tombstone)
    @Upsert suspend fun putSync(row: SyncState)
    @Upsert suspend fun putPending(row: PendingGroup)
    @Delete suspend fun deleteDog(row: Dog)
    @Delete suspend fun deleteEncounter(row: Encounter)
    @Delete suspend fun deletePhoto(row: Photo)
    @Delete suspend fun deleteTombstone(row: Tombstone)
    @Delete suspend fun deletePending(row: PendingGroup)
}

@Database(entities = [Dog::class, Encounter::class, Photo::class, Tombstone::class,
    SyncState::class, PendingGroup::class, BirthdayDelivery::class], version = 2, exportSchema = true)
@TypeConverters(Converters::class)
internal abstract class DogDatabase : RoomDatabase() {
    abstract fun records(): RecordsDao
}
