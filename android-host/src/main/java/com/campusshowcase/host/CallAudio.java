package com.campusshowcase.host;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.telephony.TelephonyManager;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** One foreground call. Controls run immediately on main, or are posted there by other threads. */
public final class CallAudio implements AutoCloseable {
    public interface Listener {
        void heard(String text);
        /** Cancel the current reply on near-end speech, transient focus loss or playback failure. */
        void interruption();
        /** Normalized RMS of the character WAV at the active playhead, or zero. */
        void level(float value);
        default void progress(int positionMs, int durationMs) {}
        /** Natural EOF. The caller owns the WAV throughout its lifetime. */
        void played();
        void status(String text);
        default void asrUnavailable(String text) { status(text); }
        /** Terminal system interruption. Explicit close does not invoke this callback. */
        default void ended(String reason) {}
    }

    private static final AudioAttributes VOICE = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context context;
    private final AudioManager audio;
    private final Listener listener;
    private final CallEcho echo = new CallEcho();
    private final CallAsr asr;
    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private final AudioFocusRequest focus;
    private boolean started, closed, focused, muted;
    private boolean preferSpeaker = true, forceSpeaker, routed, legacySpeaker, scoRequested;
    private boolean phoneRegistered, devicesRegistered;
    private final Set<Integer> headsets = new HashSet<>();
    private int playbackId;
    private Future<?> loading;
    private MediaPlayer player;
    private int lastPosition;

    public CallAudio(Activity activity, Listener listener) {
        this(activity, listener, AsrVocabularyProvider.from(activity, "", "", ""));
    }

    CallAudio(Activity activity, Listener listener, AsrTextNormalizer normalizer) {
        context = activity.getApplicationContext();
        audio = context.getSystemService(AudioManager.class);
        this.listener = listener;
        asr = new CallAsr(context, main, listener, echo, () -> {
            stopPlayer();
            listener.interruption();
        }, normalizer);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(VOICE).setWillPauseWhenDucked(true)
                .setAcceptsDelayedFocusGain(true)
                .setOnAudioFocusChangeListener(this::focusChanged, main).build();
    }

    public void start() {
        onMain(() -> {
            if (closed) return;
            if (started) {
                if (focused && !muted) asr.start();
                return;
            }
            started = true;
            if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                    == PackageManager.PERMISSION_GRANTED) {
                IntentFilter filter = new IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED);
                if (Build.VERSION.SDK_INT >= 33)
                    context.registerReceiver(phoneReceiver, filter, Context.RECEIVER_EXPORTED);
                else context.registerReceiver(phoneReceiver, filter);
                phoneRegistered = true;
            }
            if (inPhoneCall()) {
                end("phone_call");
                return;
            }
            audio.registerAudioDeviceCallback(devices, main);
            devicesRegistered = true;
            main.postDelayed(checkPhone, 350);
            int result = audio.requestAudioFocus(focus);
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) gainFocus();
            else if (result == AudioManager.AUDIOFOCUS_REQUEST_DELAYED) listener.status("等待音频焦点");
            else end("focus_denied");
        });
    }

    /** Borrow wav until EOF, playback failure, replacement, stop, interruption or close. */
    public void play(File wav, Runnable started) {
        onMain(() -> {
            if (closed) return;
            stopPlayer();
            if (!focused) {
                playbackFailed("尚未获得音频焦点");
                return;
            }
            int id = playbackId;
            loading = files.submit(() -> {
                try {
                    CallEcho.Reference reference = CallEcho.read(wav);
                    main.post(() -> {
                        if (id == playbackId) preparePlayer(wav, reference, started);
                    });
                } catch (IOException | RuntimeException error) {
                    main.post(() -> {
                        if (id == playbackId) playbackFailed(error.getMessage());
                    });
                }
            });
        });
    }

    public void stopPlayback() {
        onMain(() -> { if (!closed) stopPlayer(); });
    }

    public void mute(boolean value) {
        onMain(() -> {
            if (closed || muted == value) return;
            muted = value;
            if (muted) {
                asr.stop();
                listener.status("麦克风已静音");
            } else if (focused) asr.start();
        });
    }

    public void speaker(boolean value) {
        onMain(() -> {
            if (closed) return;
            preferSpeaker = value;
            forceSpeaker = value;
            if (routed) selectRoute();
        });
    }

    @Override public void close() {
        onMain(this::release);
    }

    private void onMain(Runnable run) {
        if (Looper.myLooper() == main.getLooper()) run.run();
        else main.post(run);
    }

    private void preparePlayer(File wav, CallEcho.Reference reference, Runnable started) {
        loading = null;
        try {
            MediaPlayer p = new MediaPlayer();
            player = p;
            p.setAudioAttributes(VOICE);
            p.setDataSource(wav.getAbsolutePath());
            p.setOnPreparedListener(ready -> {
                if (player != ready) return;
                try {
                    ready.start();
                    echo.start(reference, SystemClock.elapsedRealtime());
                    lastPosition = 0;
                    main.post(meter);
                    started.run();
                } catch (RuntimeException error) {
                    playbackFailed(error.getMessage());
                }
            });
            p.setOnCompletionListener(done -> {
                if (player != done) return;
                stopPlayer();
                listener.played();
            });
            p.setOnErrorListener((failed, what, extra) -> {
                if (player == failed) playbackFailed(what + "/" + extra);
                return true;
            });
            p.prepareAsync();
        } catch (IOException | RuntimeException error) {
            playbackFailed(error.getMessage());
        }
    }

    private void playbackFailed(String detail) {
        stopPlayer();
        listener.interruption();
        if (!closed) listener.status("语音播放失败：" + detail);
    }

    private final Runnable meter = new Runnable() {
        @Override public void run() {
            MediaPlayer active = player;
            if (active == null) return;
            float level = 0;
            try {
                int position = active.getCurrentPosition();
                if (active.isPlaying() && position > lastPosition) {
                    level = echo.playbackLevel(position, SystemClock.elapsedRealtime());
                    listener.progress(position, active.getDuration());
                }
                lastPosition = position;
            } catch (IllegalStateException ignored) {
                // A failed or stalled player has no advancing presentation position.
            }
            listener.level(level);
            if (player == active) main.postDelayed(this, 32);
        }
    };

    private void stopPlayer() {
        playbackId++;
        main.removeCallbacks(meter);
        if (loading != null) {
            loading.cancel(true);
            loading = null;
        }
        if (player != null) {
            MediaPlayer old = player;
            player = null;
            echo.stop(SystemClock.elapsedRealtime());
            old.release();
        }
        listener.level(0f);
    }

    private void gainFocus() {
        if (focused) return;
        focused = true;
        legacySpeaker = audio.isSpeakerphoneOn();
        audio.setMode(AudioManager.MODE_IN_COMMUNICATION);
        routed = true;
        selectRoute();
        if (!muted) asr.start();
        else listener.status("麦克风已静音");
    }

    private void focusChanged(int change) {
        if (closed || !started) return;
        if (inPhoneCall()) {
            end("phone_call");
        } else if (change == AudioManager.AUDIOFOCUS_LOSS) {
            end("focus_loss");
        } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
            gainFocus();
        } else if (focused && (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
                change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)) {
            focused = false;
            stopPlayer();
            asr.stop();
            releaseRoute();
            listener.status("音频焦点暂时丢失");
            listener.interruption();
        }
    }

    private boolean inPhoneCall() {
        int mode = audio.getMode();
        if (mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL ||
                mode == AudioManager.MODE_CALL_SCREENING || mode == AudioManager.MODE_CALL_REDIRECT)
            return true;
        if (phoneRegistered) {
            TelephonyManager phone = context.getSystemService(TelephonyManager.class);
            try {
                return phone != null && phone.getCallState() != TelephonyManager.CALL_STATE_IDLE;
            } catch (SecurityException | UnsupportedOperationException ignored) {
                // Mode and focus remain available on devices without telephony.
            }
        }
        return false;
    }

    private final BroadcastReceiver phoneReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String state = intent.getStringExtra(TelephonyManager.EXTRA_STATE);
            if (TelephonyManager.EXTRA_STATE_RINGING.equals(state) ||
                    TelephonyManager.EXTRA_STATE_OFFHOOK.equals(state)) end("phone_call");
        }
    };

    private final Runnable checkPhone = new Runnable() {
        @Override public void run() {
            if (closed) return;
            if (inPhoneCall()) end("phone_call");
            else main.postDelayed(this, 350);
        }
    };

    private void end(String reason) {
        if (closed) return;
        release();
        listener.ended(reason);
    }

    private void release() {
        if (closed) return;
        closed = true;
        main.removeCallbacks(checkPhone);
        stopPlayer();
        echo.clear();
        asr.close();
        files.shutdownNow();
        if (phoneRegistered) context.unregisterReceiver(phoneReceiver);
        if (devicesRegistered) audio.unregisterAudioDeviceCallback(devices);
        releaseRoute();
        if (started) audio.abandonAudioFocusRequest(focus);
    }

    private static int headsetRank(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
            case AudioDeviceInfo.TYPE_BLE_HEADSET:
            case AudioDeviceInfo.TYPE_HEARING_AID: return 2;
            case AudioDeviceInfo.TYPE_WIRED_HEADSET:
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
            case AudioDeviceInfo.TYPE_USB_HEADSET:
            case AudioDeviceInfo.TYPE_USB_DEVICE: return 1;
            default: return 0;
        }
    }

    private final AudioDeviceCallback devices = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
            if (!routed) return;
            for (AudioDeviceInfo dev : added) {
                if (dev.isSink() && headsetRank(dev.getType()) > 0 && !headsets.contains(dev.getId()))
                    forceSpeaker = false;
            }
            selectRoute();
        }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
            if (routed) selectRoute();
        }
    };

    private void selectRoute() {
        List<AudioDeviceInfo> endpoints = Build.VERSION.SDK_INT >= 31
                ? audio.getAvailableCommunicationDevices()
                : Arrays.asList(audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS));
        AudioDeviceInfo best = null, builtin = null;
        int type = preferSpeaker ? AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                : AudioDeviceInfo.TYPE_BUILTIN_EARPIECE;
        headsets.clear();
        for (AudioDeviceInfo dev : endpoints) {
            if (dev.getType() == type) builtin = dev;
            int rank = headsetRank(dev.getType());
            if (rank == 0) continue;
            headsets.add(dev.getId());
            if (best == null || rank > headsetRank(best.getType())) best = dev;
        }
        AudioDeviceInfo selected = best != null && !forceSpeaker ? best : builtin;
        if (Build.VERSION.SDK_INT >= 31) {
            if (selected == null) audio.clearCommunicationDevice();
            else if (!audio.setCommunicationDevice(selected)) listener.status("系统未接受通话输出设备");
        } else {
            boolean sco = selected != null && selected.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO;
            if (sco != scoRequested) {
                if (sco) audio.startBluetoothSco();
                else audio.stopBluetoothSco();
                audio.setBluetoothScoOn(sco);
                scoRequested = sco;
            }
            audio.setSpeakerphoneOn(selected != null && selected.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
        }
    }

    private void releaseRoute() {
        if (!routed) return;
        routed = false;
        if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice();
        else {
            if (scoRequested) {
                audio.stopBluetoothSco();
                audio.setBluetoothScoOn(false);
                scoRequested = false;
            }
            audio.setSpeakerphoneOn(legacySpeaker);
        }
        audio.setMode(AudioManager.MODE_NORMAL);
    }
}
