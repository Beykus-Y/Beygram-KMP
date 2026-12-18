package com.beykus.beygram.kmp

import com.beykus.beygram.update.ReleaseCatalog
import org.apache.commons.compress.archivers.zip.ZipFile
import java.nio.file.*
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.io.ByteArrayOutputStream
import java.security.*
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale
import java.util.HexFormat

/** This is a *public* trust anchor; supply only via separately reviewed source, never a feed or runtime override. */
internal const val WINDOWS_RELEASE_KEY_SPKI = ""
internal object PortableUpdates {
    private const val ZIP_BUDGET=2L*1024*1024*1024
    private val filename=Regex("[A-Za-z0-9_@().+ ,$~-]{1,120}")
    private const val NOTICE="LICENSE-concentus-1.0.2.txt"
    // The ASCII whitelist also excludes the documented superscript 1, 2 and 3 device aliases.
    private val reserved=Regex("(?i)CON|PRN|AUX|NUL|CLOCK\\$|CONIN\\$|CONOUT\\$|COM[0-9]+|LPT[0-9]+")
    fun allowedComponent(part:String):Boolean = filename.matches(part) && part!="." && part!=".." &&
        !part.startsWith(" ") && !part.endsWith(" ") && !part.endsWith(".") &&
        !reserved.matches(part.substringBefore('.').trimEnd(' ','.'))
    fun manifestHash(tag:String,size:Long,manifest:ByteArray,sig:ByteArray,publicKey:PublicKey):String {
        require(manifest.size in 1..1024 && sig.size==64)
        val verifier=Signature.getInstance("Ed25519"); verifier.initVerify(publicKey); verifier.update(manifest)
        check(verifier.verify(sig)) { "Untrusted Windows release signature." }
        val payload=manifest.toString(Charsets.US_ASCII)
        val header="BeyGram-KMP update v1\nrepository=Beykus-Y/Beygram-KMP\nrelease="+tag+
            "\nasset="+ReleaseCatalog.ZIP+"\nsize="+size+"\nsha256="
        check(payload.startsWith(header))
        val digest=payload.removePrefix(header).removeSuffix("\n")
        check(digest.matches(Regex("[0-9a-f]{64}")) && payload==header+digest+"\n")
        return digest
    }
    fun fileHash(path:Path):String {
        val digest=MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path,NOFOLLOW_LINKS).use { input ->
            val b=ByteArray(65536); while(true) { val n=input.read(b); if(n<0) break; digest.update(b,0,n) }
        }
        return HexFormat.of().formatHex(digest.digest())
    }
    private fun plainDir(p:Path):Boolean {
        val a=Files.readAttributes(p,BasicFileAttributes::class.java,NOFOLLOW_LINKS)
        return a.isDirectory && !a.isSymbolicLink && !a.isOther
    }
    /** Existing ancestors are resolved through junctions/symlinks even when the session itself is still empty. */
    private fun canonicalWithMissingTail(path:Path):Path {
        val full=path.toAbsolutePath().normalize()
        var existing=full
        while(Files.notExists(existing,NOFOLLOW_LINKS)) existing=requireNotNull(existing.parent)
        // Permission failures, dangling links and indeterminate roots must abort rather than assume safety.
        return existing.toRealPath().resolve(existing.relativize(full)).normalize()
    }
    fun requireDisjointSessions(install:Path,home:Path,roaming:Path) {
        require(install.isAbsolute && home.isAbsolute && roaming.isAbsolute)
        fun representations(p:Path)=setOf(p.toAbsolutePath().normalize(),canonicalWithMissingTail(p))
        val roots=representations(install)
        val sessions=listOf(home.resolve(".beygram-kmp/tdlib"),roaming.resolve("BeyGram-KMP/tdlib"))
        check(sessions.flatMap(::representations).none { s -> roots.any { r -> r.startsWith(s)||s.startsWith(r) } }) {
            "The application image overlaps a current or legacy Telegram session path. No replacement is allowed."
        }
    }
    /** Refuse FAT/exFAT, public-writable paths or unverified DACLs. Do not repair ACLs or ask for elevation. */
    fun requirePrivateWindowsLocation(root:Path,txn:Path?=null) {
        val ps=Path.of(requireNotNull(System.getenv("SystemRoot")),"System32","WindowsPowerShell","v1.0","powershell.exe")
        require(Files.isRegularFile(ps,NOFOLLOW_LINKS))
        val bundled=requireNotNull(javaClass.getResourceAsStream("/updates/check-update-acl.ps1")).use { it.readNBytes(16_385) }
        check(bundled.size in 1..16_384)
        val command=Base64.getEncoder().encodeToString(bundled.toString(Charsets.UTF_8).toByteArray(Charsets.UTF_16LE))
        val start=ProcessBuilder(ps.toString(),"-NoProfile","-NonInteractive","-EncodedCommand",command)
        start.directory(ps.parent.toFile()); start.redirectErrorStream(true)
        start.environment()["BG_OTA_ACL_IMAGE"]=root.toString()
        start.environment()["BG_OTA_ACL_PARENT"]=root.parent.toString()
        if(txn==null) start.environment().remove("BG_OTA_ACL_TXN") else start.environment()["BG_OTA_ACL_TXN"]=txn.toString()
        val process=start.start()
        try {
            val finished=process.waitFor(15,java.util.concurrent.TimeUnit.SECONDS)
            val result=if(finished) process.inputStream.bufferedReader().use { it.readText().trim() } else "timeout"
            check(finished && process.exitValue()==0 && result=="BeyGram-private-update-path-ok") {
                val reason=result.takeIf { it.matches(Regex("deny-(parent|image|ancestor|transaction|path)-(owner|shared-write|no-acl|redirected|unavailable)|timeout")) } ?: "unavailable"
                "Private Windows update location could not be verified ("+reason+"). Use a manual update."
            }
        } finally { if(process.isAlive) process.destroyForcibly() }
    }
    private fun installRoot():Path {
        check(System.getProperty("os.name").startsWith("Windows",true))
        val exe=Path.of(ProcessHandle.current().info().command().orElseThrow()).toAbsolutePath().normalize()
        check(exe.fileName.toString().equals("BeyGram-KMP.exe",true) && Files.isRegularFile(exe,NOFOLLOW_LINKS)) { "Not running the packaged Windows launcher." }
        val root=exe.parent
        check(root.fileName.toString().equals("BeyGram-KMP",true) && root.parent?.parent!=null && !root.toString().startsWith("\\\\"))
        requireDisjointSessions(root,Path.of(System.getProperty("user.home")),Path.of(requireNotNull(System.getenv("APPDATA"))))
        var path:Path?=root; while(path!=null) { check(plainDir(path)) { "A portable directory is redirected." }; path=path.parent }
        val protected=listOf("WINDIR","ProgramFiles","ProgramFiles(x86)","ProgramData","APPDATA","LOCALAPPDATA","TEMP")
            .mapNotNull { System.getenv(it)?.takeIf(String::isNotBlank)?.let(Path::of)?.toAbsolutePath()?.normalize() }
        check(protected.none { root.startsWith(it) } && Files.isWritable(root.parent)) { "Move the complete portable app to a writable personal folder first." }
        requirePrivateWindowsLocation(root)
        check(plainDir(root.resolve("app")) && plainDir(root.resolve("runtime")))
        check(Files.newDirectoryStream(root).use { entries -> entries.all { it.fileName.toString().lowercase(Locale.ROOT) in setOf("app","runtime","beygram-kmp.exe") || (it.fileName.toString()==NOTICE && Files.isRegularFile(it,NOFOLLOW_LINKS)) } }) {
            "Unmanaged files are present in the app folder. Use a manual update; nothing was changed."
        }
        return root
    }
    /** Authenticated ZIP only. We always create normal files in a fresh sibling staging tree. */
    fun extractAndIndex(zip:Path,target:Path,index:Path) {
        Files.createDirectory(target)
        val names=mutableSetOf<String>(); var total=0L; var count=0
        val rows=mutableListOf<String>()
        ZipFile.builder().setPath(zip).get().use { archive ->
            val entries=archive.entries
            while(entries.hasMoreElements()) {
                val e=entries.nextElement(); check(++count<=8192)
                val raw=e.name.removeSuffix("/")
                if(raw=="BeyGram-KMP" && e.isDirectory) continue
                require(raw.startsWith("BeyGram-KMP/") && !e.isUnixSymlink && (e.externalAttributes and 0x400L)==0L)
                val mode=e.unixMode and 0xF000
                require(mode==0 || mode==(if(e.isDirectory) 0x4000 else 0x8000))
                val relative=raw.removePrefix("BeyGram-KMP/")
                val pieces=relative.split('/')
                require(relative.length<=220 && pieces.all(::allowedComponent))
                require(names.add(relative.lowercase(Locale.ROOT)))
                require(pieces.first() in setOf("app","runtime") || (pieces.size==1 && !e.isDirectory &&
                    (relative=="BeyGram-KMP.exe" || (relative==NOTICE && e.size in 1..65536))))
                val p=target.resolve(relative).normalize(); require(p.startsWith(target))
                if(e.isDirectory) { Files.createDirectories(p); continue }
                require(archive.canReadEntryData(e) && e.size in 0..(512L*1024*1024) && e.size<=ZIP_BUDGET-total)
                Files.createDirectories(p.parent)
                val md=MessageDigest.getInstance("SHA-256")
                Files.newOutputStream(p,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,NOFOLLOW_LINKS).use { out ->
                    archive.getInputStream(e).use { input ->
                        val b=ByteArray(65536); var seen=0L
                        while(true) { val n=input.read(b); if(n<0) break; seen+=n; require(seen<=e.size)
                            out.write(b,0,n); md.update(b,0,n) }
                        require(seen==e.size); total+=seen
                    }
                }
                rows+=HexFormat.of().formatHex(md.digest())+"\t"+relative+"\n"
            }
        }
        require(Files.isRegularFile(target.resolve("BeyGram-KMP.exe"),NOFOLLOW_LINKS) &&
            Files.isRegularFile(target.resolve("app/BeyGram-KMP.cfg"),NOFOLLOW_LINKS) &&
            Files.isRegularFile(target.resolve("runtime/bin/server/jvm.dll"),NOFOLLOW_LINKS))
        if(names.any { it.startsWith("app/") && it.substringAfterLast('/').matches(Regex("concentus-1[.]0[.]2.*[.]jar")) })
            require(Files.isRegularFile(target.resolve(NOTICE),NOFOLLOW_LINKS)) { "Decoder redistribution notice is missing." }
        Files.writeString(index,rows.sorted().joinToString(""),StandardOpenOption.CREATE_NEW)
    }
    data class Staged(val root:Path,val transaction:Path,val indexHash:String,val expectedVersion:String)
    fun stage(release:ReleaseCatalog.Release):Staged {
        check(WINDOWS_RELEASE_KEY_SPKI.isNotBlank()) { "Windows release trust is not configured in this build." }
        check(ReleaseCatalog.newer(release.tag,System.getProperty("jpackage.app-version"))) { "Release must be newer than the running launcher." }
        val root=installRoot()
        fun bytes(asset:ReleaseCatalog.Asset?)=ByteArrayOutputStream().also { ReleaseCatalog.download(requireNotNull(asset),it) }.toByteArray()
        val zip=requireNotNull(release.zip)
        val key=KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(WINDOWS_RELEASE_KEY_SPKI)))
        val hash=manifestHash(release.tag,zip.size,bytes(release.manifest),bytes(release.signature),key)
        val txn=Files.createTempDirectory(root.parent,".beygram-update-")
        try {
            requirePrivateWindowsLocation(root,txn)
            val payload=txn.resolve("payload.zip")
            Files.newOutputStream(payload,StandardOpenOption.CREATE_NEW).use { ReleaseCatalog.download(zip,it) }
            check(fileHash(payload)==hash) { "Portable ZIP does not match the signed release manifest." }
            val index=txn.resolve("files.tsv")
            extractAndIndex(payload,txn.resolve("staged"),index)
            val indexHash=fileHash(index)
            requireNotNull(javaClass.getResourceAsStream("/updates/apply-portable.ps1")).use { Files.copy(it,txn.resolve("apply-portable.ps1")) }
            Files.delete(payload)
            return Staged(root,txn,indexHash,release.tag.removePrefix("v"))
        } catch(t:Throwable) {
            // No installed directory is under this fresh transaction before handoff.
            Files.walk(txn).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } } }
            throw t
        }
    }
    class Handoff internal constructor(private val s:Staged,private val helper:Process):AutoCloseable {
        private var committed=false
        /** Run on the UI thread after readiness and a final active-window check. */
        fun acceptAndQuit(quit:()->Unit) {
            check(helper.isAlive && !Files.exists(s.transaction.resolve("cancel"),NOFOLLOW_LINKS))
            val pending=s.transaction.resolve("go.pending")
            Files.writeString(pending,s.indexHash,StandardOpenOption.CREATE_NEW)
            Files.move(pending,s.transaction.resolve("go"),StandardCopyOption.ATOMIC_MOVE)
            quit()
            committed=true
        }
        override fun close() {
            if(committed) return
            // Positive GO is mandatory on the helper side. A canceled or interrupted starter cannot later replace anything.
            runCatching { Files.createFile(s.transaction.resolve("cancel")) }
            if(helper.isAlive) {
                helper.destroy()
                if(runCatching { helper.waitFor(1200,java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrDefault(false).not())
                    helper.destroyForcibly()
            }
        }
    }
    fun prepareHandoff(s:Staged):Handoff {
        check(installRoot()==s.root && s.transaction.parent==s.root.parent)
        requirePrivateWindowsLocation(s.root,s.transaction)
        val ps=Path.of(requireNotNull(System.getenv("SystemRoot")),"System32","WindowsPowerShell","v1.0","powershell.exe")
        require(Files.isRegularFile(ps,NOFOLLOW_LINKS))
        // Built-in, locally shipped helper, no downloaded code, elevation, execution-policy override or shell interpolation.
        val helper=ProcessBuilder(ps.toString(),"-NoProfile","-NonInteractive","-File",s.transaction.resolve("apply-portable.ps1").toString(),
            "-OwnerPid",ProcessHandle.current().pid().toString(),"-IndexHash",s.indexHash,"-ExpectedVersion",s.expectedVersion).directory(s.transaction.toFile())
            .redirectErrorStream(true).redirectOutput(s.transaction.resolve("status.log").toFile()).start()
        val pending=Handoff(s,helper)
        try {
            val until=System.nanoTime()+15_000_000_000L
            while (!Files.isRegularFile(s.transaction.resolve("ready"),NOFOLLOW_LINKS)) {
                check(helper.isAlive && System.nanoTime()<until) { "Update helper did not start. No application files were replaced." }
                Thread.sleep(100)
            }
            return pending
        } catch(t:Throwable) { pending.close(); throw t }
    }
}
