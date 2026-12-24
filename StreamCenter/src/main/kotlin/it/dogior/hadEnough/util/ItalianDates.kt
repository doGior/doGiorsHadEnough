package it.dogior.hadEnough.util

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Date e orari scritti in italiano corretto: articoli elisi ("l'8", "l'11", "all'1:30")
 * e "1°" per il primo del mese.
 */
internal object ItalianDates {
    private const val DAY_MS = 24L * 60L * 60L * 1000L

    /** Articolo determinativo per un numero di giorno: "l'" per 8 e 11 (e 80…), altrimenti "il". */
    fun dayArticle(day: Int): String = if (day == 8 || day == 11 || day in 80..89) "l'" else "il "

    /** "il 3 marzo", "l'11 gennaio", "il 1° maggio"; aggiunge l'anno se diverso da quello corrente. */
    fun dayMonth(millis: Long, abbreviatedMonth: Boolean = false, now: Long = System.currentTimeMillis()): String {
        val calendar = Calendar.getInstance().apply { timeInMillis = millis }
        val day = calendar.get(Calendar.DAY_OF_MONTH)
        val month = SimpleDateFormat(if (abbreviatedMonth) "MMM" else "MMMM", Locale.ITALY).format(Date(millis))
        val sameYear = calendar.get(Calendar.YEAR) == Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.YEAR)
        val dayLabel = if (day == 1) "1°" else day.toString()
        val year = if (sameYear) "" else " ${calendar.get(Calendar.YEAR)}"
        return "${dayArticle(day)}$dayLabel $month$year"
    }

    /** "il 03/01/2025", "l'08/01/2025", "l'11/02/2025". */
    fun numericDate(millis: Long): String {
        val day = Calendar.getInstance().apply { timeInMillis = millis }.get(Calendar.DAY_OF_MONTH)
        return dayArticle(day) + SimpleDateFormat("dd/MM/yyyy", Locale.ITALY).format(Date(millis))
    }

    /** "alle 14:30", "all'1:05", "a mezzanotte e 10" diventa semplicemente "alle 0:10". */
    fun atTime(millis: Long): String {
        val calendar = Calendar.getInstance().apply { timeInMillis = millis }
        val hour = calendar.get(Calendar.HOUR_OF_DAY)
        val time = SimpleDateFormat("H:mm", Locale.ITALY).format(Date(millis))
        return if (hour == 1) "all'$time" else "alle $time"
    }

    /** Giorni di calendario tra oggi e [millis]: 0 oggi, 1 domani, -1 ieri. */
    fun calendarDaysFromToday(millis: Long, now: Long = System.currentTimeMillis()): Int =
        ((startOfDay(millis) - startOfDay(now)) / DAY_MS).toInt()

    /** Scadenza futura: "oggi alle 14:30", "domani all'1:05", "l'11 gennaio". */
    fun futureMoment(millis: Long, now: Long = System.currentTimeMillis()): String =
        when (calendarDaysFromToday(millis, now)) {
            0 -> "oggi ${atTime(millis)}"
            1 -> "domani ${atTime(millis)}"
            else -> dayMonth(millis, now = now)
        }

    private fun startOfDay(millis: Long): Long = Calendar.getInstance().apply {
        timeInMillis = millis
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}
