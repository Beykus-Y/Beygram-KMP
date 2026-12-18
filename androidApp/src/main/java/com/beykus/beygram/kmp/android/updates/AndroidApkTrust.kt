package com.beykus.beygram.kmp.android.updates

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File

object AndroidApkTrust {
    @Suppress("DEPRECATION")
    fun verify(context:Context,apk:File,tag:String) {
        check(Build.VERSION.SDK_INT>=28 && (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)==0) {
            "Verified installation requires a non-debuggable Android 9+ build."
        }
        val pm=context.packageManager; val id=context.packageName
        val candidate=pm.getPackageArchiveInfo(apk.absolutePath,PackageManager.GET_SIGNING_CERTIFICATES)
            ?: error("Invalid APK.")
        val me=pm.getPackageInfo(id,PackageManager.GET_SIGNING_CERTIFICATES)
        check(candidate.packageName==id && candidate.versionName==tag.removePrefix("v") &&
            candidate.longVersionCode>me.longVersionCode) { "APK package or version does not match the release." }
        check(candidate.applicationInfo?.let { (it.flags and ApplicationInfo.FLAG_DEBUGGABLE)==0 }==true) { "Debug APK refused." }
        val current=me.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        check(current.isNotEmpty() && candidate.signingInfo?.apkContentsSigners?.toSet()==current) {
            "Signing identity differs from the installed app. Nothing will be installed; do not uninstall."
        }
    }
}
