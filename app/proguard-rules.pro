# hev-socks5-tunnel registers its JNI natives by class name
# (hev/htproxy/TProxyService) in JNI_OnLoad. Renaming or removing that class
# breaks the tunnel at runtime, so keep it exactly as-is.
-keep class hev.htproxy.TProxyService { *; }

# Bouncy Castle references optional platform classes absent on Android.
# Only the ASN.1/cert-builder subset is reachable; R8 shrinking it is
# the main size win. No blanket -keep (would retain the ~8 MB provider).
-dontwarn org.bouncycastle.**

# androidx.test references errorprone annotations not on the classpath;
# only affects minifying the androidTest APK in the emulator gate.
-dontwarn com.google.errorprone.annotations.**

# Test runner (connectedReleaseAndroidTest) loads androidx.tracing from
# the app APK; keep it so the minified gate build can run tests.
-keep class androidx.tracing.** { *; }
-keep class kotlin.** { *; }
# Instrumented gate reads these app APIs from the test APK.
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterStats { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterStats$* { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.AppBypass { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.AdBlockVpnService { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.filter.FilterLists { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.log.AppLog { *; }
-keep class kotlinx.coroutines.flow.** { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.AdBlockVpnService$* { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.AppBypass$* { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.filter.FilterLists$* { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.log.AppLog$* { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.filter.Blocklist { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.filter.Blocklist$* { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.backup.SettingsBackup { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.backup.SettingsBackup$* { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.backup.SettingsBackupData { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterSchedule { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterSchedule$* { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.ScheduleConfig { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.ui.UiSettings { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AppLanguage { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.ui.ThemeMode { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.update.AppUpdater { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.update.AppUpdater$* { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.update.UpdateChecker { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.update.UpdateFailure { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AppSettings { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AppSettings$* { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.BootReceiver { *; }
-keep class io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.BootReceiver$* { *; }
