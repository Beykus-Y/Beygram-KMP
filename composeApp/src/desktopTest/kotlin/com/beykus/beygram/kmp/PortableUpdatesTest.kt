package com.beykus.beygram.kmp

import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.*

class PortableUpdatesTest {
    @Test fun windowsAclAllowsPrivateAndRejectsSharedTransactionParent() {
        org.junit.Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows",true))
        val parent=Files.createTempDirectory(java.nio.file.Path.of(System.getProperty("user.home")),"beygram-private-ota-proof-")
        val root=parent.resolve("BeyGram-KMP"); val txn=parent.resolve(".beygram-update-1234")
        // Change only a new disposable test directory, never a user or system ACL.
        val command=checkNotNull(javaClass.getResourceAsStream("/updates/configure-disposable-acl.ps1")).bufferedReader().use { it.readText() }
        fun setFixtureAcl(shared:Boolean) {
            val encoded=java.util.Base64.getEncoder().encodeToString(command.toByteArray(Charsets.UTF_16LE))
            val p=ProcessBuilder(java.nio.file.Path.of(System.getenv("SystemRoot"),"System32","WindowsPowerShell","v1.0","powershell.exe").toString(),
                "-NoProfile","-NonInteractive","-EncodedCommand",encoded).redirectErrorStream(true)
            p.environment()["BG_OTA_TEST_PARENT"]=parent.toString(); p.environment()["BG_OTA_TEST_SHARED"]=if(shared) "yes" else "no"
            val child=p.start(); assertEquals(0,child.waitFor(),child.inputStream.bufferedReader().readText())
        }
        try {
            setFixtureAcl(false); Files.createDirectory(root); Files.createDirectory(txn)
            PortableUpdates.requirePrivateWindowsLocation(root,txn)
            setFixtureAcl(true); assertFails { PortableUpdates.requirePrivateWindowsLocation(root,txn) }
            setFixtureAcl(false)
        } finally { txn.toFile().delete(); root.toFile().delete(); parent.toFile().delete() }
    }
    @Test fun documentedWindowsComponentsAreClassifiedWithoutCreatingAnyDeviceOrPath() {
        listOf("app","commons-codec-1.19.0.jar","LICENSE-concentus-1.0.2.txt").forEach { assertTrue(PortableUpdates.allowedComponent(it)) }
        listOf("CON","PRN","AUX","NUL","CLOCK$","CONIN$","CONOUT$","com1","LPT9","LPT0",
            "CONOUT$.txt","NUL .txt","COM¹","LPT².log","LPT³").forEach { assertFalse(PortableUpdates.allowedComponent(it)) }
    }
    @Test fun signedManifestIsBoundToTheSpecificArtifactVersionAndLength() {
        val key=KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val hash="be".repeat(32)
        val manifest=("BeyGram-KMP update v1\nrepository=Beykus-Y/Beygram-KMP\nrelease=v1.2.0\n"+
            "asset=BeyGram-KMP-Windows-x64.zip\nsize=123\nsha256="+hash+"\n").toByteArray()
        val sig=Signature.getInstance("Ed25519").run { initSign(key.private); update(manifest); sign() }
        assertEquals(hash,PortableUpdates.manifestHash("v1.2.0",123,manifest,sig,key.public))
        assertFails { PortableUpdates.manifestHash("v1.2.1",123,manifest,sig,key.public) }
        val other=KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        assertFails { PortableUpdates.manifestHash("v1.2.0",123,manifest,sig,other.public) }
        assertTrue(WINDOWS_RELEASE_KEY_SPKI.isEmpty(),"Production must stay off until the owner designates a public trust anchor.")
    }
    @Test fun oldAndRoamingSessionMustStayOutsideThePortableTreeInEitherDirection() {
        val tmp=Files.createTempDirectory("bg-synthetic-session-boundaries")
        try {
            val install=Files.createDirectory(tmp.resolve("BeyGram-KMP")); val home=tmp.resolve("home"); val roaming=tmp.resolve("roaming")
            PortableUpdates.requireDisjointSessions(install,home,roaming)
            assertFails { PortableUpdates.requireDisjointSessions(install,install.resolve("app/profile"),roaming) }
            assertFails { PortableUpdates.requireDisjointSessions(install,home,install.resolve("runtime/roaming")) }
            assertFails { PortableUpdates.requireDisjointSessions(roaming.resolve("BeyGram-KMP/tdlib/image"),home,roaming) }
            assertFails { PortableUpdates.requireDisjointSessions(home.resolve(".beygram-kmp/tdlib/image"),home,roaming) }
        } finally { tmp.toFile().deleteRecursively() }
    }
    @Test fun redirectedProfileCannotAliasThePortableTree() {
        val tmp=Files.createTempDirectory("bg-redirected-profile")
        val link=tmp.resolve("roaming")
        try {
            val install=Files.createDirectory(tmp.resolve("image")); val nested=Files.createDirectories(install.resolve("app/test-profile"))
            if(System.getProperty("os.name").startsWith("Windows",true)) {
                // Junction in our own temp directory; works without enabling developer mode or requesting elevation.
                val ps=java.nio.file.Path.of(System.getenv("SystemRoot"),"System32","WindowsPowerShell","v1.0","powershell.exe")
                val process=ProcessBuilder(ps.toString(),"-NoProfile","-NonInteractive","-Command",
                    "New-Item -ItemType Junction -Path 'roaming' -Target 'image/app/test-profile' -ErrorAction Stop | Out-Null")
                    .directory(tmp.toFile()).redirectErrorStream(true).start()
                assertEquals(0,process.waitFor(),process.inputStream.bufferedReader().readText())
            } else Files.createSymbolicLink(link,nested)
            assertFails { PortableUpdates.requireDisjointSessions(install,tmp.resolve("home"),link) }
        } finally { Files.deleteIfExists(link); tmp.toFile().deleteRecursively() }
    }
    @Test fun authenticatedBenignLayoutProducesAnExactFileIndex() {
        val tmp=Files.createTempDirectory("bg-portable-index")
        try {
            val archive=tmp.resolve("fixture.zip")
            val names=listOf("BeyGram-KMP.exe","app/BeyGram-KMP.cfg","runtime/bin/server/jvm.dll",
                "app/concentus-1.0.2.jar","LICENSE-concentus-1.0.2.txt")
            ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
                names.forEach { name -> zip.putNextEntry(ZipEntry("BeyGram-KMP/"+name)); zip.write("benign fixture".toByteArray()); zip.closeEntry() }
            }
            val image=tmp.resolve("staged"); val index=tmp.resolve("files.tsv")
            PortableUpdates.extractAndIndex(archive,image,index)
            val rows=Files.readAllLines(index).map { val (h,f)=it.split('\t'); f to h }.toMap()
            assertEquals(names.toSet(),rows.keys)
            names.forEach { assertEquals("benign fixture",Files.readString(image.resolve(it))); assertEquals(PortableUpdates.fileHash(image.resolve(it)),rows[it]) }
        } finally { tmp.toFile().deleteRecursively() }
    }
}
