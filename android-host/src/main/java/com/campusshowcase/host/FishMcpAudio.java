package com.campusshowcase.host;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaDataSource;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

final class FishMcpAudio {
    private FishMcpAudio() {}

    static byte[] wave(byte[] audio, AgentHttp.Control control, long limit) throws Exception {
        if (audio.length >= 44 && ByteBuffer.wrap(audio).getInt() == 0x52494646
                && ByteBuffer.wrap(audio).getInt(8) == 0x57415645) return audio;
        var extractor = new MediaExtractor();
        try (var source = new MediaDataSource() {
            @Override public int readAt(long position, byte[] buffer, int offset, int size) {
                if (position >= audio.length) return -1;
                int count = (int)Math.min(size, audio.length - position);
                System.arraycopy(audio, (int)position, buffer, offset, count);
                return count;
            }
            @Override public long getSize() { return audio.length; }
            @Override public void close() {}
        }) {
            extractor.setDataSource(source);
            for (int track = 0; track < extractor.getTrackCount(); track++) {
                var format = extractor.getTrackFormat(track);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime == null || !mime.startsWith("audio/")) continue;
                extractor.selectTrack(track);
                return decode(extractor, format, mime, control, limit);
            }
            throw new IOException("Fish Audio output has no audio track");
        } finally {
            extractor.release();
        }
    }

    private static byte[] decode(MediaExtractor extractor, MediaFormat input, String mime,
                                 AgentHttp.Control control, long limit) throws Exception {
        var decoder = MediaCodec.createDecoderByType(mime);
        try {
            input.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
            decoder.configure(input, null, null, 0);
            decoder.start();
            var wave = new ByteArrayOutputStream();
            wave.write(new byte[44]);
            var info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            while (true) {
                control.check();
                AgentHttp.remainingMillis(limit);
                if (!inputDone) {
                    int index = decoder.dequeueInputBuffer(5_000);
                    if (index >= 0) {
                        ByteBuffer buffer = decoder.getInputBuffer(index);
                        buffer.clear();
                        int size = extractor.readSampleData(buffer, 0);
                        inputDone = size < 0;
                        decoder.queueInputBuffer(index, 0, Math.max(0, size), Math.max(0, extractor.getSampleTime()),
                                inputDone ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                        if (!inputDone) extractor.advance();
                    }
                }
                int index = decoder.dequeueOutputBuffer(info, 5_000);
                if (index < 0) continue;
                if (wave.size() + info.size > StoryPackageValidation.WAV_BYTES) throw new IOException("Fish Audio WAV too large");
                if (info.size > 0) {
                    ByteBuffer buffer = decoder.getOutputBuffer(index);
                    buffer.position(info.offset).limit(info.offset + info.size);
                    byte[] pcm = new byte[info.size];
                    buffer.get(pcm);
                    wave.write(pcm);
                }
                decoder.releaseOutputBuffer(index, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
            }
            var format = decoder.getOutputFormat();
            if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)
                    && format.getInteger(MediaFormat.KEY_PCM_ENCODING) != AudioFormat.ENCODING_PCM_16BIT)
                throw new IOException("Fish Audio decoder did not return 16-bit PCM");
            return writeHeader(wave.toByteArray(), format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                    format.getInteger(MediaFormat.KEY_CHANNEL_COUNT));
        } finally {
            decoder.release();
        }
    }

    static byte[] writeHeader(byte[] wav, int rate, int channels) throws IOException {
        int size = wav.length - 44;
        if (size <= 0 || channels < 1 || channels > 2 || size % (channels * 2) != 0 || rate < 8000 || rate > 96000)
            throw new IOException("Fish Audio PCM format is invalid");
        var header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(0x46464952).putInt(size + 36).putInt(0x45564157);
        header.putInt(0x20746d66).putInt(16).putShort((short)1).putShort((short)channels);
        header.putInt(rate).putInt(rate * channels * 2).putShort((short)(channels * 2)).putShort((short)16);
        header.putInt(0x61746164).putInt(size);
        return wav;
    }
}
