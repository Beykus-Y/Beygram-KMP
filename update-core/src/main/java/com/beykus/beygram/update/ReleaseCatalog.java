package com.beykus.beygram.update;

import kotlinx.serialization.json.*;
import java.math.BigDecimal;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.regex.*;

/** Read-only, anonymous, user-initiated checks for one stable GitHub Releases repository.
 * No latest-commit or Actions artifact fallback. Hashes supplied by GitHub are not trust anchors. */
public final class ReleaseCatalog {
    private static final String REPO = "Beykus-Y/Beygram-KMP";
    private static final String API = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final String DOWNLOAD = "https://github.com/" + REPO + "/releases/download/";
    private static final long MIB = 1024L * 1024L;
    public static final String APK = "BeyGram-KMP-release.apk", ZIP = "BeyGram-KMP-Windows-x64.zip";
    public static final String MANIFEST = "BeyGram-KMP-update-v1.txt", SIGNATURE = "BeyGram-KMP-update-v1.sig";
    private static final Pattern VERSION = Pattern.compile("(0|[1-9][0-9]{0,5})\\.(0|[1-9][0-9]{0,5})\\.(0|[1-9][0-9]{0,5})");
    private ReleaseCatalog() {}
    public static final class Release {
        public final String tag;
        public final Asset apk, zip, manifest, signature;
        private Release(String tag, Asset[] a) { this.tag=tag; apk=a[0]; zip=a[1]; manifest=a[2]; signature=a[3]; }
    }
    public static final class Asset {
        public final String name; public final long size;
        private final URL origin;
        private Asset(String tag, String name, long size) throws MalformedURLException {
            this.name=name; this.size=size; this.origin=new URL(DOWNLOAD+tag+"/"+name);
        }
    }
    public static boolean newer(String stableTag, String installed) {
        if (stableTag == null || !stableTag.startsWith("v") || installed == null) return false;
        Matcher a=VERSION.matcher(stableTag.substring(1)), b=VERSION.matcher(installed);
        if (!a.matches() || !b.matches()) return false;
        for (int i=1;i<=3;i++) {
            int diff=Integer.compare(Integer.parseInt(a.group(i)),Integer.parseInt(b.group(i)));
            if (diff!=0) return diff>0;
        }
        return false;
    }
    private static String value(JsonObject o,String key,boolean string) throws IOException {
        JsonElement element=o.get(key);
        if (!(element instanceof JsonPrimitive) || ((JsonPrimitive)element).isString()!=string) throw new IOException("Malformed release field: "+key);
        return ((JsonPrimitive)element).getContent();
    }
    private static boolean flag(JsonObject o,String key) throws IOException {
        String v=value(o,key,false);
        if ("true".equals(v)) return true;
        if ("false".equals(v)) return false;
        throw new IOException("Malformed release flag");
    }
    static Release parse(String body) throws IOException {
        try {
            JsonObject r=(JsonObject)Json.Default.parseToJsonElement(body);
            String tag=value(r,"tag_name",true);
            if (flag(r,"draft") || flag(r,"prerelease") ||
                !tag.startsWith("v") || !VERSION.matcher(tag.substring(1)).matches()) throw new IOException("Not a stable release");
            String[] names={APK,ZIP,MANIFEST,SIGNATURE}; long[] limits={256*MIB,512*MIB,1024,64}; Asset[] out=new Asset[4];
            JsonArray assets=(JsonArray)r.get("assets");
            if (assets.size()>128) throw new IOException("Too many release assets");
            for (JsonElement element:assets) {
                JsonObject a=(JsonObject)element;
                for(int i=0;i<names.length;i++) if (names[i].equals(value(a,"name",true))) {
                    long size=new BigDecimal(value(a,"size",false)).longValueExact();
                    if(out[i]!=null || size<1 || size>limits[i] ||
                       !Objects.equals(DOWNLOAD+tag+"/"+names[i],value(a,"browser_download_url",true)) ||
                       !"uploaded".equals(value(a,"state",true))) throw new IOException("Invalid asset metadata");
                    out[i]=new Asset(tag,names[i],size);
                }
            }
            return new Release(tag,out);
        } catch (RuntimeException e) { throw new IOException("Invalid release metadata", e); }
    }

    /** Null denotes no published stable release; temporary/network failures never become 'up to date'. */
    public static Release latest() throws IOException {
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        try { transfer(new URL(API),data,256*1024,-1,false); }
        catch (NotPublished e) { return null; }
        return parse(new String(data.toByteArray(),StandardCharsets.UTF_8));
    }
    public static void download(Asset asset, OutputStream out) throws IOException {
        Objects.requireNonNull(asset);
        transfer(asset.origin,out,asset.size,asset.size,true);
    }
    private static final class NotPublished extends IOException {}
    private static void transfer(URL initial, OutputStream out, long limit, long size, boolean asset) throws IOException {
        transfer(initial, out, limit, size, asset, url -> (HttpURLConnection)url.openConnection());
    }
    @FunctionalInterface interface Connections { HttpURLConnection open(URL url) throws IOException; }
    // Package-private seam for deterministic offline tests of the exact request/redirect loop.
    static void transfer(URL initial, OutputStream out, long limit, long size, boolean asset, Connections connections) throws IOException {
        URL url=initial; long deadline=System.nanoTime()+(asset?300L:20L)*1_000_000_000L;
        for(int hop=0;hop<=2;hop++) {
            HttpURLConnection c=connections.open(url);
            try {
                c.setInstanceFollowRedirects(false); c.setUseCaches(false);
                c.setConnectTimeout(8_000); c.setReadTimeout(8_000);
                c.setRequestProperty("User-Agent","BeyGram-KMP-Update/1");
                c.setRequestProperty("Accept-Encoding","identity");
                if(!asset) c.setRequestProperty("Accept","application/vnd.github+json");
                int status=c.getResponseCode();
                if (status==404&&!asset) throw new NotPublished();
                if (asset&&(status==302||status==301||status==303||status==307||status==308)) {
                    String location=c.getHeaderField("Location");
                    if (location==null || hop==2) throw new IOException("Untrusted redirect");
                    URL dest=new URL(location);
                    if (!"https".equals(dest.getProtocol()) || dest.getPort()!=-1 || dest.getUserInfo()!=null || dest.getRef()!=null ||
                        !"release-assets.githubusercontent.com".equalsIgnoreCase(dest.getHost())) throw new IOException("Release origin changed");
                    url=dest; continue;
                }
                if(status!=200) throw new IOException("GitHub HTTP "+status);
                long declared=c.getContentLengthLong();
                if(declared>limit||(size>=0&&declared>=0&&size!=declared)) throw new IOException("Size mismatch");
                long seen=0; byte[] buf=new byte[32768];
                try(InputStream in=c.getInputStream()) {
                    int n; while((n=in.read(buf))!=-1) {
                        if(Thread.currentThread().isInterrupted()||System.nanoTime()>deadline) throw new InterruptedIOException("Transfer interrupted or timed out");
                        seen+=n; if(seen>limit) throw new IOException("Size limit exceeded"); out.write(buf,0,n);
                    }
                }
                if(size>=0 && seen!=size) throw new IOException("Truncated release asset");
                return;
            } finally { c.disconnect(); }
        }
        throw new IOException("Too many redirects");
    }
}
