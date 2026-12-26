package com.beykus.beygram.kmp.ui.m37proof

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.beykus.beygram.kmp.ui.stickers.drawTgsFrame as drawAfter
import com.beykus.beygram.kmp.ui.stickers.parseTgsLottie as parseAfter
import com.beykus.beygram.kmp.ui.stickers.m37before.drawTgsFrame as drawBefore
import com.beykus.beygram.kmp.ui.stickers.m37before.parseTgsLottie as parseBefore
import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Test

/**
 * This file is compiled only by scripts/measure-m37.sh. Before-engine source is retrieved
 * from the exact baseline, with only its package name changed, in an isolated worktree.
 */
class TgsAllocationProofTest {
    @OptIn(InternalComposeUiApi::class)
    @Test(timeout = 180_000L)
    fun sameSkiaSceneBeforeAndAfter() {
        // A standalone JVM test has no Compose scene to register the platform graphics
        // backend. Use the same real Skiko registration as Compose's own primitive tests.
        registerSkikoComposeImplementation()
        val scene = sceneJson()
        val before = assertNotNull(parseBefore(scene))
        val after = assertNotNull(parseAfter(scene))
        val bitmap = ImageBitmap(192,192)
        val canvas = Canvas(bitmap)
        val scope = CanvasDrawScope()
        val density = Density(1f)
        val size = Size(192f,192f)
        val backdrop = Color.Black
        val renderA: (Int) -> Unit = { frame ->
            scope.draw(density,LayoutDirection.Ltr,canvas,size) {
                drawRect(backdrop)
                drawBefore(before,frame.toFloat())
            }
        }
        val renderB: (Int) -> Unit = { frame ->
            scope.draw(density,LayoutDirection.Ltr,canvas,size) {
                drawRect(backdrop)
                drawAfter(after,frame.toFloat())
            }
        }

        // Test actual raster pixels before measuring; no empty-frame comparison.
        val hashes = mutableSetOf<Int>()
        for (frame in listOf(0,7,23,41,59)) {
            val a = IntArray(192*192)
            val b = IntArray(192*192)
            renderA(frame)
            bitmap.readPixels(a)
            renderB(frame)
            bitmap.readPixels(b)
            assertTrue(a.any { it != 0xff000000.toInt() }, "Synthetic scene did not render")
            assertTrue(a.contentEquals(b), "Before/after pixel mismatch at frame " + frame)
            hashes.add(a.contentHashCode())
            println("M37_PIXEL frame=" + frame + " hash=" + a.contentHashCode())
        }
        assertTrue(hashes.size > 1, "The fixture must visibly animate")

        val bean = ManagementFactory.getThreadMXBean() as? ThreadMXBean
            ?: error("HotSpot ThreadMXBean allocation accounting required")
        check(bean.isThreadAllocatedMemorySupported) { "JVM thread allocation accounting unsupported" }
        if (!bean.isThreadAllocatedMemoryEnabled) bean.isThreadAllocatedMemoryEnabled = true
        val thread = Thread.currentThread().id
        // Warm both independent renderers and native raster paths on the SAME thread/JVM.
        repeat(480) { frame -> renderA(frame % 60); renderB(frame % 60) }
        println("M37_RUNTIME java=" + System.getProperty("java.runtime.version") +
            " vm=" + System.getProperty("java.vm.name") + " arch=" + System.getProperty("os.arch"))

        val frames = 180
        repeat(5) { block ->
            for ((slot, label) in listOf("A","B","B","A").withIndex()) {
                val render = if (label == "A") renderA else renderB
                val allocatedStart = bean.getThreadAllocatedBytes(thread)
                val nanosStart = System.nanoTime()
                repeat(frames) { render(it % 60) }
                val elapsed = System.nanoTime() - nanosStart
                val allocated = bean.getThreadAllocatedBytes(thread) - allocatedStart
                assertTrue(allocatedStart >= 0L && allocated > 0L && elapsed > 0L,
                    "No valid allocation/time measurement")
                println("M37_BATCH " + label + " " + block + " " + slot + " " +
                    frames + " " + allocated + " " + elapsed)
            }
        }
    }

    /** Original geometric fixture: parent chains, repeated precompositions, real moving rectangles. */
    private fun sceneJson(): String {
        val childShapes = (0 until 8).joinToString(",") { n ->
            val x = 12 + (n % 4) * 14
            val y = 16 + (n / 4) * 20
            val color = if (n % 2 == 0) "[0.8,0.2,0.1,1]" else "[0.1,0.5,0.9,1]"
            """{"ty":4,"ind":${n+10},"parent":2,"ip":0,"op":60,"shapes":[
              {"ty":"rc","p":{"a":0,"k":[$x,$y]},"s":{"a":0,"k":[10,12]},"r":{"a":0,"k":2}},
              {"ty":"fl","c":{"a":0,"k":$color},"o":{"a":0,"k":100}}
            ]}"""
        }
        val placements = (0 until 4).joinToString(",") { n ->
            val x = (n % 2) * 78
            val y = (n / 2) * 62
            """{"ty":0,"ind":${n+101},"parent":100,"refId":"tiles","ip":0,"op":60,
                "ks":{"p":{"a":0,"k":[$x,$y]}}}"""
        }
        return """{"w":192,"h":192,"fr":60,"ip":0,"op":60,
            "assets":[{"id":"tiles","layers":[{"ty":3,"ind":1,"ip":0,"op":60},
            {"ty":3,"ind":2,"parent":1,"ip":0,"op":60},$childShapes]}],
            "layers":[{"ty":3,"ind":100,"ip":0,"op":60,
            "ks":{"p":{"a":1,"k":[{"t":0,"s":[0,0],"e":[16,0]},{"t":60,"s":[16,0]}]}}},
            $placements]}"""
    }
}
