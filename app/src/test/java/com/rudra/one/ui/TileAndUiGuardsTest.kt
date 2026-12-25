package com.rudra.one.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Structural guard tests for QS lock-screen behavior, MainActivity insets/lifecycle, and resource cleanup. */
class TileAndUiGuardsTest {

    private val androidNs = "http://schemas.android.com/apk/res/android"

    private fun src(path: String): File =
        File("src/main/$path").let { if (it.exists()) it else File("app/src/main/$path") }

    private fun parseXml(path: String): Document =
        DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(src(path))

    @Test
    fun timeoutToggleActivityDoesNotShowWhenLocked() {
        val doc = parseXml("AndroidManifest.xml")
        val activities = doc.getElementsByTagName("activity")
        var timeoutActivity: Element? = null
        for (i in 0 until activities.length) {
            val el = activities.item(i) as Element
            val name = el.getAttributeNS(androidNs, "name").ifEmpty { el.getAttribute("android:name") }
            if (name == ".timeout.TimeoutToggleActivity") {
                timeoutActivity = el
                break
            }
        }
        assertNotNull("TimeoutToggleActivity must exist in AndroidManifest.xml", timeoutActivity)
        val showWhenLocked = timeoutActivity!!
            .getAttributeNS(androidNs, "showWhenLocked")
            .ifEmpty { timeoutActivity.getAttribute("android:showWhenLocked") }
        assertFalse(
            "TimeoutToggleActivity must not bypass lock screen with android:showWhenLocked=\"true\"",
            showWhenLocked == "true"
        )
    }

    @Test
    fun screenTimeoutTileGuardsActivityLaunchWhenLocked() {
        val tileSource = src("java/com/rudra/one/service/ScreenTimeoutTileService.kt").readText()
        assertTrue(
            "activityLaunchForClick must be nulled out when locked",
            Regex("""tile\.activityLaunchForClick\s*=\s*if\s*\(\s*isLocked\s*\)\s*null\s*else\s*trampolinePendingIntent\(\)""")
                .containsMatchIn(tileSource)
        )
        assertTrue(
            "onClick must keep unlockAndRun guard when locked",
            tileSource.contains("if (isLocked) unlockAndRun { launchTrampoline() }")
        )
    }

    @Test
    fun mainActivityUsesEdgeToEdgeSafeInsetsLifecyclePollingAndPermissionGuards() {
        val source = src("java/com/rudra/one/MainActivity.kt").readText()
        assertTrue("MainActivity must call enableEdgeToEdge", source.contains("enableEdgeToEdge("))
        assertTrue(
            "OneAppScreen must apply safeDrawingPadding()",
            source.contains(".safeDrawingPadding()")
        )
        assertTrue(
            "OneAppScreen poll must run inside repeatOnLifecycle(Lifecycle.State.STARTED)",
            source.contains("repeatOnLifecycle(Lifecycle.State.STARTED)")
        )
        val locationBlock = source.substringAfter("val locationLauncher =").substringBefore("Surface(")
        assertTrue(
            "locationLauncher must gate refreshWeatherNow behind if (isGranted)",
            Regex("""if\s*\(\s*isGranted\s*\)[\s\S]*refreshWeatherNow\(""")
                .containsMatchIn(locationBlock)
        )
        val calendarBlock = source.substringAfter("val calendarLauncher =").substringBefore("val locationLauncher =")
        assertTrue(
            "calendarLauncher must gate calendar refresh behind if (isGranted)",
            Regex("""if\s*\(\s*isGranted\s*\)[\s\S]*refreshCalendar\(""")
                .containsMatchIn(calendarBlock)
        )
        assertTrue(
            "KeepAwakeUiState must surface serviceRunning from KeepAwake.isServiceRunning()",
            source.contains("serviceRunning = KeepAwake.isServiceRunning()")
        )
        assertTrue(
            "MainActivity must expose resetTimeoutToDefault recovery action",
            source.contains("KeepAwake.resetTimeoutToDefault(context)")
        )
    }

    @Test
    fun keepAwakeStopReceiverIsNonExportedAndUsedByService() {
        val doc = parseXml("AndroidManifest.xml")
        val receivers = doc.getElementsByTagName("receiver")
        var stopReceiver: Element? = null
        for (i in 0 until receivers.length) {
            val el = receivers.item(i) as Element
            val name = el.getAttributeNS(androidNs, "name").ifEmpty { el.getAttribute("android:name") }
            if (name == ".timeout.KeepAwakeStopReceiver") {
                stopReceiver = el
                break
            }
        }
        assertNotNull("KeepAwakeStopReceiver must be declared in AndroidManifest.xml", stopReceiver)
        val exported = stopReceiver!!
            .getAttributeNS(androidNs, "exported")
            .ifEmpty { stopReceiver.getAttribute("android:exported") }
        assertTrue("KeepAwakeStopReceiver must have android:exported=\"false\"", exported == "false")

        val serviceSource = src("java/com/rudra/one/timeout/KeepAwakeService.kt").readText()
        assertTrue(
            "KeepAwakeService must route ACTION_STOP through PendingIntent.getBroadcast",
            serviceSource.contains("PendingIntent.getBroadcast(") && serviceSource.contains("KeepAwakeStopReceiver::class.java")
        )
        assertFalse(
            "KeepAwakeService must not use PendingIntent.getService for ACTION_STOP",
            serviceSource.contains("PendingIntent.getService(")
        )
    }

    @Test
    fun unusedStringsAndColorsRemovedWhileRequiredStringsRemain() {
        val stringsDoc = parseXml("res/values/strings.xml")
        val stringNodes = stringsDoc.getElementsByTagName("string")
        val stringNames = buildSet {
            for (i in 0 until stringNodes.length) {
                add((stringNodes.item(i) as Element).getAttribute("name"))
            }
        }

        val removedStrings = listOf(
            "permission_calendar_title",
            "permission_calendar_desc",
            "permission_location_title",
            "permission_location_desc",
            "btn_grant",
            "status_granted",
            "status_not_granted",
            "widget_preview_clock",
            "widget_preview_date",
            "widget_preview_battery",
            "widget_preview_temp",
            "widget_preview_agenda"
        )
        for (name in removedStrings) {
            assertFalse("Unused string '$name' should be removed", name in stringNames)
        }

        val keptStrings = listOf(
            "app_name",
            "widget_name",
            "widget_description",
            "tile_screen_timeout_label",
            "keep_awake_card_title",
            "stay_awake_notif_title"
        )
        for (name in keptStrings) {
            assertTrue("Required string '$name' must remain", name in stringNames)
        }

        val colorsDoc = parseXml("res/values/colors.xml")
        val colorNodes = colorsDoc.getElementsByTagName("color")
        val colorNames = buildSet {
            for (i in 0 until colorNodes.length) {
                add((colorNodes.item(i) as Element).getAttribute("name"))
            }
        }
        val removedColors = listOf("primary", "background", "surface", "text_primary", "text_secondary")
        for (name in removedColors) {
            assertFalse("Unused color '$name' should be removed", name in colorNames)
        }
    }
}
