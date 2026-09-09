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
    /** 1x clock used when the agenda row is visible: 3 rows then match the 2-row height. */
    const val CLOCK_AGENDA_SP = 50f
    private const val CLOCK_TRACKING = 0.04f
    private const val ROW_SP = 18.4f
    /** 1x row text used when the agenda row is visible (original size). */
    private const val ROW_SP_AGENDA = 16f
    private const val ICON_DP = 18.4f
    private const val BOLT_W_DP = 12.65f
    private const val BOLT_H_DP = 18.79f
    // Static XML geometry is the no-agenda default; agenda overrides (API 31+) below.
    private const val DATE_TOP_MARGIN_DP = 16f
    private const val DATE_TOP_MARGIN_AGENDA_DP = 10f
    private const val BATTERY_START_MARGIN_DP = 10.35f
    private const val BATTERY_START_MARGIN_AGENDA_DP = 9f
    private const val WEATHER_START_MARGIN_DP = 16.79f
    private const val WEATHER_START_MARGIN_AGENDA_DP = 14.6f
    private const val AGENDA_TOP_MARGIN_DP = 4.6f
    private const val AGENDA_TOP_MARGIN_AGENDA_DP = 4f
    private const val BOLT_END_MARGIN_DP = 5.75f
    private const val BOLT_END_MARGIN_AGENDA_DP = 5f
    private const val WEATHER_ICON_END_MARGIN_DP = 7.18f
    private const val WEATHER_ICON_END_MARGIN_AGENDA_DP = 6.24f
    private const val ICON_AGENDA_DP = 16f
    private const val BOLT_W_AGENDA_DP = 11f
    private const val BOLT_H_AGENDA_DP = 16.34f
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
    private val clockBmpCache = java.util.concurrent.ConcurrentHashMap<Pair<String, Float>, Bitmap>()

    fun resolveClockSp(allocatedHeightDp: Int, hasAgenda: Boolean): Float {
        return if (hasAgenda) {
            when {
                allocatedHeightDp in 1..61 -> CLOCK_ULTRA_COMPACT_SP
                allocatedHeightDp in 62..79 -> CLOCK_AGENDA_SP
                allocatedHeightDp >= 80 -> CLOCK_SP
                else -> CLOCK_AGENDA_SP // Default 1-cell slot: 1x clock keeps 3 rows at 2-row height
            }
        } else {
            when {
                allocatedHeightDp in 1..52 -> CLOCK_COMPACT_SP
                else -> CLOCK_SP // Default 1-cell slot without agenda has plenty of room for 68sp
            }
        }
    }

    /**
     * Row text size. Steps down to 1x when the agenda row is visible so the
     * 3-row stack fits the fixed host cell without resizing.
     */
    fun resolveRowSp(hasAgendaRow: Boolean): Float =
        if (hasAgendaRow) ROW_SP_AGENDA else ROW_SP

    /** Date-row top margin: tighter when the agenda row is visible (seamless height). */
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

    fun preRenderNextMinute(context: Context, nextMs: Long, targetSp: Float = lastClockSp) {
        val roundedMs = ((nextMs + 500L) / 1000L) * 1000L
        val now = Date(roundedMs)
        val timePattern = if (DateFormat.is24HourFormat(context)) "H:mm" else "h:mm"
        val timeStr = SimpleDateFormat(timePattern, Locale.getDefault()).format(now)
        val clockTf = face(context, R.font.josefin_sans_light, { clockFace }) { clockFace = it }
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

    fun build(context: Context, snap: GlanceSnapshot, maxAllocatedHeightDp: Int = 0): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_niagara_glance)
        val clockTf = face(context, R.font.josefin_sans_light, { clockFace }) { clockFace = it }
        val rowTf = face(context, R.font.josefin_sans_medium, { rowFace }) { rowFace = it }

        val agenda = snap.agenda
        val showAgenda = agenda != null && agenda.title.isNotEmpty() && agenda.relativeTime.isNotEmpty()

        val targetClockSp = resolveClockSp(maxAllocatedHeightDp, showAgenda)
        lastClockSp = targetClockSp
        val rowSp = resolveRowSp(showAgenda)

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
        val clockBmp = clockBmpCache[clockKey] ?: run {
            val bmp = cropClockInk(renderText(context, snap.time, targetClockSp, clockTf, CLOCK_TRACKING))
            clockBmpCache[clockKey] = bmp
            bmp
        }
        views.setImageViewBitmap(R.id.glance_clock, clockBmp)

        val dateBmp = if (cachedDateText == snap.date && cachedDateBmp != null) {
            cachedDateBmp!!
        } else {
            val bmp = cropLeadingColumns(renderText(context, snap.date, rowSp, rowTf))
            cachedDateText = snap.date
            cachedDateBmp = bmp
            bmp
        }
        views.setImageViewBitmap(R.id.glance_date, dateBmp)

        val batteryText = "${snap.batteryPct}%"
        val batteryBmp = if (cachedBatteryText == batteryText && cachedBatteryBmp != null) {
            cachedBatteryBmp!!
        } else {
            val bmp = cropLeadingColumns(renderText(context, batteryText, rowSp, rowTf))
            cachedBatteryText = batteryText
            cachedBatteryBmp = bmp
            bmp
        }
        views.setImageViewBitmap(R.id.glance_battery_pct, batteryBmp)

        val tempText = snap.weather.temperature
        val tempBmp = if (cachedWeatherText == tempText && cachedWeatherBmp != null) {
            cachedWeatherBmp!!
        } else {
            val bmp = cropLeadingColumns(renderText(context, tempText, rowSp, rowTf))
            cachedWeatherText = tempText
            cachedWeatherBmp = bmp
            bmp
        }
        views.setImageViewBitmap(R.id.glance_weather_temp, tempBmp)

        val iconRes = snap.weather.iconRes
        val iconBmp = if (cachedWeatherIconRes == iconRes && cachedWeatherIconBmp != null) {
            cachedWeatherIconBmp!!
        } else {
            val bmp = drawableBitmap(context, iconRes, ICON_DP, ICON_DP)
            cachedWeatherIconRes = iconRes
            cachedWeatherIconBmp = bmp
            bmp
        }
        views.setImageViewBitmap(R.id.glance_weather_icon, iconBmp)

        if (snap.isCharging) {
            val boltBmp = cachedBoltBmp ?: drawableBitmap(context, R.drawable.ic_glance_charging, BOLT_W_DP, BOLT_H_DP).also {
                cachedBoltBmp = it
            }
            views.setImageViewBitmap(R.id.glance_battery_bolt, boltBmp)
            views.setViewVisibility(R.id.glance_battery_bolt, View.VISIBLE)
        } else {
            views.setViewVisibility(R.id.glance_battery_bolt, View.GONE)
        }

        if (showAgenda) {
            val extra = if (agenda!!.additionalCount > 0) " +${agenda.additionalCount}" else ""
            val agendaText = "${agenda.title} · ${agenda.relativeTime}$extra"
            val agendaBmp = if (cachedAgendaText == agendaText && cachedAgendaBmp != null) {
                cachedAgendaBmp!!
            } else {
                val bmp = cropLeadingColumns(renderText(context, agendaText, rowSp, rowTf))
                cachedAgendaText = agendaText
                cachedAgendaBmp = bmp
                bmp
            }
            views.setImageViewBitmap(R.id.glance_agenda, agendaBmp)
            views.setViewVisibility(R.id.glance_agenda, View.VISIBLE)
        } else {
            cachedAgendaText = null
            cachedAgendaBmp = null
            views.setViewVisibility(R.id.glance_agenda, View.GONE)
        }

        bindClicks(context, views)
        applyAdaptiveGeometry(views, showAgenda)
        return views
    }

    /**
     * Steps row geometry down to 1x when the agenda row is visible so the
     * 3-row stack matches the 2-row height inside Niagara's fixed cell.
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

    private fun bindClicks(context: Context, views: RemoteViews) {
        // Clock -> the phone's Clock app. Realme UI / ColorOS Clock
        // (com.coloros.alarmclock) does not handle SHOW_ALARMS, and an implicit
        // AlarmClock PendingIntent is dropped by the launcher. Other widgets
        // work because they fire an explicit MAIN/LAUNCHER component.
        views.setOnClickPendingIntent(
            R.id.glance_clock,
            activityPendingIntent(context, 1001, IntentClock(context))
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
            activityPendingIntent(context, 1004, IntentWeather(context))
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
        if (clockFace == null) {
            loadFont(app, R.font.josefin_sans_light)?.let { clockFace = it }
        }
        if (rowFace == null) {
            loadFont(app, R.font.josefin_sans_medium)?.let { rowFace = it }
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
        cached()?.let { return it }
        val loaded = loadFont(context, id)
        if (loaded != null) {
            onLoaded(loaded)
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
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            this.typeface = typeface
            this.color = TEXT_COLOR
            this.textSize = px
            this.letterSpacing = tracking
            this.isFilterBitmap = true
            this.isDither = true
        }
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
