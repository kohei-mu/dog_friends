package com.example.dogfriendlog

import com.example.dogfriendlog.data.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import kotlin.system.measureTimeMillis

class StatisticsTest {
    @Test fun nextBirthdayHandlesUnknownYearAndLeapDay() {
        val leapDog = Dog(newId(), birthMonth = 2, birthDay = 29)
        assertEquals(LocalDate.of(2026, 2, 28), nextBirthday(leapDog, LocalDate.of(2026, 2, 28)))
        assertEquals(LocalDate.of(2028, 2, 29), nextBirthday(leapDog, LocalDate.of(2027, 3, 1)))
        assertNull(nextBirthday(leapDog.copy(birthYear = 2024, birthDay = null), LocalDate.of(2026, 1, 1)))
    }

    @Test fun monthlyStatisticsUseLocalDatesAndDistinguishUnvisitedDogs() {
        val zone = ZoneId.of("Asia/Tokyo")
        val today = LocalDate.of(2026, 11, 28)
        fun time(date: LocalDate) = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val frequent = Dog(newId(), breed = "柴犬", createdAt = time(today.withDayOfMonth(1)))
        val overdue = Dog(newId(), breed = "柴犬")
        val unvisited = Dog(newId(), birthMonth = 12, birthDay = 1)
        val rows = Records(dogs = listOf(frequent, overdue, unvisited), encounters = listOf(
            Encounter(newId(), frequent.id, time(today)), Encounter(newId(), frequent.id, time(today.minusDays(10))),
            Encounter(newId(), overdue.id, time(today.minusDays(30)))))
        val result = statistics(rows, today, zone)
        assertEquals(3, result.total)
        assertEquals(1, result.newThisMonth)
        assertEquals(2, result.visitsThisMonth)
        assertEquals(listOf("柴犬" to 2, "不明" to 1), result.breeds)
        assertEquals(listOf(frequent to 2, overdue to 1), result.leaders)
        assertEquals(listOf(overdue), result.overdue)
        assertEquals(listOf(unvisited), result.unvisited)
        assertEquals(unvisited, result.birthdays.single().dog)
    }

    @Test fun searchFixtureThousandDogsAndTenThousandVisits() {
        val profiles = List(1_000) { Dog(newId(), name = "犬友$it", breed = "柴犬") }
        val visits = profiles.flatMap { dog -> List(10) { Encounter(newId(), dog.id, it.toLong(), "Ａ公園") } }
        val found = findDogs(profiles, visits, "a公園", Filters(), Sort.RECENT)
        assertEquals(1_000, found.size)
        val elapsed = measureTimeMillis {
            assertEquals(1_000, findDogs(profiles, visits, "a公園", Filters(), Sort.COUNT).size)
        }
        println("検索 1000犬・10000遭遇 (JVM, 2回目): ${elapsed}ms")
    }
}
