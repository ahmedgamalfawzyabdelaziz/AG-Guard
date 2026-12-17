package io.github.ahmedgamalfawzyabdelaziz.agguard

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AgGuardRoot
import io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AppSettings

class MainActivity : ComponentActivity() {

    /**
     * Incremented on every onResume so the UI can refresh CA trust-store
     * status when returning from Android's certificate install / security
     * settings screens. Event-driven only — no polling.
     */
    private var resumeTick by mutableIntStateOf(0)

    override fun attachBaseContext(newBase: Context) {
        // Apply the in-app language (Arabic by default) to resources and
        // layout direction before anything inflates.
        super.attachBaseContext(AppSettings.wrapWithLocale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AgGuardRoot(
                resumeTick = resumeTick,
                onLanguageChanged = { recreate() },
            )
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick++
    }
}
