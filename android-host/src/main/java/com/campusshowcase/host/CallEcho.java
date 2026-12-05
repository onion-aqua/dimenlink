package com.campusshowcase.host;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Matches the post-AEC microphone signal against the local WAV on the playback clock. */
final class CallEcho {
    static final class Reference {
        final short[] pcm;
        final float[] envelope;
        final float[] levels;
        long started, stopped;

        Reference(short[] pcm, float[] levels) {
            this.pcm = pcm;
            this.levels = levels;
            envelope = new float[pcm.length / 8];
            for (int i = 0; i < envelope.length; i++) {
                int sum = 0;
                for (int j = 0; j < 8; j++) sum += pcm[i * 8 + j];
                envelope[i] = sum / (8f * 32768);
            }
        }
    }

    private Reference reference, tail;
    private final float[] low = new float[CallAsr.WINDOW / 8];

    synchronized void start(Reference ref, long now) {
        if (reference != null && reference.stopped >= now - 700) tail = reference;
        reference = ref;
        if (ref != null) {
            ref.started = now;
            ref.stopped = Long.MAX_VALUE;
        }
    }

    synchronized void stop(long now) {
        if (reference != null) reference.stopped = Math.min(reference.stopped, now);
    }

    synchronized void clear() {
        reference = tail = null;
    }

    synchronized float playbackLevel(int positionMs, long now) {
        if (reference == null || reference.stopped != Long.MAX_VALUE || positionMs < 0) return 0f;
        reference.started = now - positionMs;
        int window = positionMs / 20;
        return window >= reference.levels.length ? 0f : reference.levels[window];
    }

    synchronized void filter(float[] frame, long now) {
        if (reference != null && reference.stopped < now - 700) reference = null;
        if (tail != null && tail.stopped < now - 700) tail = null;
        if (reference != null) subtract(frame, now, reference);
        if (tail != null) subtract(frame, now, tail);
    }

    private void subtract(float[] frame, long now, Reference reference) {
        // Search acoustic/output latency plus recorder buffering around the current frame.
        int first = (int) Math.max(0, (now - reference.started - 700) * 2);
        int last = (int) Math.min(reference.envelope.length - low.length,
                (Math.min(now + 40, reference.stopped) - reference.started) * 2);
        if (first > last) return;
        double micEnergy = 0;
        for (int i = 0; i < low.length; i++) {
            float sum = 0;
            for (int j = 0; j < 8; j++) sum += frame[i * 8 + j];
            low[i] = sum / 8;
            micEnergy += low[i] * low[i];
        }
        if (micEnergy < 1e-7) return;
        float[] ref = reference.envelope;
        double best = 0.64 * 0.64;
        int match = -1;
        for (int at = first; at <= last; at++) {
            double energy = 0, dot = 0;
            for (int j = 0; j < low.length; j++) {
                float value = ref[at + j];
                energy += value * value;
                dot += value * low[j];
            }
            double score = dot * dot / (energy * micEnergy + 1e-15);
            if (score > best) {
                match = at * 8;
                best = score;
            }
        }
        if (match < 0) return;
        // Refine to a single 16 kHz sample; retain near-end speech in the residual.
        short[] pcm = reference.pcm;
        double frameEnergy = 0;
        for (float value : frame) frameEnergy += value * value;
        double bestScore = 0.5 * 0.5;
        int offset = -1;
        float gain = 0;
        for (int at = Math.max(0, match - 7);
                at <= Math.min(match + 7, pcm.length - frame.length); at++) {
            double energy = 0, dot = 0;
            for (int j = 0; j < frame.length; j++) {
                double value = pcm[at + j];
                energy += value * value;
                dot += value * frame[j];
            }
            double score = dot * dot / (energy * frameEnergy + 1e-15);
            if (score > bestScore) {
                bestScore = score;
                gain = (float) (dot / energy);
                offset = at;
            }
        }
        if (offset >= 0) {
            for (int i = 0; i < frame.length; i++) frame[i] -= gain * pcm[offset + i];
        }
    }

    // MediaPlayer handles decoding. Build the extra software reference for PCM WAVs.
    static Reference read(File wav) throws IOException {
        try (RandomAccessFile input = new RandomAccessFile(wav, "r")) {
            if (input.readInt() != 0x52494646) return null; // RIFF
            input.skipBytes(4);
            if (input.readInt() != 0x57415645) return null; // WAVE
            int format = 0, channels = 0, rate = 0, stride = 0, bits = 0;
            while (input.getFilePointer() + 8 <= input.length()) {
                int type = input.readInt();
                long size = Integer.toUnsignedLong(Integer.reverseBytes(input.readInt()));
                long start = input.getFilePointer();
                if (type == 0x666d7420 && size >= 16) { // fmt
                    format = littleShort(input);
                    channels = littleShort(input);
                    rate = Integer.reverseBytes(input.readInt());
                    input.skipBytes(4);
                    stride = littleShort(input);
                    bits = littleShort(input);
                    if (format == 0xfffe && size >= 40) {
                        input.seek(start + 24);
                        format = littleShort(input);
                    }
                } else if (type == 0x64617461) { // data
                    if ((format != 1 && !(format == 3 && bits == 32)) ||
                            (bits != 8 && bits != 16 && bits != 24 && bits != 32) ||
                            channels < 1 || rate <= 0 || stride < channels * (bits / 8)) return null;
                    long frames = Math.min(size, input.length() - start) / stride;
                    return resample(input, frames, rate, stride, channels, bits, format == 3);
                }
                input.seek(start + size + (size & 1));
            }
            return null;
        }
    }

    private static int littleShort(RandomAccessFile file) throws IOException {
        return Short.toUnsignedInt(Short.reverseBytes(file.readShort()));
    }

    private static Reference resample(RandomAccessFile input, long frames, int rate, int stride,
            int channels, int bits, boolean floating) throws IOException {
        short[] pcm = new short[Math.toIntExact(frames * CallAsr.RATE / rate)];
        float[] levels = new float[Math.toIntExact((frames * 50 + rate - 1) / rate)];
        int chunk = Math.max(1, 32768 / stride);
        byte[] bytes = new byte[chunk * stride];
        ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int out = 0;
        int window = 0, samples = 0;
        double energy = 0;
        for (long pos = 0; pos < frames; pos += chunk) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("播放已取消");
            int count = (int) Math.min(chunk, frames - pos);
            input.readFully(bytes, 0, count * stride);
            for (int i = 0; i < count; i++) {
                int nextWindow = (int) ((pos + i) * 50 / rate);
                if (nextWindow != window) {
                    levels[window] = (float) Math.sqrt(energy / samples);
                    window = nextWindow;
                    samples = 0;
                    energy = 0;
                }
                long mono = 0;
                for (int ch = 0; ch < channels; ch++) {
                    int at = i * stride + ch * (bits / 8);
                    int value;
                    switch (bits) {
                        case 8: value = ((bytes[at] & 255) - 128) << 8; break;
                        case 16: value = buffer.getShort(at); break;
                        case 24: value = buffer.getShort(at + 1); break;
                        case 32: value = floating ? Math.round(32767 * buffer.getFloat(at))
                                : buffer.getInt(at) >> 16; break;
                        default: throw new AssertionError(bits);
                    }
                    value = Math.max(-32768, Math.min(32767, value));
                    mono += value;
                    double amplitude = value / 32768.0;
                    energy += amplitude * amplitude;
                    samples++;
                }
                short sample = (short) (mono / channels);
                while (out < pcm.length && (long) out * rate / CallAsr.RATE <= pos + i) {
                    pcm[out++] = sample;
                }
            }
        }
        if (samples > 0) levels[window] = (float) Math.sqrt(energy / samples);
        return new Reference(pcm, levels);
    }
}
