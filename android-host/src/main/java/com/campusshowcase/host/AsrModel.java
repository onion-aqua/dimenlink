package com.campusshowcase.host;

import android.content.Context;
import android.content.res.AssetManager;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.function.IntConsumer;
import javax.net.ssl.HttpsURLConnection;

record AsrModel(AssetManager assets, String model, String tokens) {
    private static final String MODEL = "model.int8.onnx", TOKENS = "tokens.txt";
    private static final long MODEL_BYTES = 239_233_841L;
    private static final URI SOURCE = URI.create(
            "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17"
                    + "/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/" + MODEL + "?download=true");

    static boolean available(Context context) {
        return BuildConfig.LOCAL_ASR && installed(context) != null;
    }

    private static File directory(Context context) {
        return new File(context.getFilesDir(), "speech-models/sensevoice-20240717");
    }

    private static AsrModel installed(Context context) {
        File directory = directory(context);
        File model = new File(directory, MODEL);
        File tokens = new File(directory, TOKENS);
        if (model.length() == MODEL_BYTES && tokens.length() > 0) {
            return new AsrModel(null, model.getAbsolutePath(), tokens.getAbsolutePath());
        }
        var assets = context.getAssets();
        try (var asset = assets.openFd(CallAsr.MODELS + MODEL)) {
            if (asset.getLength() == MODEL_BYTES) {
                return new AsrModel(assets, CallAsr.MODELS + MODEL, CallAsr.MODELS + TOKENS);
            }
        } catch (IOException absent) { }
        return null;
    }

    // Call and note workers can request preparation at the same time.
    static synchronized AsrModel prepare(Context context, IntConsumer progress) throws IOException {
        if (!BuildConfig.LOCAL_ASR) throw new IOException(context.getString(R.string.local_asr_content_required));
        AsrModel installed = installed(context);
        if (installed != null) return installed;

        File directory = directory(context);
        Files.createDirectories(directory.toPath());
        File model = new File(directory, MODEL);
        File tokens = new File(directory, TOKENS);
        try (var source = context.getAssets().open(CallAsr.MODELS + TOKENS)) {
            Files.copy(source, tokens.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        var partial = directory.toPath().resolve(MODEL + ".part");
        progress.accept(0);
        var connection = (HttpsURLConnection) SOURCE.toURL().openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(25000);
        try {
            if (connection.getResponseCode() != HttpsURLConnection.HTTP_OK
                    || (connection.getContentLengthLong() > 0 && connection.getContentLengthLong() != MODEL_BYTES))
                throw new IOException("Unexpected local speech model response");
            try (var input = connection.getInputStream(); var output = Files.newOutputStream(partial)) {
                byte[] buffer = new byte[65536];
                long bytes = 0;
                int percent = 0;
                for (int count; (count = input.read(buffer)) != -1;) {
                    bytes += count;
                    if (bytes > MODEL_BYTES) throw new IOException("Oversized speech model");
                    output.write(buffer, 0, count);
                    int next = (int) Math.min(99, bytes * 100 / MODEL_BYTES);
                    if (next != percent) {
                        percent = next;
                        progress.accept(next);
                    }
                }
                if (bytes != MODEL_BYTES) throw new IOException("Incomplete speech model");
            }
            Files.move(partial, model.toPath(), StandardCopyOption.REPLACE_EXISTING);
            progress.accept(100);
        } finally {
            connection.disconnect();
            Files.deleteIfExists(partial);
        }
        return new AsrModel(null, model.getAbsolutePath(), tokens.getAbsolutePath());
    }
}
