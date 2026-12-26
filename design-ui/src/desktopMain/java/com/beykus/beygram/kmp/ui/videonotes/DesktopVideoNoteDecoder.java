package com.beykus.beygram.kmp.ui.videonotes;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Local MP4 video-note decoder. No shell, network, external MOV data references, metadata logging,
 * or decoded video file on disk. A fixed-size BMP is read at a time; the child's pipe backpressures
 * while paused. Short PCM is bounded before a Java Sound Clip is opened.
 */
final class DesktopVideoNoteDecoder implements AutoCloseable {
    static final int SIZE = 320;
    static final int FPS = 25;
    static final int FRAME_MS = 1000 / FPS;
    static final int FRAME_BYTES = 54 + SIZE * SIZE * 3;
    static final int SAMPLE_RATE = 48_000;
    static final int CHANNELS = 2;
    static final int MAX_SECONDS = 120;
    static final int MAX_PCM_BYTES = MAX_SECONDS * SAMPLE_RATE * CHANNELS * 2;
    // At most a single AAC padding frame, allowed only on a declared exact-limit note.
    private static final int MAX_PADDING_BYTES = 1024 * CHANNELS * 2;
    private static final long MAX_INPUT_BYTES = 32L * 1024 * 1024;
    private final long frameDeadlineNs;
    private final long audioDeadlineNs;
    private final Path executable;
    private final Path source;
    private final List<Process> children = new ArrayList<>();
    private volatile boolean closed;
    private Reader video;
    private int frames;

    DesktopVideoNoteDecoder(Path executable, Path source) throws IOException {
        this(executable, source, 10_000, 30_000);
    }

    /** Package-private shorter deadlines for deterministic process-stall regression tests. */
    DesktopVideoNoteDecoder(Path executable, Path source, long frameTimeoutMs, long audioTimeoutMs) throws IOException {
        if (frameTimeoutMs < 1 || frameTimeoutMs > 10_000 || audioTimeoutMs < 1 || audioTimeoutMs > 30_000)
            throw new IllegalArgumentException("Invalid decoder timeout");
        frameDeadlineNs = TimeUnit.MILLISECONDS.toNanos(frameTimeoutMs);
        audioDeadlineNs = TimeUnit.MILLISECONDS.toNanos(audioTimeoutMs);
        this.executable = executable.toAbsolutePath().normalize();
        Path absolute = source.toAbsolutePath().normalize();
        if (!Files.isRegularFile(absolute, LinkOption.NOFOLLOW_LINKS)
                || !absolute.equals(absolute.toRealPath())
                || Files.size(absolute) < 1 || Files.size(absolute) > MAX_INPUT_BYTES) {
            throw new IOException("Invalid video note file");
        }
        this.source = absolute;
    }

    private List<String> command(String... output) {
        var args = new ArrayList<>(List.of(executable.toString(),
                "-hide_banner", "-nostdin", "-loglevel", "error", "-xerror",
                "-max_alloc", "67108864", "-filter_threads", "1", "-threads", "2",
                "-max_pixels", "4194304", "-f", "mov", "-enable_drefs", "0",
                "-use_absolute_path", "0", "-protocol_whitelist", "file",
                "-i", source.toString()));
        args.addAll(List.of(output));
        return args;
    }

    private synchronized Reader start(List<String> args) throws IOException {
        if (closed) throw new IOException("Video note closed");
        ProcessBuilder builder = new ProcessBuilder(args);
        // FFmpeg needs no app/API credentials. Windows retains its system directory for DLLs.
        String systemRoot = builder.environment().get("SystemRoot");
        builder.environment().clear();
        if (systemRoot != null) builder.environment().put("SystemRoot", systemRoot);
        builder.environment().put("LANG", "C");
        Process process = builder.start();
        children.add(process);
        process.getOutputStream().close();
        return new Reader(process);
    }

    byte[] decodeAudio() throws IOException, InterruptedException {
        return decodeAudio(0);
    }

    /** null means the MP4 contains no audio stream, not that an audio decoder failed. */
    byte[] decodeAudio(int declaredSeconds) throws IOException, InterruptedException {
        if (declaredSeconds < 0 || declaredSeconds > MAX_SECONDS) throw new IOException("Video note duration exceeds limit");
        int readCap = MAX_PCM_BYTES + (declaredSeconds == MAX_SECONDS ? MAX_PADDING_BYTES : 0);
        Reader reader = start(command("-map", "0:a:0?", "-vn", "-sn", "-dn", "-t",
                Integer.toString(MAX_SECONDS + 1), "-af", "aresample=async=1:first_pts=0",
                "-f", "s16le", "-c:a", "pcm_s16le", "-ar", Integer.toString(SAMPLE_RATE),
                "-ac", Integer.toString(CHANNELS), "pipe:1"));
        try {
            var out = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            long deadline = System.nanoTime() + audioDeadlineNs;
            int n;
            while ((n = reader.read(chunk, 0, chunk.length, deadline)) != -1) {
                if (out.size() > readCap - n) throw new IOException("Video note audio exceeds limit");
                out.write(chunk, 0, n);
            }
            int status = reader.exit();
            if (status != 0 && out.size() == 0 && reader.noAudioStream()) return null;
            if (status != 0 || out.size() == 0 || out.size() % (CHANNELS * 2) != 0) {
                throw new IOException("Video note audio decode failed");
            }
            // Trim only the small tail on an explicitly declared limit-duration note after clean
            // native EOF. Never pass more than MAX_PCM_BYTES to Clip. The decoded video-frame cap
            // remains independent, and a 121 s audio stream exceeds readCap even if mislabelled 120.
            byte[] pcm = out.toByteArray();
            return pcm.length > MAX_PCM_BYTES ? Arrays.copyOf(pcm, MAX_PCM_BYTES) : pcm;
        } finally {
            retire(reader.process);
        }
    }

    /** Call on one worker only. Returns a complete actual decoded frame or clean EOF. */
    byte[] nextFrame() throws IOException, InterruptedException {
        if (video == null) {
            video = start(command("-map", "0:v:0", "-an", "-sn", "-dn", "-vf",
                    "scale=320:320:force_original_aspect_ratio=increase,crop=320:320,fps=25",
                    "-t", Integer.toString(MAX_SECONDS + 1),
                    "-frames:v", Integer.toString(MAX_SECONDS * FPS + 1),
                    "-c:v", "bmp", "-pix_fmt", "bgr24", "-threads", "2",
                    "-f", "image2pipe", "pipe:1"));
        }
        byte[] frame = new byte[FRAME_BYTES];
        int offset = 0;
        long deadline = System.nanoTime() + frameDeadlineNs;
        while (offset < frame.length) {
            int n = video.read(frame, offset, frame.length - offset, deadline);
            if (n == -1) {
                if (offset != 0) throw new EOFException("Incomplete video note frame");
                if (video.exit() != 0 || frames == 0) throw new IOException("Video note decode failed");
                retire(video.process);
                return null;
            }
            offset += n;
        }
        if (++frames > MAX_SECONDS * FPS || frame[0] != 'B' || frame[1] != 'M'
                || le32(frame, 2) != FRAME_BYTES || le32(frame, 10) != 54
                || le32(frame, 18) != SIZE || le32(frame, 22) != SIZE
                || (frame[28] & 255) != 24 || frame[29] != 0 || le32(frame, 30) != 0) {
            throw new IOException("Invalid or oversized video note frame");
        }
        return frame;
    }

    private static int le32(byte[] b, int i) {
        return (b[i] & 255) | ((b[i+1] & 255) << 8) | ((b[i+2] & 255) << 16) | ((b[i+3] & 255) << 24);
    }

    /** Immediate cancellation can run from composition disposal; no process joins on EDT. */
    synchronized void cancel() {
        closed = true;
        for (Process child : children) if (child.isAlive()) child.destroyForcibly();
    }

    private void retire(Process child) {
        if (child.isAlive()) child.destroyForcibly();
        try {
            child.waitFor(2, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        try { child.getInputStream().close(); } catch (IOException ignored) {}
        try { child.getErrorStream().close(); } catch (IOException ignored) {}
        if (!child.isAlive()) synchronized (this) { children.remove(child); }
    }

    @Override public void close() {
        cancel();
        List<Process> copy;
        synchronized (this) { copy = List.copyOf(children); }
        for (Process process : copy) retire(process);
    }

    synchronized boolean hasLiveProcess() {
        return children.stream().anyMatch(Process::isAlive);
    }

    private final class Reader {
        final Process process;
        final InputStream output;
        final InputStream errors;
        final ByteArrayOutputStream errorPrefix = new ByteArrayOutputStream();
        final byte[] scratch = new byte[4096];

        Reader(Process process) {
            this.process = process;
            output = process.getInputStream();
            errors = process.getErrorStream();
        }

        private void drainErrors() throws IOException {
            // Fixed memory; discard the remainder and never log FFmpeg's paths or media metadata.
            int available;
            for (int i = 0; i < 4 && (available = errors.available()) > 0; i++) {
                int n = errors.read(scratch, 0, Math.min(available, scratch.length));
                if (n <= 0) break;
                int retained = Math.min(n, 8192 - errorPrefix.size());
                if (retained > 0) errorPrefix.write(scratch, 0, retained);
            }
        }

        int read(byte[] b, int position, int length, long deadline) throws IOException, InterruptedException {
            // Read only available bytes. A silent/stalled subprocess cannot trap the IO worker in
            // an uninterruptible pipe read; cancellation closes both subprocess streams.
            while (!closed) {
                if (Thread.interrupted()) throw new InterruptedException();
                if (System.nanoTime() >= deadline) throw new IOException("Video note decoder timed out");
                drainErrors();
                int ready = output.available();
                if (ready > 0 || !process.isAlive()) {
                    int n = output.read(b, position, ready > 0 ? Math.min(length, ready) : length);
                    if (n != 0) return n;
                }
                Thread.sleep(5);
            }
            throw new IOException("Video note closed");
        }

        int exit() throws IOException, InterruptedException {
            if (!process.waitFor(2, TimeUnit.SECONDS)) throw new IOException("Video note decoder did not exit");
            drainErrors();
            return process.exitValue();
        }

        boolean noAudioStream() {
            String error = errorPrefix.toString(java.nio.charset.StandardCharsets.UTF_8);
            return error.lines().anyMatch(line ->
                    line.equals("Output file #0 does not contain any stream")
                    || line.matches("\\[out#0/s16le @ [^\\]]+\\] Output file does not contain any stream"));
        }
    }
}
