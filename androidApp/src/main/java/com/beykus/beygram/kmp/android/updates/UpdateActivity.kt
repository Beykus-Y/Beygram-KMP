package com.beykus.beygram.kmp.android.updates

import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.*
import androidx.core.content.FileProvider
import com.beykus.beygram.update.ReleaseCatalog
import kotlinx.coroutines.*
import java.io.File

/** A launcher shortcut opens this screen; opening it never queries, downloads or installs anything. */
class UpdateActivity : Activity() {
    private val ui = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var message: TextView
    private lateinit var action: Button
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        title = getString(com.beykus.beygram.kmp.android.R.string.check_updates)
        val column = LinearLayout(this).also {
            it.orientation = LinearLayout.VERTICAL
            val p=(24*resources.displayMetrics.density).toInt(); it.setPadding(p,p,p,p)
        }
        message=TextView(this); action=Button(this)
        column.addView(message); column.addView(action, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setContentView(ScrollView(this).also { it.addView(column) })
        ready("Checks the official BeyGram-KMP stable release. Your Telegram data stays on this device.")
    }
    private fun show(note:String, label:String, callback:()->Unit) {
        message.text=note; action.text=label; action.isEnabled=true; action.setOnClickListener { callback() }
    }
    private fun ready(note:String) = show(note,"Check for updates",::checkRelease)
    private fun task(note:String, block:suspend ()->Unit) {
        action.isEnabled=false; message.text=note
        ui.launch {
            try { block() } catch (e:CancellationException) { throw e }
            catch (e:Exception) { ready(e.localizedMessage?.take(160) ?: "Update unavailable.") }
        }
    }
    private fun checkRelease() = task("Checking GitHub Releases…") {
        val r=withContext(Dispatchers.IO) { ReleaseCatalog.latest() }
        val me=installed()
        when {
            r==null -> ready("No stable release has been published.")
            !ReleaseCatalog.newer(r.tag,me.versionName?.substringBefore('-')) -> ready("No newer stable version.")
            (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)!=0 -> ready("Development build: automatic APK replacement is disabled.")
            Build.VERSION.SDK_INT<28 -> ready("Verified in-app APK updates require Android 9 or later.")
            r.apk==null -> ready("This release has no approved Android APK.")
            else -> show("Version "+r.tag+" available. The package and installed signing identity will be checked.",
                "Download APK ("+((r.apk.size+1048575)/1048576)+" MiB)") { download(r) }
        }
    }
    private fun download(r:ReleaseCatalog.Release) = task("Downloading and verifying…") {
        val file=withContext(Dispatchers.IO) {
            val folder=File(cacheDir,"verified-updates"); check(folder.mkdirs()||folder.isDirectory)
            // Only our private, expired, self-named downloads are pruned. Never touch application data.
            folder.listFiles()?.filter { it.name.matches(Regex("release-[0-9]+\\.apk")) &&
                System.currentTimeMillis()-it.lastModified()>24L*60*60*1000 }?.forEach { it.delete() }
            val apk=File.createTempFile("release-",".apk",folder)
            try {
                apk.outputStream().use { ReleaseCatalog.download(r.apk,it) }
                verify(apk,r); apk
            } catch (e:Throwable) { apk.delete(); throw e }
        }
        offerInstall(r,file)
    }
    @Suppress("DEPRECATION")
    private fun installed():PackageInfo = packageManager.getPackageInfo(packageName, if (Build.VERSION.SDK_INT>=28)
        PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)

    @android.annotation.TargetApi(28)
    private fun verify(apk:File,r:ReleaseCatalog.Release) {
        check(Build.VERSION.SDK_INT>=28 && (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)==0)
        val candidate=packageManager.getPackageArchiveInfo(apk.absolutePath,PackageManager.GET_SIGNING_CERTIFICATES)
            ?: error("Invalid APK.")
        val me=installed()
        check(candidate.packageName==packageName && candidate.versionName==r.tag.removePrefix("v") &&
            candidate.longVersionCode>me.longVersionCode) { "APK package or version does not match the release." }
        check(candidate.applicationInfo?.let { (it.flags and ApplicationInfo.FLAG_DEBUGGABLE)==0 }==true) { "Debug APK refused." }
        val current=me.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        check(current.isNotEmpty() && candidate.signingInfo?.apkContentsSigners?.toSet()==current) {
            "Signing identity differs from the installed app. Nothing will be installed; do not uninstall."
        }
    }
    private fun offerInstall(r:ReleaseCatalog.Release,apk:File) {
        show("Verified "+r.tag+". Android will ask for your confirmation.", "Open system installer") {
            try {
                if (Build.VERSION.SDK_INT<28) return@show
                if (!packageManager.canRequestPackageInstalls()) {
                    show("Allow this app as an installation source in Android Settings, then return here.",
                        "Open Android Settings") {
                        offerInstall(r,apk)
                        startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+packageName)))
                    }
                } else {
                    verify(apk,r)
                    val content=FileProvider.getUriForFile(this,packageName+".updates.files",apk)
                    val install=Intent(Intent.ACTION_INSTALL_PACKAGE).setData(content).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    val handler=packageManager.resolveActivity(install,PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY)
                        ?: error("System package installer unavailable.")
                    install.setClassName(handler.activityInfo.packageName,handler.activityInfo.name)
                    startActivity(install)
                }
            } catch (e:Exception) { ready(e.localizedMessage?.take(160) ?: "Unable to open installer.") }
        }
    }
    override fun onDestroy() { ui.cancel(); super.onDestroy() }
}
