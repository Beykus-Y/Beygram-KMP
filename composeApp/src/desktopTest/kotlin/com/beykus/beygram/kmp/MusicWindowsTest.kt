package com.beykus.beygram.kmp

import com.sun.jna.Pointer
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.*
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.*

class MusicWindowsTest {
    @Test fun fmp4HlsReachesDecodedPcmAndPausesOnWindows() {
        org.junit.Assume.assumeTrue(System.getenv("BEYGRAM_WINDOWS_HLS_PROOF")=="1")
        runBlocking {
            val root=File(checkNotNull(System.getenv("BEYGRAM_HLS_DIR"))).canonicalFile
            val served=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
            server.createContext("/") { ex ->
                val name=ex.requestURI.path.removePrefix("/")
                val file=File(root,name)
                if(name !in root.list().orEmpty() || !file.isFile) ex.sendResponseHeaders(404,-1)
                else {
                    ex.responseHeaders.set("Content-Type",if(name.endsWith(".m3u8")) "application/vnd.apple.mpegurl" else "audio/mp4")
                    val bytes=file.readBytes(); served += name
                    ex.sendResponseHeaders(200,bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
                }
                ex.close()
            }
            server.start()
            val frames=AtomicLong()
            val energy=AtomicLong()
            val tap=AudioTap { _, samples:Pointer,count,_ ->
                if(count>0) {
                    frames.addAndGet(count.toLong())
                    val block=samples.getShortArray(0,minOf(count*2,320))
                    energy.addAndGet(block.sumOf { kotlin.math.abs(it.toInt()).toLong() })
                }
            }
            val deck=checkNotNull(WindowsVlcDeck.open(tap)){"libVLC 3 is required on the Windows proof runner"}
            try {
                deck.load(MusicMedia.Stream("http://127.0.0.1:"+server.address.port+"/tone.m3u8",true))
                deck.resume()
                withTimeout(30000) { while(deck.snapshot().positionMs<900 || frames.get()<4410 || energy.get()==0L) delay(40) }
                deck.pause()
                withTimeout(4000) { while(deck.snapshot().playing) delay(30) }
                val before=deck.snapshot().positionMs;delay(650)
                assertTrue(kotlin.math.abs(deck.snapshot().positionMs-before)<150)
                deck.resume()
                withTimeout(6000) { while(deck.snapshot().positionMs<before+500) delay(40) }
                assertTrue("tone.m3u8" in served);assertTrue("init.mp4" in served);assertTrue(served.any { it.endsWith(".m4s") })
                println("Windows fMP4 AAC: non-zero decoded PCM; frames="+frames.get()+", abs-sample sum="+energy.get()+", paused at="+before)
            } finally { deck.clear();server.stop(0) }
        }
    }
}
