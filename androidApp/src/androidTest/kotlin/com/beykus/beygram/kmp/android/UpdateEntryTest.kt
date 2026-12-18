package com.beykus.beygram.kmp.android

import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Button
import android.view.View
import android.view.ViewGroup
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.core.content.FileProvider
import com.beykus.beygram.kmp.android.updates.UpdateActivity
import com.beykus.beygram.kmp.android.updates.AndroidApkTrust
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UpdateEntryTest {
    @Suppress("DEPRECATION")
    @Test fun launcherEntryAndSignerAreRealButDebugUpdatesAreNotInstallable() {
        val instrument=InstrumentationRegistry.getInstrumentation()
        val context=instrument.targetContext; val id=context.packageName
        val activity=instrument.startActivitySync(Intent(context,UpdateActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            instrument.waitForIdleSync()
            instrument.runOnMainSync {
                fun buttons(v:View):List<Button> = when(v) {
                    is Button -> listOf(v)
                    is ViewGroup -> (0 until v.childCount).flatMap { buttons(v.getChildAt(it)) }
                    else -> emptyList()
                }
                val b=buttons(activity.window.decorView).single()
                assertEquals("Check for updates",b.text.toString()); assertTrue(b.isEnabled)
            }
            val own=File(context.applicationInfo.sourceDir); val flags=PackageManager.GET_SIGNING_CERTIFICATES
            val installed=context.packageManager.getPackageInfo(id,flags)
            val archived=checkNotNull(context.packageManager.getPackageArchiveInfo(own.absolutePath,flags))
            assertEquals(id,archived.packageName)
            val signer=checkNotNull(installed.signingInfo).apkContentsSigners.toSet()
            assertTrue(signer.isNotEmpty()); assertEquals(signer,checkNotNull(archived.signingInfo).apkContentsSigners.toSet())
            // A real locally signed debug package may never be offered as a production update.
            try { AndroidApkTrust.verify(context,own,"v0.1.0"); fail("Debug accepted") }
            catch(e:IllegalStateException) { assertTrue(e.message!!.contains("non-debuggable")) }
            // Only the dedicated private cache path is exposable, never the application's TDLib folder.
            val safe=File(context.cacheDir,"verified-updates/fixture.apk")
            assertEquals(id+".updates.files",FileProvider.getUriForFile(context,id+".updates.files",safe).authority)
            try {
                FileProvider.getUriForFile(context,id+".updates.files",File(context.noBackupFilesDir,"tdlib-kmp"))
                fail("Session directory exposed to updater")
            } catch(_:IllegalArgumentException) { }
        } finally { instrument.runOnMainSync { activity.finish() } }
    }
}
