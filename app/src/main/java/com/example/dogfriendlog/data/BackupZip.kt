package com.example.dogfriendlog.data

import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.JsonToken
import com.fasterxml.jackson.core.StreamReadConstraints
import com.fasterxml.jackson.core.StreamReadFeature
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.CRC32
import java.util.zip.CheckedOutputStream
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

private const val MAX_JSON = 64L * 1024 * 1024
private const val MAX_PHOTO = 20L * 1024 * 1024
private const val MAX_TOTAL = 2L * 1024 * 1024 * 1024
private const val MAX_ENTRIES = 100_000
// A row can have 14 vectors of 1024 entries, including every Dog field vector.
private const val MAX_JSON_ROW = 2L * 1024 * 1024

internal class BackupJsonTooLarge : IOException("バックアップのJSONが端末で処理できるサイズを超えています。")
private val jsonParser = JsonFactory.builder()
    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
    .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(20).maxStringLength(16_000).maxNumberLength(32).build())
    .build()

@Serializable
internal data class Counts(val dogs: Int, val encounters: Int, val photos: Int, val tombstones: Int)
internal fun Records.counts() = Counts(dogs.size, encounters.size, photos.size, tombstones.size)
@Serializable
internal data class Manifest(
    val formatVersion: Int, val exportedAt: Long, val appVersion: String, val exportId: String,
    val sourceReplicaId: String, val counts: Counts,
)

internal data class Extracted(val records: Records, val folder: File) {
    fun discard() { folder.deleteRecursively() }
    fun photo(row: Photo) = File(folder, row.relativePath.removePrefix("photos/"))
}

internal class BackupZip(
    // Room, the merge preview, and the UI also need heap while decoded records are live.
    private val jsonLimit: Long = minOf(MAX_JSON, Runtime.getRuntime().maxMemory() / 4),
    private val verifyImage: (File) -> Unit,
) {
    init {
        require(jsonLimit in 1..MAX_JSON)
    }

    fun read(input: InputStream, folder: File, checkCancellation: () -> Unit = {}): Extracted {
        require(folder.mkdir())
        try {
            val names = mutableSetOf<String>()
            var total = 0L
            val archive = File(folder, "incoming.zip")
            archive.outputStream().use { transfer(input, it, MAX_TOTAL + 128L * 1024 * 1024, checkCancellation) }
            ZipFile(archive).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val name = entry.name
                    require(!entry.isDirectory && (name in listOf("manifest.json", "records.json") || isPhotoPath(name)))
                    require(names.add(name) && names.size <= MAX_ENTRIES)
                    val out = File(folder, name.removePrefix("photos/"))
                    val checksum = CRC32()
                    zip.getInputStream(entry).use { contents ->
                        val size = CheckedOutputStream(out.outputStream(), checksum).use { stream ->
                            if (isPhotoPath(name)) {
                                transfer(contents, stream, minOf(MAX_PHOTO, MAX_TOTAL - total), checkCancellation)
                            } else {
                                val limited = JsonOutput(stream, minOf(jsonLimit, MAX_TOTAL - total))
                                transfer(contents, limited, MAX_TOTAL - total, checkCancellation)
                            }
                        }
                        require(size == entry.size && checksum.value == entry.crc)
                        total += size
                    }
                }
            }
            archive.delete()
            require("manifest.json" in names && "records.json" in names)
            val manifestJson = parse(File(folder, "manifest.json")) { parser ->
                require(parser.nextToken() == JsonToken.START_OBJECT)
                readObject(parser).also { require(parser.nextToken() == null) }
            }
            checkTypes(manifestJson, setOf("exportedAt", "formatVersion"), setOf("appVersion", "exportId", "sourceReplicaId"))
            checkTypes(manifestJson.getValue("counts").jsonObject, setOf("dogs", "encounters", "photos", "tombstones"))
            val manifest = wire.decodeFromJsonElement(Manifest.serializer(), manifestJson)
            require(manifest.formatVersion == 3 && isId(manifest.exportId) && isId(manifest.sourceReplicaId)
                && manifest.exportedAt in 0..MAX_DATE && manifest.appVersion.length in 1..100)
            val records = readRecords(File(folder, "records.json"), checkCancellation)
            records.validate(localPaths = false)
            require(records.counts() == manifest.counts)
            require(names == records.photos.map { it.relativePath }.toSet() + setOf("manifest.json", "records.json"))
            val extracted = Extracted(records, folder)
            records.photos.forEach { checkCancellation(); verify(it, extracted.photo(it)) }
            return extracted
        } catch (e: Exception) {
            folder.deleteRecursively()
            throw e
        }
    }

    fun write(output: OutputStream, records: Records, replica: String, appVersion: String, time: Long, file: (Photo) -> File) {
        records.validate()
        require(records.rows().size <= MAX_ENTRIES && records.photos.size <= MAX_ENTRIES - 2 && isId(replica))
        val manifest = wire.encodeToString(Manifest(3, time, appVersion, newId(), replica, records.counts())).encodeToByteArray()
        var total = 0L
        ZipOutputStream(output.buffered()).use { zip ->
            fun entry(name: String, write: () -> Unit) {
                zip.putNextEntry(ZipEntry(name))
                write()
                zip.closeEntry()
            }
            entry("manifest.json") {
                val json = JsonOutput(zip, jsonLimit)
                json.write(manifest)
                total += json.size
            }
            entry("records.json") {
                val json = JsonOutput(zip, jsonLimit)
                writeRecords(records, json)
                total += json.size
            }
            records.photos.forEach { photo ->
                val jpeg = file(photo)
                verify(photo, jpeg)
                entry("photos/${photo.id}.jpg") {
                    jpeg.inputStream().use { total += transfer(it, zip, minOf(MAX_PHOTO, MAX_TOTAL - total)) }
                }
            }
        }
    }

    private fun verify(photo: Photo, file: File) {
        require(file.isFile && file.length() in 1..MAX_PHOTO && file.sha256() == photo.sha256)
        verifyImage(file)
    }
}

private fun isPhotoPath(name: String) = name.startsWith("photos/") && name.endsWith(".jpg") &&
    isId(name.removePrefix("photos/").removeSuffix(".jpg"))

private fun <T> parse(file: File, read: (JsonParser) -> T): T =
    InputStreamReader(file.inputStream(), Charsets.UTF_8.newDecoder()).buffered().use { reader ->
        jsonParser.createParser(reader).use(read)
    }

private fun readObject(parser: JsonParser): JsonObject {
    require(parser.currentToken() == JsonToken.START_OBJECT)
    val bytes = ByteArrayOutputStream()
    jsonParser.createGenerator(JsonOutput(bytes, MAX_JSON_ROW)).use { it.copyCurrentStructure(parser) }
    return wire.parseToJsonElement(bytes.toString(Charsets.UTF_8.name())).jsonObject
}

private fun readRecords(file: File, checkCancellation: () -> Unit): Records = parse(file) { parser ->
    require(parser.nextToken() == JsonToken.START_OBJECT)
    val dogs = mutableListOf<Dog>()
    val encounters = mutableListOf<Encounter>()
    val photos = mutableListOf<Photo>()
    val tombstones = mutableListOf<Tombstone>()
    val available = setOf("dogs", "encounters", "photos", "tombstones")
    val seen = mutableSetOf<String>()
    var count = 0
    while (parser.nextToken() != JsonToken.END_OBJECT) {
        require(parser.currentToken() == JsonToken.FIELD_NAME)
        val type = parser.currentName()
        require(type in available && seen.add(type))
        require(parser.nextToken() == JsonToken.START_ARRAY)
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            checkCancellation()
            require(++count <= MAX_ENTRIES)
            val row = readObject(parser)
            vectorTypes(row.getValue("versionVector"))
            when (type) {
                "dogs" -> {
                    require(row.keys.containsAll(setOf("id", "createdAt", "updatedAt", "fieldVersions")))
                    checkTypes(row, Dog.ageKeys - "ageRecordedOn" + setOf("createdAt", "updatedAt"),
                        setOf("id", "name", "alias", "breed", "sex", "coatColor", "ageRecordedOn", "compatibility",
                            "ownerName", "ownerFeatures", "usualPlace", "usualTime", "memo"))
                    row["personalityTags"]?.jsonArray?.forEach { require(it is JsonPrimitive && it.isString) }
                    row.getValue("fieldVersions").jsonObject.values.forEach(::vectorTypes)
                    dogs += wire.decodeFromJsonElement(Dog.serializer(), row)
                }
                "encounters" -> {
                    require(row.keys.containsAll(setOf("id", "dogId", "createdAt", "updatedAt", "encounteredAt")))
                    checkTypes(row, setOf("encounteredAt", "createdAt", "updatedAt", "latitude", "longitude", "locationAccuracyMeters"),
                        setOf("id", "dogId", "placeName", "memo"))
                    encounters += wire.decodeFromJsonElement(Encounter.serializer(), row)
                }
                "photos" -> {
                    require(row.keys.containsAll(setOf("id", "dogId", "createdAt", "updatedAt", "sortOrder", "sha256", "archivePath")))
                    require("relativePath" !in row)
                    checkTypes(row, setOf("sortOrder", "createdAt", "updatedAt"), setOf("id", "dogId", "sha256", "archivePath"))
                    val converted = JsonObject((row - "archivePath") + ("relativePath" to row.getValue("archivePath")))
                    photos += wire.decodeFromJsonElement(Photo.serializer(), converted)
                }
                "tombstones" -> {
                    require(row.keys.containsAll(setOf("recordType", "recordId", "deletedAt", "dogId")))
                    checkTypes(row, setOf("deletedAt"), setOf("recordId", "recordType", "dogId"))
                    tombstones += wire.decodeFromJsonElement(Tombstone.serializer(), row)
                }
            }
        }
    }
    require(seen == available && parser.nextToken() == null)
    Records(dogs, encounters, photos, tombstones)
}

private fun writeRecords(records: Records, output: OutputStream) {
    fun write(value: String) = output.write(value.encodeToByteArray())
    fun <T> array(name: String, rows: List<T>, encode: (T) -> String) {
        write("\"$name\":[")
        rows.forEachIndexed { index, row ->
            if (index != 0) write(",")
            write(encode(row))
        }
        write("]")
    }
    write("{")
    array("dogs", records.dogs) { wire.encodeToString(it) }
    write(",")
    array("encounters", records.encounters) { wire.encodeToString(it) }
    write(",")
    array("photos", records.photos) { photo ->
        val row = wire.encodeToJsonElement(Photo.serializer(), photo).jsonObject
        JsonObject((row - "relativePath") + ("archivePath" to JsonPrimitive("photos/${photo.id}.jpg"))).toString()
    }
    write(",")
    array("tombstones", records.tombstones) { wire.encodeToString(it) }
    write("}")
}

private class JsonOutput(private val destination: OutputStream, private val limit: Long) : OutputStream() {
    var size: Long = 0
        private set

    override fun write(byte: Int) {
        add(1)
        destination.write(byte)
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        add(length)
        destination.write(bytes, offset, length)
    }

    private fun add(length: Int) {
        if (size + length > limit) throw BackupJsonTooLarge()
        size += length
    }
}

private fun vectorTypes(json: JsonElement) {
    require(json.jsonObject.size <= 1024)
    json.jsonObject.values.forEach { value ->
        require(value is JsonPrimitive && !value.isString && (value.longOrNull ?: 0) > 0)
    }
}

private fun checkTypes(obj: JsonObject, numeric: Set<String>, strings: Set<String> = emptySet()) {
    numeric.forEach { key -> obj[key]?.takeUnless { it is JsonNull }?.let {
        require(it is JsonPrimitive && !it.isString && it.doubleOrNull?.isFinite() == true)
    } }
    strings.forEach { key -> obj[key]?.takeUnless { it is JsonNull }?.let {
        require(it is JsonPrimitive && it.isString)
    } }
}

private fun transfer(input: InputStream, output: OutputStream, max: Long, checkCancellation: () -> Unit = {}): Long {
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        checkCancellation()
        val count = input.read(buffer)
        if (count == -1) return total
        total += count
        require(total <= max)
        output.write(buffer, 0, count)
    }
}
