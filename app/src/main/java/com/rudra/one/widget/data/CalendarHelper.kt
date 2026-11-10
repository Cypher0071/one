package com.rudra.one.widget.data

import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.provider.CalendarContract
import android.util.Log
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

data class CalendarEventDetails(
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val isAllDay: Boolean,
    val additionalCount: Int
)

data class RawCalendarEvent(
    val title: String,
    val begin: Long,
    val end: Long,
    val isAllDay: Boolean
)

object CalendarHelper {
    const val PRE_EVENT_WINDOW_MS = 24 * 60 * 60 * 1000L

    fun hasPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.READ_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * SQL filter for Instances: only calendars the user has switched on in their
     * calendar app (VISIBLE = 1), drops canceled + declined, keeps NULL status
     * (plain guest-less events). Exposed for unit tests.
     */
    fun buildInstanceSelection(): Pair<String, Array<String>> {
        val selection = "${CalendarContract.Instances.VISIBLE} = 1 AND " +
            "(${CalendarContract.Instances.STATUS} IS NULL OR ${CalendarContract.Instances.STATUS} != ?) AND " +
            "(${CalendarContract.Instances.SELF_ATTENDEE_STATUS} IS NULL OR ${CalendarContract.Instances.SELF_ATTENDEE_STATUS} != ?)"
        val args = arrayOf(
            CalendarContract.Instances.STATUS_CANCELED.toString(),
            CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED.toString()
        )
        return selection to args
    }

    fun getNextEventDetails(
        context: Context,
        now: Long = System.currentTimeMillis()
    ): CalendarEventDetails? {
        if (!hasPermission(context)) {
            return null
        }

        // Query instances from 24h ago to 36h ahead to capture ongoing events and the 24h pre-window
        val startWindow = now - (24 * 60 * 60 * 1000L)
        val endWindow = now + (36 * 60 * 60 * 1000L)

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

        // Filter out canceled and declined events.
        // NOTE: STATUS and SELF_ATTENDEE_STATUS are NULL for simple events with
        // no guests / no explicit status (e.g. a plain "Play" event). In SQLite,
        // `NULL != ?` evaluates to NULL (not TRUE) and would silently drop every
        // such event, so NULLs must be explicitly allowed.
        val (selection, selectionArgs) = buildInstanceSelection()

        var cursor: Cursor? = null
        val rawEvents = mutableListOf<RawCalendarEvent>()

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
                    rawEvents.add(RawCalendarEvent(title, begin, end, isAllDay))
                }
            }
        } catch (e: Exception) {
            Log.w("CalendarHelper", "queryEligibleEvents failed", e)
        } finally {
            cursor?.close()
        }

        return filterEligibleEvents(rawEvents, now)
    }

    internal data class ResolvedEvent(
        val title: String,
        val startMs: Long,
        val endMs: Long,
        val isAllDay: Boolean
    )

    fun filterEligibleEvents(
        rawEvents: List<RawCalendarEvent>,
        nowMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): CalendarEventDetails? {
        val resolved = rawEvents.mapNotNull { raw ->
            val (sMs, eMs) = resolveLocalWindow(raw.begin, raw.end, raw.isAllDay, timeZone)
            if (isEventActive(sMs, eMs, nowMs)) {
                ResolvedEvent(raw.title, sMs, eMs, raw.isAllDay)
            } else {
                null
            }
        }.sortedBy { it.startMs }
            // Holiday calendars (and multi-account copies) repeat the same
            // instance under identical title+start; +N is unique events.
            .distinctBy { normalizeEventTitle(it.title) to it.startMs }

        if (resolved.isEmpty()) return null

        val first = resolved.first()
        val firstDateKey = getDateKey(first.startMs, timeZone)
        val otherEventsSameDay = resolved.drop(1).count {
            getDateKey(it.startMs, timeZone) == firstDateKey
        }

        return CalendarEventDetails(
            title = first.title,
            startMs = first.startMs,
            endMs = first.endMs,
            isAllDay = first.isAllDay,
            additionalCount = otherEventsSameDay
        )
    }

    fun isEventActive(startMs: Long, endMs: Long, nowMs: Long): Boolean {
        val showStartMs = startMs - PRE_EVENT_WINDOW_MS
        return nowMs in showStartMs until endMs
    }

    fun resolveLocalWindow(
        begin: Long,
        end: Long,
        isAllDay: Boolean,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Pair<Long, Long> {
        if (!isAllDay) {
            val sMs = begin
            val eMs = if (end > begin) end else begin + (60 * 60 * 1000L)
            return Pair(sMs, eMs)
        }

        // All-day events in CalendarContract have begin/end stored as UTC midnight
        val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = begin
        }
        val startLocalCal = Calendar.getInstance(timeZone).apply {
            set(Calendar.YEAR, utcCal.get(Calendar.YEAR))
            set(Calendar.MONTH, utcCal.get(Calendar.MONTH))
            set(Calendar.DAY_OF_MONTH, utcCal.get(Calendar.DAY_OF_MONTH))
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val sMs = startLocalCal.timeInMillis

        val utcEndCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = end
        }
        val endLocalCal = Calendar.getInstance(timeZone).apply {
            set(Calendar.YEAR, utcEndCal.get(Calendar.YEAR))
            set(Calendar.MONTH, utcEndCal.get(Calendar.MONTH))
            set(Calendar.DAY_OF_MONTH, utcEndCal.get(Calendar.DAY_OF_MONTH))
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        var eMs = endLocalCal.timeInMillis
        if (eMs <= sMs) {
            eMs = sMs + (24 * 60 * 60 * 1000L)
        }
        return Pair(sMs, eMs)
    }

    fun getDateKey(timeMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = timeMs }
        return "${cal.get(Calendar.YEAR)}-${cal.get(Calendar.DAY_OF_YEAR)}"
    }

    /** Trim / collapse whitespace / lowercase so copied holiday rows collapse. */
    fun normalizeEventTitle(title: String): String {
        return title.trim().replace(WHITESPACE, " ").lowercase(Locale.ROOT)
    }

    private val WHITESPACE = Regex("\\s+")

    fun formatRelativeTime(
        startMs: Long,
        endMs: Long,
        isAllDay: Boolean,
        nowMs: Long,
        is24Hour: Boolean = false,
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        // 1. Ongoing event: startMs <= nowMs < endMs
        if (nowMs >= startMs && nowMs < endMs) {
            return if (isAllDay) "today" else "now"
        }

        // 2. Upcoming all-day event (within 24hr window before startMs)
        if (isAllDay) {
            return "tomorrow"
        }

        // 3. Upcoming timed event (nowMs < startMs)
        val diffMs = startMs - nowMs
        val diffMinutes = (diffMs / (60 * 1000L)).toInt()

        if (diffMinutes in 0..59) {
            val mins = diffMinutes.coerceAtLeast(1)
            return "in ${mins}m"
        }

        val todayCal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
        val eventCal = Calendar.getInstance(timeZone).apply { timeInMillis = startMs }

        val isToday = eventCal.get(Calendar.YEAR) == todayCal.get(Calendar.YEAR) &&
                      eventCal.get(Calendar.DAY_OF_YEAR) == todayCal.get(Calendar.DAY_OF_YEAR)

        val pattern = if (is24Hour) "H:mm" else "h:mm a"
        val timeFmt = SimpleDateFormat(pattern, Locale.getDefault()).apply {
            this.timeZone = timeZone
        }
        val timeStr = timeFmt.format(Date(startMs)).lowercase(Locale.getDefault())

        return if (isToday) {
            timeStr
        } else {
            "tomorrow · $timeStr"
        }
    }
}
