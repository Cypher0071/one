package com.rudra.one.widget.data

import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class AgendaItem(
    val title: String,
    val relativeTime: String,
    val additionalCount: Int
)

private data class CalendarEventInstance(
    val title: String,
    val begin: Long,
    val end: Long,
    val isAllDay: Boolean
)

object CalendarHelper {
    fun getNextEvent(context: Context): AgendaItem? {
        if (ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.READ_CALENDAR
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }

        val now = System.currentTimeMillis()
        // Query from beginning of today to 7 days ahead
        val startOfTodayCal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startWindow = startOfTodayCal.timeInMillis
        val endWindow = now + (7 * 24 * 60 * 60 * 1000L)

        val builder: Uri.Builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, startWindow)
        ContentUris.appendId(builder, endWindow)

        val projection = arrayOf(
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.STATUS,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS
        )

        // Filter out canceled and declined events
        val selection = "(${CalendarContract.Instances.STATUS} != ?) AND (${CalendarContract.Instances.SELF_ATTENDEE_STATUS} != ?)"
        val selectionArgs = arrayOf(
            CalendarContract.Instances.STATUS_CANCELED.toString(),
            CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED.toString()
        )

        var cursor: Cursor? = null
        val events = mutableListOf<CalendarEventInstance>()

        try {
            cursor = context.contentResolver.query(
                builder.build(),
                projection,
                selection,
                selectionArgs,
                "${CalendarContract.Instances.BEGIN} ASC"
            )

            cursor?.let {
                val titleIdx = it.getColumnIndex(CalendarContract.Instances.TITLE)
                val beginIdx = it.getColumnIndex(CalendarContract.Instances.BEGIN)
                val endIdx = it.getColumnIndex(CalendarContract.Instances.END)
                val allDayIdx = it.getColumnIndex(CalendarContract.Instances.ALL_DAY)

                while (it.moveToNext()) {
                    val title = it.getString(titleIdx) ?: "Event"
                    val begin = it.getLong(beginIdx)
                    val end = it.getLong(endIdx)
                    val isAllDay = it.getInt(allDayIdx) == 1

                    // For timed events, ignore those that already finished
                    if (!isAllDay && end <= now) {
                        continue
                    }

                    // For all-day events, verify if the event date has passed
                    if (isAllDay) {
                        val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                            timeInMillis = begin
                        }
                        val eventEndUtc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                            timeInMillis = end
                        }
                        val nowUtc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                            timeInMillis = now
                        }
                        // An all-day event ends at midnight UTC of the next day
                        if (nowUtc.after(eventEndUtc)) {
                            continue
                        }
                    }

                    events.add(CalendarEventInstance(title, begin, end, isAllDay))
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            cursor?.close()
        }

        if (events.isEmpty()) return null

        val first = events.first()
        val relativeText = formatRelativeTime(first, now)

        // Count other events occurring on the same day as the first event (e.g. "+1" today)
        val firstEventDateKey = getEventDateKey(first)
        val otherEventsSameDay = events.drop(1).count { event ->
            getEventDateKey(event) == firstEventDateKey
        }

        return AgendaItem(
            title = first.title,
            relativeTime = relativeText,
            additionalCount = otherEventsSameDay
        )
    }

    private fun getEventDateKey(event: CalendarEventInstance): String {
        return if (event.isAllDay) {
            val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                timeInMillis = event.begin
            }
            "${utcCal.get(Calendar.YEAR)}-${utcCal.get(Calendar.DAY_OF_YEAR)}"
        } else {
            val localCal = Calendar.getInstance().apply {
                timeInMillis = event.begin
            }
            "${localCal.get(Calendar.YEAR)}-${localCal.get(Calendar.DAY_OF_YEAR)}"
        }
    }

    private fun formatRelativeTime(event: CalendarEventInstance, nowMs: Long): String {
        val todayCal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val todayYear = todayCal.get(Calendar.YEAR)
        val todayDayOfYear = todayCal.get(Calendar.DAY_OF_YEAR)

        if (event.isAllDay) {
            // All-day events are stored in UTC
            val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                timeInMillis = event.begin
            }
            val eventYear = utcCal.get(Calendar.YEAR)
            val eventDayOfYear = utcCal.get(Calendar.DAY_OF_YEAR)

            return when {
                eventYear == todayYear && eventDayOfYear == todayDayOfYear -> "today"
                eventYear == todayYear && eventDayOfYear == todayDayOfYear + 1 -> "tomorrow"
                else -> {
                    val dateFormat = SimpleDateFormat("EEE", Locale.getDefault()).apply {
                        timeZone = TimeZone.getTimeZone("UTC")
                    }
                    dateFormat.format(Date(event.begin))
                }
            }
        }

        // Timed event
        val eventCal = Calendar.getInstance().apply { timeInMillis = event.begin }
        val eventYear = eventCal.get(Calendar.YEAR)
        val eventDayOfYear = eventCal.get(Calendar.DAY_OF_YEAR)

        val diffMs = event.begin - nowMs
        val diffMinutes = diffMs / (60 * 1000)

        val timeFormat = SimpleDateFormat("h:mm a", Locale.getDefault())
        val timeStr = timeFormat.format(Date(event.begin)).lowercase(Locale.getDefault())

        return when {
            event.begin <= nowMs && event.end > nowMs -> "now"
            diffMinutes in 1..59 -> "in ${diffMinutes}m"
            eventYear == todayYear && eventDayOfYear == todayDayOfYear -> timeStr
            eventYear == todayYear && eventDayOfYear == todayDayOfYear + 1 -> "tomorrow · $timeStr"
            else -> {
                val dayFormat = SimpleDateFormat("EEE", Locale.getDefault())
                "${dayFormat.format(Date(event.begin))} · $timeStr"
            }
        }
    }
}
