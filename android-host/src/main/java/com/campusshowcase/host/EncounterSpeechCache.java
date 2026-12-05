package com.campusshowcase.host;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.Comparator;
import org.json.JSONArray;

final class EncounterSpeechCache {
    private static final String DIRECTORY = "encounter-speech-v1";
    private static final long MAX_BYTES = 48L << 20;
    private static final int MAX_ENTRY_BYTES = 8 << 20, MAX_ENTRIES = 256;

    static String key(PhoneProviders.SpeechRequest request, String character, String language,
                      String emotion, String intensity) throws Exception {
        String identity = new JSONArray().put(request.configVersion()).put(request.reuseKey()).put(request.payload()).put(character).put(language)
                .put(emotion).put(intensity).toString();
        return StoryPackageValidation.hex(StoryPackageValidation.sha256().digest(identity.getBytes(StandardCharsets.UTF_8)));
    }

    static synchronized byte[] read(File cacheDir, String key) {
        File entry = entry(cacheDir, key);
        if (!entry.isFile()) return null;
        byte[] content;
        try {
            if (entry.length() > MAX_ENTRY_BYTES) {
                discard(entry.toPath());
                return null;
            }
            content = Files.readAllBytes(entry.toPath());
            StoryPackageValidation.generatedAudio(content);
        } catch (IOException invalid) {
            discard(entry.toPath());
            return null;
        }
        try {
            Files.setLastModifiedTime(entry.toPath(), FileTime.fromMillis(System.currentTimeMillis()));
        } catch (IOException ignored) {}
        return content;
    }

    static synchronized void store(File cacheDir, String key, byte[] wav) {
        if (wav.length > MAX_ENTRY_BYTES) return;
        File entry = entry(cacheDir, key);
        Path temporary = null;
        try {
            StoryPackageValidation.generatedAudio(wav);
            Path directory = Files.createDirectories(entry.getParentFile().toPath());
            temporary = Files.createTempFile(directory, "wav-", ".tmp");
            Files.write(temporary, wav);
            Files.move(temporary, entry.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            trim(entry);
        } catch (IOException ignored) {
            // Synthesis can continue with the caller's WAV bytes when the cache is unavailable.
        } finally {
            if (temporary != null) discard(temporary);
        }
    }

    private static File entry(File cacheDir, String key) {
        if (!key.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Invalid encounter speech cache key.");
        return new File(new File(cacheDir, DIRECTORY), key + ".wav");
    }

    private static void trim(File newest) {
        File[] entries = newest.getParentFile().listFiles((directory, name) -> name.endsWith(".wav"));
        if (entries == null) return;
        long bytes = Arrays.stream(entries).mapToLong(File::length).sum();
        if (entries.length <= MAX_ENTRIES && bytes <= MAX_BYTES) return;
        Arrays.sort(entries, Comparator.comparingLong(File::lastModified));
        int count = entries.length;
        for (File entry : entries) {
            long size = entry.length();
            if (!entry.equals(newest) && entry.delete()) {
                count--;
                bytes -= size;
            }
            if (count <= MAX_ENTRIES && bytes <= MAX_BYTES) break;
        }
    }

    private static void discard(Path path) {
        try { Files.deleteIfExists(path); }
        catch (IOException ignored) {}
    }

    private EncounterSpeechCache() {}
}
