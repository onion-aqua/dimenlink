package com.campusshowcase.host;

import android.content.Context;
import android.os.CancellationSignal;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

final class ScenePreloader implements AutoCloseable {
    private static final ScheduledThreadPoolExecutor WORKER = new ScheduledThreadPoolExecutor(1, job ->
            new Thread(() -> {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                job.run();
            }, "campus-scene-preload"));

    static { WORKER.setRemoveOnCancelPolicy(true); }

    final RemoteStageContent content;
    private List<RemoteStageContent.Stage> plan = List.of();
    private CancellationSignal cancellation;
    private ScheduledFuture<?> scheduled;

    ScenePreloader(Context context) {
        RemoteStageContent source = null;
        if (RemoteStageContent.available(context)) {
            try { source = new RemoteStageContent(context); }
            catch (Exception error) { Log.w("CampusB7", "Scene preload index is unavailable", error); }
        }
        content = source;
    }

    void schedule(List<RemoteStageContent.Stage> stages, long delayMs, BooleanSupplier cancelled) {
        if (stages.equals(plan)) return;
        close();
        if (stages.isEmpty() || content == null) return;
        plan = List.copyOf(stages);
        var next = plan;
        var request = new CancellationSignal();
        cancellation = request;
        scheduled = WORKER.schedule(() -> preload(next, () -> request.isCanceled() || cancelled.getAsBoolean()),
                delayMs, TimeUnit.MILLISECONDS);
    }

    private void preload(List<RemoteStageContent.Stage> stages, BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || !content.canPrefetch()) return;
        for (var stage : stages) {
            var request = List.of(stage);
            if (cancelled.getAsBoolean()) return;
            if (!content.needsDownload(request)) continue;
            long started = SystemClock.elapsedRealtime();
            try {
                content.download(request, ignored -> {}, cancelled);
                if (!cancelled.getAsBoolean() && !content.needsDownload(request))
                    Log.i("CampusB7", "STAGE_PRELOAD_READY bundle=" + stage.bundle() + " bytes=" + stage.bytes()
                            + " ms=" + (SystemClock.elapsedRealtime() - started));
            } catch (Exception error) {
                if (!cancelled.getAsBoolean()) Log.w("CampusB7", "Scene preload failed for " + stage.bundle(), error);
            }
        }
    }

    @Override public void close() {
        if (cancellation != null) cancellation.cancel();
        if (scheduled != null) scheduled.cancel(false);
        cancellation = null;
        scheduled = null;
        plan = List.of();
    }
}
