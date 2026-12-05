package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

final class ChatSelfie {
    static final int PHOTO_ORDINAL = 2;
    static final String PHOTO_TEXT = "[图片]";
    static final List<String> PHOTO_FIELDS = List.of("kind", "name", "localKey", "mime", "imageSource", "imageType",
            "provider", "model", "scene", "outfit", "photoWorld", "photoStatus");
    private static final Pattern REQUEST = Pattern.compile(
            "(?:^|[，,。！？!?\\s])(?:你|请|帮我|给我|能不能|可以|能|现在|对镜|对着镜子)*\\s*"
            + "(?:拍|发|来|给我)(?:给我|我|一张|张|一下|个|你的|新的)*自拍"
            + "|想看.{0,6}自拍|给我看看你现在的样子|自撮り.{0,8}(?:送っ|撮っ|見せ)"
            + "|(?:send|show|take).{0,12}\\b(?:a|your) selfie",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern REUSE_OR_NEGATION = Pattern.compile(
            "(?:别|不用|不要|不想|无需).{0,8}自拍|(?:上次|上一张|之前|原来).{0,8}自拍|再次?发送上一张|resend\\b",
            Pattern.CASE_INSENSITIVE);

    record Request(SelfieImageApi.Config config, ModelContacts.Person character, String outfit, String scene,
                   String activity, String localTime, boolean mirror, String description) {
        String prompt(boolean hasOutfitReference) {
            return "画一张由" + character.name + "用手机拍摄、刚发给朋友的竖版 3:4 生活自拍，只出现她本人。"
                    + "严格参考第一张图保持脸、发型、瞳色、体型和年龄设定一致，沿用角色原有的日系动画画风。"
                    + (hasOutfitReference ? "第二张图是她当前的穿搭参考，保留衣服颜色、款式和配饰。"
                            : "保留人物参考图明确可见的造型特征。" + outfitHint(outfit))
                    + (scene.isEmpty() ? "背景选择简单的日常环境。" : "拍摄环境是当前所在的" + scene + "。")
                    + (activity.isEmpty() ? "" : "当前状态：" + activity + "。")
                    + (localTime.isEmpty() ? "" : "根据当地时间 " + localTime + "安排自然光线。")
                    + (description.isEmpty() ? "" : "按这些角色性格线索表现表情和姿态：" + description + "。")
                    + (mirror ? "对镜随手自拍，保留镜中视角。" : "手机前置摄像头视角，手持随拍，允许轻微偏斜和近距离透视。")
                    + "背景自然，姿态轻松，构图像聊天里发的照片，画面只包含拍摄内容。";
        }
    }

    record Photo(byte[] bytes, String mime, String extension) {}

    static JSONObject message(JSONObject reply, String id, String sentAt, JSONObject face) throws JSONException {
        return new JSONObject().put("id", id).put("turn_id", reply.getString("turn_id"))
                .put("client_request_id", reply.optString("client_request_id")).put("role", "assistant")
                .put("ordinal", PHOTO_ORDINAL).put("turn_seq", reply.getLong("turn_seq")).put("created_at", sentAt)
                .put("content", PHOTO_TEXT).put("presentation", face);
    }

    static JSONObject separateSavedPhoto(JSONObject reply) throws JSONException {
        JSONObject face = reply.optJSONObject("presentation");
        if (reply.optInt("ordinal") != 1 || face == null || !"SELFIE".equals(face.optString("imageType"))
                || !"ready".equals(face.optString("photoStatus"))) return null;
        var image = new JSONObject();
        for (String key : PHOTO_FIELDS) image.put(key, face.remove(key));
        face.remove("displayText");
        return message(reply, "", reply.optString("created_at"), image);
    }

    static boolean requested(String text) {
        return !REUSE_OR_NEGATION.matcher(text).find() && REQUEST.matcher(text).find();
    }

    static Request request(SelfieImageApi.Config config, ModelContacts.Person owner, String outfit,
                           String scene, String activity, Instant time, ZoneId timezone, String text, String personality) {
        if (config == null || owner == null || owner.portrait == 0) return null;
        String wallTime = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT).withZone(timezone).format(time);
        String description = personality.strip().replaceAll("\\s+", " ");
        int length = Math.min(140, description.codePointCount(0, description.length()));
        return new Request(config, owner, outfit, scene, activity, wallTime,
                text.contains("对镜") || text.contains("镜子"), description.substring(0, description.offsetByCodePoints(0, length)));
    }

    static Photo generate(Context context, Request request, AgentHttp.Control control) throws Exception {
        var references = new ArrayList<SelfieImageApi.Reference>();
        try (var input = context.getResources().openRawResource(request.character().portrait)) {
            references.add(reference(input));
        }
        String outfit = request.outfit();
        if (!outfit.isEmpty()) {
            var equipped = WardrobePacks.preview(context, request.character().id, outfit);
            try (var input = equipped.isFile() ? new java.io.FileInputStream(equipped)
                    : context.getAssets().open("wardrobe-parts/img_cos_" + outfit + "_body.webp")) {
                references.add(reference(input));
            } catch (IOException unavailable) {
                // Current outfit may have no local image. The prompt still carries its known category.
            }
        }
        control.check();
        byte[] bytes = SelfieImageApi.generate(request.config(), request.prompt(references.size() > 1), references, control);
        var bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        String mime = bounds.outMimeType == null ? "" : bounds.outMimeType;
        String extension = switch (mime) {
            case "image/jpeg" -> "jpg";
            case "image/png" -> "png";
            case "image/webp" -> "webp";
            default -> throw new IOException("自拍图片格式无效");
        };
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || (long) bounds.outWidth * bounds.outHeight > 18_000_000)
            throw new IOException("自拍图片分辨率无效");
        var preview = new BitmapFactory.Options();
        preview.inSampleSize = 4;
        Bitmap decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, preview);
        if (decoded == null) throw new IOException("自拍图片无法解码");
        decoded.recycle();
        return new Photo(bytes, mime, extension);
    }

    private static SelfieImageApi.Reference reference(InputStream input) throws IOException {
        Bitmap source = BitmapFactory.decodeStream(input);
        if (source == null) throw new IOException("无法读取参考图");
        int edge = Math.max(source.getWidth(), source.getHeight());
        Bitmap scaled = edge <= 768 ? source : Bitmap.createScaledBitmap(source,
                Math.max(1, source.getWidth() * 768 / edge), Math.max(1, source.getHeight() * 768 / edge), true);
        try (var output = new ByteArrayOutputStream()) {
            if (!scaled.compress(Bitmap.CompressFormat.JPEG, 92, output)) throw new IOException("无法编码参考图");
            return new SelfieImageApi.Reference("image/jpeg", output.toByteArray());
        } finally {
            if (scaled != source) scaled.recycle();
            source.recycle();
        }
    }

    private static String outfitHint(String outfit) {
        if (outfit.contains("-schl-")) return "她现在穿的是学校制服。";
        if (outfit.contains("-trng-")) return "她现在穿的是训练服。";
        if (outfit.contains("-casl-")) return "她现在穿的是日常便服。";
        return "";
    }
}
