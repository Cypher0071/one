# Proguard / R8 optimization rules for one super app
-keepattributes *Annotation*
-keep class com.rudra.one.OneApp { *; }
-keep class com.rudra.one.widget.** { *; }
-keepclassmembers class * {
    @androidx.glance.appwidget.* <methods>;
}
