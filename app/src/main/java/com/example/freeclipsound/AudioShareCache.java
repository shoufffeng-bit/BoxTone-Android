package com.example.freeclipsound;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.TimeUnit;

final class AudioShareCache {
    private static final String PREFIX = "BoxTone-Audio-Backup-";
    private static final String SUFFIX = ".zip";
    private static final long MAX_AGE_MS = TimeUnit.DAYS.toMillis(1);

    private AudioShareCache() { }

    static File create(File cacheDir) throws IOException {
        File directory = new File(cacheDir, "audio-shares");
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
            throw new IOException("Cannot create audio share cache");
        }
        // Keep recently shared files available to apps that open attachments asynchronously.
        long cutoff = System.currentTimeMillis() - MAX_AGE_MS;
        File[] expired = directory.listFiles((dir, name) -> name.startsWith(PREFIX) && name.endsWith(SUFFIX));
        if (expired != null) {
            for (File file : expired) if (file.isFile() && file.lastModified() < cutoff) file.delete();
        }
        return File.createTempFile(PREFIX, SUFFIX, directory);
    }
}
