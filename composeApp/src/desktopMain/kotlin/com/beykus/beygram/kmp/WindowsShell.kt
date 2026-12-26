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
    fun decorate(frame:JFrame, light:Boolean=false) {
        javaClass.getResourceAsStream("/branding/beygram.png")?.use { frame.iconImage=ImageIO.read(it) }
        if(isWindows) EventQueue.invokeLater {
            // Unsupported Windows builds or headless tests simply retain the native frame.
            if(frame.isDisplayable) {
                frame.jMenuBar = null
                // DWMWA_USE_IMMERSIVE_DARK_MODE (20): 0 = light title bar, 1 = dark title bar.
                runCatching { Native.load("dwmapi",DwmApi::class.java)
                    .DwmSetWindowAttribute(Native.getWindowPointer(frame),20,IntByReference(if(light) 0 else 1),4) }
            }
        }
    }
    fun checkForUpdates(frame: JFrame, scope: CoroutineScope, quit: () -> Unit) {
        if (!isWindows) return
        scope.launch {
            try {
                val r = withContext(Dispatchers.IO) { ReleaseCatalog.latest() }
                val current = System.getProperty("jpackage.app-version")
                val note = when {
                    r == null -> "Стабильные выпуски ещё не опубликованы."
                    current.isNullOrBlank() -> "Эта отладочная сборка не может заменить портативную установку."
                    !ReleaseCatalog.newer(r.tag, current) -> "Для этой сборки нет более нового стабильного выпуска."
                    WINDOWS_RELEASE_KEY_SPKI.isEmpty() -> "Доступна версия " + r.tag + ", но в сборке нет доверенного ключа выпусков Windows. Ничего не загружено."
                    r.zip == null || r.manifest == null || r.signature == null -> "Для версии " + r.tag + " нет полного подписанного портативного обновления."
                    else -> null
                }
                if (note != null) JOptionPane.showMessageDialog(frame, note, "Обновления BeyGram", JOptionPane.INFORMATION_MESSAGE)
                else if (r != null && JOptionPane.showConfirmDialog(
                        frame,
                        "Скачать " + r.tag + ", проверить подпись и перезапустить BeyGram? Предыдущий образ сохранится для отката.",
                        "Обновления BeyGram",
                        JOptionPane.YES_NO_OPTION,
                    ) == JOptionPane.YES_OPTION
                ) {
                    var handoff: PortableUpdates.Handoff? = null
                    try {
                        withContext(Dispatchers.IO) { handoff = PortableUpdates.prepareHandoff(PortableUpdates.stage(r)) }
                        currentCoroutineContext().ensureActive()
                        check(frame.isDisplayable) { "Обновление отменено." }
                        checkNotNull(handoff).acceptAndQuit(quit)
                    } finally {
                        handoff?.close()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                JOptionPane.showMessageDialog(frame, e.localizedMessage?.take(180) ?: "Не удалось проверить обновления.", "Обновления BeyGram", JOptionPane.WARNING_MESSAGE)
            }
        }
    }
}
