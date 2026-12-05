package com.campusshowcase.host;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class LifeWakeReceiver extends BroadcastReceiver {
    static final String APPOINTMENT_DUE = "com.dimenlink.agent.APPOINTMENT_DUE";
    static final String MESSAGE_DISMISSED = "com.dimenlink.agent.LIFE_MESSAGE_DISMISSED";

    @Override public void onReceive(Context context, Intent intent) {
        var app = context.getApplicationContext();
        var pending = goAsync();
        if (MESSAGE_DISMISSED.equals(intent.getAction())) {
            LifeJob.notificationDismissed(app, intent.getStringExtra("worldId"),
                    intent.getStringExtra("eventKey"), intent.getStringExtra("message"), pending::finish);
            return;
        }
        AppointmentNotifications.refresh(app, true, () -> {
            try {
                LifeJob.requestCheck(app);
            } finally {
                pending.finish();
            }
        });
    }
}
