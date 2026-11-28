package com.example.dogfriendlog.data

import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.StreamReadConstraints
import com.fasterxml.jackson.core.StreamReadFeature
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.io.File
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

internal class BackupZip(private val verifyImage: (File) -> Unit) {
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
                            transfer(contents, stream, minOf(if (isPhotoPath(name)) MAX_PHOTO else MAX_JSON, MAX_TOTAL - total), checkCancellation)
                        }
                        require(size == entry.size && checksum.value == entry.crc)
                        total += size
                    }
                }
            }
            archive.delete()
            require("manifest.json" in names && "records.json" in names)
            val manifestJson = strictJson(File(folder, "manifest.json")).jsonObject
            checkTypes(manifestJson, setOf("exportedAt", "formatVersion"), setOf("appVersion", "exportId", "sourceReplicaId"))
            checkTypes(manifestJson.getValue("counts").jsonObject, setOf("dogs", "encounters", "photos", "tombstones"))
            val manifest = wire.decodeFromJsonElement(Manifest.serializer(), manifestJson)
            require(manifest.formatVersion == 3 && isId(manifest.exportId) && isId(manifest.sourceReplicaId)
                && manifest.exportedAt in 0..MAX_DATE && manifest.appVersion.length in 1..100)
            val json = strictJson(File(folder, "records.json")).jsonObject
            require(json.keys == setOf("dogs", "encounters", "photos", "tombstones"))
            require(json.values.sumOf { it.jsonArray.size.toLong() } <= MAX_ENTRIES)
            val converted = json.mapValues { (kind, value) ->
                JsonArray(value.jsonArray.map { raw ->
                    val row = raw.jsonObject
                    val required = when (kind) {
                        "dogs" -> setOf("id", "createdAt", "updatedAt", "fieldVersions")
                        "encounters" -> setOf("id", "dogId", "createdAt", "updatedAt", "encounteredAt")
                        "photos" -> setOf("id", "dogId", "createdAt", "updatedAt", "sortOrder", "sha256", "archivePath")
                        else -> setOf("recordType", "recordId", "deletedAt", "dogId")
                    }
                    require(row.keys.containsAll(required))
                    vectorTypes(row.getValue("versionVector"))
                    when (kind) {
                        "dogs" -> {
                            checkTypes(row, Dog.ageKeys - "ageRecordedOn" + setOf("createdAt", "updatedAt"),
                                setOf("id", "name", "alias", "breed", "sex", "coatColor", "ageRecordedOn", "compatibility",
                                    "ownerName", "ownerFeatures", "usualPlace", "usualTime", "memo"))
                            row["personalityTags"]?.jsonArray?.forEach { require(it is JsonPrimitive && it.isString) }
                            row.getValue("fieldVersions").jsonObject.values.forEach(::vectorTypes)
                            row
                        }
                        "encounters" -> {
                            checkTypes(row, setOf("encounteredAt", "createdAt", "updatedAt", "latitude", "longitude", "locationAccuracyMeters"),
                                setOf("id", "dogId", "placeName", "memo"))
                            row
                        }
                        "photos" -> {
                            require("relativePath" !in row)
                            checkTypes(row, setOf("sortOrder", "createdAt", "updatedAt"), setOf("id", "dogId", "sha256", "archivePath"))
                            JsonObject((row - "archivePath") + ("relativePath" to row.getValue("archivePath")))
                        }
                        else -> {
                            checkTypes(row, setOf("deletedAt"), setOf("recordId", "recordType", "dogId"))
                            row
                        }
                    }
                })
            }
            val records = wire.decodeFromJsonElement(Records.serializer(), JsonObject(converted))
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
        val raw = wire.encodeToJsonElement(Records.serializer(), records).jsonObject
        val photos = raw.getValue("photos").jsonArray.map {
            val row = it.jsonObject
            JsonObject((row - "relativePath") + ("archivePath" to JsonPrimitive("photos/${row.getValue("id").jsonPrimitive.content}.jpg")))
        }
        val json = JsonObject(raw + ("photos" to JsonArray(photos))).toString().encodeToByteArray()
        require(manifest.size <= MAX_JSON && json.size <= MAX_JSON)
        var total = manifest.size.toLong() + json.size
        ZipOutputStream(output.buffered()).use { zip ->
            fun entry(name: String, write: () -> Unit) {
                zip.putNextEntry(ZipEntry(name))
                write()
                zip.closeEntry()
            }
            entry("manifest.json") { zip.write(manifest) }
            entry("records.json") { zip.write(json) }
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

private fun strictJson(file: File): JsonElement {
    jsonParser.createParser(file).use { parser ->
        require(parser.nextToken() == com.fasterxml.jackson.core.JsonToken.START_OBJECT)
        parser.skipChildren()
        require(parser.nextToken() == null)
    }
    return wire.parseToJsonElement(file.readText(Charsets.UTF_8))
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
