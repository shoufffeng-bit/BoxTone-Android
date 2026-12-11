package com.example.freeclipsound;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;

import de.sciss.jump3r.mp3.*;
import de.sciss.jump3r.mpg.Common;
import de.sciss.jump3r.mpg.Interface;
import de.sciss.jump3r.mpg.MPGLib;

/** Streams mono PCM to the jump3r encoder without using Java Sound. */
final class AndroidMp3Encoder implements AutoCloseable {
    private final Lame lame = new Lame();
    private final LameGlobalFlags flags;
    private final int[] samples = new int[1152];
    // LAME requires at least 1.25 * samples.length + 7200 bytes.
    private final byte[] encoded = new byte[8640];
    private int pending;

    AndroidMp3Encoder(int sampleRate) throws IOException {
        GainAnalysis gain = new GainAnalysis();
        BitStream bits = new BitStream();
        Presets presets = new Presets();
        QuantizePVT tables = new QuantizePVT();
        Quantize quantize = new Quantize();
        VBRTag tag = new VBRTag();
        Version version = new Version();
        ID3Tag id3 = new ID3Tag();
        Reservoir reservoir = new Reservoir();
        Takehiro takehiro = new Takehiro();
        MPGLib mpg = new MPGLib();
        Interface decoder = new Interface();
        Common common = new Common();
        lame.setModules(gain, bits, presets, tables, quantize, tag, version, id3, mpg);
        bits.setModules(gain, mpg, version, tag);
        id3.setModules(bits, version);
        presets.setModules(lame);
        quantize.setModules(bits, reservoir, tables, takehiro);
        tables.setModules(takehiro, reservoir, lame.enc.psy);
        reservoir.setModules(bits);
        takehiro.setModules(tables);
        tag.setModules(lame, bits, version);
        mpg.setModules(decoder, common);
        decoder.setModules(tag, common);

        flags = lame.lame_init();
        flags.num_channels = 1;
        flags.in_samplerate = sampleRate;
        flags.brate = 96;
        flags.mode = MPEGMode.MONO;
        flags.quality = 5;
        flags.bWriteVbrTag = false;
        flags.write_id3tag_automatic = false;
        flags.findReplayGain = false;
        id3.id3tag_init(flags);
        if (lame.lame_init_params(flags) < 0) {
            close();
            throw new IOException("无法初始化 MP3 编码器");
        }
    }

    void writePcm16(ByteBuffer pcm, int channels, OutputStream output) throws IOException {
        while (pcm.remaining() >= channels * Short.BYTES) {
            int sum = 0;
            for (int channel = 0; channel < channels; channel++) sum += pcm.getShort();
            // LAME's int API takes full-scale 32-bit PCM rather than 16-bit values in an int.
            append((sum / channels) << 16, output);
        }
    }

    void writePcmFloat(ByteBuffer pcm, int channels, OutputStream output) throws IOException {
        while (pcm.remaining() >= channels * Float.BYTES) {
            float sum = 0;
            for (int channel = 0; channel < channels; channel++) sum += pcm.getFloat();
            float sample = Math.max(-1, Math.min(1, sum / channels));
            append((int) (sample * 2147483647.0), output);
        }
    }

    private void append(int sample, OutputStream output) throws IOException {
        samples[pending++] = sample;
        if (pending == samples.length) encodePending(output);
    }

    private void encodePending(OutputStream output) throws IOException {
        int size = lame.lame_encode_buffer_int(flags, samples, samples, pending, encoded, 0, encoded.length);
        writeEncoded(output, size);
        pending = 0;
    }

    void finish(OutputStream output) throws IOException {
        if (pending > 0) encodePending(output);
        writeEncoded(output, lame.lame_encode_flush(flags, encoded, 0, encoded.length));
    }

    private void writeEncoded(OutputStream output, int size) throws IOException {
        if (size < 0) throw new IOException("MP3 编码失败");
        output.write(encoded, 0, size);
    }

    @Override public void close() {
        lame.lame_close(flags);
    }
}
