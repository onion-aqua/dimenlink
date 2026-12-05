package com.campusshowcase.host;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;

public final class EncounterHostService extends Service {
    private final Binder binding = new Binder();

    @Override public IBinder onBind(Intent intent) { return binding; }
}
