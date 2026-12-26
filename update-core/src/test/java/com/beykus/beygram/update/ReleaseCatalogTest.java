package com.beykus.beygram.update;

import org.junit.Test;
import java.io.*;
import java.net.*;
import java.util.*;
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
    private static final URL origin;
    static {
        try { origin = new URL("https://github.com/Beykus-Y/Beygram-KMP/releases/download/v1.2.0/BeyGram-KMP-release.apk"); }
        catch (MalformedURLException e) { throw new ExceptionInInitializerError(e); }
    }
    private static class FakeConnection extends HttpURLConnection {
        final int code; final String location; final byte[] body; boolean disconnected;
        FakeConnection(URL url,int code,String location,byte[] body) {
            super(url); this.code=code; this.location=location; this.body=body;
        }
        @Override public int getResponseCode(){ return code; }
        @Override public String getHeaderField(String key){ return "Location".equalsIgnoreCase(key) ? location : null; }
        @Override public long getContentLengthLong(){ return body==null ? -1 : body.length; }
        @Override public InputStream getInputStream(){ return new ByteArrayInputStream(body); }
        @Override public void disconnect(){ disconnected=true; }
        @Override public boolean usingProxy(){ return false; }
        @Override public void connect(){}
    }
    @Test public void redirectsOnlyToTrustedGithubAssetHostAndAlwaysDisconnects() throws Exception {
        List<FakeConnection> opened=new ArrayList<>();
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        ReleaseCatalog.transfer(origin,data,3,3,true,url->{
            FakeConnection c = opened.isEmpty()
                ? new FakeConnection(url,302,"https://release-assets.githubusercontent.com/asset?token=fixture",null)
                : new FakeConnection(url,200,null,new byte[]{1,2,3});
            opened.add(c); return c;
        });
        assertArrayEquals(new byte[]{1,2,3},data.toByteArray());
        assertEquals(2,opened.size());
        assertEquals("release-assets.githubusercontent.com",opened.get(1).getURL().getHost());
        for (FakeConnection c:opened) { assertTrue(c.disconnected); assertFalse(c.getInstanceFollowRedirects()); }
    }
    @Test public void rejectsForeignRelativeUserInfoPortsFragmentsAndNonHttpsRedirects() throws Exception {
        for (String location : Arrays.asList(
                "https://evil.example/asset", "https://release-assets.githubusercontent.com.evil.example/asset",
                "https://evil@release-assets.githubusercontent.com/asset", "http://release-assets.githubusercontent.com/asset",
                "https://release-assets.githubusercontent.com:443/asset", "https://release-assets.githubusercontent.com/asset#fragment",
                "/relative", null)) {
            List<FakeConnection> opened=new ArrayList<>();
            assertThrows(IOException.class,()->ReleaseCatalog.transfer(origin,new ByteArrayOutputStream(),3,3,true,url->{
                FakeConnection c=new FakeConnection(url,302,location,null); opened.add(c); return c;
            }));
            assertEquals("Untrusted location must not be opened",1,opened.size());
            assertTrue(opened.get(0).disconnected);
        }
    }
    @Test public void boundsRedirectChainAndRejectsMetadataRedirectOrTruncatedAsset() throws Exception {
        List<FakeConnection> opened=new ArrayList<>();
        assertThrows(IOException.class,()->ReleaseCatalog.transfer(origin,new ByteArrayOutputStream(),3,3,true,url->{
            FakeConnection c=new FakeConnection(url,307,"https://release-assets.githubusercontent.com/next",null); opened.add(c); return c;
        }));
        assertEquals(3,opened.size());
        assertTrue(opened.stream().allMatch(c->c.disconnected));
        opened.clear();
        assertThrows(IOException.class,()->ReleaseCatalog.transfer(origin,new ByteArrayOutputStream(),3,-1,false,url->{
            FakeConnection c=new FakeConnection(url,302,"https://release-assets.githubusercontent.com/next",null); opened.add(c); return c;
        }));
        assertEquals(1,opened.size());
        assertThrows(IOException.class,()->ReleaseCatalog.transfer(origin,new ByteArrayOutputStream(),3,3,true,url->
            new FakeConnection(url,200,null,new byte[]{1,2}) { @Override public long getContentLengthLong(){ return -1; } }));
    }
}
