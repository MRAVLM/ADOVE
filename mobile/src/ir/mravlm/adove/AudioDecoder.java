package ir.mravlm.adove;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

/**
 * تبدیل فایل صوتی (mp3، m4a، wav، mp4 و…) به قطعه‌های ۱۶ کیلوهرتز مونو
 * بدون هیچ سرور بیرونی. فایل‌های WAV با تحلیل مستقیم هدر و بقیه با MediaCodec گوشی.
 */
final class AudioDecoder {

    static final int RATE = 16000;
    static final int CHUNK_SAMPLES = RATE * 28; // ۲۸ ثانیه؛ Whisper پنجره ۳۰ ثانیه‌ای دارد.

    interface Sink {
        void onChunk(float[] samples, long startSample) throws Exception;
    }

    private AudioDecoder() {
    }

    static long decode(File file, Sink sink) throws Exception {
        PcmConverter converter = new PcmConverter(RATE, 1, sink);
        if (isWav(file)) {
            decodeWav(file, converter);
        } else {
            decodeWithMediaCodec(file, converter);
        }
        return converter.finish();
    }

    private static boolean isWav(File file) {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            if (raf.length() < 12) {
                return false;
            }
            byte[] head = new byte[12];
            raf.readFully(head);
            String riff = new String(head, 0, 4, StandardCharsets.ISO_8859_1);
            String wave = new String(head, 8, 4, StandardCharsets.ISO_8859_1);
            return "RIFF".equals(riff) && "WAVE".equals(wave);
        } catch (IOException e) {
            return false;
        }
    }

    // ------------------------- WAV -------------------------

    private static void decodeWav(File file, PcmConverter converter) throws Exception {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            raf.seek(12);
            int format = 1;
            int channels = 1;
            int rate = RATE;
            int bits = 16;
            long dataOffset = -1;
            long dataLen = 0;
            long length = raf.length();
            while (raf.getFilePointer() + 8 <= length) {
                byte[] header = new byte[8];
                raf.readFully(header);
                String id = new String(header, 0, 4, StandardCharsets.ISO_8859_1);
                long size = readU32(header, 4);
                long next = raf.getFilePointer() + size + (size & 1);
                if ("fmt ".equals(id)) {
                    int readSize = (int) Math.min(size, 64);
                    byte[] fmt = new byte[readSize];
                    raf.readFully(fmt);
                    if (readSize >= 16) {
                        format = readU16(fmt, 0);
                        channels = Math.max(1, readU16(fmt, 2));
                        rate = readS32(fmt, 4);
                        bits = readU16(fmt, 14);
                    }
                    if (next > raf.getFilePointer() && next <= length) {
                        raf.seek(next);
                    }
                } else if ("data".equals(id)) {
                    dataOffset = raf.getFilePointer();
                    dataLen = size;
                    if (dataLen <= 0 || dataLen == 0xFFFFFFFFL || dataOffset + dataLen > length) {
                        dataLen = length - dataOffset;
                    }
                    break;
                } else if (next <= raf.getFilePointer() || next > length + 1) {
                    break;
                } else {
                    raf.seek(next);
                }
            }
            if (dataOffset < 0 || dataLen <= 0) {
                throw new IOException("داده صوتی در فایل WAV پیدا نشد.");
            }
            PcmConverter target = new PcmConverter(rate, channels, converter.sink);
            raf.seek(dataOffset);
            int bytesPerSample = Math.max(1, bits / 8);
            int frameBytes = bytesPerSample * channels;
            byte[] buffer = new byte[Math.max(frameBytes, 262144)];
            long remaining = dataLen;
            while (remaining > 0) {
                int toRead = (int) Math.min(buffer.length, remaining);
                toRead -= toRead % frameBytes;
                if (toRead <= 0) {
                    break;
                }
                int read = raf.read(buffer, 0, toRead);
                if (read <= 0) {
                    break;
                }
                read -= read % frameBytes;
                remaining -= read;
                float[] mono = toMono(buffer, read, channels, bits, format);
                target.feed(mono);
            }
            // انتقال نمونه‌های باقی‌مانده به مبدل اصلی
            target.flushInto(converter);
        }
    }

    private static float[] toMono(byte[] data, int length, int channels, int bits, int format) {
        int bytesPerSample = Math.max(1, bits / 8);
        int frames = length / (bytesPerSample * channels);
        float[] mono = new float[frames];
        int offset = 0;
        for (int i = 0; i < frames; i++) {
            float sum = 0;
            for (int c = 0; c < channels; c++) {
                float value;
                if (format == 3 && bits == 32) {
                    int raw = (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8)
                            | ((data[offset + 2] & 0xFF) << 16) | (data[offset + 3] << 24);
                    value = Float.intBitsToFloat(raw);
                } else if (bits == 16) {
                    int raw = (short) ((data[offset] & 0xFF) | (data[offset + 1] << 8));
                    value = raw / 32768f;
                } else if (bits == 8) {
                    value = ((data[offset] & 0xFF) - 128) / 128f;
                } else if (bits == 24) {
                    int raw = (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8) | (data[offset + 2] << 16);
                    value = raw / 8388608f;
                } else if (bits == 32) {
                    int raw = (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8)
                            | ((data[offset + 2] & 0xFF) << 16) | (data[offset + 3] << 24);
                    value = raw / 2147483648f;
                } else {
                    value = 0;
                }
                sum += value;
                offset += bytesPerSample;
            }
            mono[i] = sum / channels;
        }
        return mono;
    }

    private static int readU16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static long readU32(byte[] b, int off) {
        return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8) | ((b[off + 2] & 0xFFL) << 16) | ((b[off + 3] & 0xFFL) << 24);
    }

    private static int readS32(byte[] b, int off) {
        return (int) readU32(b, off);
    }

    // ------------------------- mp3 / m4a / mp4 -------------------------

    private static void decodeWithMediaCodec(File file, PcmConverter converter) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            extractor.setDataSource(file.getAbsolutePath());
            int track = -1;
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    track = i;
                    format = f;
                    break;
                }
            }
            if (track < 0 || format == null) {
                throw new IOException("فایل صوتی معتبر نیست یا مسیر صوت ندارد.");
            }
            extractor.selectTrack(track);
            String mime = format.getString(MediaFormat.KEY_MIME);
            int rate = format.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? format.getInteger(MediaFormat.KEY_SAMPLE_RATE) : RATE;
            int channels = format.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 1;
            try {
                format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
            } catch (Exception ignored) {
                // بعضی کدک‌ها این کلید را نمی‌پذیرند؛ مقدار پیش‌فرض ۱۶ بیتی است.
            }
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();

            PcmConverter target = new PcmConverter(Math.max(8000, rate), Math.max(1, channels), converter.sink);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            int idle = 0;
            while (!outputDone) {
                if (!inputDone) {
                    int inIndex = codec.dequeueInputBuffer(10000);
                    if (inIndex >= 0) {
                        ByteBuffer input = codec.getInputBuffer(inIndex);
                        int size = input == null ? -1 : extractor.readSampleData(input, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                        idle = 0;
                    }
                }
                int outIndex = codec.dequeueOutputBuffer(info, 10000);
                if (outIndex >= 0) {
                    idle = 0;
                    ByteBuffer output = codec.getOutputBuffer(outIndex);
                    if (output != null && info.size > 0) {
                        byte[] pcm = new byte[info.size];
                        output.position(info.offset);
                        output.get(pcm, 0, info.size);
                        float[] mono = pcm16ToMono(pcm, target.channels);
                        target.feed(mono);
                    }
                    boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    codec.releaseOutputBuffer(outIndex, false);
                    if (eos) {
                        outputDone = true;
                    }
                } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outFormat = codec.getOutputFormat();
                    int outRate = outFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                            ? outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) : target.inRate;
                    int outChannels = outFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                            ? outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : target.channels;
                    if (outRate != target.inRate || outChannels != target.channels) {
                        target.flushInto(converter);
                        target = new PcmConverter(Math.max(8000, outRate), Math.max(1, outChannels), converter.sink);
                    }
                    idle = 0;
                } else {
                    idle++;
                    if (idle > 600) {
                        throw new IOException("رمزگشایی صوت متوقف شد (فایل ممکن است خراب باشد).");
                    }
                }
            }
            target.flushInto(converter);
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Exception ignored) {
                }
                try {
                    codec.release();
                } catch (Exception ignored) {
                }
            }
            extractor.release();
        }
    }

    // ------------------------- FLV: AAC / MP3 -------------------------

    /** خواندن AudioSpecificConfig از فایل FLV (اگر صوت AAC باشد). */
    static byte[] findFlvAsc(RandomAccessFile raf) throws IOException {
        long len = raf.length();
        long pos = flvStart(raf);
        byte[] tag = new byte[11];
        while (pos + 11 <= len) {
            raf.seek(pos);
            raf.readFully(tag);
            int type = tag[0] & 0xFF;
            int size = ((tag[1] & 0xFF) << 16) | ((tag[2] & 0xFF) << 8) | (tag[3] & 0xFF);
            long next = pos + 11 + size + 4L;
            if (size <= 0 || next > len) {
                break;
            }
            if (type == 8 && size > 2) {
                int head = raf.read();
                int packetType = raf.read();
                if (head >= 0 && ((head >> 4) & 0x0F) == 10 && packetType == 0) {
                    byte[] asc = new byte[size - 2];
                    raf.readFully(asc);
                    return asc;
                }
            }
            pos = next;
        }
        return null;
    }

    /** شروع داده‌های FLV (بعد از هدر و PreviousTagSize0). */
    private static long flvStart(RandomAccessFile raf) throws IOException {
        if (raf.length() < 13) {
            throw new IOException("فایل FLV خیلی کوتاه است.");
        }
        byte[] head = new byte[13];
        raf.seek(0);
        raf.readFully(head);
        if (head[0] != 'F' || head[1] != 'L' || head[2] != 'V') {
            throw new IOException("فایل FLV نیست.");
        }
        long offset = ((head[5] & 0xFFL) << 24) | ((head[6] & 0xFFL) << 16)
                | ((head[7] & 0xFFL) << 8) | (head[8] & 0xFFL);
        if (offset < 9) {
            offset = 9;
        }
        return offset + 4;
    }

    /** پخش یکایک فریم‌های خام AAC از داخل FLV. */
    static final class FlvAacReader {
        private final RandomAccessFile raf;
        private final byte[] tag = new byte[11];
        private long pos;
        byte[] frame = new byte[2048];

        FlvAacReader(RandomAccessFile raf) throws IOException {
            this.raf = raf;
            this.pos = flvStart(raf);
        }

        /** فریم بعدی AAC را در frame می‌گذارد و طولش را برمی‌گرداند؛ -1 در پایان. */
        int next() throws IOException {
            long len = raf.length();
            while (pos + 11 <= len) {
                raf.seek(pos);
                raf.readFully(tag);
                int type = tag[0] & 0xFF;
                int size = ((tag[1] & 0xFF) << 16) | ((tag[2] & 0xFF) << 8) | (tag[3] & 0xFF);
                long next = pos + 11 + size + 4L;
                if (size <= 0 || next > len) {
                    break;
                }
                if (type == 8 && size > 2) {
                    int head = raf.read();
                    int packetType = raf.read();
                    if (head >= 0 && ((head >> 4) & 0x0F) == 10 && packetType == 1) {
                        int payload = size - 2;
                        if (frame.length < payload) {
                            frame = new byte[payload];
                        }
                        raf.readFully(frame, 0, payload);
                        pos = next;
                        return payload;
                    }
                }
                pos = next;
            }
            return -1;
        }
    }

    /** رمزگشایی صدای AAC داخل FLV بدون نیاز به MediaExtractor. */
    static long decodeFlvAac(File file, Sink sink) throws Exception {
        byte[] asc;
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            asc = findFlvAsc(raf);
        }
        if (asc == null || asc.length < 2) {
            throw new IOException("پیکربندی AAC در FLV پیدا نشد.");
        }
        int[] info = parseAudioSpecificConfig(asc);
        int rate = Math.max(8000, info[0]);
        int channels = info[1];
        PcmConverter converter = new PcmConverter(RATE, 1, sink);
        MediaCodec codec = null;
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            MediaFormat format = MediaFormat.createAudioFormat("audio/mp4a-latm", rate, channels);
            format.setByteBuffer("csd-0", ByteBuffer.wrap(asc));
            codec = MediaCodec.createDecoderByType("audio/mp4a-latm");
            codec.configure(format, null, null, 0);
            codec.start();

            FlvAacReader reader = new FlvAacReader(raf);
            PcmConverter target = new PcmConverter(rate, channels, converter.sink);
            MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            int idle = 0;
            long pts = 0;
            long ptsStep = 1024L * 1000000L / rate;
            while (!outputDone) {
                if (!inputDone) {
                    int inIndex = codec.dequeueInputBuffer(10000);
                    if (inIndex >= 0) {
                        ByteBuffer input = codec.getInputBuffer(inIndex);
                        int size = input == null ? -1 : reader.next();
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            input.clear();
                            input.put(reader.frame, 0, size);
                            codec.queueInputBuffer(inIndex, 0, size, pts, 0);
                            pts += ptsStep;
                        }
                        idle = 0;
                    }
                }
                int outIndex = codec.dequeueOutputBuffer(bufferInfo, 10000);
                if (outIndex >= 0) {
                    ByteBuffer output = codec.getOutputBuffer(outIndex);
                    if (output != null && bufferInfo.size > 0) {
                        byte[] pcm = new byte[bufferInfo.size];
                        output.position(bufferInfo.offset);
                        output.get(pcm, 0, bufferInfo.size);
                        target.feed(pcm16ToMono(pcm, target.channels));
                    }
                    boolean eos = (bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    codec.releaseOutputBuffer(outIndex, false);
                    if (eos) {
                        outputDone = true;
                    }
                    idle = 0;
                } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outFormat = codec.getOutputFormat();
                    int outRate = outFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                            ? outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) : target.inRate;
                    int outChannels = outFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                            ? outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : target.channels;
                    if (outRate != target.inRate || outChannels != target.channels) {
                        target.flushInto(converter);
                        target = new PcmConverter(Math.max(8000, outRate), Math.max(1, outChannels), converter.sink);
                    }
                    idle = 0;
                } else {
                    idle++;
                    if (idle > 900) {
                        throw new IOException("رمزگشایی AAC متوقف شد.");
                    }
                }
            }
            target.flushInto(converter);
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Exception ignored) {
                }
                try {
                    codec.release();
                } catch (Exception ignored) {
                }
            }
        }
        return converter.finish();
    }

    /** نرخ و تعداد کانال را از AudioSpecificConfig می‌خواند. */
    static int[] parseAudioSpecificConfig(byte[] asc) {
        int objectType = readMsbBits(asc, 0, 5);
        int freqIndex = readMsbBits(asc, 5, 4);
        int channels = readMsbBits(asc, 9, 4);
        int bit = 13;
        int rate = aacSampleRate(freqIndex);
        if (freqIndex == 15) {
            rate = readMsbBits(asc, 13, 24);
            bit = 37;
        }
        if (objectType == 5 || objectType == 29) {
            int extIndex = readMsbBits(asc, bit, 4);
            int extRate = extIndex == 15 ? readMsbBits(asc, bit + 4, 24) : aacSampleRate(extIndex);
            if (extRate > 0) {
                rate = extRate;
            }
        }
        if (rate <= 0) {
            rate = 44100;
        }
        if (channels <= 0 || channels > 8) {
            channels = 1;
        }
        return new int[]{rate, channels};
    }

    private static int readMsbBits(byte[] data, int bitPos, int count) {
        int value = 0;
        for (int i = 0; i < count; i++) {
            int pos = bitPos + i;
            int bit = pos / 8 < data.length ? (data[pos / 8] >> (7 - (pos % 8))) & 1 : 0;
            value = (value << 1) | bit;
        }
        return value;
    }

    private static int aacSampleRate(int index) {
        int[] rates = {96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350};
        return index >= 0 && index < rates.length ? rates[index] : 0;
    }

    /** جداکردن فریم‌های MP3 از داخل FLV در یک جریان خروجی. تعداد فریم‌ها را برمی‌گرداند. */
    static int copyFlvMp3(File file, OutputStream os) throws IOException {
        int frames = 0;
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long len = raf.length();
            long pos = flvStart(raf);
            byte[] tag = new byte[11];
            while (pos + 11 <= len) {
                raf.seek(pos);
                raf.readFully(tag);
                int type = tag[0] & 0xFF;
                int size = ((tag[1] & 0xFF) << 16) | ((tag[2] & 0xFF) << 8) | (tag[3] & 0xFF);
                long next = pos + 11 + size + 4L;
                if (size <= 0 || next > len) {
                    break;
                }
                if (type == 8 && size > 1) {
                    int head = raf.read();
                    int format = head < 0 ? -1 : (head >> 4) & 0x0F;
                    if (format == 2 || format == 14) {
                        byte[] payload = new byte[size - 1];
                        raf.readFully(payload);
                        os.write(payload);
                        frames++;
                    }
                }
                pos = next;
            }
        }
        return frames;
    }

    /** رمزگشایی صدای MP3 داخل FLV: فریم‌ها جدا و با MediaExtractor گوشی پخش می‌شوند. */
    static long decodeFlvMp3(File file, Sink sink) throws Exception {
        File tmp = new File(file.getParentFile(), file.getName() + ".mp3tmp");
        int frames;
        try (OutputStream os = new BufferedOutputStream(new FileOutputStream(tmp), 131072)) {
            frames = copyFlvMp3(file, os);
        }
        if (frames == 0) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return 0;
        }
        try {
            return decode(tmp, sink);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    private static float[] pcm16ToMono(byte[] pcm, int channels) {
        int frameBytes = 2 * channels;
        int frames = pcm.length / frameBytes;
        float[] mono = new float[frames];
        int offset = 0;
        if (channels == 1) {
            for (int i = 0; i < frames; i++) {
                short s = (short) ((pcm[offset] & 0xFF) | (pcm[offset + 1] << 8));
                mono[i] = s / 32768f;
                offset += 2;
            }
            return mono;
        }
        for (int i = 0; i < frames; i++) {
            float sum = 0;
            for (int c = 0; c < channels; c++) {
                short s = (short) ((pcm[offset] & 0xFF) | (pcm[offset + 1] << 8));
                sum += s / 32768f;
                offset += 2;
            }
            mono[i] = sum / channels;
        }
        return mono;
    }

    // ------------------------- نمونه‌ساز مجدد و قطعه‌بندی -------------------------

    private static final class PcmConverter {
        final int inRate;
        final int channels;
        final Sink sink;
        final double step;
        float[] carry = new float[0];
        double frac = 0;
        final float[] chunk = new float[CHUNK_SAMPLES];
        int chunkLen = 0;
        long totalOut = 0;

        PcmConverter(int inRate, int channels, Sink sink) {
            this.inRate = inRate <= 0 ? RATE : inRate;
            this.channels = channels <= 0 ? 1 : channels;
            this.sink = sink;
            this.step = this.inRate / (double) RATE;
        }

        void feed(float[] mono) throws Exception {
            if (mono == null || mono.length == 0) {
                return;
            }
            if (step == 1.0) {
                push(mono, 0, mono.length);
                return;
            }
            float[] combined = new float[carry.length + mono.length];
            System.arraycopy(carry, 0, combined, 0, carry.length);
            System.arraycopy(mono, 0, combined, carry.length, mono.length);
            int len = combined.length;
            int maxOut = (int) (len / step) + 2;
            float[] tmp = new float[maxOut];
            int outLen = 0;
            double pos = frac;
            while (pos + step <= len) {
                int a = (int) Math.floor(pos);
                int b = (int) Math.floor(pos + step);
                if (b <= a) {
                    b = a + 1;
                }
                if (b > len) {
                    b = len;
                }
                float sum = 0;
                for (int i = a; i < b; i++) {
                    sum += combined[i];
                }
                if (outLen < maxOut) {
                    tmp[outLen++] = sum / (b - a);
                }
                pos += step;
            }
            int keepFrom = Math.min(len, (int) Math.floor(pos));
            carry = Arrays.copyOfRange(combined, keepFrom, len);
            frac = pos - keepFrom;
            push(tmp, 0, outLen);
        }

        private void push(float[] data, int offset, int length) throws Exception {
            int remaining = length;
            int off = offset;
            while (remaining > 0) {
                int n = Math.min(remaining, CHUNK_SAMPLES - chunkLen);
                System.arraycopy(data, off, chunk, chunkLen, n);
                chunkLen += n;
                off += n;
                remaining -= n;
                if (chunkLen == CHUNK_SAMPLES) {
                    emit();
                }
            }
        }

        private void emit() throws Exception {
            float[] copy = Arrays.copyOf(chunk, chunkLen);
            long start = totalOut;
            totalOut += chunkLen;
            chunkLen = 0;
            sink.onChunk(copy, start);
        }

        /** نمونه‌های پرشده در این مبدل را به مبدل دیگر منتقل می‌کند (تغییر نرخ یا کانال وسط فایل). */
        void flushInto(PcmConverter outer) throws Exception {
            if (this == outer) {
                return;
            }
            if (chunkLen > 0) {
                float[] rest = Arrays.copyOf(chunk, chunkLen);
                chunkLen = 0;
                outer.push(rest, 0, rest.length);
            }
        }

        long finish() throws Exception {
            if (chunkLen > RATE / 2) { // قطعه‌های خیلی کوتاه (کمتر از نیم ثانیه) فرستاده نمی‌شوند.
                emit();
            } else {
                chunkLen = 0;
            }
            return totalOut;
        }

        @Override
        public String toString() {
            return String.format(Locale.US, "PcmConverter(%d Hz, %d ch)", inRate, channels);
        }
    }
}
