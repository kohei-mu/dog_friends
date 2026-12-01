package com.example.dogfriendlog.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.text.Normalizer
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID

internal val wire = Json { encodeDefaults = true }
internal fun newId() = UUID.randomUUID().toString()
internal fun isId(value: String) = runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
internal typealias Vector = Map<String, Long>
internal enum class Order { BEFORE, EQUAL, AFTER, CONCURRENT }
internal fun Vector.compare(other: Vector): Order {
    val keys = this.keys + other.keys
    val lower = keys.any { getOrDefault(it, 0) < other.getOrDefault(it, 0) }
    val higher = keys.any { getOrDefault(it, 0) > other.getOrDefault(it, 0) }
    return when {
        lower && higher -> Order.CONCURRENT
        lower -> Order.BEFORE
        higher -> Order.AFTER
        else -> Order.EQUAL
    }
}
internal fun Vector.join(other: Vector): Vector =
    (keys + other.keys).sorted().associateWith { maxOf(getOrDefault(it, 0), other.getOrDefault(it, 0)) }
        .also { it.validate() }
internal fun Vector.next(replica: String): Vector =
    (this + (replica to Math.addExact(getOrDefault(replica, 0), 1))).also { it.validate() }
internal fun Vector.validate() {
    require(isNotEmpty() && size <= 1024 && all { (id, value) -> isId(id) && value > 0 })
}

@Serializable
internal enum class Kind { DOG, ENCOUNTER, PHOTO }
internal data class Key(val kind: Kind, val id: String)

internal interface Active {
    val id: String
    val createdAt: Long
    val updatedAt: Long
    val versionVector: Vector
}

@Serializable
@Entity(tableName = "dogs")
internal data class Dog(
    @PrimaryKey override val id: String,
    val name: String? = null,
    val alias: String? = null,
    val breed: String? = null,
    val sex: String = "UNKNOWN",
    val coatColor: String? = null,
    val birthYear: Int? = null,
    val birthMonth: Int? = null,
    val birthDay: Int? = null,
    val estimatedAgeMonths: Int? = null,
    val ageRecordedOn: String? = null,
    val personalityTags: List<String> = emptyList(),
    val compatibility: String = "UNKNOWN",
    val ownerName: String? = null,
    val ownerFeatures: String? = null,
    val usualPlace: String? = null,
    val usualTime: String? = null,
    val memo: String? = null,
    override val createdAt: Long = 0,
    override val updatedAt: Long = 0,
    override val versionVector: Vector = emptyMap(),
    val fieldVersions: Map<String, Vector> = emptyMap(),
) : Active {
    val displayName get() = name ?: alias ?: "名前不明の犬"
    fun fields(): Map<String, JsonElement> {
        val values = wire.encodeToJsonElement(serializer(), this) as JsonObject
        return groups.associateWith { group ->
            if (group == "age") JsonObject(values.filterKeys { it in ageKeys }) else values.getValue(group)
        }
    }
    fun withFields(fields: Map<String, JsonElement>): Dog {
        val values = wire.encodeToJsonElement(serializer(), this) as JsonObject
        return wire.decodeFromJsonElement(serializer(), JsonObject(values + (fields - "age") + (fields["age"] as? JsonObject).orEmpty()))
    }
    fun validate(today: LocalDate? = null) {
        validateStrings(100 to name, 100 to alias, 100 to breed, 100 to coatColor, 100 to ownerName,
            500 to ownerFeatures, 200 to usualPlace, 100 to usualTime, 5000 to memo)
        require(sex in listOf("UNKNOWN", "MALE", "FEMALE"))
        require(compatibility in listOf("UNKNOWN", "GOOD", "NEUTRAL", "CAUTION"))
        require(personalityTags.size <= 20 && personalityTags.distinct() == personalityTags)
        validateStrings(*personalityTags.map { 30 to it }.toTypedArray())
        birthYear?.let { require(it in 1900..(today?.year ?: 9999)) }
        birthMonth?.let {
            require(it in 1..12 && (birthYear != null || birthDay != null))
            birthDay?.let { day ->
                val date = LocalDate.of(birthYear ?: 2000, it, day)
                if (today != null && birthYear != null) require(date <= today)
            }
            if (today != null && birthYear != null && birthDay == null) {
                require(YearMonth.of(birthYear, it) <= YearMonth.from(today))
            }
        }
        require(birthDay == null || birthMonth != null)
        require((estimatedAgeMonths == null) == (ageRecordedOn == null))
        estimatedAgeMonths?.let { require(it >= 0 && birthYear == null) }
        ageRecordedOn?.let { require(LocalDate.parse(it).toString() == it) }
    }

    fun age(today: LocalDate): String? {
        val months = if (birthYear != null) {
            ChronoUnit.MONTHS.between(LocalDate.of(birthYear, birthMonth ?: 1, birthDay ?: 1), today)
        } else if (estimatedAgeMonths != null && ageRecordedOn != null) {
            estimatedAgeMonths.toLong() + ChronoUnit.MONTHS.between(LocalDate.parse(ageRecordedOn), today).coerceAtLeast(0)
        } else return null
        val safe = months.coerceAtLeast(0)
        val prefix = if (birthYear == null || birthMonth == null || birthDay == null) "約" else ""
        return if (safe < 12) "${prefix}${safe}か月" else "${prefix}${safe / 12}歳"
    }

    companion object {
        val ageKeys = setOf("birthYear", "birthMonth", "birthDay", "estimatedAgeMonths", "ageRecordedOn")
        val groups = setOf("name", "alias", "breed", "sex", "coatColor", "age", "personalityTags",
            "compatibility", "ownerName", "ownerFeatures", "usualPlace", "usualTime", "memo")
    }
}

@Serializable
@Entity(tableName = "encounters",
    foreignKeys = [ForeignKey(entity = Dog::class, parentColumns = ["id"], childColumns = ["dogId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("encounteredAt"), Index("dogId", "encounteredAt")])
internal data class Encounter(
    @PrimaryKey override val id: String,
    val dogId: String,
    val encounteredAt: Long,
    val placeName: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val locationAccuracyMeters: Float? = null,
    val memo: String? = null,
    override val createdAt: Long = 0,
    override val updatedAt: Long = 0,
    override val versionVector: Vector = emptyMap(),
) : Active {
    fun validate(now: Long? = null) {
        validateStrings(200 to placeName, 5000 to memo)
        require(encounteredAt in 0..(now ?: MAX_DATE))
        require((latitude == null) == (longitude == null))
        require(latitude == null || (latitude in -90.0..90.0 && longitude!! in -180.0..180.0))
        require(locationAccuracyMeters == null || (latitude != null && locationAccuracyMeters.isFinite() && locationAccuracyMeters >= 0))
    }
}

@Serializable
@Entity(tableName = "dog_photos",
    foreignKeys = [ForeignKey(entity = Dog::class, parentColumns = ["id"], childColumns = ["dogId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("dogId"), Index(value = ["relativePath"], unique = true)])
internal data class Photo(
    @PrimaryKey override val id: String,
    val dogId: String,
    val relativePath: String,
    val sortOrder: Int,
    val sha256: String,
    override val createdAt: Long = 0,
    override val updatedAt: Long = 0,
    override val versionVector: Vector = emptyMap(),
) : Active

@Serializable
@Entity(tableName = "tombstones", primaryKeys = ["recordType", "recordId"])
internal data class Tombstone(
    val recordType: Kind,
    val recordId: String,
    val dogId: String?,
    val versionVector: Vector,
    val deletedAt: Long,
)

internal const val MAX_DATE = 253402300799999L
internal fun String.clean() = trim().ifEmpty { null }
private fun validateStrings(vararg values: Pair<Int, String?>) {
    require(values.all { (limit, s) -> s == null || (s.isNotEmpty() && s == s.trim() && s.length <= limit) })
}

internal fun normalized(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKC)
    .lowercase(Locale.ROOT).map { if (it in 'ァ'..'ヶ') it - 0x60 else it }.joinToString("").trim()

internal enum class Sort { RECENT, NEW, NAME, COUNT }
internal data class Filters(
    val breeds: Set<String> = emptySet(), val sexes: Set<String> = emptySet(),
    val compatibility: Set<String> = emptySet(), val nameless: Boolean = false,
)
internal fun findDogs(dogs: List<Dog>, encounters: List<Encounter>, query: String, filters: Filters, sort: Sort): List<Dog> {
    val history = encounters.groupBy { it.dogId }
    val needle = normalized(query)
    val comparator = when (sort) {
        Sort.RECENT -> compareByDescending<Dog> { dog -> history[dog.id]?.maxOfOrNull { it.encounteredAt } }
        Sort.NEW -> compareByDescending { it.createdAt }
        Sort.NAME -> compareBy { normalized(it.displayName) }
        Sort.COUNT -> compareByDescending { history[it.id]?.size ?: 0 }
    }
    return dogs.filter { dog ->
        (filters.breeds.isEmpty() || dog.breed.orEmpty() in filters.breeds) &&
            (filters.sexes.isEmpty() || dog.sex in filters.sexes) &&
            (filters.compatibility.isEmpty() || dog.compatibility in filters.compatibility) &&
            (!filters.nameless || dog.name == null) &&
            (needle.isEmpty() || (listOf(dog.name, dog.alias, dog.breed, dog.coatColor, dog.ownerName, dog.memo,
                dog.ownerFeatures, dog.usualPlace) + dog.personalityTags + history[dog.id].orEmpty().map { it.placeName })
                .filterNotNull().any { normalized(it).contains(needle) })
    }.sortedWith(comparator.thenBy { it.id })
}
