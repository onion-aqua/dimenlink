package com.campusshowcase.host;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.net.Uri;
import android.view.View;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

final class FlowLogClipboard {
    private final View owner;

    FlowLogClipboard(View owner) {
        this.owner = owner;
    }

    boolean copy(FlowLog.Detail detail) {
        if (!owner.isAttachedToWindow() || !owner.hasWindowFocus()) return false;
        Context context = owner.getContext();
        File written = null;
        try {
            String label = context.getString(R.string.shell_logs_clipboard_label, detail.summary.id);
            ClipData clip;
            if (detail.jsonText.length() <= 64 * 1024) {
                clip = ClipData.newPlainText(label, detail.jsonText);
            } else {
                // Keep the text out of the Binder transaction. Paste targets read it as text/plain.
                File directory = FlowLogTextProvider.directory(context);
                Files.createDirectories(directory.toPath());
                written = File.createTempFile("flow-", ".txt", directory);
                Files.write(written.toPath(), detail.jsonText.getBytes(StandardCharsets.UTF_8));
                Uri uri = new Uri.Builder().scheme("content").authority(context.getPackageName() + ".flowlog")
                        .appendPath(written.getName()).build();
                clip = ClipData.newUri(context.getContentResolver(), label, uri);
            }
            context.getSystemService(ClipboardManager.class).setPrimaryClip(clip);
            File[] previous = FlowLogTextProvider.directory(context).listFiles();
            if (previous != null) {
                for (File file : previous) if (!file.equals(written)) file.delete();
            }
            return true;
        } catch (IOException | RuntimeException error) {
            if (written != null) written.delete();
            return false;
        }
    }
}
