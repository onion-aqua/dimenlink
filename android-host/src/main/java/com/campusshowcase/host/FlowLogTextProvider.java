package com.campusshowcase.host;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

public final class FlowLogTextProvider extends ContentProvider {
    static File directory(Context context) { return new File(context.getCacheDir(), "flow-log-clipboard"); }

    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) { return "text/plain"; }

    @Override public String[] getStreamTypes(Uri uri, String filter) {
        return android.content.ClipDescription.compareMimeTypes("text/plain", filter) ? new String[]{"text/plain"} : null;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (!"r".equals(mode) || uri.getPathSegments().size() != 1 || name == null ||
                !name.matches("flow--?[0-9]+\\.txt")) throw new FileNotFoundException();
        return ParcelFileDescriptor.open(new File(directory(getContext()), name), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public AssetFileDescriptor openTypedAssetFile(Uri uri, String mime, Bundle options) throws FileNotFoundException {
        if (!android.content.ClipDescription.compareMimeTypes("text/plain", mime)) throw new FileNotFoundException();
        ParcelFileDescriptor file = openFile(uri, "r");
        return new AssetFileDescriptor(file, 0, file.getStatSize());
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
