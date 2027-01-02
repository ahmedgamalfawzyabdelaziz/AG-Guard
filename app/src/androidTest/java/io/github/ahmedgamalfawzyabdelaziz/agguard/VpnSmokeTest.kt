package io.github.ahmedgamalfawzyabdelaziz.agguard

import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import io.github.ahmedgamalfawzyabdelaziz.agguard.MainActivity
import io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AppSettings
import io.github.ahmedgamalfawzyabdelaziz.agguard.ui.ThemeMode
import android.graphics.Bitmap
import java.io.File
import java.io.FileOutputStream
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.FilterLists
import io.github.ahmedgamalfawzyabdelaziz.agguard.log.AppLog
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.AdBlockVpnService
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.BootReceiver
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.AppBypass
import io.github.ahmedgamalfawzyabdelaziz.agguard.backup.SettingsBackup
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterSchedule
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterStats
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.ScheduleConfig
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Release gate: actually runs the app on an emulator before any release
 * is published. This exists because v0.1.0-v0.1.3 shipped with runtime
 * bugs (blackholed traffic, ANR, protect() refusal) that unit tests and
 * a successful build did not catch.
 *
 * What it verifies:
 *  - MainActivity launches and the start button works.
 *  - System VPN consent (and notification permission) dialogs are handled.
 *  - Filtering reaches the running state (no hang/ANR on start).
 *  - Real traffic from OUTSIDE the app process (shell uid, which is not
 *    excluded from the VPN like our own package is) flows through the
 *    tunnel: a DNS lookup increments the DNS counter and a TCP connect
 *    increments the TCP-allowed counter. The protect()-refusal bug made
 *    tcpAllowed stay 0 while DNS worked, so both counters are asserted.
 *  - Stop responds promptly and filtering actually stops.
 *  - Bottom navigation reaches Dashboard / Log / Settings (Arabic default
 *    UI), and the Settings screen shows the HTTPS-inspection and local-CA
 *    sections.
 *
 * Limits: an emulator is not the user's Xiaomi/Android 16 phone. OEM
 * VPN quirks, real carrier/Wi-Fi networks, and battery behaviour still
 * need on-device confirmation.
 */
@RunWith(AndroidJUnit4::class)
class VpnSmokeTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device: UiDevice = UiDevice.getInstance(instrumentation)

    @Test
    fun startFiltering_trafficFlows_stopResponds() {
        val context = instrumentation.targetContext
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: throw AssertionError("No launch intent for ${context.packageName}")
        launch.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
        // Pre-grant VPN consent + notifications: on the API 36 ATD image
        // the system dialogs are not reliably clickable via UiAutomator
        // (filtering never started). acceptSystemDialogs() stays as a
        // fallback for images where the dialogs do appear.
        runCatching {
            device.executeShellCommand(
                "appops set --uid ${context.packageName} ACTIVATE_VPN allow",
            )
        }
        runCatching {
            device.executeShellCommand(
                "pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS",
            )
        }
        context.startActivity(launch)

        // Counters are cumulative/persisted since v0.3.1: assert INCREASE
        // over the baseline, never an absolute > 0 from a previous run.
        val dnsBaseline = FilterStats.state.value.allowedDns
        val tcpBaseline = FilterStats.state.value.allowedTcp

        // Auto-resume may already have started filtering if a previous
        // run died with filtering on; only tap start when stopped.
        if (!FilterStats.state.value.running) {
            clickText("تشغيل الحجب", 15_000)
        }

        acceptSystemDialogs()

        waitUntil("filtering running", 30_000) { FilterStats.state.value.running }
        assertTrue(
            "Stop button should be visible while running",
            waitForText("إيقاف الحجب", 10_000) != null,
        )
        assertTrue(
            "Running status should be visible while running",
            waitForText("الحماية مفعّلة", 10_000) != null,
        )
        capture("01-home-running")
        // The VPN network must inherit the underlying network's
        // meteredness in BOTH directions, or system apps treat plain
        // Wi-Fi as a metered hotspot (tunnel established on mobile
        // data, then switched) and defer downloads. Builder
        // .setMetered(true) locks metered regardless of underlying;
        // setMetered(false) is the inherit setting. The emulator
        // underlying network is unmetered, so equality here asserts
        // the Wi-Fi direction; the mobile direction follows from the
        // same inheritance contract and needs a real device.
        val connectivity =
            context.getSystemService(ConnectivityManager::class.java)
        waitUntil("VPN meteredness matches underlying", 10_000) {
            val allCaps = connectivity.allNetworks
                .mapNotNull { connectivity.getNetworkCapabilities(it) }
            val underlying = allCaps.firstOrNull { caps ->
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            }
            val vpn = allCaps.firstOrNull { caps ->
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            }
            underlying != null && vpn != null &&
                underlying.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_NOT_METERED,
                ) == vpn.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_NOT_METERED,
                )
        }

        // Traffic from the shell uid goes through the VPN (only our own
        // package is excluded). DNS first: ping resolves the name through
        // the fake DNS server we advertise, even though ICMP itself is
        // not forwarded by tun2socks.
        runCatching { device.executeShellCommand("ping -c 1 -W 3 example.com") }
        waitUntil("DNS counter moves", 30_000) { FilterStats.state.value.allowedDns > dnsBaseline }

        // Then a real TCP connect through the tunnel + SOCKS layer. This
        // is the assertion that would have caught the protect() bug.
        val tcpAttempts = listOf(
            "echo | toybox nc -w 8 1.1.1.1 443",
            "toybox nc -w 8 1.1.1.1 443 </dev/null",
            "nc -w 8 1.1.1.1 443 </dev/null",
        )
        var tcpFlowed = false
        for (command in tcpAttempts) {
            runCatching { device.executeShellCommand(command) }
            if (poll(10_000) { FilterStats.state.value.allowedTcp > tcpBaseline }) {
                tcpFlowed = true
                break
            }
        }
        if (!tcpFlowed) {
            // Fallback: open a page in the system browser (separate uid).
            runCatching {
                device.executeShellCommand(
                    "am start -a android.intent.action.VIEW -d https://example.com",
                )
            }
            tcpFlowed = poll(30_000) { FilterStats.state.value.allowedTcp > tcpBaseline }
        }
        assertTrue(
            "TCP traffic did not flow through the tunnel " +
                "(tcpAllowed=${FilterStats.state.value.allowedTcp}, " +
                "dnsAllowed=${FilterStats.state.value.allowedDns})",
            tcpFlowed,
        )

        // Phase 4 split tunneling: exclude an app while running; the
        // tunnel must rebuild in place and traffic must keep flowing
        // (counters preserved, still running, DNS moves again).
        val dnsBeforeRestart = FilterStats.state.value.allowedDns
        AppBypass.saveExcluded(context, setOf("com.android.settings"))
        AdBlockVpnService.restart(context)
        Thread.sleep(3_000)
        waitUntil("filtering running after split-tunnel restart", 30_000) {
            FilterStats.state.value.running
        }
        runCatching { device.executeShellCommand("ping -c 1 -W 3 example.org") }
        waitUntil("DNS counter moves after restart", 30_000) {
            FilterStats.state.value.allowedDns > dnsBeforeRestart
        }
        AppBypass.saveExcluded(context, emptySet())

        // Back to our app and stop: must respond, not hang (v0.1.0 ANR).
        device.pressHome()
        context.startActivity(launch)
        val stopStarted = System.currentTimeMillis()
        clickText("إيقاف الحجب", 15_000)
        waitUntil("filtering stopped", 15_000) { !FilterStats.state.value.running }
        assertTrue(
            "Stop took too long: ${System.currentTimeMillis() - stopStarted}ms",
            System.currentTimeMillis() - stopStarted < 15_000,
        )

        // Toggle regression (2026-12-19): the shield button must stop
        // AND restart AND stop again promptly, every time. A network
        // check queued on the control thread once made stop appear
        // dead while traffic stayed blackholed.
        clickText("تشغيل الحجب", 15_000)
        acceptSystemDialogs()
        waitUntil("filtering running after toggle restart", 30_000) {
            FilterStats.state.value.running
        }
        val dnsBeforeSecondStop = FilterStats.state.value.allowedDns
        runCatching { device.executeShellCommand("ping -c 1 -W 3 example.net") }
        waitUntil("DNS counter moves after toggle restart", 30_000) {
            FilterStats.state.value.allowedDns > dnsBeforeSecondStop
        }
        val secondStopStarted = System.currentTimeMillis()
        clickText("إيقاف الحجب", 15_000)
        waitUntil("filtering stopped after toggle restart", 15_000) {
            !FilterStats.state.value.running
        }
        assertTrue(
            "Second stop took too long: " +
                "${System.currentTimeMillis() - secondStopStarted}ms",
            System.currentTimeMillis() - secondStopStarted < 15_000,
        )

        // Boot path: filtering is stopped and the start-on-boot toggle
        // defaults on, so a BOOT_COMPLETED delivery must start filtering
        // by itself (user decision: every boot, even if off before
        // shutdown). The shell may refuse the protected broadcast, so
        // fall back to delivering the same intent to the receiver
        // directly; either way the receiver -> FGS -> tunnel path runs.
        assertTrue(
            "filtering stopped before boot simulation",
            !FilterStats.state.value.running,
        )
        val dnsBeforeBoot = FilterStats.state.value.allowedDns
        runCatching {
            device.executeShellCommand(
                "am broadcast -a android.intent.action.BOOT_COMPLETED " +
                    "-n ${context.packageName}/.vpn.BootReceiver",
            )
        }
        if (!poll(15_000) { FilterStats.state.value.running }) {
            BootReceiver().onReceive(
                context,
                Intent(Intent.ACTION_BOOT_COMPLETED),
            )
        }
        waitUntil("filtering auto-started on boot", 30_000) {
            FilterStats.state.value.running
        }
        // A name never resolved earlier in this test: example.com was
        // already pinged above, so a cached answer could move no
        // counter at all. The query counts whether or not it resolves.
        runCatching { device.executeShellCommand("ping -c 1 -W 3 boot-check.example.com") }
        waitUntil("DNS counter moves after boot start", 30_000) {
            FilterStats.state.value.allowedDns > dnsBeforeBoot
        }
        // Stop again so the navigation checks below run stopped, as before.
        device.pressHome()
        context.startActivity(launch)
        clickText("إيقاف الحجب", 15_000)
        waitUntil("filtering stopped after boot check", 15_000) {
            !FilterStats.state.value.running
        }

        // Forged OEM quick-boot broadcast must NOT start filtering
        // (v0.13.2: QUICKBOOT_POWERON is unprotected/spoofable and
        // no longer handled). Both shell delivery (manifest filter
        // gone) and direct delivery (receiver guard) stay stopped.
        runCatching {
            device.executeShellCommand(
                "am broadcast -a android.intent.action.QUICKBOOT_POWERON " +
                    "-n ${context.packageName}/.vpn.BootReceiver",
            )
        }
        BootReceiver().onReceive(
            context,
            Intent("android.intent.action.QUICKBOOT_POWERON"),
        )
        assertTrue(
            "forged QUICKBOOT_POWERON must not start filtering",
            !poll(5_000) { FilterStats.state.value.running },
        )

        // Package-replaced (update) respects a manual stop, and
        // resumes when filtering was desired before the update.
        AppSettings.setFilteringWasOn(context, false)
        BootReceiver().onReceive(
            context,
            Intent(Intent.ACTION_MY_PACKAGE_REPLACED),
        )
        assertTrue(
            "update after manual stop must stay stopped",
            !poll(5_000) { FilterStats.state.value.running },
        )
        AppSettings.setFilteringWasOn(context, true)
        BootReceiver().onReceive(
            context,
            Intent(Intent.ACTION_MY_PACKAGE_REPLACED),
        )
        waitUntil("filtering resumed after update", 30_000) {
            FilterStats.state.value.running
        }
        AdBlockVpnService.stop(context)
        waitUntil("filtering stopped after update-resume check", 15_000) {
            !FilterStats.state.value.running
        }

        // Bottom navigation: every tab must open and show its content.
        // (Arabic is the default UI language on a fresh install.)
        clickText("لوحة المعلومات", 10_000)
        // The last-7-days report card sits at the top of the dashboard
        // (v0.13.0), which pushes the blocked-ratio card below the fold
        // on emulator-sized screens: assert the report first, then
        // scroll to the ratio instead of expecting it visible at once.
        assertTrue(
            "Dashboard should show the last-7-days report",
            waitForText("تقرير آخر 7 أيام", 10_000) != null,
        )
        assertTrue(
            "Dashboard should show the blocked share of counted attempts",
            (scrollUntilText("نسبة المحجوب من المحاولات المعدودة", 20_000)
                ?: scrollUntilText(
                    "نسبة المحجوب من المحاولات المعدودة", 20_000,
                )) != null,
        )
        capture("02-dashboard")

        clickText("السجل", 10_000)
        assertTrue(
            "Log should show recently blocked domains section",
            waitForText("آخر النطاقات المحجوبة", 10_000) != null,
        )
        assertTrue(
            "Log should offer the diagnostics share button",
            waitForText("مشاركة سجل التشخيص", 10_000) != null,
        )

        clickText("الإعدادات", 10_000)
        capture("03-settings")
        // Presets + self-test sit above the section list.
        assertTrue(
            "Settings home should show protection presets",
            waitForText("أوضاع حماية جاهزة", 10_000) != null,
        )
        assertTrue(
            "Settings home should show the leak self-test",
            scrollUntilText("اختبار الحماية والتسريب", 20_000) != null,
        )
        assertTrue(
            "Settings home should show the filters entry",
            scrollUntilText("الفلاتر", 20_000) != null,
        )
        clickText("الفلاتر", 10_000)
        assertTrue(
            "Filters page should show filter search",
            waitForText("ابحث في الفلاتر", 10_000) != null,
        )
        assertTrue(
            "Filters page should show a filter category",
            scrollUntilText("حجب الإعلانات", 20_000) != null,
        )
        device.pressBack(); Thread.sleep(500)
        scrollUntilText("فحص HTTPS", 20_000)
        clickText("فحص HTTPS", 10_000)
        assertTrue(
            "HTTPS page should show the local CA section",
            scrollUntilText("الشهادة المحلية (CA)", 20_000) != null,
        )
        device.pressBack(); Thread.sleep(500)
        assertTrue(
            "Settings home should show the app exclusion entry",
            scrollUntilText("استثناء تطبيقات", 20_000) != null,
        )

        // Diagnostics share as a .txt file + merged rules load.
        val diagnosticsFile = AppLog.writeReportFile(context)
        assertTrue(
            "Diagnostics .txt file should be created",
            diagnosticsFile != null && diagnosticsFile.exists() &&
                diagnosticsFile.name.endsWith(".txt") && diagnosticsFile.length() > 0,
        )
        assertTrue(
            "Diagnostics should report underlying vs VPN meteredness",
            diagnosticsFile!!.readText().contains("meteredSource=inherited-underlying"),
        )
        assertTrue(
            "Merged blocklist should load at least the starter rules",
            FilterLists.reload(context).blockedCount >= 58,
        )

        // Weekly stats: 7 daily buckets, today counted the traffic above
        // (persisted on stop). Dashboard card renders from the same data.
        val weekly = FilterStats.state.value.weekly
        assertTrue("Weekly stats should hold 7 days: $weekly", weekly.size == 7)
        assertTrue(
            "Today's bucket should count allowed traffic: ${weekly.last()}",
            weekly.last().allowed > 0,
        )

        // Settings backup round-trip on device: collect -> encode ->
        // decode -> apply must preserve settings and never carry secrets.
        val collected = SettingsBackup.collect(context)
        val encoded = SettingsBackup.encode(collected)
        assertTrue(
            "Backup must not contain key material",
            !encoded.lowercase().contains("private"),
        )
        val decoded = SettingsBackup.decode(encoded)
        assertTrue("Backup should decode", decoded != null)
        SettingsBackup.apply(context, decoded!!)
        assertTrue(
            "Backup apply should preserve UI settings",
            SettingsBackup.collect(context).ui == collected.ui,
        )

        // Scheduled filtering: an all-day schedule applied now starts
        // filtering; disabling it and stopping returns to stopped.
        FilterSchedule.save(
            context,
            ScheduleConfig(
                enabled = true, startMinute = 0, endMinute = 0,
                daysMask = 0b1111111,
            ),
        )
        waitUntil("schedule starts filtering", 30_000) {
            FilterStats.state.value.running
        }
        FilterSchedule.save(context, ScheduleConfig(enabled = false))
        AdBlockVpnService.stop(context)
        waitUntil("filtering stopped after schedule test", 15_000) {
            !FilterStats.state.value.running
        }

        // Visual-review captures (demo/emulator data only): large
        // system font on the dashboard, then the light theme in
        // settings. Both settings are restored before continuing.
        runCatching {
            device.executeShellCommand("settings put system font_scale 1.3")
        }
        Thread.sleep(1_500)
        context.startActivity(launch)
        clickText("لوحة المعلومات", 10_000)
        waitForText("نسبة المحجوب من المحاولات المعدودة", 10_000)
        capture("04-dashboard-large-font")
        runCatching {
            device.executeShellCommand("settings put system font_scale 1.0")
        }
        val uiSettings = AppSettings(context)
        val originalSettings = uiSettings.load()
        uiSettings.save(originalSettings.copy(themeMode = ThemeMode.LIGHT))
        Thread.sleep(500)
        context.startActivity(launch)
        clickText("الإعدادات", 10_000)
        waitForText("أوضاع حماية جاهزة", 10_000)
        capture("05-settings-light")
        uiSettings.save(originalSettings)
        Thread.sleep(500)
        context.startActivity(launch)

        clickText("الرئيسية", 10_000)
        assertTrue(
            "Home should show the start button again",
            waitForText("تشغيل الحجب", 10_000) != null,
        )

        // Back-stack regression (2026-12-19): opening the app again
        // (notification tap) must not stack duplicate MainActivity
        // copies that Back then walks through one by one. Launch it
        // twice more, then ONE Back must exit the app.
        repeat(2) {
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            Thread.sleep(1_000)
        }
        assertTrue(
            "Home should still show after relaunch",
            waitForText("تشغيل الحجب", 10_000) != null,
        )
        device.pressBack()
        waitUntil("one Back exits the app", 10_000) {
            device.currentPackageName != context.packageName
        }
    }

    /**
     * Saves a screenshot for visual review of each release (Arabic UI,
     * emulator/demo data only — no real domains or personal data).
     * CI pulls these from the emulator and publishes them on the
     * ci-status branch. Never fails the gate.
     */
    private fun capture(name: String) {
        runCatching {
            // Headless emulator display can be asleep (black frames)
            // while accessibility clicks still work.
            device.wakeUp()
            device.executeShellCommand(
                "settings put system screen_off_timeout 1800000",
            )
            device.waitForIdle(2_000)
            Thread.sleep(600)
            val dir = File("/sdcard/Pictures/ag-guard")
            device.executeShellCommand("mkdir -p ${dir.absolutePath}")
            // UiAutomation bitmap, not screencap: the CI emulator's
            // swiftshader GPU makes device.takeScreenshot() black.
            val bitmap = instrumentation.uiAutomation.takeScreenshot()
            if (bitmap != null) {
                FileOutputStream(File(dir, "$name.png")).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
            }
        }
    }

    /**
     * Scrolls the current screen down until [text] appears or time runs
     * out. Settings is a long scrollable column; the CA section
     * start below the fold on small emulator screens.
     */
    private fun scrollUntilText(text: String, timeoutMs: Long): UiObject2? {
        // UiScrollable drives the Compose scroll container directly and
        // is far more reliable than raw swipes over switches/buttons.
        runCatching {
            val scroller = UiScrollable(UiSelector().scrollable(true))
            scroller.setMaxSearchSwipes(30)
            if (scroller.scrollTextIntoView(text)) {
                device.findObject(By.textContains(text))?.let { return it }
            }
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        var swipes = 0
        while (System.currentTimeMillis() < deadline) {
            (device.findObject(By.text(text)) ?: device.findObject(By.textContains(text)))?.let { return it }
            val width = device.displayWidth
            val height = device.displayHeight
            // Scroll down; every 12 swipes scroll back up in case we
            // overshot past the target to the bottom of the screen.
            val down = (swipes % 16) < 12
            device.swipe(
                width / 2,
                (height * if (down) 0.75 else 0.35).toInt(),
                width / 2,
                (height * if (down) 0.45 else 0.7).toInt(),
                20,
            )
            swipes++
            device.waitForIdle(1_000)
            Thread.sleep(300)
        }
        return device.findObject(By.text(text)) ?: device.findObject(By.textContains(text))
    }

    /** Accept notification-permission and VPN-consent dialogs if shown. */
    private fun acceptSystemDialogs() {
        val acceptTexts = listOf("OK", "Allow", "موافق", "سماح", "Allow only while using the app")
        val deadline = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < deadline) {
            if (FilterStats.state.value.running) return
            var clicked = false
            for (text in acceptTexts) {
                val button: UiObject2? = device.findObject(By.text(text))
                    ?: device.findObject(By.textContains(text))
                try {
                    if (button != null && button.isClickable) {
                        button.click()
                        clicked = true
                        device.waitForIdle(2_000)
                        break
                    }
                } catch (e: StaleObjectException) {
                    // Dialog recomposed between find and click; re-find.
                }
            }
            if (!clicked) Thread.sleep(500)
        }
    }

    private fun waitForText(text: String, timeoutMs: Long): UiObject2? =
        device.wait(Until.findObject(By.text(text)), timeoutMs)
            ?: device.wait(Until.findObject(By.desc(text)), 1_000)

    /**
     * Click by text, re-finding on StaleObjectException: Compose
     * recomposition (seen on the API 36 ATD image) can invalidate a
     * UiObject2 between find and click.
     */
    private fun clickText(text: String, timeoutMs: Long) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val button = device.findObject(By.text(text)) ?: device.findObject(By.textContains(text))
                ?: device.findObject(By.desc(text))
            if (button != null) {
                try {
                    button.click()
                    return
                } catch (e: StaleObjectException) {
                    // Re-find and retry.
                }
            }
            Thread.sleep(250)
        }
        throw AssertionError("Button ($text) not clickable within ${timeoutMs}ms")
    }

    private fun poll(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(250)
        }
        return condition()
    }

    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        if (!poll(timeoutMs, condition)) {
            throw AssertionError(
                "Timed out waiting for $what; stats=${FilterStats.state.value}",
            )
        }
    }
}
