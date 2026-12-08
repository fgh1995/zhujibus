package org.zjfgh.zhujibus;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaPlayer;
import android.media.SoundPool;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class TTSUtils implements TextToSpeech.OnInitListener {
    private static final String TAG = "TTSUtils";

    private static TTSUtils instance;
    private TextToSpeech tts;
    private boolean isInitialized = false;
    private Context context;
    private Locale defaultLocale = Locale.CHINESE;
    private float speechRate = 1.0f;
    private float pitch = 1.0f;

    private SoundPool soundPool;
    private MediaPlayer mediaPlayer;
    private HashMap<Integer, Integer> soundMap = new HashMap<>();
    private Handler mainHandler = new Handler();
    private Handler backgroundHandler;
    private HandlerThread backgroundThread;
    private boolean isPlaying = false;
    private String currentUtteranceId;
    private List<QueuedAnnouncement> pendingAnnouncements = new ArrayList<>();
    // 计划发车提醒队列：多条线路同一分钟发车时依次播报
    private final List<DepartureAnnouncement> pendingDepartures = new ArrayList<>();

    // 合成完成闩：utteranceId -> 闩，用于 synthesizeToFile 后精确等待落盘，
    // 避免固定 500ms 盲等读到"半截文件"（WAV 头/数据不完整 → 解析出错误采样率 → 重采样后变快/变调）。
    private final Map<String, CountDownLatch> pendingSynthLatches = new ConcurrentHashMap<>();

    private AudioManager audioManager;
    private AudioFocusRequest audioFocusRequest;
    private boolean hasAudioFocus = false;

    private byte[] mergedAudioBytes;

    private static final AudioAttributes UNIFIED_AUDIO_ATTRIBUTES = new AudioAttributes.Builder()
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .build();

    private static class PlaybackItem {
        enum Type { WAV, TTS_CN, TTS_EN, MEDIA_PLAYER_WAV, FILE_WAV }
        Type type;
        int rawResId;
        String text;
        String wavFilePath;

        PlaybackItem(int rawResId) {
            this.type = Type.WAV;
            this.rawResId = rawResId;
        }

        PlaybackItem(String text, Type type) {
            this.type = type;
            this.text = text;
        }

        PlaybackItem(int rawResId, Type type) {
            this.type = type;
            this.rawResId = rawResId;
        }

        PlaybackItem(String wavFilePath, boolean isFileWav) {
            this.type = Type.FILE_WAV;
            this.wavFilePath = wavFilePath;
        }
    }

    private static class QueuedAnnouncement {
        String lineName;
        String endStation;
        String nextStationName;

        QueuedAnnouncement(String lineName, String endStation, String nextStationName) {
            this.lineName = lineName;
            this.endStation = endStation;
            this.nextStationName = nextStationName;
        }
    }

    /** 计划发车提醒的播报参数（planTime 统一为 HH:mm） */
    private static class DepartureAnnouncement {
        String lineName;
        String startStation;
        String endStation;
        String planTime;

        DepartureAnnouncement(String lineName, String startStation, String endStation, String planTime) {
            this.lineName = lineName;
            this.startStation = startStation;
            this.endStation = endStation;
            this.planTime = planTime;
        }
    }

    public static synchronized TTSUtils getInstance(Context context) {
        if (instance == null) {
            instance = new TTSUtils(context);
        }
        return instance;
    }

    private TTSUtils(Context context) {
        this.context = context.getApplicationContext();
        audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        backgroundThread = new HandlerThread("TTSBackgroundThread");
        backgroundThread.start();
        backgroundHandler = new Handler(backgroundThread.getLooper());
        initAudioFocusRequest();
        initTTS();
        initSoundPool();
    }

    private void initAudioFocusRequest() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(UNIFIED_AUDIO_ATTRIBUTES)
                    .setOnAudioFocusChangeListener(new AudioManager.OnAudioFocusChangeListener() {
                        @Override
                        public void onAudioFocusChange(int focusChange) {
                            switch (focusChange) {
                                case AudioManager.AUDIOFOCUS_LOSS:
                                    Log.d(TAG, "AudioFocus: 失去焦点, 停止播放");
                                    stopAll();
                                    hasAudioFocus = false;
                                    break;
                                case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                                    Log.d(TAG, "AudioFocus: 暂时失去焦点");
                                    pausePlayback();
                                    break;
                                case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                                    Log.d(TAG, "AudioFocus: 暂时失去焦点, 降低音量");
                                    break;
                                case AudioManager.AUDIOFOCUS_GAIN:
                                    Log.d(TAG, "AudioFocus: 获得焦点");
                                    hasAudioFocus = true;
                                    resumePlayback();
                                    break;
                            }
                        }
                    })
                    .build();
        }
    }

    private boolean requestAudioFocus() {
        if (audioManager == null || audioFocusRequest == null) {
            return false;
        }
        int result = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            result = audioManager.requestAudioFocus(audioFocusRequest);
        }
        hasAudioFocus = (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        return hasAudioFocus;
    }

    private void abandonAudioFocus() {
        if (audioManager != null && audioFocusRequest != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioManager.abandonAudioFocusRequest(audioFocusRequest);
            }
            hasAudioFocus = false;
        }
    }

    private void pausePlayback() {
        if (mediaPlayer != null && mediaPlayer.isPlaying()) {
            mediaPlayer.pause();
        }
    }

    private void resumePlayback() {
        if (mediaPlayer != null && !mediaPlayer.isPlaying()) {
            mediaPlayer.start();
        }
    }

    private void initSoundPool() {
        soundPool = new SoundPool.Builder()
                .setMaxStreams(10)
                .setAudioAttributes(UNIFIED_AUDIO_ATTRIBUTES)
                .build();
        backgroundHandler.post(this::loadSounds);
    }

    private void loadSounds() {
        int[] cnNumRes = {
                R.raw.dingdong,
                R.raw.network_stop_chime,
                R.raw.cn_num_0, R.raw.cn_num_1, R.raw.cn_num_2, R.raw.cn_num_3, R.raw.cn_num_4,
                R.raw.cn_num_5, R.raw.cn_num_6, R.raw.cn_num_7, R.raw.cn_num_8, R.raw.cn_num_9,
                R.raw.cn_num_10, R.raw.cn_num_11, R.raw.cn_num_12, R.raw.cn_num_13, R.raw.cn_num_14,
                R.raw.cn_num_15, R.raw.cn_num_16, R.raw.cn_num_17, R.raw.cn_num_18, R.raw.cn_num_19,
                R.raw.cn_num_20, R.raw.cn_num_21, R.raw.cn_num_22, R.raw.cn_num_23, R.raw.cn_num_24,
                R.raw.cn_num_25, R.raw.cn_num_26, R.raw.cn_num_27, R.raw.cn_num_28, R.raw.cn_num_29,
                R.raw.cn_num_30, R.raw.cn_num_31, R.raw.cn_num_32, R.raw.cn_num_33, R.raw.cn_num_34,
                R.raw.cn_num_35, R.raw.cn_num_36, R.raw.cn_num_37, R.raw.cn_num_38, R.raw.cn_num_39,
                R.raw.cn_num_40, R.raw.cn_num_41, R.raw.cn_num_42, R.raw.cn_num_43, R.raw.cn_num_44,
                R.raw.cn_num_45, R.raw.cn_num_46, R.raw.cn_num_47, R.raw.cn_num_48, R.raw.cn_num_49,
                R.raw.cn_num_50, R.raw.cn_num_51, R.raw.cn_num_52, R.raw.cn_num_53, R.raw.cn_num_54,
                R.raw.cn_num_55, R.raw.cn_num_56, R.raw.cn_num_57, R.raw.cn_num_58, R.raw.cn_num_59,
                R.raw.cn_num_60, R.raw.cn_num_61, R.raw.cn_num_62, R.raw.cn_num_63, R.raw.cn_num_64,
                R.raw.cn_num_65, R.raw.cn_num_66, R.raw.cn_num_67, R.raw.cn_num_68, R.raw.cn_num_69,
                R.raw.cn_num_70, R.raw.cn_num_71, R.raw.cn_num_72, R.raw.cn_num_73, R.raw.cn_num_74,
                R.raw.cn_num_75, R.raw.cn_num_76, R.raw.cn_num_77, R.raw.cn_num_78, R.raw.cn_num_79,
                R.raw.cn_num_80, R.raw.cn_num_81, R.raw.cn_num_82, R.raw.cn_num_83, R.raw.cn_num_84,
                R.raw.cn_num_85, R.raw.cn_num_86, R.raw.cn_num_87, R.raw.cn_num_88, R.raw.cn_num_89,
                R.raw.cn_num_90, R.raw.cn_num_91, R.raw.cn_num_92, R.raw.cn_num_93, R.raw.cn_num_94,
                R.raw.cn_num_95, R.raw.cn_num_96, R.raw.cn_num_97, R.raw.cn_num_98, R.raw.cn_num_99,
                R.raw.cn_num_100, R.raw.cn_num_yao, R.raw.cn_route,
                R.raw.cn_00_welcom_zhuji, R.raw.cn_00_bus, R.raw.cn_01_this_bus_is_from,R.raw.cn_this_bus_has_no_conductor,
                R.raw.cn_01_zhuji_bus_reminder, R.raw.cn_02_heading_to, R.raw.cn_03_direction,
                R.raw.cn_03_starting_stop_departing, R.raw.cn_04_arriving, R.raw.cn_04_the_bus_is_moving_tips,
                R.raw.cn_05_next_station, R.raw.cn_06_press_the_bell_to_get_off_tips, R.raw.cn_66_press_the_bell_to_get_off,
                R.raw.cn_17_terminal_station, R.raw.cn_07_passengers_terminal_station, R.raw.cn_08_thank_you_for_riding_with_us, R.raw.cn_091_we_are_now_at,
                R.raw.en_00_welcome_aboard_the_zhuji, R.raw.en_01_this_bus_is_from, R.raw.en_01_zhuji_bus_reminder, R.raw.en_02_bound_for,
                R.raw.en_02_to, R.raw.en_03_is_arriving_at, R.raw.en_03_starting_stop_departing,
                R.raw.en_04_the_bus_is_moving_tips, R.raw.en_05_next_station,
                R.raw.en_06_press_the_bell_to_get_off_tips, R.raw.en_66_press_the_bell_to_get_off,
                R.raw.en_17_terminal_station,R.raw.en_07_passengers_terminal_station,
                R.raw.en_08_thank_you_for_riding_with_us, R.raw.en_091_we_are_now_at, R.raw.en_092_passengers_getting_off,
                R.raw.cn_031_starting_stop_departing
        };
        int[] enNumRes = {
                R.raw.dingdong,
                R.raw.en_num_0, R.raw.en_num_1, R.raw.en_num_2, R.raw.en_num_3, R.raw.en_num_4,
                R.raw.en_num_5, R.raw.en_num_6, R.raw.en_num_7, R.raw.en_num_8, R.raw.en_num_9,
                R.raw.en_num_10, R.raw.en_num_11, R.raw.en_num_12, R.raw.en_num_13, R.raw.en_num_14,
                R.raw.en_num_15, R.raw.en_num_16, R.raw.en_num_17, R.raw.en_num_18, R.raw.en_num_19,
                R.raw.en_num_20, R.raw.en_num_21, R.raw.en_num_22, R.raw.en_num_23, R.raw.en_num_24,
                R.raw.en_num_25, R.raw.en_num_26, R.raw.en_num_27, R.raw.en_num_28, R.raw.en_num_29,
                R.raw.en_num_30, R.raw.en_num_31, R.raw.en_num_32, R.raw.en_num_33, R.raw.en_num_34,
                R.raw.en_num_35, R.raw.en_num_36, R.raw.en_num_37, R.raw.en_num_38, R.raw.en_num_39,
                R.raw.en_num_40, R.raw.en_num_41, R.raw.en_num_42, R.raw.en_num_43, R.raw.en_num_44,
                R.raw.en_num_45, R.raw.en_num_46, R.raw.en_num_47, R.raw.en_num_48, R.raw.en_num_49,
                R.raw.en_num_50, R.raw.en_num_51, R.raw.en_num_52, R.raw.en_num_53, R.raw.en_num_54,
                R.raw.en_num_55, R.raw.en_num_56, R.raw.en_num_57, R.raw.en_num_58, R.raw.en_num_59,
                R.raw.en_num_60, R.raw.en_num_61, R.raw.en_num_62, R.raw.en_num_63, R.raw.en_num_64,
                R.raw.en_num_65, R.raw.en_num_66, R.raw.en_num_67, R.raw.en_num_68, R.raw.en_num_69,
                R.raw.en_num_70, R.raw.en_num_71, R.raw.en_num_72, R.raw.en_num_73, R.raw.en_num_74,
                R.raw.en_num_75, R.raw.en_num_76, R.raw.en_num_77, R.raw.en_num_78, R.raw.en_num_79,
                R.raw.en_num_80, R.raw.en_num_81, R.raw.en_num_82, R.raw.en_num_83, R.raw.en_num_84,
                R.raw.en_num_85, R.raw.en_num_86, R.raw.en_num_87, R.raw.en_num_88, R.raw.en_num_89,
                R.raw.en_num_90, R.raw.en_num_91, R.raw.en_num_92, R.raw.en_num_93, R.raw.en_num_94,
                R.raw.en_num_95, R.raw.en_num_96, R.raw.en_num_97, R.raw.en_num_98, R.raw.en_num_99,
                R.raw.en_route, R.raw.en_031_starting_stop_departing,R.raw.en_this_bus_has_no_conductor
        };
        for (int resId : cnNumRes) {
            int soundId = soundPool.load(context, resId, 1);
            soundMap.put(resId, soundId);
        }
        for (int resId : enNumRes) {
            int soundId = soundPool.load(context, resId, 1);
            soundMap.put(resId, soundId);
        }
    }

    private void initTTS() {
        tts = new TextToSpeech(context, this);
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(String utteranceId) {
                Log.d(TAG, "TTS开始: " + utteranceId);
            }

            @Override
            public void onDone(String utteranceId) {
                Log.d(TAG, "TTS完成: " + utteranceId);
                CountDownLatch latch = pendingSynthLatches.get(utteranceId);
                if (latch != null) latch.countDown();
            }

            @Override
            public void onError(String utteranceId) {
                Log.e(TAG, "TTS出错: " + utteranceId);
                CountDownLatch latch = pendingSynthLatches.get(utteranceId);
                if (latch != null) latch.countDown();
            }
        });
    }

    @Override
    public void onInit(int status) {
        if (status == TextToSpeech.SUCCESS) {
            int result = tts.setLanguage(defaultLocale);
            if (result == TextToSpeech.LANG_MISSING_DATA ||
                    result == TextToSpeech.LANG_NOT_SUPPORTED) {
                Log.e(TAG, "语言不支持或数据缺失");
            } else {
                isInitialized = true;
                tts.setSpeechRate(speechRate);
                tts.setPitch(pitch);
                Log.d(TAG, "TTS初始化成功");
            }
        } else {
            Log.e(TAG, "TTS初始化失败" + status);
        }
    }

    public void setLanguage(Locale locale) {
        if (isInitialized) {
            defaultLocale = locale;
            tts.setLanguage(locale);
        }
    }

    public void setSpeechRate(float rate) {
        if (isInitialized) {
            speechRate = rate;
            tts.setSpeechRate(rate);
        }
    }

    public void setPitch(float pitch) {
        if (isInitialized) {
            this.pitch = pitch;
            tts.setPitch(pitch);
        }
    }

    public void speak(String text) {
        speak(text, null);
    }

    public void speak(String text, String utteranceId) {
        if (isInitialized && text != null && !text.isEmpty()) {
            if (utteranceId == null) {
                utteranceId = String.valueOf(System.currentTimeMillis());
            }
            if (!requestAudioFocus()) {
                Log.w(TAG, "无法获取音频焦点");
            }
            tts.setAudioAttributes(UNIFIED_AUDIO_ATTRIBUTES);
            tts.stop();
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId);
        }
    }

    public void playArrivalAnnouncement(String lineName, String startStation, String endStation, String nextStationName) {
        if (isPlaying) {
            // 正在播（或正在合成，见下面的占位）：排队，等当前内容播完后由回调续播
            pendingAnnouncements.add(new QueuedAnnouncement(lineName, endStation, nextStationName));
            return;
        }
        pendingAnnouncements.clear();
        pendingAnnouncements.add(new QueuedAnnouncement(lineName, endStation, nextStationName));
        // 先占位标记为播放中：合并音频是在后台线程构建的（TTS 合成可能耗时数百毫秒），
        // 若等到真正 start() 才置位，这段空窗期内进来的提醒会被误判为“空闲”，
        // 从而执行 pendingAnnouncements.clear() 把本条（乃至刚排队的）提醒丢掉、或重复启动播放互相打断。
        isPlaying = true;
        backgroundHandler.post(() -> {
            List<PlaybackItem> items = new ArrayList<>();
            buildArrivalAnnouncementWithDirection(items, lineName, endStation, nextStationName);
            buildAndPlayMergedAudio(items);
        });
    }

    /**
     * 进站提醒（排队播报）。用于同一条线路/多线路同一批播报时把后续车队接在后面播。
     * 若当前没有任何内容在播（例如上一段刚播完），则立即启动播放，避免排队项一直没人播。
     */
    public void queueArrivalAnnouncement(String lineName, String startStation, String endStation, String nextStationName) {
        if (!isPlaying && pendingAnnouncements.isEmpty()) {
            // 当前没有任何内容在播：不排队，直接播，避免“排进队列却没人触发播放”而漏播
            playArrivalAnnouncement(lineName, startStation, endStation, nextStationName);
            return;
        }
        pendingAnnouncements.add(new QueuedAnnouncement(lineName, endStation, nextStationName));
    }

    /**
     * 计划发车提醒（立即播报）。当前播放器忙（正在播进站提醒或其它发车提醒）时自动改为排队。
     *
     * @param lineName     线路名，如 "9路A"
     * @param startStation 起点站
     * @param endStation   终点站
     * @param planTime     计划发车时间，形如 "HH:mm"（也兼容 "HH:mm:ss"、"yyyy-MM-dd HH:mm:ss"）
     */
    public void playDepartureAnnouncement(String lineName, String startStation, String endStation, String planTime) {
        DepartureAnnouncement da = new DepartureAnnouncement(lineName, startStation, endStation, planTime);
        pendingDepartures.add(da);
        // 有正在播放/待播的内容时排队，等它播完后依次播；
        // 否则必须在这里启动播放 —— 注意不能因为「队列里还有之前排队的项」就直接返回，
        // 否则那些排队项没有任何时机被触发播放（表现为计划发车提醒一直不响）。
        if (isPlaying || !pendingAnnouncements.isEmpty()) {
            return;
        }
        playNextDepartureAnnouncement();
    }

    /**
     * 计划发车提醒（排队播报）。用于"同一时刻多条线路发车"时把后续线路接在后面播。
     * 若当前没有任何内容在播，则立即启动播放，避免排队项一直没人播。
     */
    public void queueDepartureAnnouncement(String lineName, String startStation, String endStation, String planTime) {
        pendingDepartures.add(new DepartureAnnouncement(lineName, startStation, endStation, planTime));
        if (!isPlaying && pendingAnnouncements.isEmpty()) {
            playNextDepartureAnnouncement();
        }
    }

    /** 取队首的发车提醒并播放；播放结束由 MediaPlayer 回调再次调用本方法完成续播 */
    private void playNextDepartureAnnouncement() {
        if (pendingDepartures.isEmpty()) {
            return;
        }
        final DepartureAnnouncement da = pendingDepartures.remove(0);
        // 先占位标记为播放中：合并音频是在后台线程构建的，若等到真正 start() 才置位，
        // 这段空窗期内再有新的提醒进来会被误判为"空闲"而重复启动一次播放、互相打断。
        isPlaying = true;
        backgroundHandler.post(() -> {
            List<PlaybackItem> items = new ArrayList<>();
            buildDepartureAnnouncement(items, da.lineName, da.startStation, da.endStation, da.planTime);
            buildAndPlayMergedAudio(items);
        });
    }

    // 公交车：复用既有 cn_00_bus（语义等同 cn_bus_vehicle）
    private static final int RES_BUS_VEHICLE = R.raw.cn_00_bus;
    // 「零」：复用既有 cn_num_0（语义等同 cn_minute_ling），用于 0X 分的口播
    private static final int RES_ZERO = R.raw.cn_num_0;

    /**
     * 拼接"计划发车提醒"语音（预制音频 + 站名语音包，缺失片段由 TTS 兜底）。
     * <p>
     * 片段顺序：叮咚 → 诸暨公交提醒您 → 线路号 → 公交车 → 计划 → 时间口播 → 由 → 起点站 → 开往 → 终点站 → 发车时间仅供参考…
     * <p>
     * 计划发车时间无法解析（异常返回值）时，整句退化为
     * {@link #buildDepartureAnnouncementText} 交由 TTS 合成，避免漏播。
     */
    private void buildDepartureAnnouncement(List<PlaybackItem> items, String lineName,
                                            String startStation, String endStation, String planTime) {
        int[] hourMinute = parseHourMinute(planTime);
        if (hourMinute == null) {
            items.add(new PlaybackItem(R.raw.network_stop_chime));
            items.add(new PlaybackItem(
                    buildDepartureAnnouncementText(lineName, startStation, endStation, planTime),
                    PlaybackItem.Type.TTS_CN));
            items.add(new PlaybackItem(
                    buildDepartureAnnouncementTextEn(lineName, startStation, endStation, planTime),
                    PlaybackItem.Type.TTS_EN));
            return;
        }

        items.add(new PlaybackItem(R.raw.network_stop_chime));             // 叮咚提示音
        items.add(new PlaybackItem(R.raw.cn_01_zhuji_bus_reminder));       // 诸暨公交提醒您
        addCnLineNumber(items, lineName);                                  // 线路号，如「九 路 A」
        items.add(new PlaybackItem(RES_BUS_VEHICLE));                      // 公交车
        items.add(new PlaybackItem(R.raw.cn_plan));                        // 计划
        addDepartureTime(items, hourMinute[0], hourMinute[1]);             // 六点整 / 六点零五分 / 六点三十分
        items.add(new PlaybackItem(R.raw.cn_from));                        // 由
        addCnStationName(items, startStation);                             // 起点站（语音包优先）
        items.add(new PlaybackItem(R.raw.cn_02_heading_to));               // 开往
        addCnStationName(items, endStation);                               // 终点站（语音包优先）
        items.add(new PlaybackItem(R.raw.cn_plan_reference_only));         // 发车时间仅供参考，请注意实际发车车辆信息

        // 英文：与既有报站一致，中英连续播报且叮咚只响一次
        items.add(new PlaybackItem(R.raw.en_01_zhuji_bus_reminder));       // Zhuji Bus reminds you
        addEnLineNumber(items, lineName);                                  // 线路号，如 route + nine + A
        items.add(new PlaybackItem(R.raw.en_plan));                        // scheduled departure at
        addDepartureTimeEn(items, hourMinute[0], hourMinute[1]);           // six o'clock / six oh five / six thirty
        items.add(new PlaybackItem(R.raw.en_from));                        // from
        addEnStationName(items, startStation);                             // 起点站（英文语音包优先）
        items.add(new PlaybackItem(R.raw.en_02_to));                       // to
        addEnStationName(items, endStation);                               // 终点站（英文语音包优先）
        items.add(new PlaybackItem(R.raw.en_plan_reference_only));         // departure time is for reference only…
    }

    /**
     * 计划发车时间的口播片段（优化读法）：
     * <ul>
     *   <li>06:00 → 六 + 点 + 整；</li>
     *   <li>06:05 → 六 + 点 + 零 + 五 + 分；</li>
     *   <li>06:30 → 六 + 点 + 三十 + 分。</li>
     * </ul>
     * 全部片段均为预制音频（含「整」= cn_sharp）。
     */
    private void addDepartureTime(List<PlaybackItem> items, int hour, int minute) {
        addCnNumber(items, hour);
        items.add(new PlaybackItem(R.raw.cn_hour));                        // 点
        if (minute == 0) {
            items.add(new PlaybackItem(R.raw.cn_sharp));                   // 整点：X点整
            return;
        }
        if (minute < 10) {
            items.add(new PlaybackItem(RES_ZERO));                         // 零X分
        }
        addCnNumber(items, minute);
        items.add(new PlaybackItem(R.raw.cn_minute));                      // 分
    }

    /**
     * 计划发车时间的英文口播片段，与 {@link #formatPlanTimeToSpeechEn} 文本保持同读法：
     * <ul>
     *   <li>06:00 → six + o'clock；</li>
     *   <li>06:05 → six + oh + five；</li>
     *   <li>06:30 → six + thirty。</li>
     * </ul>
     */
    private void addDepartureTimeEn(List<PlaybackItem> items, int hour, int minute) {
        addEnNumber(items, hour);
        if (minute == 0) {
            items.add(new PlaybackItem(R.raw.en_oclock));                  // 整点：X o'clock
            return;
        }
        if (minute < 10) {
            items.add(new PlaybackItem(R.raw.en_oh));                      // oh，如 six oh five
        }
        addEnNumber(items, minute);
    }

    /**
     * 计划发车提醒的完整文本。抽出为独立方法，便于：
     * <ul>
     *   <li>语音包生成脚本（AI 语音生成）直接复用，按片段录制同名预制音频；</li>
     *   <li>调试/日志确认实际播报内容。</li>
     * </ul>
     * 播报内容："诸暨公交提醒您，XX路公交车，计划 xx 点 xx 分，由 起点站 开往 终点站，发车时间仅供参考，请注意实际发车车辆信息。"
     */
    public static String buildDepartureAnnouncementText(String lineName, String startStation,
                                                        String endStation, String planTime) {
        return "诸暨公交提醒您，" + nullToEmpty(lineName) + "公交车，计划"
                + formatPlanTimeToSpeech(planTime) + "，由"
                + nullToEmpty(startStation) + "开往" + nullToEmpty(endStation)
                + "，发车时间仅供参考，请注意实际发车车辆信息。";
    }

    /**
     * 计划发车提醒的完整文本（英文版），仅供无法解析时间的 TTS 兜底、日志核对与语音包生成脚本对齐。
     */
    public String buildDepartureAnnouncementTextEn(String lineName, String startStation,
                                                   String endStation, String planTime) {
        String enLine = getEnLineName(lineName);
        String enStart = VoicePackManager.getInstance(context).getStationEnglish(startStation);
        String enEnd = VoicePackManager.getInstance(context).getStationEnglish(endStation);
        return "Zhuji Bus reminds you, " + nullToEmpty(enLine) + " bus, scheduled departure at "
                + formatPlanTimeToSpeechEn(planTime) + ", from "
                + nullToEmpty(enStart) + " to " + nullToEmpty(enEnd)
                + ", departure time is for reference only, "
                + "please pay attention to the actual bus departure information.";
    }

    /**
     * 把计划发车时间转成英文口语文本，读法与 {@link #addDepartureTimeEn} 保持一致：
     * "06:30" → "6 30"；"06:05" → "6 oh 5"；整点 "06:00" → "6 o'clock"。
     * 无法解析时返回空串。
     */
    public static String formatPlanTimeToSpeechEn(String planTime) {
        int[] hourMinute = parseHourMinute(planTime);
        if (hourMinute == null) return "";
        int hour = hourMinute[0];
        int minute = hourMinute[1];
        if (minute == 0) return hour + " o'clock";
        if (minute < 10) return hour + " oh " + minute;
        return hour + " " + minute;
    }

    /**
     * "06:30" → "6点30分"；"06:05" → "6点零5分"；整点 "06:00" → "6点整"。
     * 无法解析时返回空串。
     */
    public static String formatPlanTimeToSpeech(String planTime) {
        int[] hourMinute = parseHourMinute(planTime);
        if (hourMinute == null) return "";
        int hour = hourMinute[0];
        int minute = hourMinute[1];
        if (minute == 0) return hour + "点整";
        if (minute < 10) return hour + "点零" + minute + "分";
        return hour + "点" + minute + "分";
    }

    /** 从 "HH:mm" / "HH:mm:ss" / "yyyy-MM-dd HH:mm:ss" 中解析出 {时, 分}；失败返回 null */
    public static int[] parseHourMinute(String planTime) {
        if (planTime == null || planTime.isEmpty()) return null;
        java.util.regex.Matcher matcher =
                java.util.regex.Pattern.compile("(\\d{1,2}):(\\d{2})").matcher(planTime);
        if (!matcher.find()) return null;
        try {
            int hour = Integer.parseInt(matcher.group(1));
            int minute = Integer.parseInt(matcher.group(2));
            if (hour < 0 || hour > 23 || minute < 0 || minute > 59) return null;
            return new int[]{hour, minute};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private void buildArrivalAnnouncementWithDirection(List<PlaybackItem> items, String lineName, String endStation, String nextStationName) {
        items.add(new PlaybackItem(R.raw.network_stop_chime));
        items.add(new PlaybackItem(R.raw.cn_01_zhuji_bus_reminder));
        addCnLineNumber(items, lineName);
        items.add(new PlaybackItem(R.raw.cn_04_arriving));
        addCnStationName(items, nextStationName);
        items.add(new PlaybackItem(R.raw.en_01_zhuji_bus_reminder));
        addEnLineNumber(items, lineName);
        items.add(new PlaybackItem(R.raw.en_03_is_arriving_at));
        addEnStationName(items, nextStationName);
    }

    private void buildArrivalAnnouncement(List<PlaybackItem> items, String lineName, String nextStationName) {
        items.add(new PlaybackItem(R.raw.network_stop_chime));
        items.add(new PlaybackItem(R.raw.cn_01_zhuji_bus_reminder));
        addCnLineNumber(items, lineName);
        items.add(new PlaybackItem(R.raw.cn_04_arriving));
        addCnStationName(items, nextStationName);

        items.add(new PlaybackItem(R.raw.en_01_zhuji_bus_reminder));
        addEnLineNumber(items, lineName);
        items.add(new PlaybackItem(R.raw.en_03_is_arriving_at));
        addEnStationName(items, nextStationName);
    }

    private void mergeAndPlayQueuedAnnouncements() {
        backgroundHandler.post(() -> {
            if (pendingAnnouncements.size() <= 1) {
                pendingAnnouncements.clear();
                isPlaying = false;
                mainHandler.post(this::abandonAudioFocus);
                return;
            }

            List<PlaybackItem> items = new ArrayList<>();
            String firstNextStation = pendingAnnouncements.get(1).nextStationName;
            items.add(new PlaybackItem(R.raw.network_stop_chime));
            items.add(new PlaybackItem(R.raw.cn_01_zhuji_bus_reminder));
            for (int i = 1; i < pendingAnnouncements.size(); i++) {
                QueuedAnnouncement qa = pendingAnnouncements.get(i);
                addCnLineNumber(items, qa.lineName);
            }
            items.add(new PlaybackItem(R.raw.cn_04_arriving));
            addCnStationName(items, firstNextStation);

            items.add(new PlaybackItem(R.raw.en_01_zhuji_bus_reminder));
            for (int i = 1; i < pendingAnnouncements.size(); i++) {
                QueuedAnnouncement qa = pendingAnnouncements.get(i);
                addEnLineNumber(items, qa.lineName);
            }
            items.add(new PlaybackItem(R.raw.en_03_is_arriving_at));
            addEnStationName(items, firstNextStation);

            pendingAnnouncements.clear();
            isPlaying = true; // 同为构建期占位，避免构建期间被误判为空闲
            buildAndPlayMergedAudio(items);
        });
    }

    public void playLineDetailAnnouncement(String lineName, String startStation, String endStation, String nextStationName) {
        stopAll();
        backgroundHandler.post(() -> {
            List<PlaybackItem> items = new ArrayList<>();
            items.add(new PlaybackItem(R.raw.network_stop_chime));
            items.add(new PlaybackItem(R.raw.cn_01_zhuji_bus_reminder));
            items.add(new PlaybackItem(R.raw.cn_02_heading_to));
            addCnStationName(items, endStation);
            items.add(new PlaybackItem(R.raw.cn_03_direction));
            addCnLineNumber(items, lineName);
            items.add(new PlaybackItem(R.raw.cn_04_arriving));
            addCnStationName(items, nextStationName);

            items.add(new PlaybackItem(R.raw.en_01_zhuji_bus_reminder));
            addEnLineNumber(items, lineName);
            items.add(new PlaybackItem(R.raw.en_02_bound_for));
            addEnStationName(items, endStation);
            items.add(new PlaybackItem(R.raw.en_03_is_arriving_at));
            addEnStationName(items, nextStationName);

            buildAndPlayMergedAudio(items);
        });
    }

    public void playGpsStartStationAnnouncement(String lineName, String startStation, String endStation, String nextStation) {
        stopAll();
        backgroundHandler.post(() -> {
            List<PlaybackItem> items = new ArrayList<>();
            items.add(new PlaybackItem(R.raw.cn_00_welcom_zhuji));
            addCnLineNumber(items, lineName);
            items.add(new PlaybackItem(R.raw.cn_this_bus_has_no_conductor));
            items.add(new PlaybackItem(R.raw.cn_01_this_bus_is_from));
            addCnStationName(items, startStation);
            items.add(new PlaybackItem(R.raw.cn_02_heading_to));
            addCnStationName(items, endStation);
            items.add(new PlaybackItem(R.raw.cn_03_starting_stop_departing));
            items.add(new PlaybackItem(R.raw.cn_05_next_station));
            addCnStationName(items, nextStation);
            items.add(new PlaybackItem(R.raw.cn_66_press_the_bell_to_get_off));
            items.add(new PlaybackItem(R.raw.en_00_welcome_aboard_the_zhuji));
            addEnLineNumber(items, lineName);
            items.add(new PlaybackItem(R.raw.en_this_bus_has_no_conductor));
            items.add(new PlaybackItem(R.raw.en_01_this_bus_is_from));
            addEnStationName(items, startStation);
            items.add(new PlaybackItem(R.raw.en_02_to));
            addEnStationName(items, endStation);
            items.add(new PlaybackItem(R.raw.en_03_starting_stop_departing));
            items.add(new PlaybackItem(R.raw.en_05_next_station));
            addEnStationName(items, nextStation);
            items.add(new PlaybackItem(R.raw.en_66_press_the_bell_to_get_off));
            buildAndPlayMergedAudio(items);
        });
    }

    public void playGpsMiddleStationAnnouncement(String stationName) {
        stopAll();
        backgroundHandler.post(() -> {
            List<PlaybackItem> items = new ArrayList<>();
            items.add(new PlaybackItem(R.raw.dingdong));
            addCnStationName(items, stationName);
            items.add(new PlaybackItem(R.raw.cn_091_we_are_now_at));
            items.add(new PlaybackItem(R.raw.en_091_we_are_now_at));
            addEnStationName(items, stationName);
            items.add(new PlaybackItem(R.raw.en_092_passengers_getting_off));
            buildAndPlayMergedAudio(items);
        });
    }

    public void playGpsTerminalStationAnnouncement(String stationName) {
        stopAll();
        backgroundHandler.post(() -> {
            List<PlaybackItem> items = new ArrayList<>();
            items.add(new PlaybackItem(R.raw.dingdong));
            items.add(new PlaybackItem(R.raw.cn_07_passengers_terminal_station));
            addCnStationName(items, stationName);
            items.add(new PlaybackItem(R.raw.cn_08_thank_you_for_riding_with_us));
            items.add(new PlaybackItem(R.raw.en_07_passengers_terminal_station));
            addEnStationName(items, stationName);
            items.add(new PlaybackItem(R.raw.en_08_thank_you_for_riding_with_us));
            buildAndPlayMergedAudio(items);
        });
    }

    public void playGpsLeavingStationAnnouncement(String nextStation, boolean isTerminal) {
        stopAll();
        backgroundHandler.post(() -> {
            List<PlaybackItem> items = new ArrayList<>();
            items.add(new PlaybackItem(R.raw.dingdong));
            items.add(new PlaybackItem(R.raw.cn_04_the_bus_is_moving_tips));
            items.add(new PlaybackItem(R.raw.cn_05_next_station));
            if (isTerminal) {
                items.add(new PlaybackItem(R.raw.cn_17_terminal_station));
            }
            addCnStationName(items, nextStation);
            if (isTerminal) {
                items.add(new PlaybackItem(R.raw.cn_031_starting_stop_departing));
            } else {
                items.add(new PlaybackItem(R.raw.cn_06_press_the_bell_to_get_off_tips));
            }

            items.add(new PlaybackItem(R.raw.en_04_the_bus_is_moving_tips));
            items.add(new PlaybackItem(R.raw.en_05_next_station));
            if (isTerminal) {
                items.add(new PlaybackItem(R.raw.en_17_terminal_station));
            }
            addEnStationName(items, nextStation);
            if (isTerminal) {
                items.add(new PlaybackItem(R.raw.en_031_starting_stop_departing));
            } else {
                items.add(new PlaybackItem(R.raw.en_06_press_the_bell_to_get_off_tips));
            }
            buildAndPlayMergedAudio(items);
        });
    }

    /**
     * 按「自定义报站格式」模板播放某场景的报站。
     * <p>模板由 {@link AnnouncementFormatManager} 提供，经 {@link AnnouncementFormatter} 解析为
     * 文本段（TTS 合成）与语音包段（按 {@link AnnouncementFormatter.VoicePackResolver} 解析）。
     * 当前语音包架构尚未接入目录读取，解析不到时优雅回退为 TTS 播报包名并打日志。
     *
     * @param scenario 报站场景（起点站 / 已到站 / 下一站 / 终点站 等）
     * @param ctx      变量上下文（线路名、站点、票价等）
     */
    public void playFormattedAnnouncement(AnnouncementFormatManager.Scenario scenario,
                                          AnnouncementFormatter.VariableContext ctx) {
        if (scenario == null) return;
        stopAll();
        backgroundHandler.post(() -> {
            AnnouncementFormatManager fm = AnnouncementFormatManager.getInstance(context);
            String template = fm.getTemplate(scenario);
            // 接入用户自定义语音包目录：模板中的 [语音包名] 解析为用户所选目录里「名称.*」的音频
            AnnouncementFormatter.VoicePackResolver resolver = packName -> {
                File f = VoicePackManager.getInstance(context).resolveUserPackByName(packName);
                return (f != null) ? f.getAbsolutePath() : null;
            };
            List<AnnouncementFormatter.Segment> segments =
                    AnnouncementFormatter.parse(template, ctx, resolver);

            List<PlaybackItem> items = new ArrayList<>();
            for (AnnouncementFormatter.Segment seg : segments) {
                if (seg.type == AnnouncementFormatter.Segment.Type.TEXT) {
                    if (seg.text != null && !seg.text.isEmpty()) {
                        items.add(new PlaybackItem(seg.text, PlaybackItem.Type.TTS_CN));
                    }
                } else { // VOICE_PACK
                    if (seg.voicePackResolved && seg.resolvedPath != null) {
                        items.add(new PlaybackItem(seg.resolvedPath, true));
                    } else {
                        // 架构占位：语音包未找到，回退为 TTS 播报包名并提示
                        Log.w(TAG, "语音包未找到(架构占位)，回退 TTS: " + seg.text);
                        if (seg.text != null && !seg.text.isEmpty()) {
                            items.add(new PlaybackItem(seg.text, PlaybackItem.Type.TTS_CN));
                        }
                    }
                }
            }
            if (items.isEmpty()) {
                Log.w(TAG, "playFormattedAnnouncement: 解析后无有效播放内容, scenario=" + scenario);
                return;
            }
            buildAndPlayMergedAudio(items);
        });
    }

    public void playScanCodeSuccessSound() {
        stopAll();
        backgroundHandler.post(() -> {
            List<PlaybackItem> items = new ArrayList<>();
            items.add(new PlaybackItem(R.raw.di));
            items.add(new PlaybackItem(R.raw.payment_successful));
            buildAndPlayMergedAudio(items);
        });
    }

    public void playCardSwipeSuccessSound() {
        stopAll();
        backgroundHandler.post(() -> {
            List<PlaybackItem> items = new ArrayList<>();
            items.add(new PlaybackItem(R.raw.di));
            buildAndPlayMergedAudio(items);
        });
    }

    private static class WavInfo {
        byte[] pcmData;
        int sampleRate;
        int channels;
        int bitsPerSample;
        /** WAV fmt 标签：1=整数 PCM，3=IEEE 浮点；解码器输出固定为 1。 */
        int audioFormat;

        WavInfo(byte[] pcmData, int sampleRate, int channels, int bitsPerSample, int audioFormat) {
            this.pcmData = pcmData;
            this.sampleRate = sampleRate;
            this.channels = channels;
            this.bitsPerSample = bitsPerSample;
            this.audioFormat = audioFormat;
        }
    }

    private void buildAndPlayMergedAudio(List<PlaybackItem> items) {
        try {
            List<WavInfo> wavInfos = new ArrayList<>();

            for (PlaybackItem item : items) {
                if (item.type == PlaybackItem.Type.TTS_CN || item.type == PlaybackItem.Type.TTS_EN) {
                    // TTS_CN 用中文引擎（避免中文被读成拼音），TTS_EN 用英文引擎（美式）
                    Locale locale = (item.type == PlaybackItem.Type.TTS_CN) ? Locale.CHINESE : Locale.US;
                    WavInfo ttsWav = synthesizeTtsToWav(item.text, locale);
                    if (ttsWav != null && ttsWav.pcmData.length > 0) {
                        wavInfos.add(ttsWav);
                    }
                } else if (item.type == PlaybackItem.Type.FILE_WAV) {
                    // 支持市面常见格式：WAV 直接解析，mp3/m4a/aac/ogg/flac 等由解码器转为 PCM。
                    // 是否转换取决于各段格式是否一致 + 用户在「语音格式设置」中的目标参数。
                    WavInfo fileWav = decodeVoicePackFile(new File(item.wavFilePath));
                    if (fileWav != null && fileWav.pcmData.length > 0) {
                        wavInfos.add(fileWav);
                    }
                } else {
                    WavInfo rawWav = readRawWav(item.rawResId);
                    if (rawWav != null && rawWav.pcmData.length > 0) {
                        wavInfos.add(rawWav);
                    }
                }
            }

            if (wavInfos.isEmpty()) {
                isPlaying = false;
                mainHandler.post(() -> {
                    abandonAudioFocus();
                    playNextDepartureAnnouncementIfIdle();
                });
                return;
            }

            // 若所有段彼此完全一致（含整数 PCM），无论用户选了什么目标都不转换，直接按该格式合并。
            // 只有格式不一致时才使用「语音格式设置」中的目标参数；未指定的项取首段/立体声兜底。
            AudioFormatManager afm = AudioFormatManager.getInstance(context);
            int firstRate = wavInfos.get(0).sampleRate;
            int firstBits = wavInfos.get(0).bitsPerSample;
            int firstChannels = wavInfos.get(0).channels;
            boolean sameChannels = true;
            boolean allSameFormat = true;
            int firstAudioFormat = wavInfos.get(0).audioFormat;
            for (WavInfo info : wavInfos) {
                // 浮点 WAV 之间彼此相同也算「格式一致」；只在彼此不同时才需要统一。
                // 浮点→整数 PCM 的必然转换仍由下方 audioFormat != 1 条件处理，但采样率/位深/声道保持原样。
                if (info.sampleRate != firstRate || info.channels != firstChannels
                        || info.bitsPerSample != firstBits || info.audioFormat != firstAudioFormat) {
                    allSameFormat = false;
                }
                if (info.channels != firstChannels) {
                    sameChannels = false;
                }
            }
            Log.d(TAG, "格式判定 allSameFormat=" + allSameFormat + " 段数=" + wavInfos.size()
                    + " 首段=" + firstRate + "Hz/" + firstChannels + "ch/" + firstBits + "bit/fmt" + firstAudioFormat);
            int targetSampleRate;
            int targetBitsPerSample;
            int targetChannels;
            if (allSameFormat) {
                targetSampleRate = firstRate;
                targetBitsPerSample = firstBits;
                targetChannels = firstChannels;
            } else {
                targetSampleRate = afm.getSampleRate() != AudioFormatManager.KEEP_ORIGINAL
                        ? afm.getSampleRate() : firstRate;
                targetBitsPerSample = afm.getBitsPerSample() != AudioFormatManager.KEEP_ORIGINAL
                        ? afm.getBitsPerSample() : firstBits;
                targetChannels = afm.getChannels() != AudioFormatManager.KEEP_ORIGINAL
                        ? afm.getChannels() : (sameChannels ? firstChannels : 2);
            }

            // 格式一致（含浮点 WAV 需转为整数 PCM 的例外）才跳过转换，避免不必要的耗时；
            // 任一格式不一致则必须转换，否则合并头声明的采样率与实际 PCM 不符会导致变快/变调。
            long convertStart = System.currentTimeMillis();
            boolean converted = false;
            List<WavInfo> aligned = new ArrayList<>();
            for (WavInfo info : wavInfos) {
                if (info.sampleRate != targetSampleRate || info.channels != targetChannels
                        || info.bitsPerSample != targetBitsPerSample || info.audioFormat != 1) {
                    Log.w(TAG, "音频格式不一致，需要转换: " + info.sampleRate + "Hz/" + info.channels + "ch/"
                            + info.bitsPerSample + "bit/fmt" + info.audioFormat + " -> " + targetSampleRate + "Hz/"
                            + targetChannels + "ch/" + targetBitsPerSample + "bit");
                    WavInfo convertedInfo = resampleAudio(info, targetSampleRate, targetChannels, targetBitsPerSample);
                    if (convertedInfo == null) {
                        Log.e(TAG, "音频格式转换失败，跳过该段: " + info.sampleRate + "Hz");
                        continue;
                    }
                    aligned.add(convertedInfo);
                    converted = true;
                } else {
                    aligned.add(info);
                }
            }
            if (converted) {
                Log.i(TAG, "音频格式转换耗时 " + (System.currentTimeMillis() - convertStart) + "ms -> "
                        + targetSampleRate + "Hz/" + targetChannels + "ch/" + targetBitsPerSample + "bit");
            }
            if (aligned.isEmpty()) {
                isPlaying = false;
                mainHandler.post(() -> {
                    abandonAudioFocus();
                    playNextDepartureAnnouncementIfIdle();
                });
                return;
            }

            int totalPcmSize = 0;
            for (WavInfo info : aligned) {
                totalPcmSize += info.pcmData.length;
            }

            byte[] mergedPcm = new byte[totalPcmSize];
            int offset = 0;
            for (WavInfo info : aligned) {
                System.arraycopy(info.pcmData, 0, mergedPcm, offset, info.pcmData.length);
                offset += info.pcmData.length;
            }

            byte[] wavHeader = buildWavHeader(mergedPcm.length, targetSampleRate, targetChannels, targetBitsPerSample);
            mergedAudioBytes = new byte[wavHeader.length + mergedPcm.length];
            System.arraycopy(wavHeader, 0, mergedAudioBytes, 0, wavHeader.length);
            System.arraycopy(mergedPcm, 0, mergedAudioBytes, wavHeader.length, mergedPcm.length);

            mainHandler.post(this::playMergedAudioFromMemory);
        } catch (Exception e) {
            Log.e(TAG, "拼接音频失败", e);
            isPlaying = false;
            mainHandler.post(() -> {
                abandonAudioFocus();
                playNextDepartureAnnouncementIfIdle();
            });
        }
    }

    /** 当前没有内容在播时，把排队的「计划发车提醒」继续播下去（构建失败等异常路径的兜底，避免队列卡死） */
    private void playNextDepartureAnnouncementIfIdle() {
        if (!isPlaying && pendingAnnouncements.isEmpty() && !pendingDepartures.isEmpty()) {
            playNextDepartureAnnouncement();
        }
    }

    private void playMergedAudioFromMemory() {
        if (!requestAudioFocus()) {
            Log.w(TAG, "无法获取音频焦点");
        }

        releaseMediaPlayer();
        mediaPlayer = new MediaPlayer();
        try {
            mediaPlayer.setAudioAttributes(UNIFIED_AUDIO_ATTRIBUTES);

            mediaPlayer.setDataSource(new ByteArrayMediaDataSource(mergedAudioBytes));

            mediaPlayer.setOnCompletionListener(mp -> {
                isPlaying = false;
                abandonAudioFocus();
                if (!pendingAnnouncements.isEmpty()) {
                    mergeAndPlayQueuedAnnouncements();
                } else if (!pendingDepartures.isEmpty()) {
                    // 上一段播完，接着播排队的「计划发车提醒」
                    playNextDepartureAnnouncement();
                }
            });
            mediaPlayer.setOnErrorListener((mp, what, extra) -> {
                Log.e(TAG, "合并音频播放出错: " + what + ", " + extra);
                isPlaying = false;
                abandonAudioFocus();
                playNextDepartureAnnouncementIfIdle();
                return true;
            });
            mediaPlayer.prepare();
            isPlaying = true;
            mediaPlayer.start();
        } catch (Exception e) {
            Log.e(TAG, "播放合并音频失败", e);
            isPlaying = false;
            abandonAudioFocus();
        }
    }

    private void releaseMediaPlayer() {
        if (mediaPlayer != null) {
            try {
                mediaPlayer.release();
            } catch (Exception e) {
                Log.e(TAG, "释放mediaPlayer异常", e);
            }
            mediaPlayer = null;
        }
    }

    private WavInfo synthesizeTtsToWav(String text, Locale locale) {
        if (!isInitialized) {
            return null;
        }

        File tempFile = new File(context.getCacheDir(), "tts_temp_" + System.nanoTime() + ".wav");

        tts.setLanguage(locale);
        tts.setSpeechRate(speechRate);
        tts.setPitch(pitch);

        final String uttId = "tts_synth_" + System.nanoTime();
        CountDownLatch latch = new CountDownLatch(1);
        pendingSynthLatches.put(uttId, latch);

        WavInfo result = null;
        try {
            int status = tts.synthesizeToFile(text, null, tempFile, uttId);
            if (status != TextToSpeech.SUCCESS) {
                Log.e(TAG, "TTS合成请求失败: " + status);
                return null;
            }
            // 精确等待本次合成真正落盘，而非固定 500ms 盲等。盲等可能在合成未完成时读到
            // "半截文件"，其 WAV 头/数据不完整，parseWav 解析出错误采样率，重采样后整段
            // 变快/变调（且因系统负载不同而时好时坏，表现为偶发）。
            boolean done = latch.await(8, TimeUnit.SECONDS);
            if (!done) {
                Log.e(TAG, "TTS合成超时(8s): " + uttId);
                return null;
            }
            if (tempFile.exists() && tempFile.length() > 0) {
                result = readWavFile(tempFile);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pendingSynthLatches.remove(uttId);
            tempFile.delete();
        }
        return result;
    }

    private WavInfo readRawWav(int rawResId) {
        try (InputStream is = context.getResources().openRawResource(rawResId);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = is.read(buffer)) != -1) {
                baos.write(buffer, 0, read);
            }
            return parseWav(baos.toByteArray());
        } catch (Exception e) {
            Log.e(TAG, "读取WAV资源失败: " + rawResId, e);
            return null;
        }
    }

    private WavInfo readWavFile(File file) {
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = fis.read(buffer)) != -1) {
                baos.write(buffer, 0, read);
            }
            return parseWav(baos.toByteArray());
        } catch (Exception e) {
            Log.e(TAG, "读取WAV文件失败", e);
            return null;
        }
    }

    /**
     * 解析 WAV：按 RIFF chunk 动态定位 fmt/data，兼容 JUNK/LIST/INFO 等额外块以及非 44 字节头。
     * 采样率/声道/位深必须从 fmt 块读取，固定偏移会在非标准头下读错并导致播放变快/变调。
     */
    private WavInfo parseWav(byte[] wavData) {
        if (wavData == null || wavData.length < 12) {
            return new WavInfo(new byte[0], 16000, 1, 16, 1);
        }
        ByteBuffer buffer = ByteBuffer.wrap(wavData).order(ByteOrder.LITTLE_ENDIAN);
        boolean riff = wavData[0] == 'R' && wavData[1] == 'I' && wavData[2] == 'F' && wavData[3] == 'F'
                && wavData[8] == 'W' && wavData[9] == 'A' && wavData[10] == 'V' && wavData[11] == 'E';
        if (!riff) {
            // 非 WAV 容器（裸 PCM 或截断文件）：保持旧的兜底行为，避免整段变无声。
            Log.w(TAG, "非标准 WAV 头，按裸 PCM 16000Hz/单声道/16bit 处理");
            return new WavInfo(wavData, 16000, 1, 16, 1);
        }

        int channels = 1;
        int sampleRate = 16000;
        int bitsPerSample = 16;
        int audioFormat = 1;
        boolean gotFmt = false;
        int dataOffset = -1;
        int dataSize = 0;

        int pos = 12;
        while (pos + 8 <= wavData.length) {
            String id = new String(wavData, pos, 4, StandardCharsets.US_ASCII);
            int size = buffer.getInt(pos + 4);
            int body = pos + 8;
            if (size < 0 || body > wavData.length) break;
            if ("fmt ".equals(id)) {
                if (size >= 16 && body + 16 <= wavData.length) {
                    audioFormat = buffer.getShort(body) & 0xFFFF;
                    channels = buffer.getShort(body + 2) & 0xFFFF;
                    sampleRate = buffer.getInt(body + 4);
                    bitsPerSample = buffer.getShort(body + 14) & 0xFFFF;
                    gotFmt = true;
                }
            } else if ("data".equals(id)) {
                dataOffset = body;
                dataSize = size;
            }
            pos = body + size + (size & 1); // RIFF chunk 按偶数字节对齐
        }

        if (!gotFmt) {
            Log.w(TAG, "WAV 缺少 fmt 块，按默认 16000Hz/单声道/16bit 处理");
        }
        if (channels <= 0 || sampleRate <= 0 || bitsPerSample <= 0) {
            Log.w(TAG, "WAV fmt 参数非法，回退默认值");
            channels = 1;
            sampleRate = 16000;
            bitsPerSample = 16;
            audioFormat = 1;
        }
        if (dataOffset < 0) dataOffset = 44;
        if (dataOffset > wavData.length) dataOffset = wavData.length;
        if (dataSize <= 0 || dataOffset + dataSize > wavData.length) {
            dataSize = wavData.length - dataOffset;
        }
        byte[] pcm = new byte[dataSize];
        System.arraycopy(wavData, dataOffset, pcm, 0, dataSize);
        return new WavInfo(pcm, sampleRate, channels, bitsPerSample, audioFormat);
    }

    /**
     * 解码用户语音包音频文件为 {@link WavInfo}（保留其原始采样率/声道/位深）。
     * <p>WAV 按 fmt 块解析；压缩格式（mp3/m4a/aac/ogg/flac 等）走 MediaExtractor + MediaCodec 解码。
     * 是否转换为统一格式由「语音格式设置」决定：各段格式相同时不转换，不同时按目标参数转换。
     *
     * @return 解码后的 PCM 信息；文件无效或解码失败返回 null（上层跳过该段）
     */
    private WavInfo decodeVoicePackFile(File file) {
        if (file == null || !file.exists() || file.length() == 0) return null;
        String name = file.getName().toLowerCase();
        if (name.endsWith(".wav")) {
            return readWavFile(file);
        }
        return decodeCompressedToWavInfo(file);
    }

    /** 用 MediaExtractor + MediaCodec 把压缩音频解码为 16bit PCM。 */
    private WavInfo decodeCompressedToWavInfo(File file) {
        MediaExtractor extractor = null;
        MediaCodec decoder = null;
        try {
            extractor = new MediaExtractor();
            extractor.setDataSource(file.getAbsolutePath());
            int trackIndex = -1;
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    trackIndex = i;
                    format = f;
                    break;
                }
            }
            if (trackIndex < 0 || format == null) return null;

            int sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            int bitsPerSample = 16;

            extractor.selectTrack(trackIndex);
            decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
            decoder.configure(format, null, null, 0);
            decoder.start();

            ByteArrayOutputStream pcmOut = new ByteArrayOutputStream();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean sawInputEos = false;
            boolean sawOutputEos = false;
            final int TIMEOUT_US = 10000;
            int consecutiveTimeout = 0;

            while (!sawOutputEos) {
                if (!sawInputEos) {
                    int inIdx = decoder.dequeueInputBuffer(TIMEOUT_US);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = decoder.getInputBuffer(inIdx);
                        if (inBuf == null) break;
                        int sampleSize = extractor.readSampleData(inBuf, 0);
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            sawInputEos = true;
                        } else {
                            long pts = extractor.getSampleTime();
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, pts, 0);
                            extractor.advance();
                        }
                    }
                }

                int outIdx = decoder.dequeueOutputBuffer(info, TIMEOUT_US);
                if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (++consecutiveTimeout > 50) break; // 防止解码器卡死导致死循环
                    continue;
                }
                consecutiveTimeout = 0;
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outFormat = decoder.getOutputFormat();
                    if (outFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    }
                    if (outFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channels = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    }
                    // MediaCodec 音频解码器输出固定为 16bit PCM；KEY_BITS_PER_SAMPLE 需 API 31，
                    // 这里保持 16，位深不一致由后续 resampleAudio 统一转换。
                    continue;
                }
                if (outIdx < 0) continue;

                ByteBuffer outBuf = decoder.getOutputBuffer(outIdx);
                if (outBuf != null && info.size > 0) {
                    byte[] chunk = new byte[info.size];
                    outBuf.get(chunk);
                    pcmOut.write(chunk, 0, info.size);
                }
                decoder.releaseOutputBuffer(outIdx, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    sawOutputEos = true;
                }
            }

            byte[] pcm = pcmOut.toByteArray();
            if (pcm.length == 0) return null;
            return new WavInfo(pcm, sampleRate, channels, bitsPerSample, 1);
        } catch (Exception e) {
            Log.e(TAG, "解码压缩音频失败: " + file.getName(), e);
            return null;
        } finally {
            try { if (decoder != null) { decoder.stop(); decoder.release(); } } catch (Exception ignore) {}
            try { if (extractor != null) extractor.release(); } catch (Exception ignore) {}
        }
    }

    private byte[] buildWavHeader(int pcmDataLength, int sampleRate, int channels, int bitsPerSample) {
        int byteRate = sampleRate * channels * bitsPerSample / 8;
        int blockAlign = channels * bitsPerSample / 8;
        int totalDataLen = pcmDataLength + 36;

        ByteBuffer buffer = ByteBuffer.allocate(44);
        buffer.order(ByteOrder.LITTLE_ENDIAN);
        buffer.put(new byte[]{'R', 'I', 'F', 'F'});
        buffer.putInt(totalDataLen);
        buffer.put(new byte[]{'W', 'A', 'V', 'E'});
        buffer.put(new byte[]{'f', 'm', 't', ' '});
        buffer.putInt(16);
        buffer.putShort((short) 1);
        buffer.putShort((short) channels);
        buffer.putInt(sampleRate);
        buffer.putInt(byteRate);
        buffer.putShort((short) blockAlign);
        buffer.putShort((short) bitsPerSample);
        buffer.put(new byte[]{'d', 'a', 't', 'a'});
        buffer.putInt(pcmDataLength);
        return buffer.array();
    }

    /**
     * 格式转换：在浮点域统一处理声道、位深与采样率，避免逐字节处理时的错位/越界。
     * 支持 8/16/24/32bit 整数 PCM 与 32/64bit IEEE 浮点 WAV。
     */
    private WavInfo resampleAudio(WavInfo source, int targetSampleRate, int targetChannels, int targetBitsPerSample) {
        try {
            if (source.pcmData == null || source.pcmData.length == 0
                    || source.sampleRate <= 0 || source.channels <= 0 || source.bitsPerSample <= 0) {
                return null;
            }
            float[] samples = pcmToFloats(source.pcmData, source.bitsPerSample, source.audioFormat);
            if (samples.length == 0) return null;
            samples = changeChannels(samples, source.channels, targetChannels);
            samples = resampleFloats(samples, source.sampleRate, targetSampleRate, targetChannels);
            if (samples.length == 0) return null;
            byte[] pcm = floatsToPcm(samples, targetBitsPerSample);
            if (pcm.length == 0) return null;
            return new WavInfo(pcm, targetSampleRate, targetChannels, targetBitsPerSample, 1);
        } catch (Exception e) {
            Log.e(TAG, "音频格式转换失败", e);
            return null;
        }
    }

    private static float clamp(float value) {
        if (Float.isNaN(value)) return 0f;
        if (value > 1f) return 1f;
        if (value < -1f) return -1f;
        return value;
    }

    /** PCM 字节流 -> 归一化浮点采样（交错排列，取值范围 [-1,1]）。 */
    private static float[] pcmToFloats(byte[] data, int bits, int audioFormat) {
        int bytes = bits / 8;
        if (bytes <= 0) bytes = 2;
        int count = data.length / bytes;
        float[] out = new float[count];
        ByteBuffer buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < count; i++) {
            int off = i * bytes;
            float value;
            switch (bits) {
                case 8: // WAV 8bit 为无符号
                    value = (data[off] & 0xFF) / 128.0f - 1.0f;
                    break;
                case 16:
                    value = buffer.getShort(off) / 32768.0f;
                    break;
                case 24: {
                    int v = (data[off] & 0xFF) | ((data[off + 1] & 0xFF) << 8) | ((data[off + 2] & 0xFF) << 16);
                    if ((v & 0x800000) != 0) v |= 0xFF000000; // 符号扩展
                    value = v / 8388608.0f;
                    break;
                }
                case 32:
                    value = audioFormat == 3 ? buffer.getFloat(off) : buffer.getInt(off) / 2147483648.0f;
                    break;
                case 64:
                    value = audioFormat == 3
                            ? (float) buffer.getDouble(off)
                            : (float) (buffer.getLong(off) / (double) Long.MAX_VALUE);
                    break;
                default:
                    value = 0f;
                    break;
            }
            out[i] = clamp(value);
        }
        return out;
    }

    /** 归一化浮点采样 -> 整数 PCM 字节流（输出 WAV fmt=1）。 */
    private static byte[] floatsToPcm(float[] samples, int bits) {
        int bytes = bits / 8;
        if (bytes <= 0) bytes = 2;
        byte[] out = new byte[samples.length * bytes];
        ByteBuffer buffer = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < samples.length; i++) {
            float v = clamp(samples[i]);
            switch (bits) {
                case 8:
                    out[i] = (byte) Math.round((v + 1f) * 127.5f);
                    break;
                case 16:
                    buffer.putShort(i * 2, (short) Math.round(v * 32767f));
                    break;
                case 24: {
                    int iv = Math.round(v * 8388607f);
                    out[i * 3] = (byte) iv;
                    out[i * 3 + 1] = (byte) (iv >> 8);
                    out[i * 3 + 2] = (byte) (iv >> 16);
                    break;
                }
                case 32: {
                    long lv = Math.round(v * 2147483647.0);
                    buffer.putInt(i * 4, (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, lv)));
                    break;
                }
                default:
                    buffer.putShort(i * 2, (short) Math.round(v * 32767f));
                    break;
            }
        }
        return out;
    }

    /** 声道转换：单声道->立体声复制；立体声->单声道取平均；多声道->立体声取前两声道。 */
    private static float[] changeChannels(float[] src, int srcChannels, int dstChannels) {
        if (srcChannels <= 0 || dstChannels <= 0 || src.length < srcChannels) return new float[0];
        int frames = src.length / srcChannels;
        if (srcChannels == dstChannels) return src;
        float[] out = new float[frames * dstChannels];
        for (int f = 0; f < frames; f++) {
            float left = src[f * srcChannels];
            float right = srcChannels >= 2 ? src[f * srcChannels + 1] : left;
            for (int c = 0; c < dstChannels; c++) {
                out[f * dstChannels + c] = dstChannels == 1 ? (left + right) / 2f : (c % 2 == 0 ? left : right);
            }
        }
        return out;
    }

    /** 线性插值重采样（按帧处理，避免声道错位）。 */
    private static float[] resampleFloats(float[] src, int sourceRate, int targetRate, int channels) {
        if (sourceRate <= 0 || targetRate <= 0 || channels <= 0) return new float[0];
        if (sourceRate == targetRate) return src;
        int frames = src.length / channels;
        if (frames == 0) return new float[0];
        int targetFrames = (int) Math.round((double) frames * targetRate / sourceRate);
        if (targetFrames <= 0) return new float[0];
        float[] out = new float[targetFrames * channels];
        for (int i = 0; i < targetFrames; i++) {
            double pos = (double) i * sourceRate / targetRate;
            int i0 = (int) pos;
            float frac = (float) (pos - i0);
            if (i0 >= frames - 1) {
                i0 = frames - 1;
                frac = 0f;
            }
            if (i0 < 0) i0 = 0;
            for (int c = 0; c < channels; c++) {
                float a = src[i0 * channels + c];
                float b = (i0 + 1 < frames) ? src[(i0 + 1) * channels + c] : a;
                out[i * channels + c] = a + (b - a) * frac;
            }
        }
        return out;
    }

    private static class ByteArrayMediaDataSource extends android.media.MediaDataSource {
        private final byte[] data;

        ByteArrayMediaDataSource(byte[] data) {
            this.data = data;
        }

        @Override
        public int readAt(long position, byte[] buffer, int offset, int size) {
            if (position >= data.length) {
                return -1;
            }
            int length = (int) Math.min(size, data.length - position);
            System.arraycopy(data, (int) position, buffer, offset, length);
            return length;
        }

        @Override
        public long getSize() {
            return data.length;
        }

        @Override
        public void close() {
        }
    }

    private static final int[] CN_NUM_RES = {
        R.raw.cn_num_0, R.raw.cn_num_1, R.raw.cn_num_2, R.raw.cn_num_3, R.raw.cn_num_4,
        R.raw.cn_num_5, R.raw.cn_num_6, R.raw.cn_num_7, R.raw.cn_num_8, R.raw.cn_num_9,
        R.raw.cn_num_10, R.raw.cn_num_11, R.raw.cn_num_12, R.raw.cn_num_13, R.raw.cn_num_14,
        R.raw.cn_num_15, R.raw.cn_num_16, R.raw.cn_num_17, R.raw.cn_num_18, R.raw.cn_num_19,
        R.raw.cn_num_20, R.raw.cn_num_21, R.raw.cn_num_22, R.raw.cn_num_23, R.raw.cn_num_24,
        R.raw.cn_num_25, R.raw.cn_num_26, R.raw.cn_num_27, R.raw.cn_num_28, R.raw.cn_num_29,
        R.raw.cn_num_30, R.raw.cn_num_31, R.raw.cn_num_32, R.raw.cn_num_33, R.raw.cn_num_34,
        R.raw.cn_num_35, R.raw.cn_num_36, R.raw.cn_num_37, R.raw.cn_num_38, R.raw.cn_num_39,
        R.raw.cn_num_40, R.raw.cn_num_41, R.raw.cn_num_42, R.raw.cn_num_43, R.raw.cn_num_44,
        R.raw.cn_num_45, R.raw.cn_num_46, R.raw.cn_num_47, R.raw.cn_num_48, R.raw.cn_num_49,
        R.raw.cn_num_50, R.raw.cn_num_51, R.raw.cn_num_52, R.raw.cn_num_53, R.raw.cn_num_54,
        R.raw.cn_num_55, R.raw.cn_num_56, R.raw.cn_num_57, R.raw.cn_num_58, R.raw.cn_num_59,
        R.raw.cn_num_60, R.raw.cn_num_61, R.raw.cn_num_62, R.raw.cn_num_63, R.raw.cn_num_64,
        R.raw.cn_num_65, R.raw.cn_num_66, R.raw.cn_num_67, R.raw.cn_num_68, R.raw.cn_num_69,
        R.raw.cn_num_70, R.raw.cn_num_71, R.raw.cn_num_72, R.raw.cn_num_73, R.raw.cn_num_74,
        R.raw.cn_num_75, R.raw.cn_num_76, R.raw.cn_num_77, R.raw.cn_num_78, R.raw.cn_num_79,
        R.raw.cn_num_80, R.raw.cn_num_81, R.raw.cn_num_82, R.raw.cn_num_83, R.raw.cn_num_84,
        R.raw.cn_num_85, R.raw.cn_num_86, R.raw.cn_num_87, R.raw.cn_num_88, R.raw.cn_num_89,
        R.raw.cn_num_90, R.raw.cn_num_91, R.raw.cn_num_92, R.raw.cn_num_93, R.raw.cn_num_94,
        R.raw.cn_num_95, R.raw.cn_num_96, R.raw.cn_num_97, R.raw.cn_num_98, R.raw.cn_num_99,
        R.raw.cn_num_100
    };

    private static final int[] EN_NUM_RES = {
        R.raw.en_num_0, R.raw.en_num_1, R.raw.en_num_2, R.raw.en_num_3, R.raw.en_num_4,
        R.raw.en_num_5, R.raw.en_num_6, R.raw.en_num_7, R.raw.en_num_8, R.raw.en_num_9,
        R.raw.en_num_10, R.raw.en_num_11, R.raw.en_num_12, R.raw.en_num_13, R.raw.en_num_14,
        R.raw.en_num_15, R.raw.en_num_16, R.raw.en_num_17, R.raw.en_num_18, R.raw.en_num_19,
        R.raw.en_num_20, R.raw.en_num_21, R.raw.en_num_22, R.raw.en_num_23, R.raw.en_num_24,
        R.raw.en_num_25, R.raw.en_num_26, R.raw.en_num_27, R.raw.en_num_28, R.raw.en_num_29,
        R.raw.en_num_30, R.raw.en_num_31, R.raw.en_num_32, R.raw.en_num_33, R.raw.en_num_34,
        R.raw.en_num_35, R.raw.en_num_36, R.raw.en_num_37, R.raw.en_num_38, R.raw.en_num_39,
        R.raw.en_num_40, R.raw.en_num_41, R.raw.en_num_42, R.raw.en_num_43, R.raw.en_num_44,
        R.raw.en_num_45, R.raw.en_num_46, R.raw.en_num_47, R.raw.en_num_48, R.raw.en_num_49,
        R.raw.en_num_50, R.raw.en_num_51, R.raw.en_num_52, R.raw.en_num_53, R.raw.en_num_54,
        R.raw.en_num_55, R.raw.en_num_56, R.raw.en_num_57, R.raw.en_num_58, R.raw.en_num_59,
        R.raw.en_num_60, R.raw.en_num_61, R.raw.en_num_62, R.raw.en_num_63, R.raw.en_num_64,
        R.raw.en_num_65, R.raw.en_num_66, R.raw.en_num_67, R.raw.en_num_68, R.raw.en_num_69,
        R.raw.en_num_70, R.raw.en_num_71, R.raw.en_num_72, R.raw.en_num_73, R.raw.en_num_74,
        R.raw.en_num_75, R.raw.en_num_76, R.raw.en_num_77, R.raw.en_num_78, R.raw.en_num_79,
        R.raw.en_num_80, R.raw.en_num_81, R.raw.en_num_82, R.raw.en_num_83, R.raw.en_num_84,
        R.raw.en_num_85, R.raw.en_num_86, R.raw.en_num_87, R.raw.en_num_88, R.raw.en_num_89,
        R.raw.en_num_90, R.raw.en_num_91, R.raw.en_num_92, R.raw.en_num_93, R.raw.en_num_94,
        R.raw.en_num_95, R.raw.en_num_96,         R.raw.en_num_97, R.raw.en_num_98, R.raw.en_num_99
    };

    /** 单字母预制音频（中文）：a~z → R.raw.cn_a .. R.raw.cn_z */
    private static final int[] CN_LETTER_RES = {
        R.raw.cn_a, R.raw.cn_b, R.raw.cn_c, R.raw.cn_d, R.raw.cn_e, R.raw.cn_f, R.raw.cn_g,
        R.raw.cn_h, R.raw.cn_i, R.raw.cn_j, R.raw.cn_k, R.raw.cn_l, R.raw.cn_m, R.raw.cn_n,
        R.raw.cn_o, R.raw.cn_p, R.raw.cn_q, R.raw.cn_r, R.raw.cn_s, R.raw.cn_t, R.raw.cn_u,
        R.raw.cn_v, R.raw.cn_w, R.raw.cn_x, R.raw.cn_y, R.raw.cn_z
    };

    /** 单字母预制音频（英文）：a~z → R.raw.en_a .. R.raw.en_z */
    private static final int[] EN_LETTER_RES = {
        R.raw.en_a, R.raw.en_b, R.raw.en_c, R.raw.en_d, R.raw.en_e, R.raw.en_f, R.raw.en_g,
        R.raw.en_h, R.raw.en_i, R.raw.en_j, R.raw.en_k, R.raw.en_l, R.raw.en_m, R.raw.en_n,
        R.raw.en_o, R.raw.en_p, R.raw.en_q, R.raw.en_r, R.raw.en_s, R.raw.en_t, R.raw.en_u,
        R.raw.en_v, R.raw.en_w, R.raw.en_x, R.raw.en_y, R.raw.en_z
    };

    private static boolean isLatinLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    /** 字母 → 中文预制音频资源；非拉丁字母返回 0 */
    private static int cnLetterRes(char c) {
        if (c >= 'a' && c <= 'z') return CN_LETTER_RES[c - 'a'];
        if (c >= 'A' && c <= 'Z') return CN_LETTER_RES[c - 'A'];
        return 0;
    }

    /** 字母 → 英文预制音频资源；非拉丁字母返回 0 */
    private static int enLetterRes(char c) {
        if (c >= 'a' && c <= 'z') return EN_LETTER_RES[c - 'a'];
        if (c >= 'A' && c <= 'Z') return EN_LETTER_RES[c - 'A'];
        return 0;
    }

    /** 线路名 token：连续数字段 / 单字母 / "路"标记 */
    private static class LineToken {
        enum Kind { NUMBER, LETTER, ROUTE }
        Kind kind;
        int number;  // NUMBER
        char letter; // LETTER
    }

    /**
     * 按原始字符顺序拆解线路名为 token 序列：连续数字合并为 NUMBER，单字母为 LETTER，
     * "路"为 ROUTE。遇中文等不可拆解字符返回 null（交由整条 TTS 兜底）。
     * 例：
     *   9路A  → [NUMBER 9][ROUTE][LETTER A]
     *   Y1A路 → [LETTER Y][NUMBER 1][LETTER A][ROUTE]
     *   108A  → [NUMBER 108][LETTER A]
     */
    private static List<LineToken> tokenizeLineName(String lineName) {
        List<LineToken> tokens = new ArrayList<>();
        int i = 0, n = lineName.length();
        while (i < n) {
            char c = lineName.charAt(i);
            if (c == '路') {
                LineToken t = new LineToken();
                t.kind = LineToken.Kind.ROUTE;
                tokens.add(t);
                i++;
                continue;
            }
            if (isLatinLetter(c)) {
                LineToken t = new LineToken();
                t.kind = LineToken.Kind.LETTER;
                t.letter = c;
                tokens.add(t);
                i++;
                continue;
            }
            if (Character.isDigit(c)) {
                StringBuilder dig = new StringBuilder();
                while (i < n && Character.isDigit(lineName.charAt(i))) dig.append(lineName.charAt(i++));
                LineToken t = new LineToken();
                t.kind = LineToken.Kind.NUMBER;
                t.number = Integer.parseInt(dig.toString());
                tokens.add(t);
                continue;
            }
            // 含中文/其它不可拆解字符：整条 TTS 兜底
            return null;
        }
        return tokens;
    }

    /** 中文数字段：≤100 整读，>100 逐字读（"1"读"幺"） */
    private void addCnNumber(List<PlaybackItem> items, int num) {
        if (num >= 1 && num <= 100) {
            items.add(new PlaybackItem(CN_NUM_RES[num]));
        } else {
            String digits = String.valueOf(num);
            for (char c : digits.toCharArray()) {
                int d = c - '0';
                if (d == 1) {
                    items.add(new PlaybackItem(R.raw.cn_num_yao));
                } else {
                    items.add(new PlaybackItem(CN_NUM_RES[d]));
                }
            }
        }
    }

    /** 英文数字段：≤99 整读，≥100 逐字读 */
    private void addEnNumber(List<PlaybackItem> items, int num) {
        if (num >= 0 && num <= 99) {
            items.add(new PlaybackItem(EN_NUM_RES[num]));
        } else {
            String digits = String.valueOf(num);
            for (char c : digits.toCharArray()) {
                int d = c - '0';
                if (d >= 0 && d <= 9) {
                    items.add(new PlaybackItem(EN_NUM_RES[d]));
                }
            }
        }
    }

    /**
     * 中文线路名拆解：严格按原始字符顺序拼预制音频，使"路"出现在它本来的位置
     * （例：9路A → 九 + 路 + A，而非九 + A + 路）。
     * 含中文等不可拆解字符时，整条走 TTS（保留旧行为）。
     * 例：
     *   9路A  → 九 + 路 + A
     *   108A  → 一零八 + A（无"路"）
     *   105L  → 一零伍 + L（无"路"）
     *   Y1A路 → Y + 一 + A + 路
     */
    private void addCnLineNumber(List<PlaybackItem> items, String lineName) {
        if (lineName == null || lineName.isEmpty()) return;
        List<LineToken> tokens = tokenizeLineName(lineName);
        if (tokens == null) {
            items.add(new PlaybackItem(lineName, PlaybackItem.Type.TTS_CN));
            return;
        }
        for (LineToken t : tokens) {
            switch (t.kind) {
                case NUMBER:
                    addCnNumber(items, t.number);
                    break;
                case LETTER:
                    int cres = cnLetterRes(t.letter);
                    if (cres != 0) items.add(new PlaybackItem(cres));
                    else items.add(new PlaybackItem(String.valueOf(t.letter), PlaybackItem.Type.TTS_CN));
                    break;
                case ROUTE:
                    items.add(new PlaybackItem(R.raw.cn_route));
                    break;
            }
        }
    }

    /**
     * 英文线路名拆解：英文习惯把 "route" 放在线路号最前面，因此若线路名含"路"，
     * 先播 route，再按原始顺序播字母/数字。
     * 例：
     *   9路A  → route + nine + A
     *   Y1A路 → route + Y + one + A
     *   108A  → one zero eight + A（无 route）
     * 含中文等不可拆解字符时，整条走 TTS（英文）。
     */
    private void addEnLineNumber(List<PlaybackItem> items, String lineName) {
        if (lineName == null || lineName.isEmpty()) return;
        List<LineToken> tokens = tokenizeLineName(lineName);
        if (tokens == null) {
            items.add(new PlaybackItem(lineName, PlaybackItem.Type.TTS_EN));
            return;
        }
        boolean hasRoute = false;
        for (LineToken t : tokens) if (t.kind == LineToken.Kind.ROUTE) hasRoute = true;
        if (hasRoute) items.add(new PlaybackItem(R.raw.en_route)); // 英文：route 前置
        for (LineToken t : tokens) {
            if (t.kind == LineToken.Kind.ROUTE) continue; // route 已前置，跳过
            switch (t.kind) {
                case NUMBER:
                    addEnNumber(items, t.number);
                    break;
                case LETTER:
                    int eres = enLetterRes(t.letter);
                    if (eres != 0) items.add(new PlaybackItem(eres));
                    else items.add(new PlaybackItem(String.valueOf(t.letter), PlaybackItem.Type.TTS_EN));
                    break;
            }
        }
    }

    /**
     * 生成线路英文名（文本），规则与语音报站英文线路拆解 {@link #addEnLineNumber} 完全一致：
     * 含"路"时 "Route" 前置，数字与字母按原始顺序拼接；数字以阿拉伯数字呈现。
     * 无法拆解（含中文等非数字/字母/"路"字符，{@code tokenizeLineName} 返回 null）或仅含"路"等无效组合时，
     * 回退为全拼音（与站点英文 {@code VoicePackManager.getStationEnglish} 的拼音回退一致），不再返回 null。
     * 例：9路A → "Route 9A"；108A → "108A"；Y1A路 → "Route Y1A"；纯中文"诸暨公交" → "Zhu Ji Gong Jiao"
     */
    public static String getEnLineName(String lineName) {
        if (lineName == null || lineName.isEmpty()) return null;
        List<LineToken> tokens = tokenizeLineName(lineName);
        if (tokens == null) return VoicePackManager.toPinyinTitleCase(lineName);
        boolean hasRoute = false;
        StringBuilder body = new StringBuilder();
        for (LineToken t : tokens) {
            if (t.kind == LineToken.Kind.ROUTE) { hasRoute = true; continue; }
            if (t.kind == LineToken.Kind.NUMBER) body.append(String.valueOf(t.number));
            else if (t.kind == LineToken.Kind.LETTER) body.append(t.letter);
        }
        if (body.length() == 0) return VoicePackManager.toPinyinTitleCase(lineName); // 仅含"路"等无效组合，回退拼音
        return hasRoute ? "Route " + body : body.toString();
    }

    private void addCnStationName(List<PlaybackItem> items, String stationName) {
        File file = VoicePackManager.getInstance(context).getStationFile(stationName, true);
        if (file != null) {
            items.add(new PlaybackItem(file.getAbsolutePath(), true));
        } else {
            items.add(new PlaybackItem(stationName, PlaybackItem.Type.TTS_CN));
        }
    }

    private void addEnStationName(List<PlaybackItem> items, String stationName) {
        File file = VoicePackManager.getInstance(context).getStationFile(stationName, false);
        if (file != null) {
            items.add(new PlaybackItem(file.getAbsolutePath(), true));
        } else {
            // 英文语音包缺失/下载中：改用中文站名播报（避免英文/拼音被读成拼音）
            items.add(new PlaybackItem(stationName, PlaybackItem.Type.TTS_CN));
        }
    }

    public void stopAll() {
        pendingAnnouncements.clear();
        pendingDepartures.clear();
        isPlaying = false;
        currentUtteranceId = null;
        mainHandler.removeCallbacksAndMessages(null);
        if (mediaPlayer != null) {
            try {
                mediaPlayer.stop();
            } catch (Exception e) {
                Log.e(TAG, "停止mediaPlayer异常", e);
            }
        }
        releaseMediaPlayer();
        abandonAudioFocus();
        if (isInitialized) {
            tts.stop();
        }
    }

    public void stop() {
        abandonAudioFocus();
        if (isInitialized) {
            tts.stop();
        }
    }

    public void shutdown() {
        stopAll();
        abandonAudioFocus();
        if (tts != null) {
            tts.stop();
            tts.shutdown();
            isInitialized = false;
        }
        if (soundPool != null) {
            soundPool.release();
            soundPool = null;
        }
        if (backgroundThread != null) {
            backgroundThread.quitSafely();
            backgroundThread = null;
            backgroundHandler = null;
        }
        mergedAudioBytes = null;
        instance = null;
    }

    public boolean isSpeaking() {
        return isPlaying || (isInitialized && tts.isSpeaking());
    }

    public boolean isInitialized() {
        return isInitialized;
    }
}
