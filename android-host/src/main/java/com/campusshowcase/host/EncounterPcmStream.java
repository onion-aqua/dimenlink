package com.campusshowcase.host;

import android.os.SystemClock;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

final class EncounterPcmStream {
    static final String ENABLED = "streamingPcmEnabled";
    static final int RATE = 24000;
    private static final int MAX_BYTES = 60 * RATE * 2;
    final String id = UUID.randomUUID().toString();
    private final AgentHttp.Control control = new AgentHttp.Control();
    private final Path data, terminal, marker;
    private boolean writing, released;

    EncounterPcmStream(File sharedRoot) throws IOException {
        var directory = Files.createDirectories(sharedRoot.toPath().resolve("campus-pcm"));
        data = directory.resolve(id + ".pcm");
        terminal = directory.resolve(id + ".end");
        marker = directory.resolve(id + ".tmp");
    }

    static void prune(File sharedRoot) {
        if (sharedRoot == null) return;
        var files = new File(sharedRoot, "campus-pcm").listFiles();
        if (files == null) return;
        long cutoff = System.currentTimeMillis() - 600_000;
        for (var file : files) {
            if (file.lastModified() < cutoff && file.isFile()
                    && file.getName().matches("[a-f0-9-]{36}\\.(pcm|end|tmp)")) file.delete();
        }
    }

    interface Ready { void publish() throws Exception; }

    void transfer(StorySpeech.PcmLine line, File cacheDir, long deadline, Ready ready) {
        synchronized (this) {
            if (released) return;
            writing = true;
        }
        long started = SystemClock.elapsedRealtime();
        line.timing().started = started;
        long[] written = {0};
        try {
            PhoneProviders.PcmResult result;
            long providerFinished;
            try (var output = Files.newOutputStream(data)) {
                result = PhoneProviders.streamPcm(line.request(), control, deadline, new PhoneProviders.PcmSink() {
                    @Override public void begin(PhoneProviders.PcmFormat format) throws IOException {
                        if (format.sampleRate() != RATE || format.channels() != 1 || format.bitsPerSample() != 16)
                            throw new IOException("Unsupported encounter stream format");
                    }

                    private int chunks;
                    @Override public void chunk(byte[] bytes, int size) throws Exception {
                        long arrived = SystemClock.elapsedRealtimeNanos();
                        control.check();
                        if (size <= 0 || (size & 1) != 0 || written[0] + size > MAX_BYTES)
                            throw new IOException("Invalid encounter PCM block");
                        output.write(bytes, 0, size);
                        if (BuildConfig.DEBUG && ++chunks <= 256)
                            Log.d("CampusWorld", "PCM_CHUNK stream=" + id + " n=" + chunks + " bytes=" + size
                                    + " frames=" + size / 2 + " arrived_ns=" + arrived
                                    + " written_ns=" + SystemClock.elapsedRealtimeNanos());
                        boolean first = written[0] == 0;
                        written[0] += size;
                        if (first) {
                            line.timing().firstDataMs = SystemClock.elapsedRealtime() - started;
                            Log.i("CampusWorld", "PCM_FIRST_DATA stream=" + id + " slot=" + line.speaker()
                                    + " elapsed_ms=" + (SystemClock.elapsedRealtime() - started)
                                    + " at_elapsed_ms=" + SystemClock.elapsedRealtime());
                            ready.publish();
                        }
                    }
                });
                providerFinished = SystemClock.elapsedRealtime();
            }
            control.check();
            if (result.bytes() != written[0] || written[0] == 0) throw new IOException("Incomplete encounter PCM");
            line.timing().completeMs = providerFinished - started;
            Log.i("CampusWorld", "PCM_PROVIDER_END stream=" + id + " slot=" + line.speaker()
                    + " bytes=" + result.bytes() + " chunks=" + result.chunks()
                    + " elapsed_ms=" + result.transferMs() + " at_elapsed_ms=" + providerFinished);
            // Read the completed spool before exposing EOF to the consumer.
            byte[] wav = line.cacheKey() == null ? null : waveForCache(Files.readAllBytes(data));
            control.check();
            mark("ok " + written[0]);
            if (wav != null && !control.isCancelled()) EncounterSpeechCache.store(cacheDir, line.cacheKey(), wav);
        } catch (Exception error) {
            if (!control.isCancelled()) {
                try { mark("error"); }
                catch (IOException ignored) {}
            }
            Log.i("CampusWorld", "PCM_PROVIDER_TERMINATED stream=" + id + " slot=" + line.speaker()
                    + " reason=" + (control.isCancelled() ? "cancelled" : error.getClass().getSimpleName()));
        } finally {
            synchronized (this) {
                writing = false;
                if (released) remove();
            }
        }
    }

    private void mark(String status) throws IOException {
        Files.write(marker, status.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Files.move(marker, terminal, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    static byte[] wave(byte[] pcm) throws IOException {
        if (pcm.length == 0 || (pcm.length & 1) != 0 || pcm.length > MAX_BYTES)
            throw new IOException("Invalid PCM length");
        return ByteBuffer.allocate(44 + pcm.length).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0x46464952).putInt(36 + pcm.length).putInt(0x45564157)
                .putInt(0x20746d66).putInt(16).putShort((short) 1).putShort((short) 1)
                .putInt(RATE).putInt(RATE * 2).putShort((short) 2).putShort((short) 16)
                .putInt(0x61746164).putInt(pcm.length).put(pcm).array();
    }

    static byte[] waveForCache(byte[] pcm) throws IOException {
        for (byte value : pcm) {
            if (value != 0) return wave(pcm);
        }
        return null;
    }

    void release() {
        synchronized (this) {
            if (released) return;
            released = true;
            if (!writing) remove();
        }
        control.cancel();
    }

    private void remove() {
        for (var path : new Path[]{data, terminal, marker}) {
            try { Files.deleteIfExists(path); }
            catch (IOException ignored) {}
        }
    }
}
