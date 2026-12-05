package com.campusshowcase.host;

import android.content.Context;
import android.net.Uri;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.json.JSONException;
import org.json.JSONObject;

final class WardrobePacks {
    private WardrobePacks() {}

    static File root(Context context) {
        File storage = context.getExternalFilesDir(null);
        return new File(storage == null ? context.getFilesDir() : storage, "wardrobe-packs");
    }

    static File preview(Context context, String role, String outfit) {
        return new File(new File(new File(root(context), role), "previews"), outfit + ".webp");
    }

    static void install(Context context, Uri file) throws IOException, JSONException {
        try (var input = context.getContentResolver().openInputStream(file)) {
            if (input == null) throw new IOException("Missing wardrobe document");
            install(context, input, null);
        }
    }

    static void install(Context context, InputStream input, String expectedRole) throws IOException, JSONException {
        File root = root(context);
        Files.createDirectories(root.toPath());
        File incoming = Files.createTempDirectory(root.toPath(), ".import-").toFile();
        try {
            try (var zip = new ZipInputStream(input)) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    String name = entry.getName();
                    if (name.equals("models.bundle") || name.equals("catalog.json")
                            || name.matches("previews/[a-z0-9]+-[a-z0-9]+-[0-9]+\\.webp")) {
                        var target = new File(incoming, name);
                        Files.createDirectories(target.toPath().getParent());
                        Files.copy(zip, target.toPath());
                    }
                    zip.closeEntry();
                }
            }
            var indexFile = new File(incoming, "catalog.json");
            var index = new JSONObject(new String(Files.readAllBytes(indexFile.toPath()), StandardCharsets.UTF_8));
            String role = index.getString("role");
            var outfits = index.getJSONArray("entries");
            if (!role.matches("[a-z0-9]+") || (expectedRole != null && !expectedRole.equals(role)) || outfits.length() == 0
                    || new File(incoming, "models.bundle").length() == 0)
                throw new IOException("Incomplete wardrobe package");
            if (index.has("bundleSha256")) {
                String expected = index.getString("bundleSha256");
                if (!expected.matches("[0-9a-f]{64}") || index.getInt("minimumVersionCode") > BuildConfig.VERSION_CODE)
                    throw new IOException("Unsupported wardrobe content version");
                if (!expected.equals(digest(new File(incoming,"models.bundle")))) throw new IOException("Wardrobe bundle checksum mismatch");
            }
            for (int i = 0; i < outfits.length(); i++) {
                var outfit = outfits.getJSONObject(i);
                if (!outfit.getString("id").matches(role + "-[a-z0-9]+-[0-9]+"))
                    throw new IOException("Outfit belongs to a different wardrobe package");
            }
            replace(root, incoming, role);
        } finally {
            delete(incoming);
        }
    }

    static String digest(File file) throws IOException {
        var digest = StoryPackageValidation.sha256();
        byte[] block = new byte[65536];
        try (var input = Files.newInputStream(file.toPath())) {
            for (int count; (count = input.read(block)) != -1;) digest.update(block,0,count);
        }
        return StoryPackageValidation.hex(digest.digest());
    }

    private static synchronized void replace(File root, File incoming, String role) throws IOException {
        try (var channel = FileChannel.open(new File(root, ".lock").toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            var target = new File(root, role);
            File previous = new File(root, ".previous-" + role);
            if (previous.exists() && !target.exists()) Files.move(previous.toPath(), target.toPath());
            delete(previous);
            if (target.exists()) Files.move(target.toPath(), previous.toPath());
            try {
                Files.move(incoming.toPath(), target.toPath());
            } catch (IOException error) {
                if (previous.exists()) Files.move(previous.toPath(), target.toPath());
                throw error;
            }
            delete(previous);
        }
    }

    static synchronized void remove(Context context, String role) throws IOException {
        if (!role.matches("[a-z0-9]+")) throw new IOException("Invalid wardrobe role");
        File root = root(context);
        try (var channel = FileChannel.open(new File(root, ".lock").toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            File installed = new File(root, role);
            delete(installed);
            File previous = new File(root, ".previous-" + role);
            delete(previous);
            if (installed.exists() || previous.exists()) throw new IOException("Could not remove wardrobe pack");
        }
    }

    private static void delete(File file) {
        var children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        file.delete();
    }
}
