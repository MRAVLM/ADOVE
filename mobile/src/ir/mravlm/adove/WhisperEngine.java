package ir.mravlm.adove;

import android.content.Context;

import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig;

/** موتور تبدیل صوت به متن لوکال با sherpa-onnx (مدل Whisper روی CPU گوشی). */
final class WhisperEngine implements AutoCloseable {

    private final OfflineRecognizer recognizer;

    WhisperEngine(Context context, ModelManager.Files files, String language) {
        FeatureConfig feature = new FeatureConfig();
        feature.setSampleRate(AudioDecoder.RATE);
        feature.setFeatureDim(80);
        feature.setDither(0f);

        OfflineWhisperModelConfig whisper = new OfflineWhisperModelConfig();
        whisper.setEncoder(files.encoder.getAbsolutePath());
        whisper.setDecoder(files.decoder.getAbsolutePath());
        whisper.setLanguage(language == null ? "" : language);
        whisper.setTask("transcribe");
        whisper.setEnableTokenTimestamps(false);
        whisper.setEnableSegmentTimestamps(false);

        OfflineModelConfig model = new OfflineModelConfig();
        model.setWhisper(whisper);
        model.setTokens(files.tokens.getAbsolutePath());
        model.setModelType("whisper");
        model.setProvider("cpu");
        model.setNumThreads(Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors())));
        model.setDebug(false);

        OfflineRecognizerConfig config = new OfflineRecognizerConfig();
        config.setFeatConfig(feature);
        config.setModelConfig(model);
        config.setDecodingMethod("greedy_search");

        recognizer = new OfflineRecognizer(context.getAssets(), config);
    }

    /** یک قطعه ۲۸ ثانیه‌ای ۱۶ کیلوهرتز را رونویسی می‌کند. */
    String transcribeChunk(float[] samples) {
        OfflineStream stream = recognizer.createStream();
        try {
            stream.acceptWaveform(samples, AudioDecoder.RATE);
            recognizer.decode(stream);
            OfflineRecognizerResult result = recognizer.getResult(stream);
            String text = result == null ? "" : result.getText();
            return text == null ? "" : text.trim();
        } finally {
            try {
                stream.release();
            } catch (Exception ignored) {
            }
        }
    }

    /** انرژی مؤثر قطعه؛ برای رد کردن سکوت‌های طولانی و جلوگیری از توهم مدل. */
    static double rms(float[] samples) {
        if (samples == null || samples.length == 0) {
            return 0;
        }
        double sum = 0;
        for (float s : samples) {
            sum += (double) s * s;
        }
        return Math.sqrt(sum / samples.length);
    }

    @Override
    public void close() {
        try {
            recognizer.release();
        } catch (Exception ignored) {
        }
    }
}
