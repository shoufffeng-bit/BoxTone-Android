package com.example.freeclipsound;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Base64;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public class AudioArchiveTest {

    private static String library() throws Exception {
        JSONArray sounds = new JSONArray();
        sounds.put(new JSONObject().put("name", "清透铃声").put("note", "备注")
                .put("favorite", true)
                .put("data", Base64.getEncoder().encodeToString(new byte[2000])));
        sounds.put(new JSONObject().put("name", "第二段")
                .put("data", Base64.getEncoder().encodeToString(new byte[]{1, 0, 2, 0})));
        return sounds.toString();
    }

    @Test public void roundTripKeepsMetadataAndAudio() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertEquals(2, AudioArchive.write(out, library()));
        JSONArray before = new JSONArray(library());
        JSONArray after = new JSONArray(AudioArchive.read(new ByteArrayInputStream(out.toByteArray())));
        assertEquals(2, after.length());
        for (int i = 0; i < 2; i++) {
            assertEquals(before.getJSONObject(i).getString("name"), after.getJSONObject(i).getString("name"));
            assertEquals(before.getJSONObject(i).optString("note", ""), after.getJSONObject(i).getString("note"));
            assertEquals(before.getJSONObject(i).optBoolean("favorite", false), after.getJSONObject(i).getBoolean("favorite"));
            assertEquals(before.getJSONObject(i).getString("data"), after.getJSONObject(i).getString("data"));
        }
    }

    @Test public void wrapsPcmAsPlayableWav() {
        byte[] pcm = new byte[]{1, 0, 2, 0};
        byte[] wav = AudioArchive.wave(pcm);
        assertEquals(pcm.length + 44, wav.length);
        assertEquals('R', wav[0]);
        assertEquals('I', wav[1]);
        assertEquals('F', wav[2]);
        assertEquals('F', wav[3]);
        assertEquals(44 + pcm.length - 8, readInt(wav, 4));
        assertEquals(16700, readInt(wav, 24));
        assertEquals(pcm.length, readInt(wav, 40));
        assertArrayEquals(pcm, java.util.Arrays.copyOfRange(wav, 44, wav.length));
    }

    @Test public void rejectsMalformedInput() {
        expectFailure(() -> AudioArchive.read(new ByteArrayInputStream(new byte[]{1, 2, 3})));
        expectFailure(() -> AudioArchive.write(new ByteArrayOutputStream(), "[]"));
        expectFailure(() -> AudioArchive.write(new ByteArrayOutputStream(), "[{\"name\":\"bad\",\"data\":\"!@#$\"}]"));
        expectFailure(() -> AudioArchive.write(new ByteArrayOutputStream(), "[{\"name\":\"bad\",\"data\":\"AQ==\"}]"));
    }

    private static int readInt(byte[] data, int offset) {
        return (data[offset] & 255) | ((data[offset + 1] & 255) << 8)
                | ((data[offset + 2] & 255) << 16) | ((data[offset + 3] & 255) << 24);
    }

    private interface Failing { void run() throws Exception; }

    private static void expectFailure(Failing action) {
        try {
            action.run();
            fail("expected failure");
        } catch (Exception expected) {
            // expected
        }
    }
}
