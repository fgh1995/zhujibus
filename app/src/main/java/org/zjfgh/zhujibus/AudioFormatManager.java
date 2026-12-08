package org.zjfgh.zhujibus;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Locale;

/**
 * 音频格式设置：保存用户在「语音格式设置」中选择的转换目标参数。
 *
 * <p>取值为 {@link #KEEP_ORIGINAL} 时表示"保持原始"：若同一条报站里的所有音频参数一致，
 * 则完全跳过转换；若参数不一致，则由 {@code TTSUtils} 按规则推导目标格式
 * （声道默认取立体声，避免混合时被强制降为单声道）。
 *
 * <p>「首选格式」只影响同名多格式语音包的选择顺序，不改变播放链路：
 * 所有格式最终都解码为 PCM 后再按目标参数合并播放。
 */
public class AudioFormatManager {

    public static final int KEEP_ORIGINAL = 0;

    public static final int[] SAMPLE_RATES = {0, 8000, 11025, 16000, 22050, 32000, 44100, 48000};
    public static final String[] SAMPLE_RATE_LABELS = {
            "保持原始", "8000 Hz", "11025 Hz", "16000 Hz", "22050 Hz", "32000 Hz", "44100 Hz", "48000 Hz"
    };

    public static final int[] BIT_DEPTHS = {0, 8, 16, 24, 32};
    public static final String[] BIT_DEPTH_LABELS = {"保持原始", "8 bit", "16 bit", "24 bit", "32 bit"};

    public static final int[] CHANNELS = {0, 1, 2};
    public static final String[] CHANNEL_LABELS = {"保持原始", "单声道", "立体声"};

    /** 与 VoicePackManager.SUPPORTED_AUDIO_EXT 保持一致；空串表示自动。 */
    public static final String[] FORMATS = {"", "wav", "mp3", "m4a", "aac", "ogg", "flac", "amr", "3gp", "opus", "wma"};
    public static final String[] FORMAT_LABELS = {
            "自动（首个匹配）", "WAV", "MP3", "M4A", "AAC", "OGG", "FLAC", "AMR", "3GP", "Opus", "WMA"
    };

    private static final String PREFS_NAME = "audio_format_prefs";
    private static final String KEY_SAMPLE_RATE = "target_sample_rate";
    private static final String KEY_BITS = "target_bits_per_sample";
    private static final String KEY_CHANNELS = "target_channels";
    private static final String KEY_FORMAT = "preferred_audio_format";

    private static AudioFormatManager sInstance;
    private final SharedPreferences prefs;

    public static synchronized AudioFormatManager getInstance(Context context) {
        if (sInstance == null) {
            sInstance = new AudioFormatManager(context.getApplicationContext());
        }
        return sInstance;
    }

    private AudioFormatManager(Context context) {
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public int getSampleRate() {
        return prefs.getInt(KEY_SAMPLE_RATE, KEEP_ORIGINAL);
    }

    public void setSampleRate(int sampleRate) {
        prefs.edit().putInt(KEY_SAMPLE_RATE, sampleRate).apply();
    }

    public int getBitsPerSample() {
        return prefs.getInt(KEY_BITS, KEEP_ORIGINAL);
    }

    public void setBitsPerSample(int bitsPerSample) {
        prefs.edit().putInt(KEY_BITS, bitsPerSample).apply();
    }

    public int getChannels() {
        return prefs.getInt(KEY_CHANNELS, KEEP_ORIGINAL);
    }

    public void setChannels(int channels) {
        prefs.edit().putInt(KEY_CHANNELS, channels).apply();
    }

    /** 返回首选扩展名（不含点）；空串/未知值表示自动。 */
    public String getPreferredFormat() {
        String v = prefs.getString(KEY_FORMAT, "");
        if (v == null) return "";
        for (String f : FORMATS) {
            if (f.equals(v.toLowerCase(Locale.ROOT))) return f;
        }
        return "";
    }

    public void setPreferredFormat(String format) {
        prefs.edit().putString(KEY_FORMAT, format == null ? "" : format.toLowerCase(Locale.ROOT)).apply();
    }

    /** 把数组中的实际值转换为 Spinner 位置；找不到时回退到 0（保持原始/自动）。 */
    public static int indexOf(int[] values, int value) {
        for (int i = 0; i < values.length; i++) {
            if (values[i] == value) return i;
        }
        return 0;
    }

    /** 把数组中的扩展名转换为 Spinner 位置；找不到时回退到 0（自动）。 */
    public static int indexOf(String[] values, String value) {
        if (value == null) return 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i].equalsIgnoreCase(value)) return i;
        }
        return 0;
    }
}
