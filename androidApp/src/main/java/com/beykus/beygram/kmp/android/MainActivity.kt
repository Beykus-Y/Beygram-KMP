package com.beykus.beygram.kmp.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.beykus.beygram.kmp.App
import com.beykus.beygram.kmp.TdGateway
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val client = synchronized(MainActivity::class.java) {
            gateway ?: TdGateway(File(noBackupFilesDir, "tdlib-kmp").absolutePath).also { gateway = it }
        }
        setContent { App(client, rememberDocuments(this@MainActivity)) }
    }
    companion object { private var gateway: TdGateway? = null }
}
