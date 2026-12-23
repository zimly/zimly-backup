# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.kts.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# Got some inspiration from here:
# https://stackoverflow.com/a/51083930

# Print removed classes to file
#-printusage ./usage.txt

-dontwarn edu.umd.cs.findbugs.annotations.SuppressFBWarnings
-dontwarn java.beans.ConstructorProperties

-keepattributes Signature, *Annotation*

# AWS SDK for Kotlin: optional integrations referenced by the runtime but not on the classpath
-dontwarn org.slf4j.impl.StaticLoggerBinder
-dontwarn org.slf4j.impl.StaticMDCBinder
-dontwarn org.slf4j.impl.StaticMarkerBinder
-dontwarn javax.naming.**
-dontwarn org.ietf.jgss.**
