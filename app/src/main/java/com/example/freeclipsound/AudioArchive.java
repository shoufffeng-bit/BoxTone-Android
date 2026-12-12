package com.example.freeclipsound;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Portable audio library backup containing metadata and playable WAV files. */
final class AudioArchive {
    static final int MAX_JSON = 24 * 1024 * 1024;
    private static final int MAX_TOTAL = 8 * 1024 * 1024;
    private static final int MAX_MANIFEST = 2 * 1024 * 1024;
    private static final int MAX_SOUNDS = 1000;
    private static final int MAX_PCM = 93520;
    private static final int RATE = 16700;
    private static final String FORMAT = "boxtone-android-audio";

    static int write(OutputStream output, String encodedLibrary) throws Exception {
        if (encodedLibrary == null || encodedLibrary.length() > MAX_JSON) {
            throw new IOException("音效库过大，无法打包");
        }
        JSONArray sounds = new JSONArray(encodedLibrary);
        checkCount(sounds.length());
        JSONObject manifest = new JSONObject();
        manifest.put("format", FORMAT);
        manifest.put("version", 1);
        manifest.put("sampleRate", RATE);
        manifest.put("channels", 1);
        manifest.put("bitsPerSample", 16);
        JSONArray records = new JSONArray();
        int total = 0;
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            for (int i = 0; i < sounds.length(); i++) {
                JSONObject sound = sounds.getJSONObject(i);
                JSONObject record = metadata(sound);
                String encoded = sound.getString("data");
                if (encoded.length() > 124696) throw new IOException("音效数据过长");
                byte[] pcm = Base64.getDecoder().decode(encoded);
                checkPcm(pcm);
                total += pcm.length + 44;
                if (total > MAX_TOTAL) throw new IOException("音效总大小超过 8 MB，请精简后再打包");
                String file = "sounds/" + (i + 1) + ".wav";
                record.put("file", file);
                records.put(record);
                zip.putNextEntry(new ZipEntry(file));
                zip.write(wave(pcm));
                zip.closeEntry();
            }
            manifest.put("sounds", records);
            byte[] json = manifest.toString().getBytes(StandardCharsets.UTF_8);
            if (json.length > MAX_MANIFEST || total + json.length > MAX_TOTAL) {
                throw new IOException("备份信息过大，请精简备注或音效后重试");
            }
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write(json);
            zip.closeEntry();
        }
        return sounds.length();
    }

    static String read(InputStream input) throws Exception {
        Map<String, byte[]> files = new HashMap<>();
        int total = 0;
        try (ZipInputStream zip = new ZipInputStream(input)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (entry.isDirectory() || (!name.equals("manifest.json") && !name.matches("sounds/[0-9]+\\.wav"))) {
                    throw new IOException("备份包包含不支持的文件");
                }
                if (files.containsKey(name) || files.size() >= MAX_SOUNDS + 1) {
                    throw new IOException("备份包存在重复文件或音效过多");
                }
                int limit = name.equals("manifest.json") ? MAX_MANIFEST : MAX_PCM + 44;
                ByteArrayOutputStream data = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int size;
                while ((size = zip.read(buffer)) != -1) {
                    total += size;
                    if (data.size() + size > limit || total > MAX_TOTAL) {
                        throw new IOException("备份包超过允许大小");
                    }
                    data.write(buffer, 0, size);
                }
                files.put(name, data.toByteArray());
                zip.closeEntry();
            }
        }
        byte[] json = files.remove("manifest.json");
        if (json == null) throw new IOException("请选择盒音工坊生成的音频备份 ZIP");
        JSONObject manifest = new JSONObject(new String(json, StandardCharsets.UTF_8));
        if (!FORMAT.equals(manifest.getString("format")) || manifest.getInt("version") != 1
                || manifest.getInt("sampleRate") != RATE || manifest.getInt("channels") != 1
                || manifest.getInt("bitsPerSample") != 16) {
            throw new IOException("备份格式或版本不受支持");
        }
        JSONArray records = manifest.getJSONArray("sounds");
        checkCount(records.length());
        JSONArray sounds = new JSONArray();
        Set<String> used = new HashSet<>();
        for (int i = 0; i < records.length(); i++) {
            JSONObject record = records.getJSONObject(i);
            String name = record.getString("file");
            if (!used.add(name)) throw new IOException("备份中的音效文件重复");
            byte[] wav = files.remove(name);
            if (wav == null) throw new IOException("备份中的音效文件缺失");
            JSONObject sound = metadata(record);
            sound.put("data", Base64.getEncoder().encodeToString(pcm(wav)));
            sounds.put(sound);
        }
        if (!files.isEmpty()) throw new IOException("备份中的文件与音效清单不一致");
        return sounds.toString();
    }

    private static JSONObject metadata(JSONObject source) throws Exception {
        Object name = source.get("name");
        Object note = source.opt("note");
        Object favorite = source.opt("favorite");
        if (!(name instanceof String) || ((String) name).isEmpty() || ((String) name).length() > 1024
                || (note != null && !(note instanceof String))
                || (note instanceof String && ((String) note).length() > 10000)
                || (favorite != null && !(favorite instanceof Boolean))) {
            throw new IOException("备份中的音效名称或备注无效");
        }
        JSONObject result = new JSONObject();
        result.put("name", name);
        result.put("note", note == null ? "" : note);
        result.put("favorite", favorite == null ? false : favorite);
        return result;
    }

    private static void checkCount(int count) throws IOException {
        if (count < 1 || count > MAX_SOUNDS) throw new IOException("备份需包含 1–1000 个音效");
    }

    private static void checkPcm(byte[] data) throws IOException {
        if (data.length == 0 || data.length > MAX_PCM || data.length % 2 != 0) {
            throw new IOException("备份中的音频长度无效");
        }
    }

    /** 把 16,700 Hz 单声道 16 位 PCM 包装成可被普通播放器识别的 WAV 文件。 */
    static byte[] wave(byte[] data) {
        ByteBuffer wav = ByteBuffer.allocate(data.length + 44).order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(data.length + 36);
        wav.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16);
        wav.putShort((short) 1).putShort((short) 1).putInt(RATE).putInt(RATE * 2);
        wav.putShort((short) 2).putShort((short) 16);
        wav.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(data.length).put(data);
        return wav.array();
    }

    private static byte[] pcm(byte[] wav) throws IOException {
        if (wav.length < 46) throw new IOException("备份中的 WAV 文件不完整");
        ByteBuffer buffer = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
        if (buffer.getInt(0) != 0x46464952 || buffer.getInt(4) != wav.length - 8
                || buffer.getInt(8) != 0x45564157 || buffer.getInt(12) != 0x20746d66
                || buffer.getInt(16) != 16 || buffer.getShort(20) != 1 || buffer.getShort(22) != 1
                || buffer.getInt(24) != RATE || buffer.getInt(28) != RATE * 2
                || buffer.getShort(32) != 2 || buffer.getShort(34) != 16
                || buffer.getInt(36) != 0x61746164 || buffer.getInt(40) != wav.length - 44) {
            throw new IOException("备份中的 WAV 规格无效");
        }
        byte[] data = new byte[wav.length - 44];
        buffer.position(44);
        buffer.get(data);
        checkPcm(data);
        return data;
    }
}
