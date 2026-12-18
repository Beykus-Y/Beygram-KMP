package com.beykus.beygram.kmp.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.beykus.beygram.kmp.App
import com.beykus.beygram.kmp.TdGateway
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val client = synchronized(MainActivity::class.java) {
            gateway ?: TdGateway(File(noBackupFilesDir, "tdlib-kmp").absolutePath).also { created ->
                gateway = created
                val context = applicationContext
                CoroutineScope(Dispatchers.IO).launch { runCatching { restoreOwnedDocuments(context,created) } }
            }
        }
        setContent { App(client, rememberDocuments(this@MainActivity)) }
    }
    companion object { private var gateway: TdGateway? = null }
}
