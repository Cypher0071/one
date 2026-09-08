# Proguard / R8 optimization rules for one super app
-keepattributes *Annotation*
-keep class com.rudra.one.OneApp { *; }
-keep class com.rudra.one.widget.** { *; }
-keep class com.rudra.one.timeout.** { *; }
-keep class com.rudra.one.service.ScreenTimeoutTileService { *; }
-keepclassmembers class * {
    @androidx.glance.appwidget.* <methods>;
}
