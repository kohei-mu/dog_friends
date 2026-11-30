package com.example.dogfriendlog

import com.example.dogfriendlog.data.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

class BackupZipTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun jsonBudgetAppliesToImportAndExportAndCleansTemporaryFiles() {
        val replica = newId()
        val version = mapOf(replica to 1L)
        val dog = Dog(newId(), versionVector = version, fieldVersions = Dog.groups.associateWith { version })
        val notes = List(20) {
            Encounter(newId(), dog.id, 10, memo = "犬".repeat(4_500), versionVector = version)
        }
        val records = Records(dogs = listOf(dog), encounters = notes)
        val raw = ByteArrayOutputStream()
        val standard = BackupZip { error("fixture has no photos") }
        standard.write(raw, records, replica, "test", 10) { error("fixture has no photos") }
        val target = File(temp.root, "enough-memory")
        val decoded = standard.read(raw.toByteArray().inputStream(), target)
        assertEquals(records, decoded.records)
        decoded.discard()

        val limited = BackupZip(jsonLimit = 32 * 1024L) { error("fixture has no photos") }
        val rejected = File(temp.root, "not-enough-memory")
        assertThrows(BackupJsonTooLarge::class.java) { limited.read(raw.toByteArray().inputStream(), rejected) }
        assertFalse(rejected.exists())
        assertThrows(BackupJsonTooLarge::class.java) {
            limited.write(ByteArrayOutputStream(), records, replica, "test", 10) { error("fixture has no photos") }
        }
    }
}
