package ir.mravlm.adove;

/**
 * رمزگشای Nellymoser Asao (کدک صدای FLV در ضبط‌های Adobe Connect).
 * پورت جاوا از libavcodec/nellymoserdec.c و nellymoser.c در FFmpeg (MIT).
 * خروجی: نمونه‌های float مونو (۲۵۶ نمونه برای هر بلوک ۶۴ بایتی).
 */
final class NellymoserDecoder {

    static final int BLOCK_LEN = 64;
    private static final int HEADER_BITS = 116;
    private static final int DETAIL_BITS = 198;
    private static final int BUF_LEN = 128;
    private static final int FILL_LEN = 124;
    private static final int BIT_CAP = 6;
    static final int SAMPLES = 256;

    private static final float SQRT1_2 = 0.7071067811865476f;
    private static final float SCALE_BIAS = 1.0f / (32768 * 8);

    /** وضعیت اولیه av_lfg_init(seed=0) در FFmpeg. */
    private static final int[] LFG_SEED = {
        0, 0, 0, 0, 0, 0, 0, 0, 993487710, -177477789, -878532612, -1756253497, -83467302,
        -918793952, 1290051261, -1073241565, 931957983, 625063464, -411210757, 2120077587,
        -1752986325, -1334151424, -478822543, -118074766, 1857650097, 816985726, -1462509782,
        -1085127089, 914932016, -193590553, 1196767843, -221501818, 330692274, 560200859,
        187748243, 2109828151, -1962986525, -230942206, -839086717, -308075446, -718372442,
        -655763604, -1535523809, -295803375, -1471031179, 1830758153, 777305478, 87935953,
        -1731449791, -113704807, 2003076411, 41280624, -1538843446, 98396285, 1094250575,
        1451376201, -289319444, -1481435340, 1451737352, 1895684777, 654241511, 1663248509,
        -1896309044, -504568018
    };

    private static final float[] SINE = new float[128];
    private static final float[][] COS = new float[128][128];

    static {
        for (int i = 0; i < 128; i++) {
            SINE[i] = (float) Math.sin((i + 0.5) * (Math.PI / (2.0 * 128)));
        }
        for (int n = 0; n < 128; n++) {
            double base = Math.PI / 128.0 * (n + 0.5 + 128.0);
            for (int k = 0; k < 128; k++) {
                COS[n][k] = (float) Math.cos(base * (k + 0.5));
            }
        }
    }

    private final int[] lfg = LFG_SEED.clone();
    private int lfgIndex;
    private final float[] imdctPrev = new float[128];
    private final float[] imdctOut = new float[128];
    private final float[] buf = new float[FILL_LEN];
    private final float[] pows = new float[FILL_LEN];
    private final int[] bits = new int[BUF_LEN];
    private final short[] sbuf = new short[128];

    /** یک بلوک ۶۴ بایتی را در out[outOff .. outOff+255] می‌نویسد. */
    void decodeBlock(byte[] block, int off, float[] out, int outOff) {
        int baseBit = off * 8;
        int val = NellyTables.INIT[readBits(block, baseBit, 6)];
        int bit = 6;
        int idx = 0;
        for (int i = 0; i < 23; i++) {
            if (i > 0) {
                val += NellyTables.DELTA[readBits(block, baseBit + bit, 5)];
                bit += 5;
            }
            float pval = (float) (-Math.pow(2.0, val / 2048.0) * SCALE_BIAS);
            int size = NellyTables.BAND_SIZES[i];
            for (int j = 0; j < size; j++) {
                buf[idx] = val;
                pows[idx] = pval;
                idx++;
            }
        }
        getSampleBits(buf, bits);
        for (int half = 0; half < 2; half++) {
            int aOff = outOff + half * BUF_LEN;
            int bitPos = baseBit + HEADER_BITS + half * DETAIL_BITS;
            for (int j = 0; j < FILL_LEN; j++) {
                int n = bits[j];
                if (n <= 0) {
                    float v = SQRT1_2 * pows[j];
                    if ((lfgNext() & 1) != 0) {
                        v = -v;
                    }
                    out[aOff + j] = v;
                } else {
                    int v = readBits(block, bitPos, n);
                    bitPos += n;
                    out[aOff + j] = NellyTables.DEQUANT[(1 << n) - 1 + v] * pows[j];
                }
            }
            for (int j = FILL_LEN; j < BUF_LEN; j++) {
                out[aOff + j] = 0f;
            }
            imdct(out, aOff, imdctOut);
            vectorFmulWindow(out, aOff, imdctPrev, imdctOut);
            for (int k = 0; k < 128; k++) {
                float t = imdctPrev[k];
                imdctPrev[k] = imdctOut[k];
                imdctOut[k] = t;
            }
        }
    }

    private int lfgNext() {
        int a = lfg[lfgIndex & 63] = lfg[(lfgIndex - 24) & 63] + lfg[(lfgIndex - 55) & 63];
        lfgIndex++;
        return a;
    }

    private static int readBits(byte[] data, int bitPos, int n) {
        int v = 0;
        for (int i = 0; i < n; i++) {
            int b = (data[bitPos >> 3] >> (bitPos & 7)) & 1;
            v |= b << i;
            bitPos++;
        }
        return v;
    }

    private static void imdct(float[] in, int inOff, float[] out) {
        for (int n = 0; n < 128; n++) {
            float[] row = COS[n];
            double sum = 0;
            for (int k = 0; k < 128; k++) {
                sum += in[inOff + k] * row[k];
            }
            out[n] = (float) -sum;
        }
    }

    private static void vectorFmulWindow(float[] dst, int dstOff, float[] prev, float[] out) {
        for (int i = -64, j = 63; i < 0; i++, j--) {
            float s0 = prev[128 + i];
            float s1 = out[j];
            float wi = SINE[64 + i];
            float wj = SINE[64 + j];
            dst[dstOff + 64 + i] = s0 * wj - s1 * wi;
            dst[dstOff + 64 + j] = s0 * wi + s1 * wj;
        }
    }

    private static int signedShift(int i, int shift) {
        if (shift > 0) {
            return i << shift;
        }
        return i >> -shift;
    }

    private static int avLog2(int v) {
        return v == 0 ? 0 : 31 - Integer.numberOfLeadingZeros(v);
    }

    private static int headroom(int[] la) {
        if (la[0] == 0) {
            return 31;
        }
        int l = 30 - avLog2(Math.abs(la[0]));
        la[0] *= (1 << l);
        return l;
    }

    private static int clip(int v, int a, int b) {
        return v < a ? a : (v > b ? b : v);
    }

    private int sumBits(short[] sbuf, int shift, int off) {
        int ret = 0;
        for (int i = 0; i < FILL_LEN; i++) {
            int b = sbuf[i] - off;
            b = ((b >> (shift - 1)) + 1) >> 1;
            ret += clip(b, 0, BIT_CAP);
        }
        return ret;
    }

    private void getSampleBits(float[] b, int[] bitsOut) {
        short[] sbuf = this.sbuf;
        int bitsum, last_bitsum = 0, small_bitsum = 0, big_bitsum = 0;
        int shift, shift_saved;
        int max = 0;
        for (int i = 0; i < FILL_LEN; i++) {
            max = Math.max(max, (int) b[i]);
        }
        shift = -16;
        int[] maxRef = {max};
        shift += headroom(maxRef);
        int sum = 0;
        for (int i = 0; i < FILL_LEN; i++) {
            sbuf[i] = (short) signedShift((int) b[i], shift);
            sbuf[i] = (short) ((3 * sbuf[i]) >> 2);
            sum += sbuf[i];
        }
        shift += 11;
        shift_saved = shift;
        sum -= DETAIL_BITS << shift;
        int[] sumRef = {sum};
        shift += headroom(sumRef);
        sum = sumRef[0];
        int small_off = (4228 * (sum >> 16)) >> 15;
        shift = shift_saved - (19 + shift - 31);
        small_off = signedShift(small_off, shift);
        bitsum = sumBits(sbuf, shift_saved, small_off);
        int last_off = 0;
        int big_off = 0;
        if (bitsum != DETAIL_BITS) {
            int off = bitsum - DETAIL_BITS;
            for (shift = 0; Math.abs(off) <= 16383; shift++) {
                off *= 2;
            }
            off = (off * 4228) >> 15;
            shift = shift_saved - (19 + shift - 15);
            off = signedShift(off, shift);
            int j;
            for (j = 1; j < 20; j++) {
                last_off = small_off;
                small_off += off;
                last_bitsum = bitsum;
                bitsum = sumBits(sbuf, shift_saved, small_off);
                if ((bitsum - DETAIL_BITS) * (last_bitsum - DETAIL_BITS) <= 0) {
                    break;
                }
            }
            if (bitsum > DETAIL_BITS) {
                big_off = small_off;
                small_off = last_off;
                big_bitsum = bitsum;
                small_bitsum = last_bitsum;
            } else {
                big_off = last_off;
                big_bitsum = last_bitsum;
                small_bitsum = bitsum;
            }
            while (bitsum != DETAIL_BITS && j <= 19) {
                off = (big_off + small_off) >> 1;
                bitsum = sumBits(sbuf, shift_saved, off);
                if (bitsum > DETAIL_BITS) {
                    big_off = off;
                    big_bitsum = bitsum;
                } else {
                    small_off = off;
                    small_bitsum = bitsum;
                }
                j++;
            }
            if (Math.abs(big_bitsum - DETAIL_BITS) >= Math.abs(small_bitsum - DETAIL_BITS)) {
                bitsum = small_bitsum;
            } else {
                small_off = big_off;
                bitsum = big_bitsum;
            }
        }
        for (int i = 0; i < FILL_LEN; i++) {
            int tmp = sbuf[i] - small_off;
            tmp = ((tmp >> (shift_saved - 1)) + 1) >> 1;
            bitsOut[i] = clip(tmp, 0, BIT_CAP);
        }
        if (bitsum > DETAIL_BITS) {
            int tmp = 0, i = 0;
            while (tmp < DETAIL_BITS) {
                tmp += bitsOut[i];
                i++;
            }
            bitsOut[i - 1] -= tmp - DETAIL_BITS;
            for (; i < FILL_LEN; i++) {
                bitsOut[i] = 0;
            }
        }
    }
}
