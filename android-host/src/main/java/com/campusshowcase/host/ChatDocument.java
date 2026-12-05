package com.campusshowcase.host;

import android.util.Xml;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipFile;
import org.xmlpull.v1.XmlPullParser;

final class ChatDocument {
    private static final int MAX_CHARS = 8000;
    private static final Set<String> TEXT_SUFFIXES = Set.of("txt", "md", "markdown", "csv", "tsv",
            "json", "xml", "html", "log", "yaml", "yml", "ini", "srt", "vtt");

    static String prompt(String text, String name, String path, String mime) throws Exception {
        String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        File file = new File(path);
        if (!file.isFile()) throw new B6Client.Failure(422, "chat_attachment_unavailable");
        String content;
        if ("docx".equals(extension)) content = wordText(file);
        else if (TEXT_SUFFIXES.contains(extension) || mime.startsWith("text/")) content = plainText(file);
        else throw new B6Client.Failure(422, "chat_attachment_format");
        if (content.length() > MAX_CHARS) throw new B6Client.Failure(422, "chat_attachment_too_long");
        if (content.isBlank()) throw new B6Client.Failure(422, "chat_attachment_empty");
        return text + "\n\n[附件：" + name + "]\n" + content;
    }

    private static String plainText(File file) throws Exception {
        if (file.length() > 4L * MAX_CHARS + 3) throw new B6Client.Failure(422, "chat_attachment_too_long");
        byte[] bytes = Files.readAllBytes(file.toPath());
        var encoding = StandardCharsets.UTF_8;
        int offset = 0;
        if (bytes.length >= 2 && ((bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xfe)
                || (bytes[0] == (byte) 0xfe && bytes[1] == (byte) 0xff))) encoding = StandardCharsets.UTF_16;
        else if (bytes.length >= 3 && bytes[0] == (byte) 0xef && bytes[1] == (byte) 0xbb && bytes[2] == (byte) 0xbf)
            offset = 3;
        String text = encoding.newDecoder().decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset)).toString();
        if (text.indexOf(0) >= 0) throw new IOException("invalid_text");
        return text;
    }

    private static String wordText(File file) throws Exception {
        var text = new StringBuilder();
        try (var archive = new ZipFile(file)) {
            var entry = archive.getEntry("word/document.xml");
            if (entry == null) throw new IOException("invalid_docx");
            try (var input = archive.getInputStream(entry)) {
                var parser = Xml.newPullParser();
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
                parser.setInput(input, null);
                for (int event = parser.next(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
                    if (event != XmlPullParser.START_TAG && event != XmlPullParser.END_TAG) continue;
                    if (!"http://schemas.openxmlformats.org/wordprocessingml/2006/main".equals(parser.getNamespace()))
                        continue;
                    String tag = parser.getName();
                    if (event == XmlPullParser.START_TAG) {
                        if ("t".equals(tag)) text.append(parser.nextText());
                        else if ("tab".equals(tag)) text.append('\t');
                        else if ("br".equals(tag)) text.append('\n');
                    } else if ("p".equals(tag)) text.append('\n');
                    if (text.length() > MAX_CHARS) throw new B6Client.Failure(422, "chat_attachment_too_long");
                }
            }
        }
        return text.toString().stripTrailing();
    }
}
