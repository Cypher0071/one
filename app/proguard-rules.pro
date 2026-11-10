# R8 rules for One.
# Manifest components (activities, services, receivers, the widget provider and the
# QS tile) are kept automatically by AAPT-generated rules, and the app uses no
# reflection, so no blanket package keeps are needed: they only disabled shrinking.
-keepattributes *Annotation*
