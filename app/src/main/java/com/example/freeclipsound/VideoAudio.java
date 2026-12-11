package com.example.freeclipsound;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.SystemClock;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.function.IntConsumer;

final class VideoAudio {
    private static final int MAX_SECONDS = 300;
    private static final long MAX_DURATION_US = MAX_SECONDS * 1_000_000L;

    static void extract(Context context, Uri uri, File target, IntConsumer progress) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(context, uri, null);
            MediaFormat track = selectAudioTrack(extractor);
            long duration = track.containsKey(MediaFormat.KEY_DURATION) ? track.getLong(MediaFormat.KEY_DURATION) : 0;
            if (duration > MAX_DURATION_US) throw tooLong();

            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(target))) {
                MediaCodec codec = MediaCodec.createDecoderByType(track.getString(MediaFormat.KEY_MIME));
                try {
                    codec.configure(track, null, null, 0);
                    codec.start();
                    decode(extractor, codec, duration, out, progress);
                } finally {
                    codec.release();
                }
            }
        } finally {
            extractor.release();
        }
    }

    private static MediaFormat selectAudioTrack(MediaExtractor extractor) throws IOException {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            MediaFormat track = extractor.getTrackFormat(i);
            String mime = track.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) {
                extractor.selectTrack(i);
                return track;
            }
        }
        throw new ImportException("这个视频没有音轨");
    }

    private static void decode(MediaExtractor extractor, MediaCodec codec, long duration,
                               OutputStream out, IntConsumer progress) throws IOException {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        AndroidMp3Encoder encoder = null;
        boolean inputDone = false;
        int sampleRate = 0;
        long frames = 0;
        int lastPercent = 0;
        long lastOutput = SystemClock.elapsedRealtime();

        try {
            while (true) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                if (!inputDone) inputDone = queueInput(extractor, codec);
                int index = codec.dequeueOutputBuffer(info, 10_000);
                if (index < 0) {
                    if (SystemClock.elapsedRealtime() - lastOutput > 15_000) {
                        throw new ImportException("视频音轨读取超时，请换一个视频试试");
                    }
                    continue;
                }

                lastOutput = SystemClock.elapsedRealtime();
                try {
                    boolean audio = info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0;
                    if (audio) {
                        MediaFormat pcm = codec.getOutputFormat(index);
                        int rate = pcm.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                        int channels = pcm.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                        int encoding = pcm.containsKey(MediaFormat.KEY_PCM_ENCODING)
                                ? pcm.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
                        boolean floatingPoint = encoding == AudioFormat.ENCODING_PCM_FLOAT;
                        if (rate <= 0 || channels <= 0 || channels > 32
                                || (!floatingPoint && encoding != AudioFormat.ENCODING_PCM_16BIT)) {
                            throw new ImportException("手机暂时无法处理这个视频的音频格式");
                        }
                        if (encoder == null) {
                            encoder = new AndroidMp3Encoder(rate);
                            sampleRate = rate;
                        }
                        if (rate != sampleRate) throw new ImportException("暂不支持采样率变化的视频音轨");
                        frames += info.size / (channels * (floatingPoint ? Float.BYTES : Short.BYTES));
                        if (frames > (long) sampleRate * MAX_SECONDS + 4096) throw tooLong();

                        ByteBuffer buffer = codec.getOutputBuffer(index);
                        if (buffer == null) throw new IOException("Missing PCM output");
                        buffer.limit(info.offset + info.size);
                        buffer.position(info.offset);
                        buffer.order(ByteOrder.nativeOrder());
                        if (floatingPoint) encoder.writePcmFloat(buffer, channels, out);
                        else encoder.writePcm16(buffer, channels, out);

                        if (duration > 0) {
                            int percent = (int) Math.min(95, 95 * frames * 1_000_000L / sampleRate / duration);
                            if (percent > lastPercent) {
                                progress.accept(percent);
                                lastPercent = percent;
                            }
                        }
                    }
                } finally {
                    codec.releaseOutputBuffer(index, false);
                }
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
            }
            if (encoder == null || frames == 0) throw new ImportException("这个视频没有可播放的音频");
            encoder.finish(out);
        } finally {
            if (encoder != null) encoder.close();
        }
    }

    private static boolean queueInput(MediaExtractor extractor, MediaCodec codec) {
        int index = codec.dequeueInputBuffer(10_000);
        if (index < 0) return false;
        ByteBuffer buffer = codec.getInputBuffer(index);
        if (buffer == null) throw new IllegalStateException("Missing decoder input");
        buffer.clear();
        int size = extractor.readSampleData(buffer, 0);
        if (size < 0) {
            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            return true;
        }
        codec.queueInputBuffer(index, 0, size, extractor.getSampleTime(), 0);
        extractor.advance();
        return false;
    }

    private static ImportException tooLong() {
        return new ImportException("请选择音轨不超过 5 分钟的视频");
    }

    static final class ImportException extends IOException {
        ImportException(String message) { super(message); }
    }
}
