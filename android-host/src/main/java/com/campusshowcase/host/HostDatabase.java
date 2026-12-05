package com.campusshowcase.host;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.room.Dao;
import androidx.room.Database;
import androidx.room.Entity;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.room.Update;
import java.util.List;

@Database(entities = {HostDatabase.Cache.class, HostDatabase.Turn.class}, version = 1, exportSchema = false)
abstract class HostDatabase extends RoomDatabase {
    static HostDatabase open(Context context) {
        return Room.databaseBuilder(context, HostDatabase.class, "campus-host.db").build();
    }

    @Entity(primaryKeys = {"scope", "key"})
    static class Cache {
        @NonNull public String scope = "", key = "";
        public String value;

        Cache(String scope, String key, String value) {
            this.scope = scope;
            this.key = key;
            this.value = value;
        }
    }

    @Entity(tableName = "outbox")
    static class Turn {
        @androidx.room.PrimaryKey @NonNull public String requestId = "";
        public String scope, branchId, characterId, text, turnId, speechId, behavior, error;
        public String partial = "", state = "pending";
        public long createdAt, revision = -1, cursor;
        public boolean speech, interrupt;
    }

    @Dao
    interface Store {
        @Query("SELECT value FROM Cache WHERE scope = :scope AND `key` = :key")
        String read(String scope, String key);

        @Insert(onConflict = OnConflictStrategy.REPLACE)
        void cache(Cache cache);

        @Insert(onConflict = OnConflictStrategy.REPLACE)
        void save(Turn turn);

        @Update
        int update(Turn turn);

        @Query("SELECT * FROM outbox WHERE scope = :scope AND branchId = :branch ORDER BY createdAt, requestId")
        List<Turn> turns(String scope, String branch);

        @Query("SELECT * FROM outbox WHERE scope = :scope AND state = 'pending' ORDER BY createdAt, requestId")
        List<Turn> pending(String scope);

        @Query("SELECT * FROM outbox WHERE scope = :scope AND requestId = :id")
        Turn find(String scope, String id);

        @Query("DELETE FROM outbox WHERE requestId = :id")
        void remove(String id);
    }

    abstract Store store();
}
