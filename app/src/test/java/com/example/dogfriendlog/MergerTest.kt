package com.example.dogfriendlog

import com.example.dogfriendlog.data.*
import org.junit.Assert.*
import org.junit.Test

class MergerTest {
    private val a = newId()
    private val b = newId()
    private val c = newId()
    private val original = Dog(newId(), name = "むぎ", createdAt = 10, updatedAt = 10,
        versionVector = mapOf(a to 1), fieldVersions = Dog.groups.associateWith { mapOf(a to 1) })
    private fun edit(replica: String, value: Dog, vararg fields: String): Dog {
        val version = value.versionVector.next(replica)
        return value.copy(versionVector = version, updatedAt = if (replica == a) 5 else 20,
            fieldVersions = value.fieldVersions + fields.associateWith { version })
    }
    private fun group(dog: Dog) = Records(dogs = listOf(dog))
    private fun merge(x: Dog, y: Dog, vararg decisions: Pair<String, Decision>) =
        Merger(c, 30).merge(group(x), group(y), decisions.toMap())

    @Test fun compareMissingComponentsJoinAndOverflow() {
        val va = mapOf(a to 2L)
        val vb = mapOf(a to 1L, b to 2L)
        assertEquals(Order.CONCURRENT, va.compare(vb))
        assertEquals(Order.EQUAL, va.compare(va))
        assertEquals(Order.BEFORE, original.versionVector.compare(va))
        assertEquals(Order.AFTER, va.compare(original.versionVector))
        assertEquals(mapOf(a to 2L, b to 2L), va.join(vb))
        assertThrows(ArithmeticException::class.java) { mapOf(a to Long.MAX_VALUE).next(a) }
    }

    @Test fun unrelatedFieldsConvergeDespiteReversedClock() {
        val left = edit(a, original.copy(name = null), "name")
        val right = edit(b, original.copy(personalityTags = listOf("おだやか")), "personalityTags")
        val together = merge(left, right).result!!.dogs.single()
        assertNull(together.name)
        assertEquals(listOf("おだやか"), together.personalityTags)
        assertEquals(left.versionVector.join(right.versionVector), together.versionVector)
        assertEquals(left.fieldVersions["name"], together.fieldVersions["name"])
        assertEquals(right.fieldVersions["personalityTags"], together.fieldVersions["personalityTags"])
        assertEquals(together, merge(together, left).result!!.dogs.single())
        assertEquals(together, merge(right, left).result!!.dogs.single())
    }

    @Test fun sameValuesJoinButDifferentValuesCanBeResolvedPerField() {
        val left = edit(a, original.copy(name = "こむぎ", memo = "広場"), "name", "memo")
        val right = edit(b, original.copy(name = "こむぎ", memo = "ベンチ"), "name", "memo")
        val sameName = merge(left, right).conflicts.single()
        assertEquals("memo", sameName.field)
        val different = right.copy(name = "ぽち")
        val conflicts = merge(left, different).conflicts.associateBy { it.field }
        assertEquals(setOf("name", "memo"), conflicts.keys)
        val resolved = merge(left, different, conflicts.getValue("name").id to Decision(Pick.INCOMING),
            conflicts.getValue("memo").id to Decision(Pick.BOTH)).result!!.dogs.single()
        assertEquals("ぽち", resolved.name)
        assertEquals("広場\nベンチ", resolved.memo)
        assertEquals(1L, resolved.versionVector[c])
        assertEquals(resolved.versionVector, resolved.fieldVersions["memo"])
        assertEquals(original.fieldVersions["age"], resolved.fieldVersions["age"])
        assertTrue(merge(resolved, different).conflicts.isEmpty())
    }

    @Test fun independentResolutionsMeetAsNewConflict() {
        val left = edit(a, original.copy(name = "こむぎ"), "name")
        val right = edit(b, original.copy(name = "ぽち"), "name")
        val item = merge(left, right).conflicts.single()
        val one = Merger(a, 31).merge(group(left), group(right), mapOf(item.id to Decision(Pick.LOCAL))).result!!
        val two = Merger(b, 32).merge(group(left), group(right), mapOf(item.id to Decision(Pick.INCOMING))).result!!
        assertEquals("name", Merger(c, 33).merge(one, two).conflicts.single().field)
    }

    @Test fun ageIsAtomicAndInvalidFieldMetadataRejected() {
        val left = edit(a, original.copy(birthMonth = 2, birthDay = 29), "age")
        val right = edit(b, original.copy(birthYear = 2022, birthMonth = 3, birthDay = 1), "age")
        val item = merge(left, right).conflicts.single()
        assertEquals("age", item.field)
        val merged = merge(left, right, item.id to Decision(Pick.LOCAL)).result!!.dogs.single()
        assertNull(merged.birthYear)
        assertEquals(29, merged.birthDay)
        assertThrows(IllegalArgumentException::class.java) { group(left.copy(fieldVersions = left.fieldVersions - "age")).validate() }
        assertThrows(IllegalArgumentException::class.java) { merge(left, original.copy(name = "不整合")) }
        assertThrows(IllegalArgumentException::class.java) { merge(original, original.copy(name = "不整合")) }
        val invalid = original.copy(versionVector = mapOf(a to 2, b to 1), fieldVersions =
            original.fieldVersions + ("name" to mapOf(b to 1)))
        assertThrows(IllegalArgumentException::class.java) { merge(original, invalid) }
    }

    @Test fun dogDeleteChecksUnseenChildrenAndBothChoicesConverge() {
        val deleted = Records(tombstones = listOf(original.deleted(Kind.DOG, null, a, 16)))
        val child = Encounter(newId(), original.id, 12, createdAt = 12, updatedAt = 12, versionVector = mapOf(b to 1))
        val incoming = group(original).copy(encounters = listOf(child))
        val engine = Merger(c, 20)
        val item = engine.merge(deleted, incoming).conflicts.single()
        assertEquals(ChildImpact(retained = 1, deleted = 0, conflicts = 0), item.childrenIfKept)
        val kept = engine.merge(deleted, incoming, mapOf(item.id to Decision(Pick.KEEP))).result!!
        assertEquals(listOf(child), kept.encounters)
        assertTrue(engine.merge(kept, deleted).conflicts.isEmpty())
        val removed = engine.merge(deleted, incoming, mapOf(item.id to Decision(Pick.DELETE))).result!!
        assertEquals(setOf(Kind.DOG, Kind.ENCOUNTER), removed.tombstones.map { it.recordType }.toSet())
        assertEquals(removed, engine.merge(removed, incoming).result)
    }

    @Test fun parallelDeleteAndProfileEditIsExplicitAndOldVersionsCannotUndoIt() {
        val deletion = Records(tombstones = listOf(original.deleted(Kind.DOG, null, a, 16)))
        val active = group(edit(b, original.copy(ownerName = "花"), "ownerName"))
        val engine = Merger(c, 30)
        val key = engine.merge(deletion, active).conflicts.single().id
        for (decision in listOf(Pick.KEEP, Pick.DELETE)) {
            val resolved = engine.merge(deletion, active, mapOf(key to Decision(decision))).result!!
            assertEquals(resolved, engine.merge(resolved, active).result)
            assertEquals(resolved, engine.merge(resolved, deletion).result)
        }
    }
}
