package com.campusshowcase.host;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

public final class LifeJob extends JobService {
    private static final int PERIODIC = 20161, CHECK = 20162, RECONNECTED = 20164;
    private static final String CHANNEL = "character_life";
    private static final java.util.concurrent.Executor WORK = Executors.newSingleThreadExecutor();
    private static final java.util.concurrent.Executor DISMISSALS = Executors.newSingleThreadExecutor();
    private static final AtomicReference<JobRun> ACTIVE = new AtomicReference<>();
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private final java.util.Map<Integer, JobRun> signals = new java.util.HashMap<>();

    private record JobRun(WorldScope scope, AgentHttp.Control control) {
        boolean stopped(Context context) { return control.isCancelled() || !scope.current(context); }
    }

    static void cancelWorld(WorldScope previous) {
        JobRun job = ACTIVE.get();
        if (job != null && job.scope().equals(previous)) job.control().cancel();
    }

    static void schedule(Context context, boolean checkNow) {
        if (checkNow) appointmentsChanged(context);
        var scheduler = context.getSystemService(JobScheduler.class);
        if (!CharacterLife.backgroundContactEnabled(context)) scheduler.cancel(RECONNECTED);
        if (!needsCheck(context)) {
            scheduler.cancel(PERIODIC);
            scheduler.cancel(CHECK);
            return;
        }
        var periodic = scheduler.getPendingJob(PERIODIC);
        if (periodic == null || periodic.getNetworkType() != JobInfo.NETWORK_TYPE_NONE) {
            scheduler.schedule(new JobInfo.Builder(PERIODIC, new ComponentName(context, LifeJob.class))
                    .setPersisted(true).setPeriodic(900_000L).build());
        }
        if (checkNow) requestCheck(context);
    }

    private static boolean needsCheck(Context context) {
        var settings = WorldScope.settings(context);
        return WorldSimulationEngine.enabled(settings) || NarrativeDirector.enabled(settings)
                || settings.getBoolean(LivingWorld.APPOINTMENT_ENABLED, true)
                || CharacterLife.backgroundContactEnabled(context);
    }

    static void requestCheck(Context context) {
        if (needsCheck(context)) queueCheck(context, CHECK, JobInfo.NETWORK_TYPE_NONE);
    }

    private static void queueCheck(Context context, int id, int network) {
        var scheduler = context.getSystemService(JobScheduler.class);
        var existing = scheduler.getPendingJob(id);
        if (existing == null || existing.getNetworkType() != network) {
            scheduler.schedule(new JobInfo.Builder(id, new ComponentName(context, LifeJob.class))
                    .setPersisted(true).setMinimumLatency(0).setRequiredNetworkType(network).build());
        }
    }

    @Override public boolean onStartJob(JobParameters params) {
        if (params.getJobId() == AppointmentNotifications.JOB) {
            AppointmentNotifications.refresh(this, true, () -> jobFinished(params, false));
            return true;
        }
        appointmentsChanged(this);
        var job = new JobRun(WorldScope.capture(this), new AgentHttp.Control());
        signals.put(params.getJobId(), job);
        WORK.execute(() -> {
            ACTIVE.set(job);
            try {
                BooleanSupplier stopped = () -> job.stopped(this);
                if (params.getJobId() != RECONNECTED) advanceWorld(this, job, stopped);
                if (!stopped.getAsBoolean() && CharacterLife.backgroundContactEnabled(this)) {
                    var connectivity = getSystemService(ConnectivityManager.class);
                    boolean online = connectivity.getActiveNetwork() != null;
                    PhoneClient.open(this).proactive().scan(job.scope(), job.control(), stopped, online);
                    if (!online && !stopped.getAsBoolean() && params.getJobId() != RECONNECTED)
                        queueCheck(this, RECONNECTED, JobInfo.NETWORK_TYPE_ANY);
                }
            }
            catch (Exception error) { Log.w("CharacterLife", "Scheduled scan failed", error); }
            finally {
                ACTIVE.compareAndSet(job, null);
                main.post(() -> {
                    if (signals.remove(params.getJobId(), job)) jobFinished(params, false);
                });
            }
        });
        return true;
    }

    static void advanceForeground(Context context, Runnable complete) {
        appointmentsChanged(context);
        var app = context.getApplicationContext();
        var scope = WorldScope.capture(app);
        var job = new JobRun(scope, new AgentHttp.Control());
        WORK.execute(() -> {
            ACTIVE.set(job);
            try { advanceWorld(app, job, () -> job.stopped(app)); }
            finally { ACTIVE.compareAndSet(job, null); }
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                if (scope.current(app)) complete.run();
            });
        });
    }

    static void appointmentsChanged(Context context) { AppointmentNotifications.refresh(context); }

    private static void advanceWorld(Context context, JobRun job, BooleanSupplier stopped) {
        var scope = job.scope();
        var settings = context.getSharedPreferences("host", Context.MODE_PRIVATE);
        boolean simulate = WorldSimulationEngine.enabled(settings);
        boolean narrative = NarrativeDirector.enabled(settings);
        if (stopped.getAsBoolean() || !simulate && !narrative && !settings.getBoolean(LivingWorld.APPOINTMENT_ENABLED, true)) return;
        try (var store = new PhoneStore(context)) {
            var world = new LivingWorld(context, store);
            if (world.worldSaveId().endsWith(".debug")) return;
            Instant now = world.now();
            if (world.appointmentEnabled()) WorldScope.whenCurrent(context, scope, () -> store.inWorld(scope.worldId(), () -> {
                WorldAppointments.settleDue(store, world, scope.worldId(), now);
                return null;
            }));
            if (simulate) {
                var advance = WorldScope.whenCurrent(context, scope,
                        () -> store.inWorld(scope.worldId(), () -> new WorldSimulationEngine(context, store).advance(world, now)));
                if (advance != null && !advance.completed().isEmpty())
                    AutonomousNarrative.consider(context, scope, new JSONArray(advance.completed()), now, job.control(), stopped);
            } else if (narrative) WorldScope.whenCurrent(context, scope, () -> store.inWorld(scope.worldId(), () -> store.transaction(() -> {
                NarrativeDirector.observe(context, store, world, now);
                return null;
            })));
        } catch (Exception error) {
            Log.w("LivingWorld", "World simulation advance failed", error);
        }
    }

    @Override public boolean onStopJob(JobParameters params) {
        var job = signals.remove(params.getJobId());
        if (job != null) job.control().cancel();
        return true;
    }

    static void deliverCommitted(Context context, PhoneStore store, String person, JSONObject event, boolean visible,
                                 Instant worldNow) throws Exception {
        if (!"COMMITTED".equals(event.optString("status"))) return;
        Instant now = Instant.now();
        String state = event.optString("notification_state");
        if ("EXPIRED".equals(state) || "CANCELLED".equals(state)) return;
        String id = event.getString("message_id");
        String tag = notificationTag(id);
        var manager = context.getSystemService(NotificationManager.class);
        var message = new ProactiveContact.Delivery(event.getString("character"), event.getString("branch"),
                id, event.getString("notification_text"), event.optString("world"));
        var active = active(manager, tag);
        if (!visible) {
            manager.cancel(tag, 1);
            notificationState(store, event, "CANCELLED", now);
        } else if (active != null || event.has("notification_opened_at")) {
            deliveryConfirmed(store, event, active == null ? Instant.parse(event.getString("notification_opened_at"))
                    : Instant.ofEpochMilli(active.getPostTime()));
        } else if (!worldNow.isBefore(Instant.parse(event.getString("expires_at")))) {
            notificationState(store, event, "EXPIRED", now);
        } else {
            if ("POSTING".equals(state)
                    && now.isBefore(Instant.parse(event.getString("notification_updated_at")).plusSeconds(5))) return;
            if ("PENDING".equals(state)) announce(context, message);
            if (!canNotify(context, manager)) {
                if (!"BLOCKED".equals(state)) notificationState(store, event, "BLOCKED", now);
                return;
            }
            notificationState(store, event, "POSTING", now);
            post(context, manager, person, message, tag, event.getString("key"));
            var posted = active(manager, tag);
            if (posted != null) deliveryConfirmed(store, event, Instant.ofEpochMilli(posted.getPostTime()));
        }
    }

    static String notificationTag(String messageId) { return "life:" + messageId; }

    static void notificationDismissed(Context context, String world, String key, String message, Runnable complete) {
        DISMISSALS.execute(() -> {
            try (var store = new PhoneStore(context)) {
                store.inWorld(world, () -> store.transaction(() -> {
                    var event = store.get(CharacterLife.EXECUTION, key);
                    if (event != null && "COMMITTED".equals(event.optString("status"))
                            && message.equals(event.optString("message_id")))
                        deliveryConfirmed(store, event, Instant.now());
                    return null;
                }));
            } catch (Exception error) {
                Log.w("CharacterLife", "Could not record dismissed notification", error);
            } finally {
                complete.run();
            }
        });
    }

    private static StatusBarNotification active(NotificationManager manager, String tag) {
        for (var notification : manager.getActiveNotifications())
            if (tag.equals(notification.getTag()) && notification.getId() == 1) return notification;
        return null;
    }

    private static void deliveryConfirmed(PhoneStore store, JSONObject event, Instant now) throws Exception {
        event.put("status", "DELIVERED").put("delivered_at", now.toString());
        notificationState(store, event, "DELIVERED", now);
    }

    private static void notificationState(PhoneStore store, JSONObject event, String state, Instant now) throws Exception {
        event.put("notification_state", state).put("notification_updated_at", now.toString());
        store.put(CharacterLife.EXECUTION, event.getString("key"), event.getString("character"), event);
    }

    private static boolean canNotify(Context context, NotificationManager manager) {
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                context.getString(R.string.life_title), NotificationManager.IMPORTANCE_DEFAULT));
        var channel = manager.getNotificationChannel(CHANNEL);
        return manager.areNotificationsEnabled() && channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    private static void announce(Context context, ProactiveContact.Delivery message) {
        context.sendBroadcast(new Intent(CharacterLife.ACTION_CHANGED).setPackage(context.getPackageName())
                .putExtra("owner", message.owner()).putExtra("room", message.branch()).putExtra("worldId", message.world()));
    }

    private static void post(Context context, NotificationManager manager, String person,
                             ProactiveContact.Delivery message, String tag, String eventKey) {
        var launch = new Intent(context, MainActivity.class).setAction(CharacterLife.ACTION_OPEN)
                .setData(Uri.parse("dimenlink://life/" + message.id()))
                .putExtra("owner", message.owner()).putExtra("room", message.branch())
                .putExtra("message", message.id()).putExtra("worldId", message.world())
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        var pending = PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_IMMUTABLE);
        var notification = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.sym_action_chat).setContentTitle(person)
                .setContentText(message.text()).setStyle(new Notification.BigTextStyle().bigText(message.text()))
                .setContentIntent(pending).setOnlyAlertOnce(true).setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE);
        var dismiss = new Intent(context, LifeWakeReceiver.class).setAction(LifeWakeReceiver.MESSAGE_DISMISSED)
                .setData(launch.getData()).putExtra("worldId", message.world())
                .putExtra("eventKey", eventKey).putExtra("message", message.id());
        notification.setDeleteIntent(PendingIntent.getBroadcast(context, 0, dismiss, PendingIntent.FLAG_IMMUTABLE));
        manager.notify(tag, 1, notification.build());
    }
}
