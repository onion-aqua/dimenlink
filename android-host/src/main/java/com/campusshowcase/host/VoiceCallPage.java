package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

final class VoiceCallPage extends LinearLayout {
    private final GlassUi glass;
    private final TextView status, spoken, response;
    private final CallControls actions;

    VoiceCallPage(Context context, GlassUi glass, String name, ModelContacts.Person person, boolean video,
                  Runnable toggleMic, Runnable toggleSpeaker, Runnable hangup, Runnable upgradeVideo) {
        super(context);
        this.glass = glass;
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_HORIZONTAL);
        setPadding(dp(20), dp(20), dp(20), dp(10));
        addView(label(video ? getContext().getString(R.string.shell_video_call) : getContext().getString(R.string.shell_voice_call), 17, false));
        addView(new View(context), new LayoutParams(1, 0, .45f));
        ImageView face = glass.fullGlass() ? new GlassPortrait(context, glass, 0xbde3f4e7) : new ImageView(context);
        face.setImageResource(person == null ? R.drawable.campus_chat_logo : person.portrait);
        face.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (!glass.fullGlass()) {
            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(0xffe3f4e7);
            face.setBackground(circle);
        }
        face.setClipToOutline(true);
        addView(face, new LayoutParams(dp(104), dp(104)));
        TextView identity = label(name, 24, true);
        identity.setGravity(Gravity.CENTER);
        identity.setPadding(0, dp(10), 0, dp(4));
        addView(identity);
        status = label(getContext().getString(R.string.shell_connecting), 15, false);
        status.setGravity(Gravity.CENTER);
        addView(status);

        ScrollView scroll = ElasticViewport.vertical(context);
        LinearLayout captions = new LinearLayout(context);
        captions.setPadding(dp(8), dp(16), dp(8), dp(12));
        captions.setOrientation(VERTICAL);
        spoken = label("", 15, false);
        response = label("", 17, false);
        response.setPadding(0, dp(8), 0, 0);
        captions.addView(spoken);
        captions.addView(response);
        scroll.addView(captions);
        addView(ElasticViewport.wrap(scroll), new LayoutParams(-1,0,1));

        actions = new CallControls(context, glass, false, toggleMic, toggleSpeaker, hangup, upgradeVideo);
        addView(actions, new LayoutParams(-1, -2));
    }

    void controls(boolean available, boolean muted, boolean speaker) {
        actions.update(available, muted, speaker);
    }
    void status(String value) { status.setText(statusText(getContext(), value)); }

    static String statusText(Context context, String value) {
        if (value == null) return null;
        int label = switch (value) {
            case "正在倾听", "正在聆听" -> R.string.shell_call_listening;
            case "正在准备本地语音识别" -> R.string.shell_call_preparing_asr;
            case "正在回复…" -> R.string.shell_reply_generating;
            case "本轮仅显示文字" -> R.string.shell_call_reply_text_only;
            case "正在播放" -> R.string.shell_call_playing;
            case "服务端取消未确认" -> R.string.shell_call_cancel_unconfirmed;
            case "通话请求未完成" -> R.string.shell_call_request_failed;
            case "等待音频焦点" -> R.string.shell_call_audio_wait;
            case "麦克风已静音" -> R.string.shell_call_mic_muted;
            case "音频焦点暂时丢失" -> R.string.shell_call_audio_focus_lost;
            case "系统未接受通话输出设备" -> R.string.shell_call_route_failed;
            case "本地识别积压，本段语音未转写" -> R.string.shell_call_asr_backlog;
            default -> 0;
        };
        return label == 0 ? value : context.getString(label);
    }
    void restoreConversation(VoiceCallPage previous) {
        status.setText(previous.status.getText());
        spoken.setText(previous.spoken.getText());
        response.setText(previous.response.getText());
    }
    void transcript(String user, String reply) { spoken.setText(user); response.setText(reply); }

    private TextView label(String value, int size, boolean bold) {
        TextView text = new TextView(getContext());
        text.setText(value);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        glass.text(text,size,0xff183e32);
        return text;
    }
    private int dp(int units) { return Math.round(units * getResources().getDisplayMetrics().density); }
}
