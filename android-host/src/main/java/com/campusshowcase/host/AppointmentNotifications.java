package com.campusshowcase.host;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobScheduler;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.concurrent.Executors;

final class AppointmentNotifications {
    static final int JOB = 20163;
    static final int PERMISSION = 2961;
    static final String OPEN = "com.campusshowcase.host.OPEN_APPOINTMENT";
    private static final String CHANNEL = "campus_appointments";
    private static final String TAG_PREFIX = "appointment:";
    private static final java.util.concurrent.Executor WORKER = Executors.newSingleThreadExecutor();
    private static ScheduledWake scheduledWake;

    private record ScheduledWake(String world, Instant boundary, boolean exact) {}
    private AppointmentNotifications() {}

    static void refresh(Context context) { refresh(context, false, null); }

    static void refresh(Context context, boolean rebuildAlarm, Runnable complete) {
        var app = context.getApplicationContext();
        var scope = WorldScope.capture(app);
        WORKER.execute(() -> {
            if (rebuildAlarm) scheduledWake = null;
            try (var store = new PhoneStore(app)) {
                var world = new LivingWorld(app, store);
                WorldScope.whenCurrent(app, scope, () -> {
                    update(app, store, world, scope.worldId());
                    return null;
                });
            } catch (Exception error) {
                Log.w("CampusWorld", "Appointment reminder update failed", error);
            } finally {
                if (complete != null) new Handler(Looper.getMainLooper()).post(complete);
            }
        });
    }

    private static void update(Context context, PhoneStore store, LivingWorld world, String id) throws Exception {
        Instant now = world.now(id);
        Instant next = null;
        var manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                context.getString(R.string.appointment_notification_title), NotificationManager.IMPORTANCE_DEFAULT));
        var channel = manager.getNotificationChannel(CHANNEL);
        boolean allowed = manager.areNotificationsEnabled() && channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
        var sent = context.getSharedPreferences("appointment-reminders", Context.MODE_PRIVATE);
        var active = new HashSet<String>();
        if (world.appointmentEnabled()) for (var saved : WorldAppointments.list(store, id)) {
            if (saved.status() != WorldAppointments.Status.confirmed || !world.appointmentOnActiveRoute(saved)) continue;
            var booking = WorldAppointments.refresh(store, world, saved, now);
            if (booking.status() != WorldAppointments.Status.confirmed) continue;
            Instant boundary = now.isBefore(booking.start()) ? booking.start() : booking.end();
            if (next == null || boundary.isBefore(next)) next = boundary;
            if (booking.playerArrivedAt() != null || booking.reminderSuppressed()) continue;
            if (now.isBefore(booking.start())) {
                Instant approaching = booking.start().minus(Duration.ofMinutes(45));
                if (CharacterLife.backgroundContactEnabled(context) && now.isBefore(approaching)
                        && approaching.isBefore(next)) next = approaching;
            } else if (booking.active(now) && booking.charactersArrivedAt() != null) {
                String tag = TAG_PREFIX + id + "/" + booking.id() + "/" + booking.revision();
                active.add(tag);
                if (allowed && !sent.getBoolean(tag, false)) {
                    post(context, manager, world, booking, tag, now);
                    sent.edit().putBoolean(tag, true).apply();
                }
            }
        }
        for (var item : manager.getActiveNotifications()) {
            String tag = item.getTag();
            if (tag != null && tag.startsWith(TAG_PREFIX) && !active.contains(tag)) manager.cancel(tag, item.getId());
        }
        scheduleNext(context, id, now, next);
    }

    private static void scheduleNext(Context context, String world, Instant now, Instant next) {
        var alarm = context.getSystemService(AlarmManager.class);
        var intent = new Intent(context, LifeWakeReceiver.class).setAction(LifeWakeReceiver.APPOINTMENT_DUE);
        int flags = PendingIntent.FLAG_IMMUTABLE;
        if (next == null || world.endsWith(".debug")) {
            var wake = PendingIntent.getBroadcast(context, JOB, intent, flags | PendingIntent.FLAG_NO_CREATE);
            if (wake != null) {
                alarm.cancel(wake);
                wake.cancel();
            }
            scheduledWake = null;
            return;
        }
        boolean exact = Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms();
        var wake = new ScheduledWake(world, next, exact);
        if (wake.equals(scheduledWake)) return;
        var pending = PendingIntent.getBroadcast(context, JOB, intent, flags);
        long trigger = SystemClock.elapsedRealtime() + Math.max(1L, Duration.between(now, next).toMillis());
        if (exact) {
            try {
                alarm.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pending);
            } catch (SecurityException revoked) {
                exact = false;
            }
        }
        if (!exact) alarm.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pending);
        scheduledWake = new ScheduledWake(world, next, exact);
        var oldJobs = context.getSystemService(JobScheduler.class);
        if (oldJobs.getPendingJob(JOB) != null) oldJobs.cancel(JOB);
    }

    private static void post(Context context, NotificationManager manager, LivingWorld world,
                             WorldAppointments.Appointment booking, String tag, Instant now) {
        var character = ModelContacts.find(booking.character());
        var scene = world.scene(booking.scene());
        String text = context.getString(R.string.appointment_notification_body,
                character == null ? booking.character() : character.name,
                scene == null ? booking.scene() : scene.displayName(), booking.title());
        var link = new Intent(context, MainActivity.class).setAction(OPEN)
                .setData(new Uri.Builder().scheme("dimenlink").authority("appointment")
                        .appendPath(booking.worldId()).appendPath(booking.id()).build())
                .putExtra("worldId", booking.worldId()).putExtra("appointmentId", booking.id())
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        var pending = PendingIntent.getActivity(context, 0, link, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        manager.notify(tag, 1, new Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(context.getString(R.string.appointment_notification_title))
                .setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text)).setContentIntent(pending)
                .setCategory(Notification.CATEGORY_REMINDER).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setOnlyAlertOnce(true).setAutoCancel(true).setTimeoutAfter(Math.max(1, Duration.between(now, booking.end()).toMillis()))
                .build());
    }
}
