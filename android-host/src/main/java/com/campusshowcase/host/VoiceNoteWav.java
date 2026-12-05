package com.campusshowcase.host;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** The recorder writes one PCM16 mono stream; duration is measured in captured samples. */
final class VoiceNoteWav implements AutoCloseable {
    static final int HEADER = 44;
    private final RandomAccessFile output;
    private final ByteBuffer bytes = ByteBuffer.allocate(CallAsr.WINDOW * 2).order(ByteOrder.LITTLE_ENDIAN);
    private long samples;

    VoiceNoteWav(File emptyFile) throws IOException {
        output = new RandomAccessFile(emptyFile, "rw");
    }

    static void finishStreamedHeader(File wav) throws IOException {
        try (var file = new RandomAccessFile(wav, "rw")) {
            long length = file.length();
            if (length < 12 || file.readInt() != 0x52494646) return; // RIFF
            long riffSize = readSize(file);
            if (file.readInt() != 0x57415645 || riffSize <= length - 8) return; // WAVE
            while (file.getFilePointer() + 8 <= length) {
                int type = file.readInt();
                long size = readSize(file);
                long start = file.getFilePointer();
                if (type == 0x64617461) { // data
                    long received = length - start;
                    if (received > 0 && size > received) {
                        // A streamed response can retain the provisional sizes after download.
                        file.seek(4);
                        file.writeInt(Integer.reverseBytes((int) (length - 8)));
                        file.seek(start - 4);
                        file.writeInt(Integer.reverseBytes((int) received));
                    }
                    return;
                }
                file.seek(start + size + (size & 1));
            }
        }
    }

    private static long readSize(RandomAccessFile file) throws IOException {
        return Integer.toUnsignedLong(Integer.reverseBytes(file.readInt()));
    }

    void append(short[] pcm, int count) throws IOException {
        if (samples == 0) output.seek(HEADER);
        bytes.clear();
        bytes.asShortBuffer().put(pcm, 0, count);
        output.write(bytes.array(), 0, count * 2);
        samples += count;
    }

    long finish() throws IOException {
        int size = (int) (samples * 2);
        var header = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(0x46464952).putInt(36 + size).putInt(0x45564157); // RIFF, WAVE
        header.putInt(0x20746d66).putInt(16).putShort((short) 1).putShort((short) 1); // fmt, PCM mono
        header.putInt(CallAsr.RATE).putInt(CallAsr.RATE * 2).putShort((short) 2).putShort((short) 16);
        header.putInt(0x61746164).putInt(size); // data
        output.seek(0);
        output.write(header.array());
        return samples * 1000 / CallAsr.RATE;
    }

    @Override public void close() throws IOException { output.close(); }
}
