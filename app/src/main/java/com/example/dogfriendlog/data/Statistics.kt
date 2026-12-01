package com.example.dogfriendlog.data

import java.time.Instant
import java.time.LocalDate
import java.time.MonthDay
import java.time.YearMonth
import java.time.ZoneId

internal data class Birthday(val dog: Dog, val next: LocalDate)
internal data class Statistics(
    val total: Int, val newThisMonth: Int, val visitsThisMonth: Int, val breeds: List<Pair<String, Int>>,
    val leaders: List<Pair<Dog, Int>>, val overdue: List<Dog>, val unvisited: List<Dog>, val birthdays: List<Birthday>,
)

internal fun nextBirthday(dog: Dog, today: LocalDate): LocalDate? {
    val month = dog.birthMonth ?: return null
    val day = dog.birthDay ?: return null
    val birthday = MonthDay.of(month, day)
    return birthday.atYear(today.year).let { if (it < today) birthday.atYear(today.year + 1) else it }
}

internal fun statistics(records: Records, today: LocalDate, zone: ZoneId): Statistics {
    val month = YearMonth.from(today)
    fun date(time: Long) = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
    val history = records.encounters.groupBy { it.dogId }
    val dogs = records.dogs
    return Statistics(dogs.size, dogs.count { YearMonth.from(date(it.createdAt)) == month },
        records.encounters.count { YearMonth.from(date(it.encounteredAt)) == month },
        dogs.groupingBy { it.breed ?: "不明" }.eachCount().toList().sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first }),
        dogs.mapNotNull { dog -> history[dog.id]?.size?.let { dog to it } }
            .sortedWith(compareByDescending<Pair<Dog, Int>> { it.second }.thenBy { it.first.id }).take(5),
        dogs.filter { dog -> history[dog.id]?.maxOfOrNull { it.encounteredAt }?.let { date(it) <= today.minusDays(30) } ?: false },
        dogs.filter { it.id !in history },
        dogs.mapNotNull { dog -> nextBirthday(dog, today)?.let { Birthday(dog, it) } }
            .sortedWith(compareBy<Birthday> { it.next }.thenBy { it.dog.id }))
}
