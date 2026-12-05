package com.campusshowcase.host;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** V3 is a sequence of length-prefixed UTF-8 rows. The zero-length terminator is covered by the digest. */
final class WorldBackupStream {
    static final int FORMAT = -3;
    static final long MAX_BYTES = 1L << 30;
    static final int MAX_ROWS = 1_000_000, MAX_ROW = 24 << 20;

    private static final class Bounds {
        long bytes;
        int records;
        void add(int length) throws IOException {
            if (length < 1 || length > MAX_ROW || ++records > MAX_ROWS || (bytes += 4L + length) > MAX_BYTES)
                throw new IOException("backup_size");
        }
    }

    static int export(Context context, PhoneStore store, OutputStream destination) throws Exception {
        var sink = new DataOutputStream(new BufferedOutputStream(destination, 65536));
        sink.writeInt(WorldBackup.MAGIC);
        sink.writeInt(FORMAT);
        var digest = MessageDigest.getInstance("SHA-256");
        var frames = new DataOutputStream(new DigestOutputStream(sink, digest));
        frames.writeUTF(WorldBackup.resourceVersions(context));
        var bounds = new Bounds();
        WorldBackup.visit(context, store, row -> {
            byte[] bytes = row.json().toString().getBytes(StandardCharsets.UTF_8);
            bounds.add(bytes.length);
            frames.writeInt(bytes.length);
            frames.write(bytes);
        });
        frames.writeInt(0);
        sink.write(digest.digest());
        sink.flush();
        return bounds.records;
    }

    static WorldBackup.Restore restore(Context context, PhoneStore store, DataInputStream input) throws Exception {
        var path = Files.createTempFile(context.getCacheDir().toPath(), "world-verify-", ".tmp");
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            var source = new DataInputStream(new BufferedInputStream(input, 65536));
            var frames = new DataInputStream(new DigestInputStream(source, digest));
            if (!WorldBackup.resourceVersions(context).equals(frames.readUTF())) throw new IOException("backup_version");
            var bounds = new Bounds();
            byte[] block = new byte[65536];
            try (var spool = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(path), 65536))) {
                for (int length; (length = frames.readInt()) != 0;) {
                    bounds.add(length);
                    spool.writeInt(length);
                    int remaining = length;
                    while (remaining > 0) {
                        int count = Math.min(remaining, block.length);
                        frames.readFully(block, 0, count);
                        spool.write(block, 0, count);
                        remaining -= count;
                    }
                }
            }
            byte[] expected = new byte[32];
            source.readFully(expected);
            if (!MessageDigest.isEqual(expected, digest.digest()) || source.read() != -1)
                throw new IOException("backup_checksum");
            return apply(context, store, path, bounds.records);
        } finally { Files.deleteIfExists(path); }
    }

    private static WorldBackup.Restore apply(Context context, PhoneStore store, Path spool, int count) throws Exception {
        var files = new ArrayList<Path>();
        var worlds = new ArrayList<String>();
        var settings = WorldScope.settings(context).edit();
        try (var rows = new DataInputStream(new BufferedInputStream(Files.newInputStream(spool), 65536))) {
            store.transaction(() -> {
                var db = store.getWritableDatabase();
                db.execSQL("CREATE TEMP TABLE archive_ref(w TEXT,k TEXT,id TEXT,o TEXT,ref TEXT,linked TEXT,n INTEGER,PRIMARY KEY(w,k,id)) WITHOUT ROWID");
                db.execSQL("CREATE INDEX temp.archive_owner ON archive_ref(w,k,o)");
                try (var insert = db.compileStatement("INSERT INTO archive_ref VALUES(?,?,?,?,?,?,?)")) {
                    WorldBackup.Row card = null;
                    for (int i = 0; i < count; i++) {
                        byte[] bytes = new byte[rows.readInt()];
                        rows.readFully(bytes);
                        var row = WorldBackup.Row.read(new JSONObject(new String(bytes, StandardCharsets.UTF_8)));
                        String w = row.world(), k = row.kind(), id = row.id(), o = row.owner();
                        var data = row.data();
                        String ref = "", linked = "";
                        int records = 0;
                        if (id.isBlank()) throw new IOException("backup_format");
                        if (card != null && !(w.isEmpty() && k.equals("backup_card_asset"))) throw new IOException("backup_card_resource_missing");
                        if (w.isEmpty()) {
                            if (k.equals("backup_unresolved")) {
                                String kind = data.getString("kind"), key = data.getString("id");
                                var marker = data.getJSONObject("marker");
                                if (!PhoneStore.isWorldKind(kind) || !id.equals(new JSONArray(List.of(kind, key)).toString())
                                        || !kind.equals(marker.optString("kind")) || !key.equals(marker.optString("id")))
                                    throw new IOException("backup_unresolved_reference");
                                WorldBackup.restoreLocal(store, kind, key, data.getString("owner"), data.getJSONObject("data"));
                                WorldBackup.restoreLocal(store, "world_migration_pending", id, kind, marker);
                            } else if (k.equals("backup_card_asset")) {
                                restoreCard(context, card, row, files);
                                card = null;
                            } else {
                                if (!WorldBackup.GLOBAL.contains(k)) throw new IOException("backup_kind");
                                if (k.equals("world_registry")) {
                                    var world = WorldRegistry.Entry.read(data);
                                    if (!id.equals(world.id()) || !WorldBackup.validWorld(id)) throw new IOException("backup_world");
                                    if (store.get(k, id) != null && (!id.equals(LivingWorld.DEFAULT_WORLD) ||
                                            exists(db, "SELECT 1 FROM world_records WHERE world_id=? LIMIT 1", id) ||
                                            exists(db, "SELECT 1 FROM local_records WHERE kind='world_checkpoint' AND owner=? LIMIT 1", id)))
                                        throw new IOException("backup_world_conflict");
                                    worlds.add(id);
                                    ref = world.parent(); linked = world.checkpoint();
                                    store.put(k, id, o, data);
                                } else {
                                    if (k.equals("card")) { WorldBackup.cardFile(data); card = row; }
                                    if (k.equals("world_checkpoint")) {
                                        var point = WorldCheckpoint.Entry.read(data);
                                        if (!id.equals(point.id()) || !o.equals(point.world())) throw new IOException("backup_checkpoint_reference");
                                        records = point.records();
                                    }
                                    WorldBackup.restoreLocal(store, k, id, o, data);
                                }
                            }
                        } else if (k.equals("backup_room")) {
                            ref = data.getString("branchId");
                            settings.putString(PhoneStore.roomKey(w, id), ref);
                        } else {
                            if (!PhoneStore.isWorldKind(k) || WorldBackup.TASKS.contains(k)) throw new IOException("backup_kind");
                            if (!exists(db, "SELECT 1 FROM archive_ref WHERE w='' AND k='world_registry' AND id=?", w))
                                throw new IOException("backup_world_reference");
                            if (k.equals(WorldAppointments.KIND) && !w.equals(data.optString("worldId"))) throw new IOException("backup_appointment_world");
                            if (k.equals("world_encounter_transcript")) ref = data.optString("sharedEventId");
                            PhoneStore.insertWorldRow(db, w, k, id, o, data.toString());
                        }
                        insert.bindString(1,w); insert.bindString(2,k); insert.bindString(3,id); insert.bindString(4,o);
                        insert.bindString(5,ref); insert.bindString(6,linked); insert.bindLong(7,records);
                        insert.executeInsert();
                    }
                    if (card != null) throw new IOException("backup_card_resource_missing");
                }
                validate(db);
                db.execSQL("DROP TABLE temp.archive_ref");
                return null;
            });
        } catch (Exception failure) {
            for (var file : files) Files.deleteIfExists(file);
            throw failure;
        }
        settings.apply();
        return new WorldBackup.Restore(List.copyOf(worlds), count);
    }

    private static boolean exists(SQLiteDatabase db, String sql, String... args) {
        try (var cursor = db.rawQuery(sql, args)) { return cursor.moveToFirst(); }
    }

    private static void validate(SQLiteDatabase db) throws IOException {
        missing(db, "a.k='world_registry' AND a.ref<>''", "b.w='' AND b.k='world_registry' AND b.id=a.ref", "backup_world_reference");
        missing(db, "a.k='world_registry' AND a.linked<>''", "b.w='' AND b.k='world_checkpoint' AND b.id=a.linked AND b.o=a.ref", "backup_checkpoint_reference");
        missing(db, "a.k='world_checkpoint'", "b.w='' AND b.k='world_registry' AND b.id=a.o", "backup_checkpoint_reference");
        missing(db, "a.k='world_checkpoint'", "b.w='' AND b.k='world_checkpoint_snapshot' AND b.id=a.id AND b.o=a.o", "backup_checkpoint_reference");
        missing(db, "a.k='world_checkpoint_snapshot'", "b.w='' AND b.k='world_checkpoint' AND b.id=a.id AND b.o=a.o", "backup_checkpoint_reference");
        missing(db, "a.k='world_checkpoint_row'", "b.w='' AND b.k='world_checkpoint' AND b.id=a.o", "backup_checkpoint_reference");
        if (exists(db,"SELECT 1 FROM archive_ref a WHERE k='world_checkpoint' AND n<>(SELECT count(*) FROM archive_ref b WHERE b.w='' AND b.k='world_checkpoint_row' AND b.o=a.id) LIMIT 1"))
            throw new IOException("backup_checkpoint_reference");
        missing(db, "a.k IN ('turn','inherited','world_encounter_transcript')", "b.w=a.w AND b.k='branch' AND b.id=a.o", "backup_branch_reference");
        missing(db, "a.k='backup_room'", "b.w=a.w AND b.k='branch' AND b.id=a.ref AND b.o=a.id", "backup_branch_reference");
        missing(db, "a.k='world_encounter_transcript' AND a.ref<>''", "b.w=a.w AND b.k='world_encounter_group' AND b.id=a.ref", "backup_shared_reference");
    }

    private static void missing(SQLiteDatabase db, String filter, String target, String error) throws IOException {
        if (exists(db, "SELECT 1 FROM archive_ref a WHERE " + filter
                + " AND NOT EXISTS (SELECT 1 FROM archive_ref b WHERE " + target + ") LIMIT 1")) throw new IOException(error);
    }

    private static void restoreCard(Context context, WorldBackup.Row card, WorldBackup.Row asset, List<Path> installed) throws Exception {
        if (card == null || !WorldBackup.cardFile(card.data()).equals(asset.id()) || !card.id().equals(asset.owner()))
            throw new IOException("backup_card_resource_missing");
        var folder = Files.createDirectories(WorldBackup.cardFolder(context));
        byte[] document = WorldBackup.sanitize(asset.data().getJSONObject("document")).toString().getBytes(StandardCharsets.UTF_8);
        if (document.length > CharacterCardFile.JSON_LIMIT) throw new IOException("backup_card_size");
        WorldBackup.installCard(folder.resolve(asset.id() + ".json"), document, installed);
        if (card.data().optBoolean("has_cover")) {
            byte[] png = android.util.Base64.decode(asset.data().getString("cover"), android.util.Base64.DEFAULT);
            if (png.length < 8 || png.length > 10 * 1024 * 1024 || png[0] != (byte)0x89 || png[1] != 'P' || png[2] != 'N' || png[3] != 'G')
                throw new IOException("backup_card_cover");
            WorldBackup.installCard(folder.resolve(asset.id() + ".png"), png, installed);
        }
    }

    private WorldBackupStream() {}
}
