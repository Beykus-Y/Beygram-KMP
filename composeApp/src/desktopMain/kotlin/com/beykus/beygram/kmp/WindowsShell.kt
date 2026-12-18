package com.beykus.beygram.kmp

import com.beykus.beygram.update.ReleaseCatalog
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import java.awt.EventQueue
import javax.imageio.ImageIO
import javax.swing.*
import kotlinx.coroutines.*

internal interface DwmApi : StdCallLibrary {
    fun DwmSetWindowAttribute(hwnd:Pointer,attribute:Int,value:IntByReference,bytes:Int):Int
}
internal object WindowsShell {
    private val isWindows get()=System.getProperty("os.name").startsWith("Windows",true)
    fun decorate(frame:JFrame) {
        javaClass.getResourceAsStream("/branding/beygram.png")?.use { frame.iconImage=ImageIO.read(it) }
        if(isWindows) EventQueue.invokeLater {
            // Unsupported Windows builds or headless tests simply retain the native frame.
            if(frame.isDisplayable) runCatching { Native.load("dwmapi",DwmApi::class.java)
                .DwmSetWindowAttribute(Native.getWindowPointer(frame),20,IntByReference(1),4) }
        }
    }
    fun addUpdateMenu(frame:JFrame,scope:CoroutineScope,quit:()->Unit):()->Unit {
        if(!isWindows) return {}
        val original=frame.jMenuBar
        val bar=original ?: JMenuBar(); val menu=JMenu("BeyGram")
        val item=JMenuItem("Check for updates…"); menu.add(item); bar.add(menu); frame.jMenuBar=bar; frame.revalidate()
        item.addActionListener {
            if(item.isEnabled) {
                item.isEnabled=false
                scope.launch {
                    try {
                        val r=withContext(Dispatchers.IO) { ReleaseCatalog.latest() }
                        val current=System.getProperty("jpackage.app-version")
                        val note=when {
                            r==null -> "No stable release has been published."
                            current.isNullOrBlank() -> "This development launcher cannot replace a portable installation."
                            !ReleaseCatalog.newer(r.tag,current) -> "There is no newer stable release for this build."
                            WINDOWS_RELEASE_KEY_SPKI.isEmpty() -> "Version "+r.tag+" is available, but this build has no trusted Windows release key. Nothing was downloaded."
                            r.zip==null || r.manifest==null || r.signature==null -> "Version "+r.tag+" has no complete signed portable update."
                            else -> null
                        }
                        if(note!=null) JOptionPane.showMessageDialog(frame,note,"BeyGram updates",JOptionPane.INFORMATION_MESSAGE)
                        else if(r!=null && JOptionPane.showConfirmDialog(frame,
                            "Download "+r.tag+", verify its signature and restart BeyGram? The previous image is retained for rollback.",
                            "BeyGram updates",JOptionPane.YES_NO_OPTION)==JOptionPane.YES_OPTION) {
                            var handoff:PortableUpdates.Handoff?=null
                            try {
                                withContext(Dispatchers.IO) { handoff=PortableUpdates.prepareHandoff(PortableUpdates.stage(r)) }
                                currentCoroutineContext().ensureActive()
                                check(frame.isDisplayable) { "Update canceled." }
                                checkNotNull(handoff).acceptAndQuit(quit)
                            } finally { handoff?.close() }
                        }
                    } catch(e:CancellationException) { throw e }
                    catch(e:Exception) {
                        JOptionPane.showMessageDialog(frame,e.localizedMessage?.take(180) ?: "Update check failed.","BeyGram updates",JOptionPane.WARNING_MESSAGE)
                    } finally { item.isEnabled=true }
                }
            }
        }
        return { bar.remove(menu); frame.jMenuBar=original; frame.revalidate() }
    }
}
