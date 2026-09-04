# Proguard / R8 optimization rules for one super app
-keepattributes *Annotation*
-keepclassmembers class * {
    @androidx.glance.appwidget.* <methods>;
}
