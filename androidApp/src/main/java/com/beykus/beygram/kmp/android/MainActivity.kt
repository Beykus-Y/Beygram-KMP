package com.beykus.beygram.kmp.android

import android.graphics.Color
import android.os.Bundle
import android.os.Build
import android.content.res.Configuration
import android.view.View
import android.view.WindowInsetsController
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.beykus.beygram.kmp.App
import com.beykus.beygram.kmp.AndroidAccountSession
import com.beykus.beygram.kmp.AndroidActivityLease
import com.beykus.beygram.kmp.AndroidAccountWorkspace
import com.beykus.beygram.kmp.AndroidAccountStartupError
import com.beykus.beygram.kmp.ui.AppearanceStore
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException

class MainActivity : ComponentActivity() {
    private var systemBarAppearance: Pair<Boolean, Int>? = null
    private var accountSession: AndroidAccountSession? = null
    private var accountActivityLease: AndroidActivityLease? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appContext = applicationContext
        val session = runCatching { AndroidAccountSession.forProcess(appContext) }.getOrNull()
        accountSession = session
        accountActivityLease = session?.attachActivity()
        val preferences = getSharedPreferences("beygram_kmp_appearance", MODE_PRIVATE)
        val appearance = object : AppearanceStore {
            override fun read(): String? = preferences.getString("workspace", null)
            override fun write(record: String) { preferences.edit().putString("workspace", record).apply() }
        }
        val systemBars: (Boolean, Int) -> Unit = { light, surface ->
            systemBarAppearance = light to surface
            setLightSystemBars(light, surface)
        }
        val initialLight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES
        setContent {
            var lightChrome by remember { mutableStateOf(initialLight) }
            // If registry/transport startup is uncertain, fail closed. Never fall
            // back to a second, legacy client or change its native database.
            if (session == null) {
                AndroidAccountStartupError(lightChrome)
            } else AndroidAccountWorkspace(session,lightChrome) { gateway, accountHome, prefs, persistPrefs ->
                LaunchedEffect(gateway,accountHome) {
                    try { restoreOwnedDocuments(appContext,gateway,accountHome) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* existing staged files remain intact */ }
                }
                App(
                    gateway = gateway,
                    documentChooser = rememberDocuments(appContext,accountHome),
                    appearanceStore = appearance,
                    onLightChrome = { light,surface -> lightChrome = light; systemBars(light,surface) },
                    persistedNotificationPreferences = prefs,
                    onPersistNotificationPreferences = persistPrefs,
                )
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Process-owned coordinator serializes the last finishing host's raw
        // native release; configuration changes deliberately retain the client.
        accountActivityLease?.let { lease -> accountSession?.detachActivity(lease,isFinishing && !isChangingConfigurations) }
        accountActivityLease = null
        accountSession = null
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) systemBarAppearance?.let { (light, surface) -> setLightSystemBars(light, surface) }
    }

    @Suppress("DEPRECATION")
    private fun setLightSystemBars(light: Boolean, surface: Int) {
        // The themed root paints an opaque surface behind the bars. Do not layer Android's default
        // contrast scrim over that surface in three-button navigation on edge-to-edge API levels.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        // For older SDKs the framework paints the inset itself, so align its paint and icon mode.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            window.statusBarColor = surface
            window.navigationBarColor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) surface else Color.BLACK
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (light) mask else 0, mask)
        } else {
            var mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) mask = mask or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            val decor = window.decorView
            decor.systemUiVisibility = (decor.systemUiVisibility and mask.inv()) or (if (light) mask else 0)
        }
    }

}
