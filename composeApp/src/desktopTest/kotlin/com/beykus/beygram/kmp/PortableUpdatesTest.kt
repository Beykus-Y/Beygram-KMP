package com.beykus.beygram.kmp

import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.*

class PortableUpdatesTest {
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
    @Test fun authenticatedBenignLayoutProducesAnExactFileIndex() {
        val tmp=Files.createTempDirectory("bg-portable-index")
        try {
            val archive=tmp.resolve("fixture.zip")
            val names=listOf("BeyGram-KMP.exe","app/BeyGram-KMP.cfg","runtime/bin/server/jvm.dll")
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
