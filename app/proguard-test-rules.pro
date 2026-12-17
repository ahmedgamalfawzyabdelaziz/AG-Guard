# Instrumented-test APK only: R8 must not shrink the test runner deps.
-dontwarn com.google.errorprone.annotations.**
-keep class androidx.test.** { *; }
-keep class androidx.tracing.** { *; }
-keep class org.junit.** { *; }
