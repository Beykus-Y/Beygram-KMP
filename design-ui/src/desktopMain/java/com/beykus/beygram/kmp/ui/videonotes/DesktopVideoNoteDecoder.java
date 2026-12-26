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
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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
    private final List<Reader> children = new ArrayList<>();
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
        Reader reader = new Reader(process);
        children.add(reader);
        process.getOutputStream().close();
        return reader;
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
            retire(reader);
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
                retire(video);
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
        for (Reader child : children) child.abort();
    }

    private void retire(Reader reader) {
        reader.abort();
        Process child = reader.process;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        boolean interrupted = false;
        try {
            // Share the existing bounded cleanup window between the native
            // process and its one demand-read worker. Never join indefinitely.
            while (child.isAlive()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) break;
                try { child.waitFor(remaining, TimeUnit.NANOSECONDS); }
                catch (InterruptedException e) { interrupted = true; }
            }
            while (!reader.readWorker.isTerminated()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) break;
                try { reader.readWorker.awaitTermination(remaining, TimeUnit.NANOSECONDS); }
                catch (InterruptedException e) { interrupted = true; }
            }
            // Closing a pipe while a native blocking read owns it may itself
            // block. Only close after the child and worker have both exited.
            if (!child.isAlive() && reader.readWorker.isTerminated()) {
                try { child.getInputStream().close(); } catch (IOException ignored) {}
                try { child.getErrorStream().close(); } catch (IOException ignored) {}
                synchronized (this) { children.remove(reader); }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    @Override public void close() {
        cancel();
        List<Reader> copy;
        synchronized (this) { copy = List.copyOf(children); }
        for (Reader reader : copy) retire(reader);
    }

    synchronized boolean hasLiveProcess() {
        return children.stream().anyMatch(reader -> reader.process.isAlive());
    }

    synchronized boolean hasLiveReaderWorker() {
        return children.stream().anyMatch(reader -> !reader.readWorker.isTerminated());
    }

    synchronized boolean hasPendingRead() {
        return children.stream().anyMatch(Reader::hasPendingRead);
    }

    private final class Reader {
        final Process process;
        final InputStream output;
        final InputStream errors;
        final ByteArrayOutputStream errorPrefix = new ByteArrayOutputStream();
        final byte[] scratch = new byte[4096];
        // Demand-driven, one outstanding blocking read. No extra decoded
        // buffers or read-ahead while video playback is paused. The caller
        // waits with the original absolute deadline, not a blocking pipe.
        private volatile Future<Integer> pendingRead;
        final ExecutorService readWorker = Executors.newSingleThreadExecutor(task -> {
            Thread worker = new Thread(task, "beygram-video-note-reader");
            worker.setDaemon(true);
            return worker;
        });

        Reader(Process process) {
            this.process = process;
            output = process.getInputStream();
            errors = process.getErrorStream();
        }

        boolean hasPendingRead() {
            Future<Integer> pending = pendingRead;
            return pending != null && !pending.isDone();
        }

        void abort() {
            if (process.isAlive()) process.destroyForcibly();
            Future<Integer> pending = pendingRead;
            if (pending != null) pending.cancel(true);
            readWorker.shutdownNow();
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
            if (closed) throw new IOException("Video note closed");
            if (Thread.interrupted()) throw new InterruptedException();
            if (System.nanoTime() >= deadline) throw new IOException("Video note decoder timed out");
            final Future<Integer> pending;
            try {
                pending = readWorker.submit(() -> output.read(b, position, length));
                pendingRead = pending;
            } catch (RejectedExecutionException closedReader) {
                throw new IOException("Video note closed");
            }
            try {
                // Pipe.available()+Thread.sleep per chunk throttles a healthy
                // producer on Windows. The worker blocks on the actual pipe;
                // timed waits here retain the absolute deadline and continue
                // draining bounded stderr, including when output stalls.
                while (!closed) {
                    if (Thread.interrupted()) throw new InterruptedException();
                    drainErrors();
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) throw new IOException("Video note decoder timed out");
                    try {
                        int n = pending.get(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(25)), TimeUnit.NANOSECONDS);
                        if (System.nanoTime() >= deadline) throw new IOException("Video note decoder timed out");
                        if (closed) throw new IOException("Video note closed");
                        return n;
                    } catch (TimeoutException stillReading) {
                        // Only the wait slice expired, not necessarily the absolute deadline.
                    } catch (CancellationException cancelled) {
                        throw new IOException("Video note closed");
                    } catch (ExecutionException failedRead) {
                        throw new IOException("Video note decoder read failed");
                    }
                }
                throw new IOException("Video note closed");
            } finally {
                if (!pending.isDone()) {
                    pending.cancel(true);
                    // Interrupt alone cannot guarantee native pipe read wakes.
                    // Kill the child immediately; enclosing cleanup joins both.
                    abort();
                }
                pendingRead = null;
            }
        }

        int exit() throws IOException, InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (process.isAlive()) {
                drainErrors();
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw new IOException("Video note decoder did not exit");
                process.waitFor(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(25)), TimeUnit.NANOSECONDS);
            }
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
