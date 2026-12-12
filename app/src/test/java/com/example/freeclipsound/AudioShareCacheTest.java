package com.example.freeclipsound;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class AudioShareCacheTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    @Test public void createsRestorableZipInDedicatedCache() throws Exception {
        File cache = temp.newFolder("cache");
        File zip = AudioShareCache.create(cache);
        assertEquals(new File(cache, "audio-shares").getCanonicalFile(), zip.getParentFile().getCanonicalFile());
        assertTrue(zip.getName().endsWith(".zip"));
        assertNotEquals(zip, AudioShareCache.create(cache));
        JSONObject sound = new JSONObject().put("name", "分享音效").put("note", "测试")
                .put("favorite", true).put("data", "AQACAA==");
        try (FileOutputStream output = new FileOutputStream(zip)) {
            AudioArchive.write(output, new JSONArray().put(sound).toString());
        }
        try (FileInputStream input = new FileInputStream(zip)) {
            JSONObject restored = new JSONArray(AudioArchive.read(input)).getJSONObject(0);
            assertEquals(sound.getString("name"), restored.getString("name"));
            assertEquals(sound.getString("note"), restored.getString("note"));
            assertEquals(sound.getBoolean("favorite"), restored.getBoolean("favorite"));
            assertEquals(sound.getString("data"), restored.getString("data"));
        }
    }

    @Test public void expiresOldSharedZipsWithoutRemovingRecentOrUnrelatedFiles() throws Exception {
        File cache = temp.newFolder("cache");
        File expired = AudioShareCache.create(cache);
        File recent = AudioShareCache.create(cache);
        File unrelated = new File(expired.getParentFile(), "other.zip");
        File saveBackup = new File(cache, "audio-backup-123.zip");
        assertTrue(unrelated.createNewFile());
        assertTrue(saveBackup.createNewFile());
        long old = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(2);
        assertTrue(expired.setLastModified(old));
        assertTrue(unrelated.setLastModified(old));
        assertTrue(saveBackup.setLastModified(old));
        assertTrue(AudioShareCache.create(cache).isFile());
        assertFalse(expired.exists());
        assertTrue(recent.isFile());
        assertTrue(unrelated.isFile());
        assertTrue(saveBackup.isFile());
    }
}
