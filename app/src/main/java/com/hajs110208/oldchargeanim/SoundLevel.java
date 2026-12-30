package com.hajs110208.oldchargeanim;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.SystemClock;

import java.io.FileDescriptor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** 소리 파일이 얼마나 크게 들리는지 잰다. 원래 소리와 6.1 소리의 크기를 맞추는 데 쓴다. */
final class SoundLevel {

    private static final long STEP_US = 5_000;
    private static final long TIMEOUT_MS = 3_000;

    private SoundLevel() {}

    /** 체감 크기에 해당하는 에너지. (진폭으로 바꾸려면 제곱근을 씌운다) 소리가 없으면 0. */
    static double measure(FileDescriptor fd, long offset, long length) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            extractor.setDataSource(fd, offset, length);
            MediaFormat format = selectAudio(extractor);
            int haptic = format.containsKey(MediaFormat.KEY_HAPTIC_CHANNEL_COUNT)
                    ? format.getInteger(MediaFormat.KEY_HAPTIC_CHANNEL_COUNT) : 0;
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
            codec.configure(format, null, null, 0);
            codec.start();
            return decode(extractor, codec, haptic);
        } finally {
            if (codec != null) {
                codec.release();
            }
            extractor.release();
        }
    }

    private static MediaFormat selectAudio(MediaExtractor extractor) {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            MediaFormat format = extractor.getTrackFormat(i);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) {
                extractor.selectTrack(i);
                return format;
            }
        }
        throw new IllegalStateException("no audio track");
    }

    private static double decode(MediaExtractor extractor, MediaCodec codec, int haptic) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS;
        boolean inputDone = false;
        boolean isFloat = false;
        Meter meter = null;
        while (true) {
            if (SystemClock.elapsedRealtime() > deadline) {
                throw new IllegalStateException("decoder timed out");
            }
            int in = inputDone ? -1 : codec.dequeueInputBuffer(STEP_US);
            if (in >= 0) {
                int size = extractor.readSampleData(codec.getInputBuffer(in), 0);
                if (size < 0) {
                    codec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    inputDone = true;
                } else {
                    codec.queueInputBuffer(in, 0, size, extractor.getSampleTime(), 0);
                    extractor.advance();
                }
            }
            int out = codec.dequeueOutputBuffer(info, STEP_US);
            if (out < 0) {
                continue; // 아직 없음, 또는 형식 알림 (형식은 첫 버퍼에서 읽는다)
            }
            if (info.size > 0) {
                if (meter == null) {
                    MediaFormat format = codec.getOutputFormat(out);
                    isFloat = format.containsKey(MediaFormat.KEY_PCM_ENCODING)
                            && format.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            == AudioFormat.ENCODING_PCM_FLOAT;
                    meter = new Meter(format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                            format.getInteger(MediaFormat.KEY_CHANNEL_COUNT), haptic);
                }
                ByteBuffer pcm = codec.getOutputBuffer(out);
                pcm.position(info.offset);
                pcm.limit(info.offset + info.size);
                meter.add(pcm.order(ByteOrder.nativeOrder()), isFloat);
            }
            codec.releaseOutputBuffer(out, false);
            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                return meter == null ? 0 : meter.max;
            }
        }
    }

    /**
     * 에너지를 125ms 로 평균 낸 값의 최댓값을 구한다. 효과음처럼 짧은 소리의 체감 크기에 가깝다.
     * 휴대폰 스피커로 거의 들리지 않는 저음은 먼저 걸러 낸다. (2차 하이패스 필터)
     */
    static final class Meter {
        private static final double LOW_CUT_HZ = 250;
        private static final double AVERAGE_SECONDS = 0.125;

        private final int channels;
        /** 진동용 채널(맨 뒤)을 뺀 실제 소리 채널 수. */
        private final int audible;
        private final double b0;
        private final double a1;
        private final double a2;
        private final double smoothing;
        private final double[] x1;
        private final double[] x2;
        private final double[] y1;
        private final double[] y2;

        private double average;
        double max;

        Meter(int sampleRate, int channels, int haptic) {
            this.channels = channels;
            audible = Math.max(1, channels - haptic);
            double w = 2 * Math.PI * LOW_CUT_HZ / sampleRate;
            double alpha = Math.sin(w) / Math.sqrt(2);
            b0 = (1 + Math.cos(w)) / 2 / (1 + alpha);
            a1 = -2 * Math.cos(w) / (1 + alpha);
            a2 = (1 - alpha) / (1 + alpha);
            smoothing = 1 - Math.exp(-1 / (AVERAGE_SECONDS * sampleRate));
            x1 = new double[audible];
            x2 = new double[audible];
            y1 = new double[audible];
            y2 = new double[audible];
        }

        void add(ByteBuffer pcm, boolean isFloat) {
            int frame = channels * (isFloat ? 4 : 2);
            while (pcm.remaining() >= frame) {
                double energy = 0;
                for (int c = 0; c < channels; c++) {
                    double x = isFloat ? pcm.getFloat() : pcm.getShort() / 32768.0;
                    if (c < audible) {
                        double y = b0 * (x - 2 * x1[c] + x2[c]) - a1 * y1[c] - a2 * y2[c];
                        x2[c] = x1[c];
                        x1[c] = x;
                        y2[c] = y1[c];
                        y1[c] = y;
                        energy += y * y;
                    }
                }
                average += (energy / audible - average) * smoothing;
                max = Math.max(max, average);
            }
        }
    }
}
