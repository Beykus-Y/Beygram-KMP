package com.beykus.beygram.update;

import org.junit.Test;
import static org.junit.Assert.*;

public class ReleaseCatalogTest {
    private static String asset(String name,int size) {
        return "{\"name\":\""+name+"\",\"size\":"+size+",\"state\":\"uploaded\",\"browser_download_url\":\"https://github.com/Beykus-Y/Beygram-KMP/releases/download/v1.2.0/"+name+"\"}";
    }
    private static String json(String assets){return "{\"draft\":false,\"prerelease\":false,\"tag_name\":\"v1.2.0\",\"assets\":["+assets+"]}";}
    @Test public void stableOnlyWithExactAssetNames() throws Exception {
        ReleaseCatalog.Release r=ReleaseCatalog.parse(json(asset(ReleaseCatalog.APK,100)+","+asset(ReleaseCatalog.ZIP,200)));
        assertEquals(100,r.apk.size); assertEquals(200,r.zip.size); assertNull(r.signature); assertNull(r.manifest);
        assertNull(ReleaseCatalog.parse(json(asset("BeyGram-KMP-debug.apk",100))).apk);
        assertThrows(java.io.IOException.class,()->ReleaseCatalog.parse(json(asset(ReleaseCatalog.APK,100)+","+asset(ReleaseCatalog.APK,100))));
        assertThrows(java.io.IOException.class,()->ReleaseCatalog.parse(json("").replace("\"draft\":false","\"draft\":true")));
    }
    @Test public void onlyStrictlyNewerStableVersionIsOffered() {
        assertTrue(ReleaseCatalog.newer("v1.10.0","1.9.9")); assertFalse(ReleaseCatalog.newer("v1.2.0","1.2.0"));
        assertFalse(ReleaseCatalog.newer("v1.2.0-alpha","1.0.0")); assertFalse(ReleaseCatalog.newer("v1.2.0",null));
    }
}
