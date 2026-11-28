package com.example.dogfriendlog

import com.example.dogfriendlog.data.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class ProfilesTest {
    @Test fun anonymousProfilesAndKanaSearchWithCombinedFilters() {
        val dog = Dog(newId(), alias = "ﾎﾟﾁ", breed = "柴犬", sex = "MALE")
        val other = Dog(newId(), alias = "ぽち", breed = "秋田犬", sex = "FEMALE")
        val list = listOf(dog, other)
        assertEquals("名前不明の犬", Dog(newId()).displayName)
        assertEquals(setOf(dog, other), findDogs(list, emptyList(), "ポチ", Filters(nameless = true), Sort.NAME).toSet())
        assertEquals(listOf(other), findDogs(list, emptyList(), "ぽち", Filters(setOf("秋田犬"), setOf("MALE","FEMALE")), Sort.RECENT))
        val visits = listOf(Encounter(newId(), dog.id, 100, "Ａ公園"))
        assertEquals(listOf(dog), findDogs(list, visits, "a公園", Filters(), Sort.RECENT))
    }

    @Test fun birthdayValidationAndAge() {
        val today = LocalDate.of(2026, 11, 28)
        val dog = Dog(newId(), birthYear = 2020, birthMonth = 2, birthDay = 29)
        dog.validate(today)
        assertEquals("6歳", dog.age(today))
        assertThrows(Exception::class.java) { dog.copy(birthYear = 2021).validate(today) }
        assertThrows(Exception::class.java) { dog.copy(birthMonth = null).validate(today) }
        dog.copy(birthYear = null).validate(today)
    }
}
