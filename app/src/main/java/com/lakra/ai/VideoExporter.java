package com.lakra.ai;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

final class VideoExporter {
    private static final int WIDTH = 480;
    private static final int HEIGHT = 864;
    private static final int FRAME_RATE = 15;
    private static final int TIMEOUT_US = 10_000;

    private VideoExporter() {
    }

    static void export(VideoProject project, File voiceover, File output) throws Exception {
        WavData audio = readWav(voiceover);
        VideoEncoderChoice videoEncoder = selectVideoEncoder();
        File parent = output.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Could not create the temporary video folder.");
        }
        if (output.exists() && !output.delete()) throw new IOException("Could not replace the temporary video file.");
        MediaMuxer muxer = new MediaMuxer(output.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        MuxerCoordinator coordinator = new MuxerCoordinator(muxer);
        ExecutorService encoders = Executors.newFixedThreadPool(2);
        try {
            Future<?> video = encoders.submit(() -> {
                encodeVideo(project, audio.durationUs(), videoEncoder, coordinator);
                return null;
            });
            Future<?> sound = encoders.submit(() -> {
                encodeAudio(audio, coordinator);
                return null;
            });
            await(video);
            await(sound);
            coordinator.finish();
            if (!output.exists() || output.length() == 0) throw new IOException("The video encoder produced an empty file.");
        } catch (Exception exception) {
            coordinator.abort();
            if (output.exists()) output.delete();
            throw exception;
        } finally {
            encoders.shutdownNow();
            coordinator.release();
        }
    }

    private static VideoEncoderChoice selectVideoEncoder() throws IOException {
        MediaCodecList codecs = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
        for (MediaCodecInfo info : codecs.getCodecInfos()) {
            if (!info.isEncoder()) continue;
            boolean supportsAvc = false;
            for (String type : info.getSupportedTypes()) {
                if (MediaFormat.MIMETYPE_VIDEO_AVC.equalsIgnoreCase(type)) supportsAvc = true;
            }
            if (!supportsAvc) continue;
            MediaCodecInfo.CodecCapabilities capabilities = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC);
            for (int preferred : new int[]{
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible}) {
                for (int supported : capabilities.colorFormats) {
                    if (supported == preferred) return new VideoEncoderChoice(info.getName(), preferred);
                }
            }
        }
        throw new IOException("This device does not provide an H.264 YUV420 video encoder.");
    }

    private static void encodeVideo(VideoProject project, long durationUs, VideoEncoderChoice encoderChoice,
                                    MuxerCoordinator muxer) throws Exception {
        MediaCodec codec = MediaCodec.createByCodecName(encoderChoice.name);
        try {
            MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, encoderChoice.colorFormat);
            format.setInteger(MediaFormat.KEY_BIT_RATE, 1_800_000);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();

            List<byte[]> sceneFrames = new ArrayList<>();
            for (VideoProject.Scene scene : project.scenes) {
                if (scene.image == null) throw new IOException("A scene image is missing. Retry image generation before export.");
                sceneFrames.add(toYuv(renderScene(scene), encoderChoice.colorFormat));
            }
            int totalFrames = Math.max(1, (int) Math.ceil(durationUs * FRAME_RATE / 1_000_000.0));
            int[] sceneEnds = getSceneEnds(project, totalFrames);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int[] track = {-1};
            int frame = 0;
            while (frame < totalFrames) {
                int input = codec.dequeueInputBuffer(TIMEOUT_US);
                if (input < 0) {
                    drain(codec, info, muxer, track, false);
                    continue;
                }
                int sceneIndex = 0;
                while (sceneIndex < sceneEnds.length - 1 && frame >= sceneEnds[sceneIndex]) sceneIndex++;
                ByteBuffer buffer = codec.getInputBuffer(input);
                if (buffer == null) throw new IOException("The video encoder did not provide an input buffer.");
                buffer.clear();
                byte[] pixels = sceneFrames.get(sceneIndex);
                if (buffer.remaining() < pixels.length) throw new IOException("The video encoder input buffer is too small.");
                buffer.put(pixels);
                codec.queueInputBuffer(input, 0, pixels.length,
                        frame * 1_000_000L / FRAME_RATE, 0);
                frame++;
                drain(codec, info, muxer, track, false);
            }
            int eosInput = codec.dequeueInputBuffer(TIMEOUT_US);
            while (eosInput < 0) {
                drain(codec, info, muxer, track, false);
                eosInput = codec.dequeueInputBuffer(TIMEOUT_US);
            }
            codec.queueInputBuffer(eosInput, 0, 0,
                    totalFrames * 1_000_000L / FRAME_RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            drainToEnd(codec, info, muxer, track);
        } finally {
            try {
                codec.stop();
            } catch (Exception ignored) {
            }
            codec.release();
        }
    }

    private static int[] getSceneEnds(VideoProject project, int frames) {
        int[] ends = new int[project.scenes.size()];
        int totalWeight = 0;
        for (VideoProject.Scene scene : project.scenes) totalWeight += Math.max(1, scene.narration.length());
        int cumulative = 0;
        int assigned = 0;
        for (int i = 0; i < project.scenes.size(); i++) {
            cumulative += Math.max(1, project.scenes.get(i).narration.length());
            ends[i] = i == project.scenes.size() - 1
                    ? frames : Math.max(assigned + 1, (int) ((long) frames * cumulative / totalWeight));
            assigned = Math.min(ends[i], frames);
        }
        return ends;
    }

    private static Bitmap renderScene(VideoProject.Scene scene) {
        Bitmap frame = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(frame);
        Bitmap image = scene.image;
        float scale = Math.max((float) WIDTH / image.getWidth(), (float) HEIGHT / image.getHeight());
        float width = image.getWidth() * scale;
        float height = image.getHeight() * scale;
        RectF destination = new RectF((WIDTH - width) / 2f, (HEIGHT - height) / 2f,
                (WIDTH + width) / 2f, (HEIGHT + height) / 2f);
        Paint imagePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        canvas.drawBitmap(image, null, destination, imagePaint);

        Paint shade = new Paint();
        shade.setColor(Color.argb(190, 0, 0, 0));
        float panelTop = HEIGHT - 220;
        canvas.drawRect(0, panelTop, WIDTH, HEIGHT, shade);
        Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        text.setColor(Color.WHITE);
        text.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD));
        text.setTextSize(30);
        text.setTextAlign(Paint.Align.CENTER);
        List<String> lines = wrap(scene.narration, text, WIDTH - 48);
        float lineHeight = 38;
        int visibleLines = Math.min(lines.size(), 5);
        float startY = HEIGHT - 38 - visibleLines * lineHeight;
        for (int i = 0; i < visibleLines; i++) {
            canvas.drawText(lines.get(i), WIDTH / 2f, startY + i * lineHeight, text);
        }
        return frame;
    }

    private static List<String> wrap(String value, Paint paint, float maxWidth) {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : value.split("\\s+")) {
            String proposed = line.length() == 0 ? word : line + " " + word;
            if (paint.measureText(proposed) > maxWidth && line.length() > 0) {
                lines.add(line.toString());
                line = new StringBuilder(word);
            } else {
                line = new StringBuilder(proposed);
            }
        }
        if (line.length() > 0) lines.add(line.toString());
        return lines;
    }

    private static byte[] toYuv(Bitmap bitmap, int colorFormat) {
        int[] pixels = new int[WIDTH * HEIGHT];
        bitmap.getPixels(pixels, 0, WIDTH, 0, 0, WIDTH, HEIGHT);
        byte[] output = new byte[WIDTH * HEIGHT * 3 / 2];
        int yIndex = 0;
        int chromaIndex = WIDTH * HEIGHT;
        boolean planar = colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
                || colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible;
        int vIndex = chromaIndex + WIDTH * HEIGHT / 4;
        for (int row = 0; row < HEIGHT; row++) {
            for (int col = 0; col < WIDTH; col++) {
                int pixel = pixels[row * WIDTH + col];
                int red = Color.red(pixel);
                int green = Color.green(pixel);
                int blue = Color.blue(pixel);
                output[yIndex++] = clamp(((66 * red + 129 * green + 25 * blue + 128) >> 8) + 16);
                if ((row & 1) == 0 && (col & 1) == 0) {
                    int u = clamp(((-38 * red - 74 * green + 112 * blue + 128) >> 8) + 128);
                    int v = clamp(((112 * red - 94 * green - 18 * blue + 128) >> 8) + 128);
                    if (planar) {
                        output[chromaIndex++] = u;
                        output[vIndex++] = v;
                    } else {
                        output[chromaIndex++] = u;
                        output[chromaIndex++] = v;
                    }
                }
            }
        }
        bitmap.recycle();
        return output;
    }

    private static byte clamp(int value) {
        return (byte) Math.max(0, Math.min(255, value));
    }

    private static void encodeAudio(WavData audio, MuxerCoordinator muxer) throws Exception {
        MediaCodec codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
        try {
            MediaFormat format = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC, audio.sampleRate, audio.channels);
            format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            format.setInteger(MediaFormat.KEY_BIT_RATE, 128_000);
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024);
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int[] track = {-1};
            int offset = 0;
            long samplesSubmitted = 0;
            while (offset < audio.pcm.length) {
                int input = codec.dequeueInputBuffer(TIMEOUT_US);
                if (input < 0) {
                    drain(codec, info, muxer, track, false);
                    continue;
                }
                ByteBuffer buffer = codec.getInputBuffer(input);
                if (buffer == null) throw new IOException("The audio encoder did not provide an input buffer.");
                buffer.clear();
                int length = Math.min(buffer.remaining(), audio.pcm.length - offset);
                int bytesPerSample = audio.channels * 2;
                length -= length % bytesPerSample;
                if (length <= 0) throw new IOException("The audio encoder input buffer is too small.");
                buffer.put(audio.pcm, offset, length);
                long presentationTime = samplesSubmitted * 1_000_000L / audio.sampleRate;
                codec.queueInputBuffer(input, 0, length, presentationTime, 0);
                offset += length;
                samplesSubmitted += length / bytesPerSample;
                drain(codec, info, muxer, track, false);
            }
            int eosInput = codec.dequeueInputBuffer(TIMEOUT_US);
            while (eosInput < 0) {
                drain(codec, info, muxer, track, false);
                eosInput = codec.dequeueInputBuffer(TIMEOUT_US);
            }
            codec.queueInputBuffer(eosInput, 0, 0,
                    samplesSubmitted * 1_000_000L / audio.sampleRate, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            drainToEnd(codec, info, muxer, track);
        } finally {
            try {
                codec.stop();
            } catch (Exception ignored) {
            }
            codec.release();
        }
    }

    private static void drainToEnd(MediaCodec codec, MediaCodec.BufferInfo info,
                                   MuxerCoordinator muxer, int[] track) throws Exception {
        boolean ended = false;
        while (!ended) ended = drain(codec, info, muxer, track, true);
    }

    private static boolean drain(MediaCodec codec, MediaCodec.BufferInfo info,
                                 MuxerCoordinator muxer, int[] track,
                                 boolean waitForOutput) throws Exception {
        int output = codec.dequeueOutputBuffer(info, waitForOutput ? TIMEOUT_US : 0);
        if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            track[0] = muxer.addTrack(codec.getOutputFormat());
        } else if (output >= 0) {
            ByteBuffer buffer = codec.getOutputBuffer(output);
            if (buffer != null && info.size > 0
                    && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                muxer.writeSample(track[0], buffer, info);
            }
            boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            codec.releaseOutputBuffer(output, false);
            return eos;
        }
        return false;
    }

    private static WavData readWav(File file) throws IOException {
        byte[] data;
        try (FileInputStream input = new FileInputStream(file);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[16 * 1024];
            int count;
            while ((count = input.read(chunk)) != -1) output.write(chunk, 0, count);
            data = output.toByteArray();
        }
        if (data.length < 44 || !ascii(data, 0, "RIFF") || !ascii(data, 8, "WAVE")) {
            throw new IOException("The Android TTS voiceover is not a supported WAV file.");
        }
        int channels = 0;
        int sampleRate = 0;
        int bitsPerSample = 0;
        int audioFormat = 0;
        int pcmOffset = -1;
        int pcmLength = 0;
        int cursor = 12;
        while (cursor + 8 <= data.length) {
            int chunkSize = littleInt(data, cursor + 4);
            int chunkStart = cursor + 8;
            if (chunkSize < 0 || chunkStart + (long) chunkSize > data.length) break;
            if (ascii(data, cursor, "fmt ") && chunkSize >= 16) {
                audioFormat = littleShort(data, chunkStart);
                channels = littleShort(data, chunkStart + 2);
                sampleRate = littleInt(data, chunkStart + 4);
                bitsPerSample = littleShort(data, chunkStart + 14);
            } else if (ascii(data, cursor, "data")) {
                pcmOffset = chunkStart;
                pcmLength = chunkSize;
                break;
            }
            cursor = chunkStart + chunkSize + (chunkSize & 1);
        }
        if (audioFormat != 1 || channels < 1 || channels > 2 || bitsPerSample != 16
                || sampleRate < 8000 || pcmOffset < 0 || pcmLength <= 0) {
            throw new IOException("The TTS engine must produce mono or stereo 16-bit PCM WAV audio.");
        }
        byte[] pcm = new byte[pcmLength];
        System.arraycopy(data, pcmOffset, pcm, 0, pcmLength);
        return new WavData(pcm, sampleRate, channels);
    }

    private static boolean ascii(byte[] bytes, int offset, String value) {
        if (offset + value.length() > bytes.length) return false;
        for (int i = 0; i < value.length(); i++) {
            if (bytes[offset + i] != (byte) value.charAt(i)) return false;
        }
        return true;
    }

    private static int littleShort(byte[] bytes, int offset) {
        return ByteBuffer.wrap(bytes, offset, 2).order(ByteOrder.LITTLE_ENDIAN).getShort() & 0xffff;
    }

    private static int littleInt(byte[] bytes, int offset) {
        return ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
    }

    private static void await(Future<?> future) throws Exception {
        try {
            future.get();
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw new IOException("An encoder failed.", cause);
        }
    }

    private static final class WavData {
        final byte[] pcm;
        final int sampleRate;
        final int channels;

        WavData(byte[] pcm, int sampleRate, int channels) {
            this.pcm = pcm;
            this.sampleRate = sampleRate;
            this.channels = channels;
        }

        private static final class VideoEncoderChoice {
            final String name;
            final int colorFormat;

            VideoEncoderChoice(String name, int colorFormat) {
                this.name = name;
                this.colorFormat = colorFormat;
            }
        }

        long durationUs() {
            return (long) (pcm.length / (channels * 2)) * 1_000_000L / sampleRate;
        }
    }

    private static final class MuxerCoordinator {
        private final MediaMuxer muxer;
        private int tracks;
        private boolean started;
        private boolean finished;

        MuxerCoordinator(MediaMuxer muxer) {
            this.muxer = muxer;
        }

        synchronized int addTrack(MediaFormat format) throws IOException {
            if (tracks >= 2) throw new IOException("The media muxer received an unexpected encoder track.");
            int track = muxer.addTrack(format);
            tracks++;
            if (tracks == 2) {
                muxer.start();
                started = true;
                notifyAll();
            }
            return track;
        }

        synchronized void writeSample(int track, ByteBuffer encoded, MediaCodec.BufferInfo source) throws Exception {
            if (track < 0) throw new IOException("The encoder produced media before its output format was ready.");
            long deadline = System.currentTimeMillis() + 30_000;
            while (!started && !finished) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) throw new IOException("Audio and video encoders did not initialize in time.");
                wait(remaining);
            }
            if (!started || finished) throw new IOException("The MP4 muxer stopped before writing was complete.");
            ByteBuffer copy = ByteBuffer.allocate(source.size);
            ByteBuffer duplicate = encoded.duplicate();
            duplicate.position(source.offset);
            duplicate.limit(source.offset + source.size);
            copy.put(duplicate);
            copy.flip();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            info.set(0, source.size, source.presentationTimeUs, source.flags);
            muxer.writeSampleData(track, copy, info);
        }

        synchronized void finish() {
            finished = true;
            notifyAll();
            if (started) muxer.stop();
        }

        synchronized void abort() {
            finished = true;
            notifyAll();
        }

        synchronized void release() {
            try {
                muxer.release();
            } catch (Exception ignored) {
            }
        }
    }
}
