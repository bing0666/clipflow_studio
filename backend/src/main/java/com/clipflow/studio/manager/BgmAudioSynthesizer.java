package com.clipflow.studio.manager;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;

/**
 * 程序化多声部立体声氛围 BGM 合成器（44.1kHz 16-bit Stereo WAV）：
 * 无需外部版权曲库，根据剧情情绪与曲风实时生成带立体声混响、和弦铺底与旋律泛音的漫剧背景配乐。
 */
public final class BgmAudioSynthesizer {

    private static final int SAMPLE_RATE = 44100;

    private BgmAudioSynthesizer() {}

    /**
     * 生成指定情绪曲风与毫秒时长的立体声 WAV 字节数组。
     *
     * @param style      曲风编码：rain_suspense | xianxia_epic | warm_healing | cyber_pulse
     * @param durationMs 目标配乐总时长（毫秒）
     */
    public static byte[] synthesizeStereoWav(String style, int durationMs) {
        int clampedMs = Math.max(2000, Math.min(300_000, durationMs));
        int frames = (int) ((clampedMs / 1000.0) * SAMPLE_RATE);
        int dataBytes = frames * 4; // 双声道 16-bit = 每帧 4 字节

        ByteBuffer buf = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN);
        writeWavHeader(buf, dataBytes);

        // 根据曲风选取五声/自然小调或温暖大七和弦频率组（Hz）
        double[] chordFreqs;
        double[] pluckNotes;
        double beatHz;
        boolean withRainTexture;
        switch (style == null ? "rain_suspense" : style) {
            case "xianxia_epic" -> {
                chordFreqs = new double[]{110.0, 164.81, 220.0, 329.63}; // A2 E3 A3 E4 仙侠苍茫五度
                pluckNotes = new double[]{440.0, 493.88, 523.25, 659.25, 587.33, 440.0};
                beatHz = 1.85;
                withRainTexture = false;
            }
            case "warm_healing" -> {
                chordFreqs = new double[]{130.81, 196.00, 246.94, 329.63}; // Cmaj7 温暖空灵
                pluckNotes = new double[]{523.25, 659.25, 783.99, 659.25, 587.33, 523.25};
                beatHz = 1.15;
                withRainTexture = false;
            }
            case "cyber_pulse" -> {
                chordFreqs = new double[]{73.42, 146.83, 220.00, 261.63}; // D2 D3 A3 C4 暗潮低音脉冲
                pluckNotes = new double[]{293.66, 349.23, 440.00, 523.25, 440.00, 349.23};
                beatHz = 2.20;
                withRainTexture = false;
            }
            default -> {
                // rain_suspense：雨夜古庙悬疑古琴泛音 + 低音大提琴铺底 + 柔和雨声环境底噪
                chordFreqs = new double[]{73.42, 110.00, 146.83, 220.00}; // D2 A2 D3 A3
                pluckNotes = new double[]{293.66, 329.63, 349.23, 440.00, 329.63, 293.66};
                beatHz = 1.25;
                withRainTexture = true;
            }
        }

        Random rng = new Random(42L);
        double rainFilterL = 0.0;
        double rainFilterR = 0.0;
        int delayLen = (int) (SAMPLE_RATE * 0.28); // 280ms 立体声乒乓混响延迟线
        float[] delayBufL = new float[delayLen];
        float[] delayBufR = new float[delayLen];
        int delayIdx = 0;

        for (int i = 0; i < frames; i++) {
            double t = (double) i / SAMPLE_RATE;
            // 首尾渐入渐出包络（首 0.8s 渐入，尾 1.2s 渐出）
            double totalSec = (double) frames / SAMPLE_RATE;
            double masterEnv = Math.min(1.0, Math.min(t / 0.8, Math.max(0.0, (totalSec - t) / 1.2)));

            // 1. 温暖呼吸弦乐 Pad 铺底层
            double slowLfo = 0.72 + 0.28 * Math.sin(2.0 * Math.PI * 0.18 * t);
            double padL = 0.0;
            double padR = 0.0;
            for (int c = 0; c < chordFreqs.length; c++) {
                double detune = (c % 2 == 0) ? 1.0015 : 0.9985;
                padL += Math.sin(2.0 * Math.PI * chordFreqs[c] * t) * (0.16 / chordFreqs.length);
                padR += Math.sin(2.0 * Math.PI * chordFreqs[c] * detune * t + 0.4) * (0.16 / chordFreqs.length);
            }
            padL *= slowLfo;
            padR *= slowLfo;

            // 2. 古琴/竖琴拨弦泛音分解和弦层
            double beatPos = t * beatHz;
            int stepIdx = (int) Math.floor(beatPos);
            double notePhase = (beatPos - stepIdx) / beatHz;
            double noteFreq = pluckNotes[stepIdx % pluckNotes.length];
            double pluckEnv = Math.exp(-notePhase * 5.2);
            double pluckWave = (Math.sin(2.0 * Math.PI * noteFreq * notePhase) * 0.65
                    + Math.sin(2.0 * Math.PI * (noteFreq * 2.0) * notePhase) * 0.25) * pluckEnv * 0.22;
            double pan = (stepIdx % 2 == 0) ? 0.68 : 0.32;
            double dryL = padL + pluckWave * pan;
            double dryR = padR + pluckWave * (1.0 - pan);

            // 3. 仙侠/赛博低音鼓点脉冲或雨夜细雨环境质感
            if ("xianxia_epic".equals(style) || "cyber_pulse".equals(style)) {
                double pulsePhase = (t * (beatHz * 0.5)) % 1.0;
                double kickEnv = Math.exp(-pulsePhase * 11.0);
                double kick = Math.sin(2.0 * Math.PI * (58.0 - 20.0 * pulsePhase) * pulsePhase) * kickEnv * 0.20;
                dryL += kick;
                dryR += kick;
            } else if (withRainTexture) {
                double whiteL = (rng.nextDouble() * 2.0 - 1.0) * 0.035;
                double whiteR = (rng.nextDouble() * 2.0 - 1.0) * 0.035;
                rainFilterL = rainFilterL * 0.86 + whiteL * 0.14;
                rainFilterR = rainFilterR * 0.86 + whiteR * 0.14;
                dryL += rainFilterL;
                dryR += rainFilterR;
            }

            // 4. 立体声交叉混响延迟润色
            float wetL = delayBufL[delayIdx];
            float wetR = delayBufR[delayIdx];
            double mixL = (dryL + wetR * 0.34) * masterEnv;
            double mixR = (dryR + wetL * 0.34) * masterEnv;
            delayBufL[delayIdx] = (float) (dryL + wetR * 0.26);
            delayBufR[delayIdx] = (float) (dryR + wetL * 0.26);
            delayIdx = (delayIdx + 1) % delayLen;

            short pcmL = (short) Math.max(-30000, Math.min(30000, Math.round(mixL * 24000.0)));
            short pcmR = (short) Math.max(-30000, Math.min(30000, Math.round(mixR * 24000.0)));
            buf.putShort(pcmL);
            buf.putShort(pcmR);
        }
        return buf.array();
    }

    private static void writeWavHeader(ByteBuffer buf, int dataBytes) {
        buf.put((byte) 'R').put((byte) 'I').put((byte) 'F').put((byte) 'F');
        buf.putInt(36 + dataBytes);
        buf.put((byte) 'W').put((byte) 'A').put((byte) 'V').put((byte) 'E');
        buf.put((byte) 'f').put((byte) 'm').put((byte) 't').put((byte) ' ');
        buf.putInt(16);
        buf.putShort((short) 1); // PCM
        buf.putShort((short) 2); // Stereo 双声道
        buf.putInt(SAMPLE_RATE);
        buf.putInt(SAMPLE_RATE * 4);
        buf.putShort((short) 4);
        buf.putShort((short) 16);
        buf.put((byte) 'd').put((byte) 'a').put((byte) 't').put((byte) 'a');
        buf.putInt(dataBytes);
    }
}
