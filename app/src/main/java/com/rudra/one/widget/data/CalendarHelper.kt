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

data class AgendaItem(
    val title: String,
    val relativeTime: String,
    val additionalCount: Int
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
        val end = now + (48 * 60 * 60 * 1000L) // 48 hours window

        val builder: Uri.Builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, now)
        ContentUris.appendId(builder, end)

        val projection = arrayOf(
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.ALL_DAY
        )

        var cursor: Cursor? = null
        val events = mutableListOf<Pair<String, Long>>()

        try {
            cursor = context.contentResolver.query(
                builder.build(),
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC"
            )

            cursor?.let {
                val titleIdx = it.getColumnIndex(CalendarContract.Instances.TITLE)
                val beginIdx = it.getColumnIndex(CalendarContract.Instances.BEGIN)

                while (it.moveToNext()) {
                    val title = it.getString(titleIdx) ?: "Event"
                    val begin = it.getLong(beginIdx)
                    events.add(Pair(title, begin))
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            cursor?.close()
        }

        if (events.isEmpty()) return null

        val first = events.first()
        val relativeText = formatRelativeTime(first.second)
        val extra = if (events.size > 1) events.size - 1 else 0

        return AgendaItem(
            title = first.first,
            relativeTime = relativeText,
            additionalCount = extra
        )
    }

    private fun formatRelativeTime(timeMs: Long): String {
        val nowCal = Calendar.getInstance()
        val eventCal = Calendar.getInstance().apply { timeInMillis = timeMs }

        val diffMs = timeMs - nowCal.timeInMillis
        val diffHours = diffMs / (1000 * 60 * 60)

        return when {
            diffHours in 0..1 -> "in ${diffMs / (1000 * 60)}m"
            nowCal.get(Calendar.DAY_OF_YEAR) == eventCal.get(Calendar.DAY_OF_YEAR) &&
                    nowCal.get(Calendar.YEAR) == eventCal.get(Calendar.YEAR) -> {
                val timeFormat = SimpleDateFormat("h:mm a", Locale.getDefault())
                "today · ${timeFormat.format(Date(timeMs))}"
            }
            nowCal.get(Calendar.DAY_OF_YEAR) + 1 == eventCal.get(Calendar.DAY_OF_YEAR) &&
                    nowCal.get(Calendar.YEAR) == eventCal.get(Calendar.YEAR) -> {
                "tomorrow"
            }
            else -> {
                val dateFormat = SimpleDateFormat("EEE", Locale.getDefault())
                dateFormat.format(Date(timeMs))
            }
        }
    }
}
