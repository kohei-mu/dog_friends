package com.example.dogfriendlog.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

internal data class Row(val key: Key, val dogId: String, val active: Active? = null, val tombstone: Tombstone? = null) {
    val version get() = active?.versionVector ?: requireNotNull(tombstone).versionVector
    val deleted get() = tombstone != null
    fun tomb(version: Vector, at: Long) =
        Row(key, dogId, tombstone = Tombstone(key.kind, key.id, dogId.takeUnless { key.kind == Kind.DOG }, version, at))
}

internal fun Records.rows(): List<Row> = dogs.map { Row(Key(Kind.DOG, it.id), it.id, active = it) } +
    encounters.map { Row(Key(Kind.ENCOUNTER, it.id), it.dogId, active = it) } +
    photos.map { Row(Key(Kind.PHOTO, it.id), it.dogId, active = it) } +
    tombstones.map { Row(Key(it.recordType, it.recordId), it.dogId ?: it.recordId, tombstone = it) }

internal fun records(rows: Iterable<Row>): Records {
    val active = rows.mapNotNull { it.active }
    return Records(active.filterIsInstance<Dog>().sortedBy { it.id }, active.filterIsInstance<Encounter>().sortedBy { it.id },
        active.filterIsInstance<Photo>().sortedBy { it.id }, rows.mapNotNull { it.tombstone }.sortedWith(compareBy({ it.recordType.name }, { it.recordId })))
}

internal fun Records.validate(localPaths: Boolean = true) {
    val rows = rows()
    require(rows.map { it.key }.distinct().size == rows.size)
    val activeDogs = dogs.map { it.id }.toSet()
    val knownDogs = activeDogs + tombstones.filter { it.recordType == Kind.DOG }.map { it.recordId }
    rows.forEach { row ->
        require(isId(row.key.id) && isId(row.dogId))
        row.version.validate()
        if (row.deleted) {
            val tomb = requireNotNull(row.tombstone)
            require((tomb.dogId == null) == (row.key.kind == Kind.DOG))
            require(row.dogId in knownDogs && tomb.deletedAt in 0..MAX_DATE)
        } else {
            val value = requireNotNull(row.active)
            require(value.createdAt in 0..MAX_DATE && value.updatedAt in 0..MAX_DATE && row.dogId in activeDogs)
            when (value) {
                is Dog -> {
                    value.validate()
                    require(value.fieldVersions.keys == Dog.groups)
                    value.fieldVersions.values.forEach {
                        it.validate()
                        require(it.compare(value.versionVector) in listOf(Order.BEFORE, Order.EQUAL))
                    }
                }
                is Encounter -> value.validate()
                is Photo -> {
                    require(value.sortOrder >= 0 && value.sha256.matches(Regex("[a-f0-9]{64}")))
                    require(if (localPaths) value.relativePath.startsWith("photos/") && value.relativePath.endsWith(".jpg") &&
                        isId(value.relativePath.removePrefix("photos/").removeSuffix(".jpg"))
                    else value.relativePath == "photos/${value.id}.jpg")
                }
            }
        }
    }
    require(photos.map { it.relativePath }.distinct().size == photos.size)
}

internal enum class Pick { LOCAL, INCOMING, BOTH, KEEP, DELETE, CUSTOM }
internal data class Decision(val pick: Pick, val text: String = "")
internal data class ChildImpact(val retained: Int, val deleted: Int, val conflicts: Int)

internal data class Conflict(
    val id: String, val key: Key, val field: String, val local: String, val incoming: String,
    val choices: Set<Pick>, val childrenIfKept: ChildImpact? = null,
)
internal data class GroupMerge(val result: Records?, val conflicts: List<Conflict>)

internal class Merger(private val replica: String, private val now: Long) {
    fun merge(local: Records, incoming: Records, choices: Map<String, Decision> = emptyMap()): GroupMerge {
        val a = local.rows().associateBy { it.key }
        val b = incoming.rows().associateBy { it.key }
        val keys = a.keys + b.keys
        val conflicts = mutableListOf<Conflict>()
        keys.forEach { key -> if (a[key] != null && b[key] != null) verifyPair(a.getValue(key), b.getValue(key)) }
        val dogKey = keys.singleOrNull { it.kind == Kind.DOG } ?: error("犬友単位の統合が必要です")
        val children = keys - dogKey
        val left = a[dogKey]
        val right = b[dogKey]
        val deletion = listOfNotNull(left, right).singleOrNull { it.deleted }
        val live = listOfNotNull(left, right).singleOrNull { !it.deleted }
        val hasUnseenChildren = if (deletion != null && live != null && deletion.version.compare(live.version) != Order.BEFORE) {
            val deletingSide = if (left === deletion) a else b
            val activeSide = if (left === live) a else b
            children.any { key ->
                val child = activeSide[key]?.takeUnless { it.deleted } ?: return@any false
                val marker = deletingSide[key]
                marker == null || !marker.deleted || marker.version.compare(child.version) != Order.AFTER
            }
        } else false

        val parent = if (deletion != null && live != null &&
            (hasUnseenChildren || deletion.version.compare(live.version) == Order.CONCURRENT)
        ) {
            val afterKeeping = children.map { mergeRow(a[it], b[it], emptyMap(), mutableListOf()) }
            val impact = ChildImpact(
                retained = afterKeeping.count { it?.active != null },
                deleted = afterKeeping.count { it?.deleted == true },
                conflicts = afterKeeping.count { it == null },
            )
            deletionConflict(requireNotNull(left), requireNotNull(right), choices, conflicts, impact)
        } else mergeRow(left, right, choices, conflicts)
        // A parent deletion resolves all child candidates in the same transaction.
        val output = when {
            parent == null -> null
            parent.deleted -> listOf(parent) + children.map { forceDelete(a[it], b[it]) }
            else -> listOf(parent) + children.mapNotNull { mergeRow(a[it], b[it], choices, conflicts) }
        }
        val unresolved = conflicts.any { it.id !in choices }
        return GroupMerge(output?.takeUnless { unresolved }?.let(::records)?.also { it.validate() }, conflicts)
    }

    private fun verifyPair(a: Row, b: Row) {
        require(a.dogId == b.dogId)
        val x = a.active
        val y = b.active
        if (x == null || y == null) {
            require(a.deleted == b.deleted || a.version != b.version)
            return
        }
        require(x.createdAt == y.createdAt)
        if (x is Photo && y is Photo) require(x.sha256 == y.sha256)
        val order = a.version.compare(b.version)
        if (order == Order.EQUAL) require(logical(x) == logical(y))
        if (x is Dog && y is Dog) {
            val left = x.fields()
            val right = y.fields()
            Dog.groups.forEach { group ->
                val fieldOrder = x.fieldVersions.getValue(group).compare(y.fieldVersions.getValue(group))
                if (fieldOrder == Order.EQUAL) require(left[group] == right[group])
                when (order) {
                    Order.AFTER -> require(fieldOrder == Order.AFTER || fieldOrder == Order.EQUAL)
                    Order.BEFORE -> require(fieldOrder == Order.BEFORE || fieldOrder == Order.EQUAL)
                    Order.EQUAL -> require(fieldOrder == Order.EQUAL)
                    Order.CONCURRENT -> Unit
                }
            }
        }
    }

    private fun mergeRow(a: Row?, b: Row?, choices: Map<String, Decision>, conflicts: MutableList<Conflict>): Row? {
        if (a == null || b == null) return a ?: b
        if (a.deleted && b.deleted) {
            return a.tomb(a.version.join(b.version), maxOf(a.tombstone!!.deletedAt, b.tombstone!!.deletedAt))
        }
        val order = a.version.compare(b.version)
        if (order == Order.AFTER) return a
        if (order == Order.BEFORE) return b
        if (a.deleted || b.deleted) return deletionConflict(a, b, choices, conflicts)
        val x = requireNotNull(a.active)
        val y = requireNotNull(b.active)
        val merged = a.version.join(b.version)
        val updated = maxOf(x.updatedAt, y.updatedAt)
        if (order == Order.EQUAL) return a.copy(active = versioned(x, merged, updated))
        if (x is Dog && y is Dog) return a.copy(active = mergeDog(a.key, x, y, merged, updated, choices, conflicts))
            .takeIf { it.active != null }
        if (logical(x) == logical(y)) return a.copy(active = versioned(x, merged, updated))
        val conflict = conflict(a.key, "record", text(x), text(y), setOf(Pick.LOCAL, Pick.INCOMING))
        val decision = ask(conflict, choices, conflicts) ?: return null
        return a.copy(active = versioned(if (decision.pick == Pick.LOCAL) x else y, merged.next(replica), now))
    }

    private fun mergeDog(
        key: Key, a: Dog, b: Dog, merged: Vector, updated: Long,
        choices: Map<String, Decision>, conflicts: MutableList<Conflict>,
    ): Dog? {
        val values = a.fields().toMutableMap()
        val versions = a.fieldVersions.toMutableMap()
        val resolved = mutableSetOf<String>()
        var missing = false
        val incoming = b.fields()
        Dog.groups.forEach { group ->
            val left = values.getValue(group)
            val right = incoming.getValue(group)
            val x = versions.getValue(group)
            val y = b.fieldVersions.getValue(group)
            when (x.compare(y)) {
                Order.BEFORE -> { values[group] = right; versions[group] = y }
                Order.AFTER, Order.EQUAL -> Unit
                Order.CONCURRENT -> {
                    versions[group] = x.join(y)
                    if (left != right) {
                        val allowed = setOf(Pick.LOCAL, Pick.INCOMING) + when (group) {
                            "memo" -> setOf(Pick.BOTH, Pick.CUSTOM)
                            "personalityTags" -> setOf(Pick.BOTH)
                            else -> emptySet()
                        }
                        val decision = ask(conflict(key, group, show(left), show(right), allowed), choices, conflicts)
                        if (decision == null) missing = true
                        else {
                            values[group] = when (decision.pick) {
                                Pick.LOCAL -> left
                                Pick.INCOMING -> right
                                Pick.BOTH -> if (group == "memo") JsonPrimitive(listOf(left, right).mapNotNull {
                                    it.jsonPrimitive.contentOrNull
                                }.joinToString("\n").trim()) else JsonArray(((left as JsonArray) + (right as JsonArray)).distinct())
                                Pick.CUSTOM -> decision.text.clean()?.let(::JsonPrimitive) ?: JsonNull
                                else -> error("無効な競合選択")
                            }
                            resolved += group
                        }
                    }
                }
            }
        }
        if (missing) return null
        val version = if (resolved.isEmpty()) merged else merged.next(replica)
        return a.withFields(values).copy(versionVector = version,
            updatedAt = if (resolved.isEmpty()) updated else now,
            fieldVersions = versions + resolved.associateWith { version }).also { it.validate() }
    }

    private fun deletionConflict(a: Row, b: Row, choices: Map<String, Decision>, conflicts: MutableList<Conflict>, children: ChildImpact? = null): Row? {
        val left = a.active
        val right = b.active
        val live = requireNotNull(left ?: right)
        val item = conflict(a.key, "delete", left?.let(::text) ?: "削除", right?.let(::text) ?: "削除",
            setOf(Pick.KEEP, Pick.DELETE), children)
        val decision = ask(item, choices, conflicts) ?: return null
        val version = a.version.join(b.version).next(replica)
        return if (decision.pick == Pick.DELETE) a.tomb(version, now) else {
            a.copy(active = if (live is Dog) live.copy(versionVector = version, updatedAt = now,
                fieldVersions = Dog.groups.associateWith { version }) else versioned(live, version, now), tombstone = null)
        }
    }

    private fun forceDelete(a: Row?, b: Row?): Row {
        val first = requireNotNull(a ?: b)
        val second = if (a != null) b else null
        if (second == null) return if (first.deleted) first else first.tomb(first.version.next(replica), now)
        if (first.deleted && second.deleted) return first.tomb(first.version.join(second.version),
            maxOf(first.tombstone!!.deletedAt, second.tombstone!!.deletedAt))
        if (first.deleted && first.version.compare(second.version) == Order.AFTER) return first
        if (second.deleted && second.version.compare(first.version) == Order.AFTER) return second
        return first.tomb(first.version.join(second.version).next(replica), now)
    }
}

private fun ask(conflict: Conflict, choices: Map<String, Decision>, conflicts: MutableList<Conflict>): Decision? {
    conflicts += conflict
    return choices[conflict.id]?.also { require(it.pick in conflict.choices) }
}

private fun conflict(key: Key, field: String, a: String, b: String, picks: Set<Pick>, children: ChildImpact? = null) =
    Conflict("${key.kind}:${key.id}:$field", key, field, a, b, picks, children)

private fun versioned(row: Active, vector: Vector, updated: Long): Active = when (row) {
    is Dog -> row.copy(versionVector = vector, updatedAt = updated)
    is Encounter -> row.copy(versionVector = vector, updatedAt = updated)
    is Photo -> row.copy(versionVector = vector, updatedAt = updated)
    else -> error("未対応レコード")
}

private fun logical(row: Active): Any = when (val v = versioned(row, emptyMap(), 0)) {
    is Dog -> v.copy(fieldVersions = emptyMap())
    is Photo -> v.copy(relativePath = "")
    else -> v
}

private fun show(value: JsonElement): String = when (value) {
    JsonNull -> "空欄"
    is JsonPrimitive -> value.content
    is JsonArray -> value.joinToString("、") { show(it) }.ifEmpty { "空欄" }
    else -> value.toString()
}

private fun text(row: Active): String = when (row) {
    is Dog -> row.displayName
    is Encounter -> listOfNotNull(java.time.Instant.ofEpochMilli(row.encounteredAt).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime().toString(),
        row.placeName, row.latitude?.let { "$it, ${row.longitude}" }, row.memo).joinToString(" · ")
    is Photo -> "写真 · 順位 ${row.sortOrder + 1}"
    else -> error("未対応レコード")
}
