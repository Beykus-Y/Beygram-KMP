package com.beykus.beygram.kmp

import com.sun.jna.*
import java.io.File
import kotlinx.coroutines.*

/** Optional libVLC 3 ABI. Load only an existing 64-bit install in Program Files, never DLLs
 * from the working directory, shell, PATH or a downloaded codec. Nothing is redistributed. */
internal interface Vlc3 : Library {
    fun libvlc_get_version(): String
    fun libvlc_new(argc:Int, argv:Pointer?): Pointer?
    fun libvlc_release(instance:Pointer)
    fun libvlc_media_new_path(instance:Pointer, path:String):Pointer?
    fun libvlc_media_new_location(instance:Pointer, location:String):Pointer?
    fun libvlc_media_release(media:Pointer)
    fun libvlc_media_player_new_from_media(media:Pointer):Pointer?
    fun libvlc_media_player_release(player:Pointer)
    fun libvlc_media_player_play(player:Pointer):Int
    fun libvlc_media_player_set_pause(player:Pointer, pause:Int)
    fun libvlc_media_player_stop(player:Pointer)
    fun libvlc_media_player_get_state(player:Pointer):Int
    fun libvlc_media_player_get_time(player:Pointer):Long
    fun libvlc_media_player_get_length(player:Pointer):Long
    fun libvlc_audio_set_callbacks(player:Pointer,play:AudioTap,pause:Pointer?,resume:Pointer?,flush:Pointer?,drain:Pointer?,opaque:Pointer?)
    fun libvlc_audio_set_format(player:Pointer,format:String,rate:Int,channels:Int)
}
internal fun interface AudioTap : Callback { fun invoke(opaque:Pointer?, samples:Pointer, count:Int, pts:Long) }
internal class WindowsVlcDeck private constructor(private val vlc:Vlc3, private val tap:AudioTap?): MusicDeck {
    private val transportState=VlcTransportState()
    private var instance:Pointer?=null
    private var player:Pointer?=null
    private var generated:File?=null
    override val supportsCatalogStreams=true
    override suspend fun load(media:MusicMedia) {
        clear()
        var ownInst:Pointer?=null
        var ownPlayer:Pointer?=null
        var ownFile:File?=null
        try {
            val opts=StringArray(arrayOf("--ignore-config","--no-video","--quiet","--no-metadata-network-access"))
            val inst=checkNotNull(vlc.libvlc_new(4,opts)); ownInst=inst
            val source=when(media) {
                MusicMedia.Demo -> {
                    withContext(Dispatchers.IO) { ownFile=File.createTempFile("beygram-afterglow-", ".wav").also { it.writeBytes(afterglowWav()) } }
                    vlc.libvlc_media_new_path(inst,checkNotNull(ownFile).absolutePath)
                }
                is MusicMedia.Local -> vlc.libvlc_media_new_path(inst,media.ref)
                is MusicMedia.Stream -> vlc.libvlc_media_new_location(inst,media.url)
            } ?: error("Cannot open media")
            val handle=try { checkNotNull(vlc.libvlc_media_player_new_from_media(source)) } finally { vlc.libvlc_media_release(source) }
            ownPlayer=handle
            if(tap!=null) { vlc.libvlc_audio_set_callbacks(handle,tap,null,null,null,null,null); vlc.libvlc_audio_set_format(handle,"S16N",44100,2) }
            instance=inst; player=handle; generated=ownFile
            ownInst=null; ownPlayer=null; ownFile=null
        } finally {
            ownPlayer?.let(vlc::libvlc_media_player_release)
            ownInst?.let(vlc::libvlc_release)
            ownFile?.delete()
        }
    }
    override fun resume() {
        val p=checkNotNull(player); transportState.resume()
        when(vlc.libvlc_media_player_get_state(p)) {
            4 -> vlc.libvlc_media_player_set_pause(p,0)
            6 -> { vlc.libvlc_media_player_stop(p);check(vlc.libvlc_media_player_play(p)==0) }
            else -> check(vlc.libvlc_media_player_play(p)==0)
        }
    }
    override fun pause() { transportState.pause();player?.let { vlc.libvlc_media_player_set_pause(it,1) } }
    override fun snapshot():DeckState {
        val p=player?:return DeckState(0,0,false)
        val state=vlc.libvlc_media_player_get_state(p)
        check(state!=7) { "Media decoder failed" }
        return DeckState(vlc.libvlc_media_player_get_time(p).coerceAtLeast(0),vlc.libvlc_media_player_get_length(p).coerceAtLeast(0),state==3,transportState.waitingForNative(state))
    }
    override fun clear() {
        transportState.pause()
        player?.let { vlc.libvlc_media_player_stop(it);vlc.libvlc_media_player_release(it) }
        player=null; instance?.let(vlc::libvlc_release); instance=null
        generated?.delete(); generated=null
    }
    companion object {
        fun open(tap:AudioTap?=null):WindowsVlcDeck? {
            if(!Platform.isWindows()||!Platform.is64Bit()) return null
            val dir=File(System.getenv("ProgramW6432") ?: System.getenv("ProgramFiles") ?: return null,"VideoLAN/VLC")
            val dll=File(dir,"libvlc.dll")
            if(!dll.isFile) return null
            return try {
                val lib=Native.load(dll.absolutePath,Vlc3::class.java, mapOf(Library.OPTION_STRING_ENCODING to "UTF-8",
                    // Load dependencies from the DLL directory and Windows system locations only.
                    Library.OPTION_OPEN_FLAGS to 0x00000100.or(0x00000800))) as Vlc3
                if(lib.libvlc_get_version().startsWith("3.")) WindowsVlcDeck(lib,tap) else null
            } catch(_:LinkageError) { null } catch(_:RuntimeException) { null }
        }
    }
}

/** libVLC is asynchronous: the first native sample after unpause can still report Paused.
 * Continue sampling until the real Playing event or a timeout; never manufacture a position. */
internal class VlcTransportState(private val startGate:JvmStartGate=JvmStartGate(25_000_000_000L)) {
    private var wantsPlayback=false
    fun resume() { wantsPlayback=true;startGate.start() }
    fun pause() { wantsPlayback=false;startGate.reset() }
    fun waitingForNative(state:Int):Boolean = wantsPlayback && (startGate.waiting(state==3,false) || state==1 || state==2)
}
