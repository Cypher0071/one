package com.rudra.one.widget

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.DrawableRes
import androidx.annotation.FontRes
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.drawable.toBitmap
import com.rudra.one.R
import com.rudra.one.widget.data.AgendaItem
import com.rudra.one.widget.data.WeatherInfo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil

/**
 * Builds the glance RemoteViews. Text is drawn to bitmaps with Josefin Sans in
 * *this* process — the widget host silently drops android:fontFamily.
 *
 * Niagara Neo (Peter Huber, Niagara design update): Josefin Sans is the
 * geometric face (clock + glance row). Clock = Light; row/agenda = Medium.
 */
internal data class GlanceSnapshot(
    val time: String,
    val date: String,
    val batteryPct: Int,
    val isCharging: Boolean,
    val weather: WeatherInfo,
    val agenda: AgendaItem?
)

internal object GlanceRenderer {
    const val CLOCK_SP = 68f
    const val CLOCK_COMPACT_SP = 51.7f
    const val CLOCK_ULTRA_COMPACT_SP = 40.8f
    /** Agenda-mode clock: steps down from 68sp but stays dominant; 3 rows fill the cell's dead space. */
    const val CLOCK_AGENDA_SP = 60f
    private const val CLOCK_TRACKING = 0.04f
    private const val ROW_SP = 18.4f
    /** Agenda-mode row text: near-full size so the 3-row stack reads as natural, not cramped. */
    private const val ROW_SP_AGENDA = 18f
    private const val ICON_DP = 18.4f
    private const val BOLT_W_DP = 12.65f
    private const val BOLT_H_DP = 18.79f
    // Static XML geometry is the no-agenda default; agenda overrides (API 31+) below.
    private const val DATE_TOP_MARGIN_DP = 16f
    private const val DATE_TOP_MARGIN_AGENDA_DP = 13f
    private const val BATTERY_START_MARGIN_DP = 10.35f
    private const val BATTERY_START_MARGIN_AGENDA_DP = 10.1f
    private const val WEATHER_START_MARGIN_DP = 16.79f
    private const val WEATHER_START_MARGIN_AGENDA_DP = 16.4f
    private const val AGENDA_TOP_MARGIN_DP = 4.6f
    private const val AGENDA_TOP_MARGIN_AGENDA_DP = 6.5f
    private const val BOLT_END_MARGIN_DP = 5.75f
    private const val BOLT_END_MARGIN_AGENDA_DP = 5.6f
    private const val WEATHER_ICON_END_MARGIN_DP = 7.18f
    private const val WEATHER_ICON_END_MARGIN_AGENDA_DP = 7f
    private const val ICON_AGENDA_DP = 18f
    private const val BOLT_W_AGENDA_DP = 12.4f
    private const val BOLT_H_AGENDA_DP = 18.4f
    /** Single-char ellipsis (verified present in Josefin Sans Medium). */
    const val ELLIPSIS = "…"
    /** Must match widget_niagara_glance.xml: agenda ink is capped to cell width minus these. */
    private const val WIDGET_PADDING_START_DP = 45f
    private const val WIDGET_PADDING_END_DP = 20f
    /** Safety air so agenda ink never kisses the cell edge. */
    private const val AGENDA_WIDTH_SAFETY_DP = 2f
    /** Assumed 4-wide phone cell when the host and screen both report nothing. */
    const val FALLBACK_WIDGET_WIDTH_DP = 360f
    /** Portrait-range band for host SizeF widths: above minResize, below phone landscape. */
    const val PORTRAIT_WIDTH_MIN_DP = 140f
    const val PORTRAIT_WIDTH_MAX_DP = 480f
    private const val TEXT_COLOR = 0xFFFFFFFF.toInt()

    @Volatile private var clockFace: Typeface? = null
    @Volatile private var rowFace: Typeface? = null

    @Volatile private var cachedDateText: String? = null
    @Volatile private var cachedDateBmp: Bitmap? = null

    @Volatile private var cachedBatteryText: String? = null
    @Volatile private var cachedBatteryBmp: Bitmap? = null

    @Volatile private var cachedWeatherText: String? = null
    @Volatile private var cachedWeatherBmp: Bitmap? = null

    @Volatile private var cachedWeatherIconRes: Int = 0
    @Volatile private var cachedWeatherIconBmp: Bitmap? = null

    @Volatile private var cachedBoltBmp: Bitmap? = null

    @Volatile private var cachedAgendaText: String? = null
    @Volatile private var cachedAgendaBmp: Bitmap? = null

    @Volatile var lastClockSp: Float = CLOCK_SP
    @Volatile private var lastHadAgendaRow: Boolean? = null
    /** density + fontScale the cached bitmaps were drawn at. */
    @Volatile private var lastMetricsKey: Pair<Float, Float>? = null

    // Resolved tap targets (PackageManager scans are expensive; was per build, every minute).
    private const val CLICK_TARGET_TTL_MS = 15 * 60 * 1000L
    @Volatile private var clockIntentCache: Intent? = null
    @Volatile private var weatherIntentCache: Intent? = null
    @Volatile private var clickTargetsAt: Long = 0L
    private val cacheLock = Any()
    private val clockBmpCache = java.util.concurrent.ConcurrentHashMap<Pair<String, Float>, Bitmap>()

    fun resolveClockSp(allocatedHeightDp: Int, hasAgenda: Boolean): Float {
        return if (hasAgenda) {
            when {
                allocatedHeightDp in 1..61 -> CLOCK_ULTRA_COMPACT_SP
                // Agenda present: always step down to 60sp so the 3-row stack
                // fills the fixed host cell. The host reports CELL height
                // (>= 80dp), not content height, so height-based upscale here
                // would defeat the step-down entirely (v1.0.27 regression).
                else -> CLOCK_AGENDA_SP // Covers 0 (unknown), 62..79, >= 80
            }
        } else {
            when {
                allocatedHeightDp in 1..52 -> CLOCK_COMPACT_SP
                else -> CLOCK_SP // Default 1-cell slot without agenda has plenty of room for 68sp
            }
        }
    }

    /**
     * Row text size. Near-full size in agenda mode so rows stay legible; the
     * 3-row stack intentionally grows (~+17dp) into the cell's dead space.
     */
    fun resolveRowSp(hasAgendaRow: Boolean): Float =
        if (hasAgendaRow) ROW_SP_AGENDA else ROW_SP

    /** Date-row top margin: breathing room scales with the larger agenda-mode type. */
    fun resolveDateTopMarginDp(hasAgendaRow: Boolean): Float =
        if (hasAgendaRow) DATE_TOP_MARGIN_AGENDA_DP else DATE_TOP_MARGIN_DP

    fun resolveEffectiveHeight(minH: Int, maxH: Int): Int {
        return when {
            minH in 1..350 && (maxH > 350 || maxH <= 0) -> minH
            maxH in 1..350 -> maxH
            minH in 1..350 -> minH
            maxH > 0 -> maxH
            minH > 0 -> minH
            else -> 0
        }
    }

    fun resolveEffectiveWidth(minW: Int, maxW: Int): Int {
        return when {
            minW in 1..600 && (maxW > 600 || maxW <= 0) -> minW
            maxW in 1..600 -> maxW
            minW in 1..600 -> minW
            maxW > 0 -> maxW
            minW > 0 -> minW
            else -> 0
        }
    }

    /**
     * Largest host-reported width that still looks like a portrait cell.
     * Niagara sometimes includes the XML minWidth (180dp) alongside the real
     * 4-wide size; taking the min of those clips the agenda with empty space
     * still sitting on the right.
     */
    fun pickLargestPortraitWidthDp(widthsDp: List<Float>): Int {
        return widthsDp
            .filter { it in PORTRAIT_WIDTH_MIN_DP..PORTRAIT_WIDTH_MAX_DP }
            .maxOrNull()
            ?.toInt()
            ?: 0
    }

    /**
     * Agenda ellipsis budget. Host options under-report on Niagara (often 0 or
     * the 4-wide worst-case ~290dp) while the glance cell is the portrait
     * screen; take the larger so the title can use the empty right side.
     */
    fun resolveAgendaWidgetWidthDp(allocatedWidthDp: Int, screenWidthDp: Float): Float {
        val reported = allocatedWidthDp.toFloat()
        val best = maxOf(reported, screenWidthDp)
        return when {
            best >= PORTRAIT_WIDTH_MIN_DP -> best.coerceAtMost(600f)
            else -> FALLBACK_WIDGET_WIDTH_DP
        }
    }

    /**
     * Generic end-ellipsis: longest prefix of [text] such that prefix +
     * ELLIPSIS fits [maxWidthPx]. Widths are ceil-compared, exactly matching
     * renderText's ceil(measureText) bitmap width, so the result never
     * overflows by a sub-pixel. Returns [text] unchanged when it fits.
     */
    fun ellipsizeToWidth(text: String, maxWidthPx: Float, measure: (String) -> Float): String {
        if (ceil(measure(text).toDouble()) <= maxWidthPx) return text
        if (maxWidthPx <= 0f) return ELLIPSIS
        var lo = 0
        var hi = text.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            val candidate = text.substring(0, mid) + ELLIPSIS
            if (ceil(measure(candidate).toDouble()) <= maxWidthPx) lo = mid else hi = mid - 1
        }
        return text.substring(0, lo) + ELLIPSIS
    }

    /**
     * Agenda-line ellipsis: clips only the event [title], keeping [suffix]
     * (" · relativeTime [+N]") always fully visible — the time is the
     * actionable part. Same ceil-exact pixel guarantee as ellipsizeToWidth.
     */
    fun ellipsizeAgendaText(
        title: String,
        suffix: String,
        maxWidthPx: Float,
        measure: (String) -> Float
    ): String {
        // Sloppy calendar input can pad titles ("Dentist  "); trim first so
        // the ellipsis never yields "Dentist …" with a stray gap.
        val cleanTitle = title.trimEnd()
        val full = cleanTitle + suffix
        if (ceil(measure(full).toDouble()) <= maxWidthPx) return full
        var lo = 0
        var hi = cleanTitle.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            val candidate = cleanTitle.substring(0, mid) + ELLIPSIS + suffix
            if (ceil(measure(candidate).toDouble()) <= maxWidthPx) lo = mid else hi = mid - 1
        }
        if (lo > 0) return cleanTitle.substring(0, lo) + ELLIPSIS + suffix
        // Absurdly narrow cell: title gives way entirely; hard-clip as last resort.
        val tail = ELLIPSIS + suffix
        return if (ceil(measure(tail).toDouble()) <= maxWidthPx) tail
        else ellipsizeToWidth(full, maxWidthPx, measure)
    }

    /** Whether the weather icon ImageView should be shown (avoids a blank gap for WeatherInfo.UNKNOWN). */
    fun shouldShowWeatherIcon(iconRes: Int): Boolean = iconRes != 0

    fun preRenderNextMinute(context: Context, nextMs: Long, targetSp: Float = lastClockSp) {
        val roundedMs = ((nextMs + 500L) / 1000L) * 1000L
        val now = Date(roundedMs)
        val timePattern = if (DateFormat.is24HourFormat(context)) "H:mm" else "h:mm"
        val timeStr = SimpleDateFormat(timePattern, Locale.getDefault()).format(now)
        val clockTf = face(context, R.font.josefin_sans_light, { clockFace }) { clockFace = it }
        synchronized(cacheLock) {
            invalidateIfMetricsChanged(context)
            val key = Pair(timeStr, targetSp)
            if (!clockBmpCache.containsKey(key)) {
                val bmp = cropClockInk(renderText(context, timeStr, targetSp, clockTf, CLOCK_TRACKING))
                clockBmpCache[key] = bmp
            }
            if (targetSp != CLOCK_SP) {
                val key50 = Pair(timeStr, CLOCK_SP)
                if (!clockBmpCache.containsKey(key50)) {
                    val bmp = cropClockInk(renderText(context, timeStr, CLOCK_SP, clockTf, CLOCK_TRACKING))
                    clockBmpCache[key50] = bmp
                }
            }
            if (clockBmpCache.size > 8) {
                val iterator = clockBmpCache.keys.iterator()
                while (iterator.hasNext()) {
                    val (t, _) = iterator.next()
                    if (t != timeStr) iterator.remove()
                }
            }
        }
    }

    fun snapshot(
        context: Context,
        batteryPct: Int,
        isCharging: Boolean,
        weather: WeatherInfo,
        agenda: AgendaItem?,
        nowMs: Long = System.currentTimeMillis()
    ): GlanceSnapshot {
        // Round to nearest second to guard against sub-second AlarmManager timer jitter
        // (e.g. alarm firing at :59.980 displaying previous minute)
        val roundedMs = ((nowMs + 500L) / 1000L) * 1000L
        val now = Date(roundedMs)
        val timePattern = if (DateFormat.is24HourFormat(context)) "H:mm" else "h:mm"
        return GlanceSnapshot(
            time = SimpleDateFormat(timePattern, Locale.getDefault()).format(now),
            date = SimpleDateFormat("EEE, d MMM", Locale.getDefault()).format(now),
            batteryPct = batteryPct,
            isCharging = isCharging,
            weather = weather,
            agenda = agenda
        )
    }

    /**
     * Every cached bitmap is drawn in pixels for the current density and font scale.
     * If the user changes Display size or Font size, drop them all so the widget does
     * not keep the old-size text until each string happens to change.
     */
    private fun invalidateIfMetricsChanged(context: Context) {
        synchronized(cacheLock) {
            val config = context.resources.configuration
            val key = context.resources.displayMetrics.density to config.fontScale
            if (lastMetricsKey == key) return
            if (lastMetricsKey != null) {
                clockBmpCache.clear()
                cachedDateText = null
                cachedDateBmp = null
                cachedBatteryText = null
                cachedBatteryBmp = null
                cachedWeatherText = null
                cachedWeatherBmp = null
                cachedWeatherIconRes = 0
                cachedWeatherIconBmp = null
                cachedBoltBmp = null
                cachedAgendaText = null
                cachedAgendaBmp = null
            }
            lastMetricsKey = key
        }
    }

    fun build(context: Context, snap: GlanceSnapshot, maxAllocatedHeightDp: Int = 0, maxAllocatedWidthDp: Int = 0): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_niagara_glance)
        val clockTf = face(context, R.font.josefin_sans_light, { clockFace }) { clockFace = it }
        val rowTf = face(context, R.font.josefin_sans_medium, { rowFace }) { rowFace = it }

        val agenda = snap.agenda
        val showAgenda = agenda != null && agenda.title.isNotEmpty() && agenda.relativeTime.isNotEmpty()

        val targetClockSp = resolveClockSp(maxAllocatedHeightDp, showAgenda)
        val rowSp = resolveRowSp(showAgenda)

        val clockBmp: Bitmap
        val dateBmp: Bitmap
        val batteryBmp: Bitmap
        val tempBmp: Bitmap
        val iconBmp: Bitmap?
        val boltBmp: Bitmap?
        val agendaBmp: Bitmap?

        synchronized(cacheLock) {
            invalidateIfMetricsChanged(context)
            lastClockSp = targetClockSp

            // Row bitmaps are cached per text; a size step (agenda in/out) invalidates them once.
            if (lastHadAgendaRow != null && lastHadAgendaRow != showAgenda) {
                cachedDateText = null
                cachedDateBmp = null
                cachedBatteryText = null
                cachedBatteryBmp = null
                cachedWeatherText = null
                cachedWeatherBmp = null
                cachedAgendaText = null
                cachedAgendaBmp = null
            }
            lastHadAgendaRow = showAgenda

            val clockKey = Pair(snap.time, targetClockSp)
            clockBmp = clockBmpCache[clockKey] ?: run {
                val bmp = cropClockInk(renderText(context, snap.time, targetClockSp, clockTf, CLOCK_TRACKING))
                clockBmpCache[clockKey] = bmp
                bmp
            }

            val existingDateBmp = cachedDateBmp
            dateBmp = if (cachedDateText == snap.date && existingDateBmp != null) {
                existingDateBmp
            } else {
                val bmp = cropLeadingColumns(renderText(context, snap.date, rowSp, rowTf))
                cachedDateText = snap.date
                cachedDateBmp = bmp
                bmp
            }

            val batteryText = "${snap.batteryPct}%"
            val existingBatteryBmp = cachedBatteryBmp
            batteryBmp = if (cachedBatteryText == batteryText && existingBatteryBmp != null) {
                existingBatteryBmp
            } else {
                val bmp = cropLeadingColumns(renderText(context, batteryText, rowSp, rowTf))
                cachedBatteryText = batteryText
                cachedBatteryBmp = bmp
                bmp
            }

            val tempText = snap.weather.temperature
            val existingWeatherBmp = cachedWeatherBmp
            tempBmp = if (cachedWeatherText == tempText && existingWeatherBmp != null) {
                existingWeatherBmp
            } else {
                val bmp = cropLeadingColumns(renderText(context, tempText, rowSp, rowTf))
                cachedWeatherText = tempText
                cachedWeatherBmp = bmp
                bmp
            }

            val iconRes = snap.weather.iconRes
            iconBmp = if (shouldShowWeatherIcon(iconRes)) {
                val existingIconBmp = cachedWeatherIconBmp
                if (cachedWeatherIconRes == iconRes && existingIconBmp != null) {
                    existingIconBmp
                } else {
                    val bmp = drawableBitmap(context, iconRes, ICON_DP, ICON_DP)
                    cachedWeatherIconRes = iconRes
                    cachedWeatherIconBmp = bmp
                    bmp
                }
            } else {
                null
            }

            boltBmp = if (snap.isCharging) {
                cachedBoltBmp ?: drawableBitmap(context, R.drawable.ic_glance_charging, BOLT_W_DP, BOLT_H_DP).also {
                    cachedBoltBmp = it
                }
            } else {
                null
            }

            agendaBmp = if (showAgenda) {
                val extra = if (agenda.additionalCount > 0) " +${agenda.additionalCount}" else ""
                val suffix = " · ${agenda.relativeTime}$extra"
                // Cap the title so title + suffix fits the widget width; the
                // suffix (event time) is never clipped. Measured with the exact
                // row paint so the budget is pixel-exact with the bitmap below.
                val density = context.resources.displayMetrics.density
                val screenWidthDp = context.resources.displayMetrics.widthPixels / density
                val widgetWidthDp = resolveAgendaWidgetWidthDp(maxAllocatedWidthDp, screenWidthDp)
                val maxAgendaPx =
                    (widgetWidthDp - WIDGET_PADDING_START_DP - WIDGET_PADDING_END_DP - AGENDA_WIDTH_SAFETY_DP) * density
                val rowPx = TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_SP,
                    rowSp,
                    context.resources.displayMetrics
                )
                val rowPaint = newTextPaint(rowPx, rowTf)
                val agendaText = ellipsizeAgendaText(agenda.title, suffix, maxAgendaPx) { rowPaint.measureText(it) }
                val existingAgendaBmp = cachedAgendaBmp
                if (cachedAgendaText == agendaText && existingAgendaBmp != null) {
                    existingAgendaBmp
                } else {
                    val bmp = cropLeadingColumns(renderText(context, agendaText, rowSp, rowTf))
                    cachedAgendaText = agendaText
                    cachedAgendaBmp = bmp
                    bmp
                }
            } else {
                cachedAgendaText = null
                cachedAgendaBmp = null
                null
            }
        }

        views.setImageViewBitmap(R.id.glance_clock, clockBmp)
        views.setImageViewBitmap(R.id.glance_date, dateBmp)
        views.setImageViewBitmap(R.id.glance_battery_pct, batteryBmp)
        views.setImageViewBitmap(R.id.glance_weather_temp, tempBmp)

        if (iconBmp != null) {
            views.setImageViewBitmap(R.id.glance_weather_icon, iconBmp)
            views.setViewVisibility(R.id.glance_weather_icon, View.VISIBLE)
        } else {
            views.setViewVisibility(R.id.glance_weather_icon, View.GONE)
        }

        if (boltBmp != null) {
            views.setImageViewBitmap(R.id.glance_battery_bolt, boltBmp)
            views.setViewVisibility(R.id.glance_battery_bolt, View.VISIBLE)
        } else {
            views.setViewVisibility(R.id.glance_battery_bolt, View.GONE)
        }

        if (agendaBmp != null) {
            views.setImageViewBitmap(R.id.glance_agenda, agendaBmp)
            views.setViewVisibility(R.id.glance_agenda, View.VISIBLE)
        } else {
            views.setViewVisibility(R.id.glance_agenda, View.GONE)
        }

        bindClicks(context, views)
        bindContentDescriptions(views, snap, showAgenda)
        applyAdaptiveGeometry(views, showAgenda)
        return views
    }

    /**
     * Retunes row geometry for agenda mode so the 3-row stack fills the
     * cell's dead space instead of reading cramped. Clock-to-row gap stays
     * ~2x the row-to-agenda gap so rows 2+3 group as one meta block.
     * Needs API 31 (setViewLayoutMargin/Width/Height); older hosts keep the
     * static no-agenda XML geometry, which still lays out correctly.
     */
    private fun applyAdaptiveGeometry(views: RemoteViews, showAgenda: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val dip = TypedValue.COMPLEX_UNIT_DIP
        views.setViewLayoutMargin(
            R.id.glance_date_row, RemoteViews.MARGIN_TOP,
            resolveDateTopMarginDp(showAgenda), dip
        )
        views.setViewLayoutMargin(
            R.id.glance_battery_container, RemoteViews.MARGIN_START,
            if (showAgenda) BATTERY_START_MARGIN_AGENDA_DP else BATTERY_START_MARGIN_DP, dip
        )
        views.setViewLayoutMargin(
            R.id.glance_weather_container, RemoteViews.MARGIN_START,
            if (showAgenda) WEATHER_START_MARGIN_AGENDA_DP else WEATHER_START_MARGIN_DP, dip
        )
        val iconDp = if (showAgenda) ICON_AGENDA_DP else ICON_DP
        views.setViewLayoutWidth(R.id.glance_weather_icon, iconDp, dip)
        views.setViewLayoutHeight(R.id.glance_weather_icon, iconDp, dip)
        val boltW = if (showAgenda) BOLT_W_AGENDA_DP else BOLT_W_DP
        val boltH = if (showAgenda) BOLT_H_AGENDA_DP else BOLT_H_DP
        views.setViewLayoutWidth(R.id.glance_battery_bolt, boltW, dip)
        views.setViewLayoutHeight(R.id.glance_battery_bolt, boltH, dip)
        views.setViewLayoutMargin(
            R.id.glance_battery_bolt, RemoteViews.MARGIN_END,
            if (showAgenda) BOLT_END_MARGIN_AGENDA_DP else BOLT_END_MARGIN_DP, dip
        )
        views.setViewLayoutMargin(
            R.id.glance_weather_icon, RemoteViews.MARGIN_END,
            if (showAgenda) WEATHER_ICON_END_MARGIN_AGENDA_DP else WEATHER_ICON_END_MARGIN_DP, dip
        )
        views.setViewLayoutMargin(
            R.id.glance_agenda, RemoteViews.MARGIN_TOP,
            if (showAgenda) AGENDA_TOP_MARGIN_AGENDA_DP else AGENDA_TOP_MARGIN_DP, dip
        )
    }

    /** Text is drawn as bitmaps, so screen readers need the words spelled out. */
    private fun bindContentDescriptions(views: RemoteViews, snap: GlanceSnapshot, showAgenda: Boolean) {
        views.setContentDescription(R.id.glance_clock, snap.time)
        views.setContentDescription(R.id.glance_date, snap.date)
        views.setContentDescription(
            R.id.glance_battery_container,
            "Battery ${snap.batteryPct}%" + if (snap.isCharging) ", charging" else ""
        )
        views.setContentDescription(R.id.glance_weather_container, "Temperature ${snap.weather.temperature}")
        val agenda = snap.agenda
        if (showAgenda && agenda != null) {
            val extra = if (agenda.additionalCount > 0) ", plus ${agenda.additionalCount} more" else ""
            views.setContentDescription(R.id.glance_agenda, "${agenda.title}, ${agenda.relativeTime}$extra")
        }
    }

    /** Clock/weather launch targets, re-resolved at most every [CLICK_TARGET_TTL_MS]. */
    private fun clickTargets(context: Context): Pair<Intent, Intent> {
        val now = System.currentTimeMillis()
        synchronized(cacheLock) {
            val clock = clockIntentCache
            val weather = weatherIntentCache
            if (clock != null && weather != null && now - clickTargetsAt in 0 until CLICK_TARGET_TTL_MS) {
                return clock to weather
            }
        }
        val freshClock = IntentClock(context)
        val freshWeather = IntentWeather(context)
        synchronized(cacheLock) {
            val clock = clockIntentCache
            val weather = weatherIntentCache
            val storedAt = System.currentTimeMillis()
            if (clock != null && weather != null && storedAt - clickTargetsAt in 0 until CLICK_TARGET_TTL_MS) {
                return clock to weather
            }
            clockIntentCache = freshClock
            weatherIntentCache = freshWeather
            clickTargetsAt = storedAt
        }
        return freshClock to freshWeather
    }

    private fun bindClicks(context: Context, views: RemoteViews) {
        val (clockIntent, weatherIntent) = clickTargets(context)
        // Clock -> the phone's Clock app. Realme UI / ColorOS Clock
        // (com.coloros.alarmclock) does not handle SHOW_ALARMS, and an implicit
        // AlarmClock PendingIntent is dropped by the launcher. Other widgets
        // work because they fire an explicit MAIN/LAUNCHER component.
        views.setOnClickPendingIntent(
            R.id.glance_clock,
            activityPendingIntent(context, 1001, clockIntent)
        )

        // Date / agenda -> Calendar app at the current date. Documented pattern:
        // ACTION_VIEW on content://com.android.calendar/time/<millis> (Calendar Provider guide).
        // A bare ACTION_VIEW on CONTENT_URI has no registered handler, so the time path is required.
        // millis is baked at build time; the widget rebuilds every minute tick, so it stays fresh.
        val calendar = PendingIntent.getActivity(
            context,
            1002,
            IntentCalendar(),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(R.id.glance_date, calendar)
        views.setOnClickPendingIntent(R.id.glance_agenda, calendar)

        // Battery -> power-usage settings. Documented: ACTION_POWER_USAGE_SUMMARY. Unchanged.
        val battery = PendingIntent.getActivity(
            context,
            1003,
            Intent(Intent.ACTION_POWER_USAGE_SUMMARY).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(R.id.glance_battery_container, battery)

        // Weather -> OEM weather app via the same explicit-launch path as clock.
        views.setOnClickPendingIntent(
            R.id.glance_weather_container,
            activityPendingIntent(context, 1004, weatherIntent)
        )
    }

    // Realme UI 7 Clock is ColorOS Clock. Keep it first; the rest are fallbacks.
    private val CLOCK_PACKAGES = arrayOf(
        "com.coloros.alarmclock",
        "com.oplus.alarmclock",
        "com.oppo.alarmclock",
        "com.oneplus.deskclock",
        "net.oneplus.deskclock",
        "com.google.android.deskclock",
        "com.android.deskclock",
        "com.sec.android.app.clockpackage",
        "com.huawei.deskclock",
        "com.android.BBKClock",
        "com.vivo.deskclock",
        "com.miui.clock",
        "com.asus.deskclock",
        "com.sonyericsson.organizer",
        "com.htc.android.worldclock"
    )

    private val WEATHER_PACKAGES = arrayOf(
        "com.coloros.weather2",
        "com.oplus.weather",
        "com.oppo.weather",
        "com.coloros.weather",
        "com.google.android.apps.weather",
        "com.huawei.android.totemweather",
        "com.miui.weather2",
        "com.sec.android.daemonapp",
        "com.samsung.android.weather"
    )

    private fun IntentClock(context: Context): Intent {
        val pm = context.packageManager
        // Launch the Clock app itself (MAIN/LAUNCHER). Realme UI 7 ships
        // com.coloros.alarmclock, which does not handle SHOW_ALARMS.
        for (pkg in CLOCK_PACKAGES) {
            launchPackage(pm, pkg)?.let { return it }
        }
        pinExplicit(context, Intent(AlarmClock.ACTION_SHOW_ALARMS))?.let { return it }
        // SET_ALARM is only used to discover the clock package. Firing it would
        // open the create-alarm sheet (and often requires SET_ALARM permission).
        resolvePackage(context, Intent(AlarmClock.ACTION_SET_ALARM))?.let { pkg ->
            launchPackage(pm, pkg)?.let { return it }
        }
        scanLauncher(pm, ::isClockPackage)?.let { return it }
        return Intent(AlarmClock.ACTION_SHOW_ALARMS).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
    }

    private fun IntentCalendar(): Intent {
        val builder = CalendarContract.CONTENT_URI.buildUpon().appendPath("time")
        android.content.ContentUris.appendId(builder, System.currentTimeMillis())
        return Intent(Intent.ACTION_VIEW).apply {
            data = builder.build()
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
    }

    private fun IntentWeather(context: Context): Intent {
        val pm = context.packageManager
        for (pkg in WEATHER_PACKAGES) {
            launchPackage(pm, pkg)?.let { return it }
        }
        pinExplicit(
            context,
            Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_WEATHER)
        )?.let { return it }
        pinExplicit(
            context,
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_WEATHER)
        )?.let { return it }
        scanLauncher(pm, ::isWeatherPackage)?.let { return it }
        return Intent.makeMainSelectorActivity(
            Intent.ACTION_MAIN,
            Intent.CATEGORY_APP_WEATHER
        ).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
    }

    private fun activityPendingIntent(context: Context, requestCode: Int, intent: Intent): PendingIntent {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        if (Build.VERSION.SDK_INT >= 34) {
            val options = ActivityOptions.makeBasic()
            if (Build.VERSION.SDK_INT >= 35) {
                options.pendingIntentCreatorBackgroundActivityStartMode =
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            }
            return PendingIntent.getActivity(context, requestCode, intent, flags, options.toBundle())
        }
        return PendingIntent.getActivity(context, requestCode, intent, flags)
    }

    private fun launchPackage(pm: PackageManager, pkg: String): Intent? {
        return try {
            pm.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun pinExplicit(context: Context, intent: Intent): Intent? {
        val info = resolve(context, intent)?.activityInfo ?: return null
        if (info.packageName == "android" || info.name.contains("ResolverActivity")) return null
        return Intent(intent.action).apply {
            component = ComponentName(info.packageName, info.name)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
    }

    private fun resolvePackage(context: Context, intent: Intent): String? {
        val info = resolve(context, intent)?.activityInfo ?: return null
        if (info.packageName == "android" || info.name.contains("ResolverActivity")) return null
        return info.packageName
    }

    private fun resolve(context: Context, intent: Intent): android.content.pm.ResolveInfo? {
        return try {
            val pm = context.packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.resolveActivity(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun scanLauncher(pm: PackageManager, match: (String) -> Boolean): Intent? {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(launcher, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launcher, 0)
            }
        } catch (_: Exception) {
            return null
        }
        for (info in apps) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (!match(pkg)) continue
            return launchPackage(pm, pkg)
        }
        return null
    }

    private fun isClockPackage(pkg: String): Boolean {
        val p = pkg.lowercase()
        if (p.contains("widget") || p.contains("watchface") || p.contains("screensaver")) return false
        return p.contains("alarmclock") ||
            p.contains("deskclock") ||
            p.contains("clockpackage") ||
            p.endsWith(".clock") ||
            p.endsWith(".alarm")
    }

    private fun isWeatherPackage(pkg: String): Boolean {
        val p = pkg.lowercase()
        if (p.contains("widget") || p.contains("overlay")) return false
        return p.contains("weather")
    }

    fun preloadFonts(context: Context) {
        val app = context.applicationContext
        val needsClock = synchronized(cacheLock) { clockFace == null }
        if (needsClock) {
            loadFont(app, R.font.josefin_sans_light)?.let { loaded ->
                synchronized(cacheLock) {
                    if (clockFace == null) clockFace = loaded
                }
            }
        }
        val needsRow = synchronized(cacheLock) { rowFace == null }
        if (needsRow) {
            loadFont(app, R.font.josefin_sans_medium)?.let { loaded ->
                synchronized(cacheLock) {
                    if (rowFace == null) rowFace = loaded
                }
            }
        }
    }

    private fun loadFont(context: Context, @FontRes id: Int): Typeface? {
        return try {
            ResourcesCompat.getFont(context, id)
        } catch (_: Exception) {
            null
        }
    }

    private fun face(
        context: Context,
        @FontRes id: Int,
        cached: () -> Typeface?,
        onLoaded: (Typeface) -> Unit
    ): Typeface {
        synchronized(cacheLock) {
            cached()?.let { return it }
        }
        val loaded = loadFont(context, id)
        if (loaded != null) {
            synchronized(cacheLock) {
                cached()?.let { return it }
                onLoaded(loaded)
            }
            return loaded
        }
        // Do NOT cache fallback Typeface.SANS_SERIF so future renders retry loading the custom font
        return Typeface.SANS_SERIF
    }

    private const val INK_ALPHA_THRESHOLD = 8

    /**
     * Drops fully transparent columns on the bitmap's leading edge, keeping a
     * 1px anti-alias pad. Applied to row texts so every string's ink starts at
     * the same x no matter the first glyph's side bearing ("W" vs "M", "6" vs
     * "1"). Trailing edge and height are preserved, so descenders ("p", "y")
     * and chunk spacing can never clip.
     */
    private fun cropLeadingColumns(bmp: Bitmap, padPx: Int = 1): Bitmap {
        val w = bmp.width
        val h = bmp.height
        if (w <= 1 || h <= 0 || bmp.isRecycled) return bmp
        val pixels = IntArray(w * h)
        try {
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        } catch (_: Exception) {
            return bmp
        }
        var firstInkX = 0
        outer@ for (x in 0 until w) {
            for (y in 0 until h) {
                if ((pixels[y * w + x] ushr 24) > INK_ALPHA_THRESHOLD) break@outer
            }
            firstInkX = x + 1
        }
        if (firstInkX <= 0) return bmp
        val x0 = (firstInkX - padPx).coerceAtLeast(0)
        if (x0 <= 0) return bmp
        return try {
            Bitmap.createBitmap(bmp, x0, 0, w - x0, h)
        } catch (_: Exception) {
            bmp
        }
    }

    /**
     * Crops the clock bitmap to its ink on the leading, top and bottom edges
     * (1px leading pad, 2px vertical pads). Clock strings are digits + colon
     * only, so there are no descenders below the baseline and the large
     * font-metric ascent/descent bands would otherwise render as ~17dp of
     * dead space around the digits. Trailing edge is kept full.
     */
    private fun cropClockInk(bmp: Bitmap): Bitmap {
        val w = bmp.width
        val h = bmp.height
        if (w <= 1 || h <= 0 || bmp.isRecycled) return bmp
        val pixels = IntArray(w * h)
        try {
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        } catch (_: Exception) {
            return bmp
        }
        var firstX = 0
        outerX@ for (x in 0 until w) {
            for (y in 0 until h) {
                if ((pixels[y * w + x] ushr 24) > INK_ALPHA_THRESHOLD) break@outerX
            }
            firstX = x + 1
        }
        var firstY = 0
        outerTop@ for (y in 0 until h) {
            for (x in 0 until w) {
                if ((pixels[y * w + x] ushr 24) > INK_ALPHA_THRESHOLD) break@outerTop
            }
            firstY = y + 1
        }
        var lastY = h - 1
        outerBottom@ for (y in h - 1 downTo 0) {
            for (x in 0 until w) {
                if ((pixels[y * w + x] ushr 24) > INK_ALPHA_THRESHOLD) break@outerBottom
            }
            lastY = y - 1
        }
        if (firstX <= 0 && firstY <= 0 && lastY >= h - 1) return bmp
        val x0 = (firstX - 1).coerceAtLeast(0)
        val y0 = (firstY - 2).coerceAtLeast(0)
        val y1 = (lastY + 3).coerceAtMost(h)
        if (x0 <= 0 && y0 <= 0 && y1 >= h) return bmp
        if (y1 - y0 <= 0 || w - x0 <= 0) return bmp
        return try {
            Bitmap.createBitmap(bmp, x0, y0, w - x0, y1 - y0)
        } catch (_: Exception) {
            bmp
        }
    }

    /** Single paint config for row text: shared by measure (ellipsis) and render (bitmap). */
    private fun newTextPaint(textSizePx: Float, typeface: Typeface, tracking: Float = 0f): Paint {
        return Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            this.typeface = typeface
            this.color = TEXT_COLOR
            this.textSize = textSizePx
            this.letterSpacing = tracking
            this.isFilterBitmap = true
            this.isDither = true
        }
    }

    private fun renderText(
        context: Context,
        text: String,
        sp: Float,
        typeface: Typeface,
        tracking: Float = 0f
    ): Bitmap {
        val px = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            sp,
            context.resources.displayMetrics
        )
        val paint = newTextPaint(px, typeface, tracking)
        val width = ceil(paint.measureText(text)).toInt().coerceAtLeast(1)
        val fm = paint.fontMetrics
        val height = ceil(fm.descent - fm.ascent).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawText(text, 0f, -fm.ascent, paint)
        return bmp
    }

    private fun drawableBitmap(
        context: Context,
        @DrawableRes res: Int,
        widthDp: Float,
        heightDp: Float
    ): Bitmap {
        val density = context.resources.displayMetrics.density
        val w = (widthDp * density).toInt().coerceAtLeast(1)
        val h = (heightDp * density).toInt().coerceAtLeast(1)
        if (res == 0) {
            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }
        val drawable = try {
            ContextCompat.getDrawable(context, res)?.mutate()
        } catch (_: Exception) {
            null
        } ?: return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        return drawable.toBitmap(w, h, Bitmap.Config.ARGB_8888)
    }
}
