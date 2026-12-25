package com.kladde.app.feed

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

@Immutable
internal data class FeedClock(
    val today: LocalDate,
    val is24Hour: Boolean,
    val locale: Locale,
    val zone: ZoneId = ZoneId.systemDefault(),
) {
    private val time =
        DateTimeFormatter.ofPattern(
            DateFormat.getBestDateTimePattern(locale, if (is24Hour) "Hm" else "hm"),
            locale,
        )
    private val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
    private val yesterday: LocalDate = today.minusDays(1)
    private val minuteCache = arrayOfNulls<String>(1440)
    private val parsedDayCache = ConcurrentHashMap<String, LocalDate>(64)
    private val formattedDateCache = ConcurrentHashMap<String, String>(64)

    private fun parseDay(day: String): LocalDate {
        parsedDayCache[day]?.let { return it }
        if (parsedDayCache.size >= MAX_DAY_CACHE) parsedDayCache.clear()
        return LocalDate.parse(day).also { parsedDayCache[day] = it }
    }

    fun time(minute: Int): String {
        if (minute in 0..1439) {
            minuteCache[minute]?.let { return it }
            return LocalTime.ofSecondOfDay(minute * 60L).format(time).also { minuteCache[minute] = it }
        }
        return LocalTime.ofSecondOfDay(minute * 60L).format(time)
    }

    fun date(day: String): String {
        formattedDateCache[day]?.let { return it }
        if (formattedDateCache.size >= MAX_DAY_CACHE) formattedDateCache.clear()
        return parseDay(day).format(date).also { formattedDateCache[day] = it }
    }

    fun relativeDate(
        day: String,
        todayLabel: String,
        yesterdayLabel: String,
    ): String =
        when (parseDay(day)) {
            today -> todayLabel
            yesterday -> yesterdayLabel
            else -> date(day)
        }

    private companion object {
        const val MAX_DAY_CACHE = 512
    }
}

internal fun relativeFeedDate(
    savedDay: String,
    today: LocalDate,
    todayLabel: String,
    yesterdayLabel: String,
    format: (String) -> String,
): String =
    when (LocalDate.parse(savedDay)) {
        today -> todayLabel
        today.minusDays(1) -> yesterdayLabel
        else -> format(savedDay)
    }

@Composable
internal fun rememberFeedClock(use24Hours: Boolean?): FeedClock {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]

    fun readClock(): FeedClock {
        val zone = ZoneId.systemDefault()
        return FeedClock(LocalDate.now(zone), use24Hours ?: DateFormat.is24HourFormat(context), locale, zone)
    }
    var clock by remember(context, locale, use24Hours) { mutableStateOf(readClock()) }

    fun refreshClock() {
        val next = readClock()
        if (next != clock) clock = next
    }
    DisposableEffect(context, locale, use24Hours) {
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) {
                    refreshClock()
                }
            }
        val preference =
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    refreshClock()
                }
            }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(Intent.ACTION_DATE_CHANGED)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        context.contentResolver.registerContentObserver(Settings.System.getUriFor(Settings.System.TIME_12_24), false, preference)
        refreshClock()
        onDispose {
            context.unregisterReceiver(receiver)
            context.contentResolver.unregisterContentObserver(preference)
        }
    }
    return clock
}
