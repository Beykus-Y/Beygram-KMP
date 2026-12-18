package com.beykus.beygram.kmp.android

import android.graphics.Color
import android.os.Bundle
import android.os.Build
import android.view.View
import android.view.WindowInsetsController
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.beykus.beygram.kmp.App
import com.beykus.beygram.kmp.TdGateway
import com.beykus.beygram.kmp.ui.AppearanceStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var lightSystemBars: Boolean? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val client = synchronized(MainActivity::class.java) {
            gateway ?: TdGateway(File(noBackupFilesDir, "tdlib-kmp").absolutePath).also { created ->
                gateway = created
                val context = applicationContext
                CoroutineScope(Dispatchers.IO).launch { runCatching { restoreOwnedDocuments(context,created) } }
            }
        }
        val preferences = getSharedPreferences("beygram_kmp_appearance", MODE_PRIVATE)
        val appearance = object : AppearanceStore {
            override fun read(): String? = preferences.getString("workspace", null)
            override fun write(record: String) { preferences.edit().putString("workspace", record).apply() }
        }
        val systemBars: (Boolean) -> Unit = { light ->
            lightSystemBars = light
            setLightSystemBars(light)
        }
        setContent { App(client, rememberDocuments(this@MainActivity), appearance, systemBars) }
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) lightSystemBars?.let(::setLightSystemBars)
    }

    @Suppress("DEPRECATION")
    private fun setLightSystemBars(light: Boolean) {
        // The themed root paints an opaque surface behind the bars. Do not layer Android's default
        // contrast scrim over that surface in three-button navigation on edge-to-edge API levels.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.O..34) {
            window.navigationBarColor = if (light) Color.WHITE else Color.BLACK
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

    companion object { private var gateway: TdGateway? = null }
}
