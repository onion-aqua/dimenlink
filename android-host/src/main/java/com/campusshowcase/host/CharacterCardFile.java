package com.campusshowcase.host;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.InflaterInputStream;
import org.json.JSONObject;

final class CharacterCardFile {
    static final int FILE_LIMIT = 24 * 1024 * 1024;
    static final int JSON_LIMIT = 4 * 1024 * 1024;
    private static final int ENCODED_LIMIT = 4 * ((JSON_LIMIT + 2) / 3);
    private static final byte[] PNG = {(byte) 0x89, 80, 78, 71, 13, 10, 26, 10};
    private static final String CCV3 = "chara_card_v3";
    private static final String KEY = "ccv3";
    static final String NAMESPACE = "com.dimenlink.agent";

    private record Png(byte[] image, byte[] v3, byte[] legacy) {}

    static byte[] read(InputStream input, int limit) throws IOException {
        var result = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int count; (count = input.read(buffer)) != -1;) {
            if (result.size() + count > limit) throw new IOException("文件超过大小限制");
            result.write(buffer, 0, count);
        }
        return result.toByteArray();
    }

    static JSONObject empty(JSONObject data) throws Exception {
        return new JSONObject().put("spec", CCV3).put("spec_version", "3.0").put("data", data);
    }

    static CharacterCardFile parse(byte[] bytes) throws Exception {
        Png png = isPng(bytes) ? png(bytes, true) : null;
        byte[] json = png == null ? bytes : png.v3 != null ? png.v3 : png.legacy;
        if (json == null) throw new IOException("PNG 中没有人物卡数据");
        JSONObject imported = object(json);
        String originalSpec = imported.optString("spec");
        JSONObject card;
        if (imported.optJSONObject("data") == null) {
            card = empty(imported);
        } else {
            card = imported;
            if (!CCV3.equals(card.optString("spec"))) card.put("spec_version", "3.0");
            card.put("spec", CCV3);
        }
        String source = imported == card && imported.has("data")
                ? originalSpec.equals("chara_card_v2") ? "v2" : "v3" : "v1";
        return new CharacterCardFile(card, png == null ? null : png.image, source);
    }

    static JSONObject object(byte[] bytes) throws Exception {
        String data = new String(bytes, StandardCharsets.UTF_8);
        return new JSONObject(data.startsWith("\ufeff") ? data.substring(1) : data);
    }

    static byte[] cover(byte[] image) throws IOException {
        if (!isPng(image)) throw new IOException("请选择 PNG 图片");
        return png(image, false).image;
    }

    private static boolean isPng(byte[] bytes) {
        return bytes.length >= PNG.length && Arrays.equals(PNG, Arrays.copyOf(bytes, PNG.length));
    }

    private static Png png(byte[] bytes, boolean readCard) throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        var image = new ByteArrayOutputStream();
        image.write(PNG, 0, PNG.length);
        byte[] v3 = null, legacy = null;
        int start = PNG.length;
        while (start <= bytes.length - 12) {
            int length = buffer.getInt(start);
            if (length < 0 || length > bytes.length - start - 12)
                throw new IOException("PNG 数据不完整");
            int begin = start + 8;
            int end = begin + length;
            String type = new String(bytes, start + 4, 4, StandardCharsets.US_ASCII);
            int keywordEnd = begin;
            String keyword = "";
            if (type.equals("tEXt") || type.equals("zTXt") || type.equals("iTXt")) {
                while (keywordEnd < Math.min(end, begin + 80) && bytes[keywordEnd] != 0) keywordEnd++;
                keyword = new String(bytes, begin, keywordEnd - begin, StandardCharsets.US_ASCII);
            }
            if (KEY.equals(keyword) || "chara".equals(keyword)) {
                if (readCard && KEY.equals(keyword)) v3 = decode(bytes, keywordEnd + 1, end, type);
                if (readCard && "chara".equals(keyword)) legacy = Arrays.copyOfRange(bytes, start, end);
            } else {
                image.write(bytes, start, length + 12);
            }
            start = end + 4;
            if (type.equals("IEND")) {
                if (v3 == null && legacy != null) legacy = decodeLegacy(legacy);
                return new Png(image.toByteArray(), v3, legacy);
            }
        }
        throw new IOException("PNG 缺少结束数据");
    }

    private static byte[] decodeLegacy(byte[] chunk) throws IOException {
        String type = new String(chunk, 4, 4, StandardCharsets.US_ASCII);
        return decode(chunk, 14, chunk.length, type);
    }

    private static byte[] decode(byte[] bytes, int start, int end, String type) throws IOException {
        boolean compressed = type.equals("zTXt");
        if (compressed) start++;
        if (type.equals("iTXt")) {
            if (start + 4 > end) throw new IOException("PNG 人物卡数据无效");
            compressed = bytes[start] == 1;
            start += 2;
            for (int field = 0; field < 2; field++) {
                while (start < end && bytes[start] != 0) start++;
                start++;
            }
        }
        if (start > end || end - start > FILE_LIMIT) throw new IOException("PNG 人物卡数据无效");
        try {
            byte[] encoded;
            if (compressed) {
                try (var input = new InflaterInputStream(new ByteArrayInputStream(bytes, start, end - start))) {
                    encoded = read(input, ENCODED_LIMIT);
                }
            } else {
                encoded = Arrays.copyOfRange(bytes, start, end);
            }
            if (encoded.length > ENCODED_LIMIT) throw new IOException("人物卡资料超过大小限制");
            byte[] decoded = Base64.decode(encoded, Base64.DEFAULT);
            if (decoded.length > JSON_LIMIT) throw new IOException("人物卡资料超过大小限制");
            return decoded;
        } catch (IllegalArgumentException e) {
            throw new IOException("PNG 人物卡数据无效", e);
        }
    }

    final JSONObject document;
    final String source;
    byte[] cover;

    CharacterCardFile(JSONObject document, byte[] cover) {
        this(document, cover, "v3");
    }

    private CharacterCardFile(JSONObject document, byte[] cover, String source) {
        this.document = document;
        this.cover = cover;
        this.source = source;
    }

    byte[] payload() throws IOException {
        return payload(null);
    }

    byte[] payload(JSONObject legacy) throws IOException {
        byte[] json = document.toString().getBytes(StandardCharsets.UTF_8);
        if (json.length > JSON_LIMIT) throw new IOException("人物卡资料超过大小限制");
        if (cover == null) return json;
        byte[] encoded = Base64.encode(json, Base64.NO_WRAP);
        byte[] fallback = legacy == null ? null
                : Base64.encode(legacy.toString().getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        int total = cover.length + encoded.length + 17;
        if (fallback != null) total += fallback.length + 18;
        if (total > FILE_LIMIT) throw new IOException("人物卡超过大小限制");
        var result = new ByteArrayOutputStream(total);
        var output = new DataOutputStream(result);
        int ending = cover.length - 12;
        output.write(cover, 0, ending);
        writeMetadata(output, KEY, encoded);
        if (fallback != null) writeMetadata(output, "chara", fallback);
        output.write(cover, ending, 12);
        return result.toByteArray();
    }

    private static void writeMetadata(DataOutputStream output, String keyword, byte[] encoded) throws IOException {
        byte[] prefix = ("tEXt" + keyword + "\0").getBytes(StandardCharsets.US_ASCII);
        output.writeInt(prefix.length - 4 + encoded.length);
        output.write(prefix);
        output.write(encoded);
        var crc = new CRC32();
        crc.update(prefix);
        crc.update(encoded);
        output.writeInt((int) crc.getValue());
    }

    static Bitmap thumbnail(byte[] bytes, int longEdge) {
        var options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        int edge = Math.max(options.outWidth, options.outHeight);
        while (edge / options.inSampleSize > longEdge * 2) options.inSampleSize *= 2;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }
}

