package com.example.dogfriendlog

import com.example.dogfriendlog.data.*
import org.junit.Assert.*
import org.junit.Test

class EncounterTest {
    @Test fun optionalCoordinatesAndAccuracy() {
        val encounter = Encounter(newId(), newId(), 10, "公園")
        encounter.validate(10)
        encounter.copy(latitude = 35.0, longitude = 139.0, locationAccuracyMeters = 250f).validate(10)
        assertThrows(IllegalArgumentException::class.java) { encounter.copy(latitude = 35.0).validate(10) }
        assertThrows(IllegalArgumentException::class.java) { encounter.copy(latitude = Double.NaN, longitude = 139.0).validate(10) }
        assertThrows(IllegalArgumentException::class.java) { encounter.copy(locationAccuracyMeters = 1f).validate(10) }
        assertThrows(IllegalArgumentException::class.java) { encounter.validate(9) }
    }

    @Test fun undoAdvancesVectorAndDeletesOnlyTheVisit() {
        val replica = newId()
        val visit = Encounter(newId(), newId(), 10, versionVector = mapOf(replica to 1L))
        val removed = visit.deleted(Kind.ENCOUNTER, visit.dogId, replica, 11)
        assertEquals(visit.id, removed.recordId)
        assertEquals(visit.dogId, removed.dogId)
        assertEquals(Order.AFTER, removed.versionVector.compare(visit.versionVector))
    }
}
