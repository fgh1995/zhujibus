package org.zjfgh.zhujibus;

import android.annotation.SuppressLint;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.Color;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationProvider;
import android.location.LocationManager;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.amap.api.services.busline.BusLineItem;
import com.amap.api.services.busline.BusLineQuery;
import com.amap.api.services.busline.BusLineResult;
import com.amap.api.services.busline.BusLineSearch;
import com.amap.api.services.busline.BusStationItem;
import com.amap.api.services.core.AMapException;
import com.amap.api.services.core.LatLonPoint;
import com.amap.api.services.core.ServiceSettings;

import android.animation.ValueAnimator;
import android.os.Handler;
import android.text.Html;
import android.text.Spanned;
import android.text.SpannableStringBuilder;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import android.widget.Toast;

import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;

import android.widget.ImageButton;
import androidx.recyclerview.widget.RecyclerView;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicInteger;


import io.sgr.geometry.utils.GeometryUtils;

public class BusLineDetailActivity extends AppCompatActivity implements BusRealTimeManager.RealTimeUpdateListener,
        AnnouncementStateProvider {
    private String lineID;
    private String lineName;
    private String startStation;
    private String endStation;

    /** 数据源：true=高德（非诸暨线路），false=诸暨官方接口 */
    private boolean fromAmap = false;
    private String amapLineId;
    private String amapCity;
    private HorizontalScrollTextView endStationNameView;  // ⭐ 保存终点站View引用，供POV面板读取
    private HorizontalScrollTextView endStationEnNameView; // ⭐ 终点站英文名视图
    private BusApiClient busApiClient;
    private HorizontalScrollTextView routeNumber;
    private HorizontalScrollTextView routeEnNumber;
    private TextView navHasNotification;
    private TextView noticeText;
    private DotMatrixView accessibilityIcon;
    private HorizontalScrollTextView nextStationInfo;
    private HorizontalScrollTextView tips;
    private HorizontalScrollTextView enTips;
    private ImageView navIconMessageImg;
    private TextView navIconMessageText;
    // 当前显示的方向 (1:上行, 2:下行)
    private int currentDirection = 1;
    // 线路是否有双向
    private boolean isTwoWayLine = false;
    // 缓存线路数据
    private BusApiClient.BusLineDetailResponse cachedResponse;
    private BusRealTimeManager realTimeManager;
    private final Handler handler = new Handler();
    private BusLineView busLineView;
    private ScrollView stationScrollView;
    private final List<BusEtaItem> etaItems = new ArrayList<>();
    private BusEtaAdapter busEtaAdapter;
    private static final String TAG = "BusLineDetailActivity";
    boolean isNavHidden;
    /** 隐藏前导航区的真实运行高度（运行时动态赋值，隐藏时快照，显示时恢复） */
    int navRootSavedHeight = ViewGroup.LayoutParams.WRAP_CONTENT;
    // ===== 语音包状态条 =====
    private LinearLayout llVoicepackStatus;
    private TextView tvVoicepackStatus;
    private Button btnVoicepackDetail;
    private volatile boolean voicepackDownloadingLine = false;
    private List<String> voicepackStationNames = new ArrayList<>();
    /** 配置状态监听器：统一由 VoicePackManager 推送 LOADING/READY/FAILED，避免本页面自行轮询/重试 */
    private VoicePackManager.ConfigStateListener voicepackConfigListener = null;
    private int lastMissingCount = 0;
    private VoicePackManager.MissingStat lastMissingStat = null;

    // ===== POV模式静态引用 =====
    /** ⭐ 当前 Activity 实例的静态引用（用于POV模式暂停/恢复业务） */
    private static BusLineDetailActivity currentInstance = null;

    MoreFragment moreFragment;
    // 车机显示的票价文本；接口没返回票价时用 "--"（不猜数值）
    String priceText = "--";
    // ⭐ 导航模块视图引用已迁移到 NavigationMainFragment，Activity 不再持有：
    //   navTimeHM / navTimeSecond / navDateText / navRouteNo / navNextStation / navDirection
    //   navigationTimeHandler / navigationTimeRunnable / updateNavigationTime()
    //   全部由 Fragment 内部管理。
    //
    // ⭐ tencentNavigation 也不再由 Activity 直接持有；
    //   通过 navigationMainFragment.getNavigation() 访问。
    /** ⭐ 标记 Activity 是否已 onResume：用于在 onGlobalLayout 后补一次 onResume */
    private boolean isActivityResumed = false;
    /** 当前 NavigationMainFragment 实例（用于通过它访问 navigation/调用更新方法） */
    private NavigationMainFragment navigationMainFragment;
    /** 当前 SpeakFragment 实例（用于转发 GPS 数据更新） */
    private SpeakFragment speakFragment;
    /** 当前是否在地图设置页（用于图标切换显示） */
    private boolean isShowingMapSettings = false;
    /** 当前是否显示排班页 */
    private boolean isShowingSchedule = false;
    /** 地图图标原始资源（点击切换时换图标用） */
    private android.widget.ImageView navIconMapImg;
    private android.widget.TextView navIconMapText;
    /** 排班图标 */
    private android.widget.ImageView navIconScheduleImg;
    private android.widget.TextView navIconScheduleText;

    /**
     * 导航模块时间更新方法
     */
    // ⭐ updateNavigationTime() 已迁移到 NavigationMainFragment，
    //   fragment 内部使用独立 Handler 每秒刷新，不需要 Activity 干预。

    TextView errorIndicator;
    private ValueAnimator errorBlinkAnimator;
    private ValueAnimator gpsBlinkAnimator;
    private boolean isGpsSignalNormal = false;
    private String lastErrorMessage = null;
    private String lastErrorDetail = null;
    private Handler gpsTimeHandler = new Handler();
    private Runnable gpsTimeRunnable;
    private static final long GPS_TIME_UPDATE_INTERVAL = 1000L;

    // ---- 网络模式刷新倒计时（10 秒一次）----
    /** 网络模式默认刷新间隔（秒），同时也是倒计时初始值 */
    private static final int NETWORK_REFRESH_COUNTDOWN_SEC = 10;
    /** 倒计时定时器 */
    private final Handler refreshCountdownHandler = new Handler();
    private Runnable refreshCountdownRunnable;
    /** 当前倒计时剩余秒数（0 = 未启动 / 已结束） */
    private int refreshCountdownSec = 0;
    /** 最近一次刷新是否失败（true → networkModeText 显示"检查网络"） */
    private boolean networkRefreshFailed = false;

    public enum AnnounceMode {
        NETWORK,
        GPS
    }
    private AnnounceMode currentAnnounceMode = AnnounceMode.NETWORK;

    // GPS 模式下的状态变量由后台 HandlerThread 读取/写入，加 volatile 保证可见性
    private volatile int lastAnnouncedStationIndex = -1;
    private volatile boolean isInsideStationRadius = false;
    private volatile int lastInsideStationIndex = -1;
    // ⭐ 出站判定用：进站后到该站的最小距离。
    //    "出站"必须在"距离由减小转为增大"之后才允许判定（车辆真的驶离该站），
    //    否则进站半径大于出站半径时（如进站80/出站40），车辆还在接近（距离落在40~80）
    //    就会满足"距离 > 出站半径"，表现为刚报完进站马上又报出站。
    private volatile double insideStationMinDistance = Double.MAX_VALUE;
    private volatile boolean hasLeftTerminalStation = false;
    private volatile int gpsCurrentStationIndex = -1;
    // ⭐ 已确认离开/到达的最远站点索引。离开某站时推进到该站索引，
    //    用于抑制 GPS 坐标跳变导致的"回跳进站"重复报站（见 handleGpsLocation）。
    private volatile int committedStationIndex = -1;

    private double currentGpsLat = 0;
    private double currentGpsLon = 0;
    private String nearestStationName = "";
    private double nearestStationDistance = -1;
    private double nearestStationDirectDistance = -1;
    private static final double DEFAULT_ENTER_STATION_RADIUS = 30.0;
    private static final double DEFAULT_EXIT_STATION_RADIUS = 80.0;
    // 后台 GPS 线程会读，滑块在主线程改，volatile 保证可见性
    private volatile double enterStationRadius = DEFAULT_ENTER_STATION_RADIUS;
    private volatile double exitStationRadius = DEFAULT_EXIT_STATION_RADIUS;
    // 后台 GPS 线程会读，主线程在 showDirection 中赋值，volatile 保证可见性
    private volatile List<io.sgr.geometry.Coordinate> routePoints;

    /**
     * ⭐ 获取当前公交线路路线点（供CameraActivity的POV地图使用）
     */
    public static List<io.sgr.geometry.Coordinate> getCurrentRoutePoints() {
        BusLineDetailActivity instance = currentInstance;
        if (instance != null) {
            return instance.routePoints;
        }
        return null;
    }

    /**
     * ⭐ 获取当前公交线路起点站和终点站坐标（供CameraActivity的POV导航使用）
     * @return [startLat, startLng, endLat, endLng]，如果无法获取则返回null
     */
    public static double[] getCurrentStartEndStationCoords() {
        BusLineDetailActivity instance = currentInstance;
        if (instance != null && instance.realTimeManager != null) {
            List<BusApiClient.BusLineStation> stations = instance.realTimeManager.getStationList();
            if (stations != null && stations.size() >= 2) {
                BusApiClient.BusLineStation first = stations.get(0);
                BusApiClient.BusLineStation last = stations.get(stations.size() - 1);
                if (first.poiOriginLat != 0 && first.poiOriginLon != 0
                        && last.poiOriginLat != 0 && last.poiOriginLon != 0) {
                    return new double[]{
                            first.poiOriginLat, first.poiOriginLon,
                            last.poiOriginLat, last.poiOriginLon
                    };
                }
            }
        }
        return null;
    }

    /**
     * ⭐ 获取当前公交线路名称（供CameraActivity的POV信息面板使用）
     */
    public static String getCurrentLineName() {
        BusLineDetailActivity instance = currentInstance;
        return instance != null ? instance.lineName : null;
    }

    /**
     * ⭐ 获取当前公交终点站名称（供CameraActivity的POV信息面板使用）
     */
    public static String getCurrentEndStation() {
        BusLineDetailActivity instance = currentInstance;
        if (instance == null) return null;
        // 优先从View读取当前显示的终点站名（换向后endStation字段可能还没更新）
        if (instance.endStationNameView != null) {
            String viewText = instance.endStationNameView.getText();
            if (viewText != null && !viewText.isEmpty()) return viewText;
        }
        return instance.endStation;
    }

    /**
     * ⭐ 获取起点站名称（供POV面板使用）
     */
    public static String getCurrentStartStation() {
        BusLineDetailActivity instance = currentInstance;
        return instance != null ? instance.startStation : null;
    }

    /**
     * ⭐ 获取当前GPS坐标（供POV面板使用）
     */
    public static double[] getCurrentGpsCoords() {
        BusLineDetailActivity instance = currentInstance;
        if (instance != null) {
            return new double[]{instance.currentGpsLat, instance.currentGpsLon};
        }
        return null;
    }

    /**
     * ⭐ 获取站点列表（供CameraActivity回退计算下一站使用）
     */
    public static List<BusApiClient.BusLineStation> getCurrentStationList() {
        BusLineDetailActivity instance = currentInstance;
        if (instance != null && instance.realTimeManager != null) {
            return instance.realTimeManager.getStationList();
        }
        return null;
    }

    /**
     * ⭐ 供「报站格式」试听使用：按当前实时状态构造变量上下文。
     * 当前站取最近一次已报站索引（lastAnnouncedStationIndex，实时未定位时退化为起点站），
     * 下一站取其后一站；线路名/起终点/票价/方向取自当前线路字段。
     */
    @Override
    public AnnouncementFormatter.VariableContext provideAnnouncementContext() {
        AnnouncementFormatter.VariableContext ctx = new AnnouncementFormatter.VariableContext();
        ctx.lineName = lineName;
        ctx.startStation = startStation;
        ctx.endStation = endStation;
        ctx.price = priceText;
        ctx.direction = (currentDirection == 1) ? "上行" : "下行";

        List<BusApiClient.BusLineStation> stations =
                (realTimeManager != null) ? realTimeManager.getStationList() : null;
        if (stations != null && !stations.isEmpty()) {
            int idx = lastAnnouncedStationIndex;
            if (idx < 0 || idx >= stations.size()) idx = 0; // 实时未定位：退化为起点站
            ctx.currentStation = stations.get(idx).stationName;
            if (idx + 1 < stations.size()) {
                ctx.nextStation = stations.get(idx + 1).stationName;
            } else {
                ctx.nextStation = "";
            }
        } else {
            ctx.currentStation = startStation;
            ctx.nextStation = "";
        }
        return ctx;
    }

    /** 预览：把渲染后的 LED 文本直接应用到车内 LED 滚动屏（next_station_info）。 */
    @Override
    public void applyLedPreview(String text) {
        if (nextStationInfo != null) {
            nextStationInfo.setText(text);
        }
    }

    /**
     * ⭐ 获取当前方向的线路数据（供CameraActivity的POV页面直接复用，避免重新请求接口）
     * 返回 currentDirection 对应的 BusLineDirection（含 stationList、geometry、起终点等），
     * 数据来源与 showDirection() 完全一致，不存在换向后时序不一致问题。
     */
    public static BusApiClient.BusLineDirection getCurrentLineDirection() {
        BusLineDetailActivity instance = currentInstance;
        if (instance == null) return null;
        return instance.getCurrentDirectionData();
    }

    /**
     * ⭐ 获取进站半径（供CameraActivity判断进出站使用）
     */
    public static double getEnterStationRadius() {
        BusLineDetailActivity instance = currentInstance;
        return instance != null ? instance.enterStationRadius : DEFAULT_ENTER_STATION_RADIUS;
    }

    /**
     * ⭐ 获取出站半径（供CameraActivity判断进出站使用）
     */
    public static double getExitStationRadius() {
        BusLineDetailActivity instance = currentInstance;
        return instance != null ? instance.exitStationRadius : DEFAULT_EXIT_STATION_RADIUS;
    }

    /**
     * ⭐ 获取POV下一站/当前站信息（供CameraActivity面板使用）
     * @return [isAtStation, stationName]
     *   isAtStation=true: 在站内，stationName=当前站名
     *   isAtStation=false: 出站，stationName=下一站名
     */
    public static Object[] getPovNextStationInfo() {
        BusLineDetailActivity instance = currentInstance;
        if (instance == null || instance.realTimeManager == null) return null;
        List<BusApiClient.BusLineStation> stations = instance.realTimeManager.getStationList();
        if (stations == null || stations.isEmpty()) return null;

        boolean atStation = instance.isInsideStationRadius;
        int currentIndex = instance.gpsCurrentStationIndex;

        if (atStation && currentIndex >= 0 && currentIndex < stations.size()) {
            // 在站内：显示当前站
            return new Object[]{true, stations.get(currentIndex).stationName};
        } else {
            // 出站：显示下一站
            int nextIndex = currentIndex + 1;
            if (nextIndex < stations.size()) {
                return new Object[]{false, stations.get(nextIndex).stationName};
            } else if (currentIndex >= 0 && currentIndex < stations.size()) {
                // 已到终点站
                return new Object[]{true, stations.get(currentIndex).stationName};
            }
            return null;
        }
    }

    // ==================== 高德坐标来源切换（仅诸暨市可用） ====================

    // 按方向缓存高德坐标覆盖点（key = currentDirection：1=上行，2=下行），切换方向时直接应用
    private final Map<Integer, List<LatLonPoint>> amapCoordCache = new HashMap<>();
    // 按方向缓存官方原始坐标快照（首次进入该方向、覆盖应用前采集），用于地图叠加对比，
    // 避免切回已覆盖方向时共享 stationList 被改写导致官方坐标失真
    private final Map<Integer, List<LatLonPoint>> officialCoordSnapshot = new HashMap<>();
    private boolean amapCoordEnabled = false;
    private BusRegion amapCoordRegion;
    private String amapCoordCity;
    // 站点坐标标记（官方红点 + 高德蓝点对比）显隐开关，默认关闭
    private boolean stationMarkerEnabled = false;

    // ==================== 暨阳行坐标来源切换（仅诸暨可用） ====================

    // 按方向缓存暨阳行坐标覆盖点（key = currentDirection：1=上行，2=下行），切换方向时直接应用
    private final Map<Integer, List<LatLonPoint>> jyxCoordCache = new HashMap<>();
    private boolean jyxCoordEnabled = false;

    /** 当前是否处于高德坐标覆盖模式（供 MoreFragment 按钮初始状态） */
    public boolean isAmapCoordActive() {
        return amapCoordEnabled;
    }

    /** 当前是否处于暨阳行坐标覆盖模式（供 MoreFragment 按钮初始状态） */
    public boolean isJyxCoordActive() {
        return jyxCoordEnabled;
    }

    /** 当前是否显示站点坐标对比标记（供 MoreFragment 按钮初始状态） */
    public boolean isStationMarkerActive() {
        return stationMarkerEnabled;
    }

    /** 站点坐标标记按钮：仅控制地图站点对比标记的显示/隐藏（官方红点 + 高德蓝点），默认关闭 */
    public void toggleStationMarkers() {
        if (navigationMainFragment == null || realTimeManager == null) {
            Toast.makeText(this, "尚未加载线路，无法显示站点标记", Toast.LENGTH_SHORT).show();
            return;
        }
        if (stationMarkerEnabled) {
            stationMarkerEnabled = false;
            navigationMainFragment.drawStationMarkers(null, null, null);
            if (moreFragment != null) moreFragment.setStationMarkerActive(false);
            Toast.makeText(this, "已隐藏站点坐标标记", Toast.LENGTH_SHORT).show();
        } else {
            stationMarkerEnabled = true;
            if (moreFragment != null) moreFragment.setStationMarkerActive(true);
            refreshStationMarkers();
            Toast.makeText(this, "已显示站点坐标标记", Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 更多功能：按指定参数开始模拟位置变化（模拟报站）。
     * 沿当前公交路线注入合成 GPS 位置，驱动车标与报站；需 GPS 报站模式。
     * @param speedKmh 模拟时速（km/h）
     * @param startDwellSec 起点站停留时长（秒）
     * @param terminalDwellSec 终点站停留时长（秒）
     * @param arrivalDwellSec 到站停留间隔（秒）：每个中途站到站后停留时长
     */
    public void startGpsSimulation(float speedKmh, int startDwellSec, int terminalDwellSec, int arrivalDwellSec) {
        AmapNavigationView nav = (navigationMainFragment != null) ? navigationMainFragment.getNavigation() : null;
        if (nav == null) {
            Toast.makeText(this, "导航未就绪，无法模拟", Toast.LENGTH_SHORT).show();
            return;
        }
        // 模拟报站依赖 GPS 模式，自动切到 GPS（与切换模式对话行为一致）
        if (currentAnnounceMode != AnnounceMode.GPS) {
            currentAnnounceMode = AnnounceMode.GPS;
            updateAnnounceModeState();
        }
        // 传入站点坐标（及其真实站点列表下标），使模拟能在中途站触发到站停留（下游报站自然播报）
        SimStationData simData = buildSimStationData();
        if (simData != null) {
            nav.setSimulationStations(simData.positions, simData.realIndices);
        }
        // 模拟期间完全停止真实 GPS 回调（1Hz 也会瞬时干扰报站/视角），保留后台线程
        GpsWarmingUp.pauseLocation();
        // ⭐ 重开模拟：复位 GPS 报站与站点列表状态，使本次从起点站重新开始
        //    （当前通常已是 GPS 模式，updateAnnounceModeState 不会再次复位，故此处显式复位）
        resetGpsStationState();
        nav.startLocationSimulation(speedKmh, startDwellSec, terminalDwellSec, arrivalDwellSec);
        Toast.makeText(this, "已开始位置模拟（GPS " + speedKmh + "km/h，已暂停真实GPS）", Toast.LENGTH_SHORT).show();
    }

    /**
     * 实时更新模拟参数（不重启模拟）：模拟进行中由模拟报站设置页调用，使车速/停留时长即时生效。
     */
    public void updateSimParams(float speedKmh, int startDwellSec, int terminalDwellSec, int arrivalDwellSec) {
        AmapNavigationView nav = (navigationMainFragment != null) ? navigationMainFragment.getNavigation() : null;
        if (nav != null) nav.updateSimParams(speedKmh, startDwellSec, terminalDwellSec, arrivalDwellSec);
    }

    /** 模拟站点数据：坐标列表 + 各自在真实站点列表中的下标（长度一致，用于匹配路线点并修正下标错位）。 */
    private static final class SimStationData {
        final List<com.amap.api.maps.model.LatLng> positions;
        final int[] realIndices;
        SimStationData(List<com.amap.api.maps.model.LatLng> positions, int[] realIndices) {
            this.positions = positions;
            this.realIndices = realIndices;
        }
    }

    /** 从实时站点列表抽取站点坐标（含起终点）及其真实下标，供模拟匹配路线点使用。 */
    private SimStationData buildSimStationData() {
        if (realTimeManager == null) return null;
        List<BusApiClient.BusLineStation> stations = realTimeManager.getStationList();
        if (stations == null || stations.isEmpty()) return null;
        List<com.amap.api.maps.model.LatLng> list = new ArrayList<>();
        List<Integer> idxList = new ArrayList<>();
        for (int i = 0; i < stations.size(); i++) {
            BusApiClient.BusLineStation s = stations.get(i);
            if (s != null && s.poiOriginLat != 0 && s.poiOriginLon != 0) {
                list.add(new com.amap.api.maps.model.LatLng(s.poiOriginLat, s.poiOriginLon));
                idxList.add(i);
            }
        }
        int[] realIndices = new int[idxList.size()];
        for (int i = 0; i < idxList.size(); i++) {
            realIndices[i] = idxList.get(i);
        }
        return new SimStationData(list, realIndices);
    }

    /** 停止模拟位置变化，并恢复真实 GPS。 */
    public void stopGpsSimulation() {
        AmapNavigationView nav = (navigationMainFragment != null) ? navigationMainFragment.getNavigation() : null;
        if (nav != null) {
            nav.stopLocationSimulation();
        }
        // 完全恢复真实 GPS（停止时一并恢复，避免残留暂停状态影响后续定位）
        GpsWarmingUp.resumeLocation();
        Toast.makeText(this, "已停止位置模拟", Toast.LENGTH_SHORT).show();
    }

    /** 复位 GPS 报站与站点列表状态，使一次新的模拟从起点站重新开始（列表不再残留上一轮进度）。 */
    private void resetGpsStationState() {
        lastVoiceStationOrder = -1;
        lastAnnouncedStationIndex = -1;
        isInsideStationRadius = false;
        lastInsideStationIndex = -1;
        insideStationMinDistance = Double.MAX_VALUE;
        hasLeftTerminalStation = false;
        gpsCurrentStationIndex = -1;
        committedStationIndex = -1;
        if (busLineView != null) {
            busLineView.resetAllStations();
        }
        if (navigationMainFragment != null) {
            navigationMainFragment.resetAllStations();
        }
    }

    /** 是否正在模拟位置变化。 */
    public boolean isSimulating() {
        AmapNavigationView nav = (navigationMainFragment != null) ? navigationMainFragment.getNavigation() : null;
        return nav != null && nav.isSimulating();
    }

    /** 高德坐标来源按钮：已启用则恢复诸暨官方，未启用则一次性匹配上下行并缓存 */
    public void toggleAmapCoordSource() throws AMapException {
        if (realTimeManager == null) {
            Toast.makeText(this, "尚未加载线路，无法切换坐标源", Toast.LENGTH_SHORT).show();
            return;
        }
        if (amapCoordEnabled) {
            realTimeManager.revertAmapCoordOverride();
            amapCoordEnabled = false;
            amapCoordCache.clear();
            redrawCurrentLine();
            refreshStationMarkers();
            if (moreFragment != null) moreFragment.setAmapCoordActive(false);
            Toast.makeText(this, "已恢复诸暨官方坐标", Toast.LENGTH_SHORT).show();
            return;
        }
        // 暨阳行覆盖与高德覆盖共用官方坐标备份通道：启用高德前先关闭暨阳行覆盖
        if (jyxCoordEnabled) revertJyxCoordSilently();
        enableAmapCoord();
    }

    private void redrawCurrentLine() {
        BusApiClient.BusLineDirection dir = getCurrentLineDirection();
        if (busLineView != null && dir != null && dir.stationList != null) {
            busLineView.setStations(dir.stationList);
        }
    }

    /**
     * 一次性匹配并缓存上下行两个方向的高德坐标；当前方向立即应用，切换方向时直接套用缓存。
     * 主路径（省流）：base 概要拿 lineId/方向 -> 对匹配到的 lineId 用 all 取详情（站点+坐标）；
     * 按站名匹配套用，匹配不上的站点保持原接口坐标（不再按站名反查）。
     */
    private void enableAmapCoord() {
        if (cachedResponse == null || cachedResponse.data == null) {
            Toast.makeText(this, "线路数据未加载", Toast.LENGTH_SHORT).show();
            return;
        }
        final String lineName = cachedResponse.data.lineName;
        amapCoordRegion = new RegionManager(this).getSelectedRegion();
        amapCoordCity = amapCoordRegion != null ? amapCoordRegion.adCode : "330681";
        // 必须用 adcode 检索（高德按城市名检索结果一致，但 adcode 更稳）；
        // 同名异市线路(绍兴38路/嵊州38路)会一并返回，后面再按「诸暨」关键词过滤。
        final String city = amapCoordCity;
        // 地域关键词：所选区域是区/县（districtName 与地级市不同）时，高德线路名形如「诸暨38路」，
        // 用它剔除同名异市线路；地级市本级(无区县后缀)时置空，不按关键词过滤。
        final String amapRegionKw;
        if (amapCoordRegion != null && amapCoordRegion.districtName != null
                && amapCoordRegion.cityName != null
                && !amapCoordRegion.districtName.equals(amapCoordRegion.cityName)) {
            amapRegionKw = amapCoordRegion.districtName.replaceAll("[市州县区]$", "");
        } else {
            amapRegionKw = null;
        }
        Toast.makeText(this, "正在匹配高德上下行坐标…", Toast.LENGTH_SHORT).show();
        Log.i(TAG, "高德坐标覆盖开始：lineName=" + lineName + " city=" + city);

        List<BusApiClient.BusLineDirection> dirs = new ArrayList<>();
        if (cachedResponse.data.up != null) dirs.add(cachedResponse.data.up);
        if (cachedResponse.data.down != null) dirs.add(cachedResponse.data.down);
        if (dirs.isEmpty()) {
            Toast.makeText(this, "无可用方向", Toast.LENGTH_SHORT).show();
            return;
        }
        final AtomicInteger dirPending = new AtomicInteger(dirs.size());
        // 直接查拿到的 站名->坐标（主路径数据来源），匹配不上的站保持原接口坐标
        final Map<String, LatLonPoint> directCoordMap = new HashMap<>();
        // 括号宽度归一化后的 站名->坐标（保留消歧文字，主兜底）
        final Map<String, LatLonPoint> parenNormCoordMap = new HashMap<>();
        // 去掉括号后的 站名->坐标（二次兜底，仅在无同名碰撞时使用）
        final Map<String, LatLonPoint> stripCoordMap = new HashMap<>();

        // 第1步：base 概要，只拿 lineId 与起终点（省流量），用于识别/匹配方向
        BusLineQuery sumQ = new BusLineQuery(lineName, BusLineQuery.SearchType.BY_LINE_NAME, city);
        sumQ.setPageSize(20);
        sumQ.setPageNumber(1);
        sumQ.setExtensions("base");
        final BusLineSearch sumSearch;
        try {
            sumSearch = new BusLineSearch(this, sumQ);
        } catch (AMapException e) {
            Log.e(TAG, "高德坐标覆盖[概要] 构造搜索失败", e);
            // 降级：直接查不可用，所有站保持原接口坐标
            fetchMatchedDirectionDetails(null, city, directCoordMap, parenNormCoordMap, stripCoordMap,
                    () -> startResolveDirections(dirs, directCoordMap, parenNormCoordMap, stripCoordMap, dirPending));
            return;
        }
        sumSearch.setOnBusLineSearchListener((sumResult, sumRCode) -> {
            List<String> lineIds;
            if (sumRCode != 1000 || sumResult == null || sumResult.getBusLines() == null) {
                Log.w(TAG, "高德坐标覆盖[概要] 失败 rCode=" + sumRCode + "，降级为逐站反查");
                lineIds = null;
            } else {
                List<BusLineItem> items = sumResult.getBusLines();
                // 诊断：把高德返回的全部候选线路（名称/所属城市码/起终点）打出来，核对是否选对线路
                for (BusLineItem it : items) {
                    if (it == null) continue;
                    Log.i(TAG, "高德坐标覆盖[候选] name=" + it.getBusLineName()
                            + " cityCode=" + it.getCityCode()
                            + " 起点=" + it.getOriginatingStation()
                            + " 终点=" + it.getTerminalStation());
                }
                // 按「诸暨」地域关键词过滤，剔除绍兴38路/嵊州38路等同名异市线路
                List<BusLineItem> localItems = new ArrayList<>();
                for (BusLineItem it : items) {
                    if (it == null) continue;
                    String nm = it.getBusLineName();
                    if (amapRegionKw != null && (nm == null || !nm.contains(amapRegionKw))) continue;
                    localItems.add(it);
                }
                if (localItems.isEmpty()) {
                    Log.w(TAG, "高德坐标覆盖[概要] 无本区(" + amapRegionKw + ")候选，退回全部候选");
                    localItems = items;
                }
                lineIds = pickMatchingLineIds(localItems, lineName);
                // 按起终点严格筛选真正对应诸暨官方线路的 lineId（不擅自容错字符差异）
                List<String> realIds = filterByEndpoints(localItems, lineIds);
                Log.i(TAG, "高德坐标覆盖[概要] lineName=" + lineName + " 总方向数=" + items.size()
                        + " 本区候选=" + localItems.size()
                        + " 同名候选=" + lineIds.size() + " 端点命中=" + realIds.size());
                // 自动匹配不足（命中为空或少于方向数）时，交由用户手动选择，不擅自决定
                if (realIds.isEmpty() || realIds.size() < dirs.size()) {
                    Log.w(TAG, "高德坐标覆盖[概要] 自动匹配不足(命中 " + realIds.size() + "/"
                            + dirs.size() + ")，转人工选择");
                    promptUserToSelectLines(localItems, city, directCoordMap, parenNormCoordMap,
                            stripCoordMap, dirs, dirPending);
                    return;
                }
                lineIds = realIds;
            }
            // 第2步：对匹配到的 lineId 用 all 取详情，填充 directCoordMap
            fetchMatchedDirectionDetails(lineIds, city, directCoordMap, parenNormCoordMap, stripCoordMap,
                    () -> startResolveDirections(dirs, directCoordMap, parenNormCoordMap, stripCoordMap, dirPending));
        });
        sumSearch.searchBusLineAsyn();
    }

    private void startResolveDirections(List<BusApiClient.BusLineDirection> dirs,
                                       Map<String, LatLonPoint> directCoordMap,
                                       Map<String, LatLonPoint> parenNormCoordMap,
                                       Map<String, LatLonPoint> stripCoordMap,
                                       AtomicInteger dirPending) {
        Log.i(TAG, "高德坐标覆盖[详情] 直接命中坐标站数=" + directCoordMap.size()
                + "，括号归一化候选=" + parenNormCoordMap.size()
                + "，去括号候选=" + stripCoordMap.size()
                + "，开始按方向解析（未匹配站保持原坐标）");
        for (BusApiClient.BusLineDirection d : dirs) {
            final int dirIndex = (cachedResponse.data.up == d) ? 1 : 2;
            resolveDirectionCoords(d, dirIndex, directCoordMap, parenNormCoordMap, stripCoordMap, dirPending);
        }
    }

    /** 从概要里挑出与诸暨线路同名的那些方向（去掉括号后完全相等优先；否则包含匹配；再否则全部） */
    private List<String> pickMatchingLineIds(List<BusLineItem> items, String zhujiLineName) {
        List<String> exact = new ArrayList<>();
        List<String> contains = new ArrayList<>();
        List<String> all = new ArrayList<>();
        if (items == null) return all;
        for (BusLineItem it : items) {
            if (it == null || it.getBusLineId() == null) continue;
            String n = it.getBusLineName();
            all.add(it.getBusLineId());
            if (n == null) continue;
            String core = n.replaceAll("\\s*\\([^()]*\\)\\s*", "").trim();
            if (core.equals(zhujiLineName)) {
                exact.add(it.getBusLineId());
            } else if (n.contains(zhujiLineName) || zhujiLineName.contains(core)) {
                contains.add(it.getBusLineId());
            }
        }
        return exact.isEmpty() ? (contains.isEmpty() ? all : contains) : exact;
    }

    /**
     * 按起终点站筛选真正对应诸暨官方线路的那些高德 lineId，剔除同名但不同走向的其它线路。
     * 高德同名搜索常会返回其它线路（如本例的 客运中心→后璋），必须用起终点对齐才可靠。
     */
    private List<String> filterByEndpoints(List<BusLineItem> items, List<String> candidateIds) {
        if (cachedResponse == null || cachedResponse.data == null
                || cachedResponse.data.up == null || cachedResponse.data.down == null) {
            return candidateIds;
        }
        Set<String> cand = new HashSet<>(candidateIds);
        String upS = endpointName(cachedResponse.data.up, true);
        String upE = endpointName(cachedResponse.data.up, false);
        String dnS = endpointName(cachedResponse.data.down, true);
        String dnE = endpointName(cachedResponse.data.down, false);
        List<String> result = new ArrayList<>();
        for (BusLineItem it : items) {
            if (it == null || it.getBusLineId() == null || !cand.contains(it.getBusLineId())) continue;
            String o = normalizeParen(it.getOriginatingStation());
            String t = normalizeParen(it.getTerminalStation());
            if (o == null || t == null) continue;
            if ((o.equals(upS) && t.equals(upE)) || (o.equals(dnS) && t.equals(dnE))) {
                result.add(it.getBusLineId());
            }
        }
        return result;
    }

    /**
     * 自动按起终点匹配不足时，按官方「上行 / 下行」两个方向分别给出单选组，
     * 每组在候选 A-B / B-A 中选一个高德方向；默认按单端点匹配预选，可改。不擅自决定用哪条线。
     */
    private void promptUserToSelectLines(final List<BusLineItem> items, final String city,
                                        final Map<String, LatLonPoint> directCoordMap,
                                        final Map<String, LatLonPoint> parenNormCoordMap,
                                        final Map<String, LatLonPoint> stripCoordMap,
                                        final List<BusApiClient.BusLineDirection> dirs,
                                        final AtomicInteger dirPending) {
        if (items == null || items.isEmpty()) {
            Toast.makeText(this, "无可用高德候选线路", Toast.LENGTH_SHORT).show();
            return;
        }
        // 候选方向标签：线路名 + 始发站 → 终点站
        final List<String> labels = new ArrayList<>();
        for (BusLineItem it : items) {
            String nm = it.getBusLineName() != null ? it.getBusLineName() : "(无名)";
            String s = normalizeParen(it.getOriginatingStation());
            String e = normalizeParen(it.getTerminalStation());
            labels.add(nm + "\n    " + (s != null ? s : "?") + " → " + (e != null ? e : "?"));
        }
        // 官方上下行端点
        String upS = endpointName(cachedResponse.data.up, true);
        String upE = endpointName(cachedResponse.data.up, false);
        String dnS = endpointName(cachedResponse.data.down, true);
        String dnE = endpointName(cachedResponse.data.down, false);
        // 默认：候选的始发站或终点站任一与官方端点确切相等（单端点匹配，不忽略字符差异）
        final int defUp = findDefaultIndex(items, upS, upE);
        final int defDn = findDefaultIndex(items, dnS, dnE);

        // 现代化居中弹窗：上行 / 下行 两个单选组（样式与地区选择弹窗一致）
        Dialog dirDialog = new Dialog(this);
        dirDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        View dirDialogView = LayoutInflater.from(this).inflate(R.layout.dialog_direction_select, null);
        TextView tUp = dirDialogView.findViewById(R.id.tv_up_endpoints);
        tUp.setText((upS != null ? upS : "?") + " → " + (upE != null ? upE : "?"));
        TextView tDn = dirDialogView.findViewById(R.id.tv_dn_endpoints);
        tDn.setText((dnS != null ? dnS : "?") + " → " + (dnE != null ? dnE : "?"));
        RadioGroup gUp = dirDialogView.findViewById(R.id.rg_up);
        RadioGroup gDn = dirDialogView.findViewById(R.id.rg_dn);
        for (int i = 0; i < items.size(); i++) {
            // 必须显式设置唯一 id，否则动态创建的 RadioButton 默认都是 NO_ID(-1)，
            // 导致 RadioGroup 无法互斥切换（表现为可多选/不选）。
            RadioButton rb1 = new RadioButton(this);
            rb1.setId(View.generateViewId());
            rb1.setText(labels.get(i));
            rb1.setTag(i);
            if (i == defUp) rb1.setChecked(true);
            gUp.addView(rb1);
            RadioButton rb2 = new RadioButton(this);
            rb2.setId(View.generateViewId());
            rb2.setText(labels.get(i));
            rb2.setTag(i);
            if (i == defDn) rb2.setChecked(true);
            gDn.addView(rb2);
        }
        MaterialButton btnCancel = dirDialogView.findViewById(R.id.btn_dir_cancel);
        MaterialButton btnConfirm = dirDialogView.findViewById(R.id.btn_dir_confirm);
        btnConfirm.setOnClickListener(v -> {
            int selUp = radioSelected(gUp);
            int selDn = radioSelected(gDn);
            List<String> sel = new ArrayList<>();
            if (selUp >= 0 && items.get(selUp).getBusLineId() != null) sel.add(items.get(selUp).getBusLineId());
            if (selDn >= 0 && selDn != selUp && items.get(selDn).getBusLineId() != null) {
                sel.add(items.get(selDn).getBusLineId());
            }
            if (sel.isEmpty()) {
                Toast.makeText(BusLineDetailActivity.this, "未选择任何线路", Toast.LENGTH_SHORT).show();
                return;
            }
            Log.i(TAG, "高德坐标覆盖[手动选择] 上行选=" + selUp + " 下行选=" + selDn
                    + " 共取 " + sel.size() + " 条: " + sel);
            dirDialog.dismiss();
            fetchMatchedDirectionDetails(sel, city, directCoordMap, parenNormCoordMap, stripCoordMap,
                    () -> startResolveDirections(dirs, directCoordMap, parenNormCoordMap, stripCoordMap, dirPending));
        });
        btnCancel.setOnClickListener(v -> {
            dirDialog.dismiss();
            Toast.makeText(BusLineDetailActivity.this, "已取消高德坐标覆盖", Toast.LENGTH_SHORT).show();
        });
        dirDialog.setContentView(dirDialogView);
        Window dirWindow = dirDialog.getWindow();
        if (dirWindow != null) {
            dirWindow.setBackgroundDrawableResource(android.R.color.transparent);
            int dirWidth = (int) (getResources().getDisplayMetrics().widthPixels * 0.88);
            dirWindow.setLayout(dirWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dirDialog.setCanceledOnTouchOutside(false);
        dirDialog.show();
    }

    /** 在候选中找默认项：始发站或终点站任一与给定端点确切相等；无则取首项。 */
    private static int findDefaultIndex(List<BusLineItem> items, String s, String e) {
        for (int i = 0; i < items.size(); i++) {
            String cs = normalizeParen(items.get(i).getOriginatingStation());
            String ce = normalizeParen(items.get(i).getTerminalStation());
            if ((s != null && s.equals(cs)) || (e != null && e.equals(ce))) return i;
        }
        return 0;
    }

    /** 取单选组中选中的候选下标（取 RadioButton 的 tag）。 */
    private static int radioSelected(RadioGroup group) {
        int id = group.getCheckedRadioButtonId();
        if (id == -1) return -1;
        View v = group.findViewById(id);
        if (v != null && v.getTag() instanceof Integer) return (Integer) v.getTag();
        return -1;
    }

    /** dp 转 px，用于对话框内边距。 */
    private int dp(int dp) {
        return (int) (dp * getResources().getDisplayMetrics().density + 0.5f);
    }

    private static String endpointName(BusApiClient.BusLineDirection dir, boolean start) {
        if (dir.stationList == null || dir.stationList.isEmpty()) return null;
        int idx = start ? 0 : dir.stationList.size() - 1;
        return normalizeParen(dir.stationList.get(idx).stationName);
    }

    /** 统一括号宽度：半角 () 转全角 （），保留括号内消歧文字，用于对齐高德与诸暨官方站名 */
    private static String normalizeParen(String name) {
        if (name == null) return null;
        return name.replace('(', '（').replace(')', '）').trim();
    }

    /** 去掉站名中的括号消歧片段（全角/半角），仅作为最终兜底匹配 */
    private static String stripParen(String name) {
        if (name == null) return null;
        String n = name.replaceAll("\\s*[（(][^（）()]*[)）]\\s*", "").trim();
        return n.isEmpty() ? name : n;
    }

    private static String safeStationName(BusStationItem st) {
        return st != null ? st.getBusStationName() : null;
    }

    /** 对匹配到的 lineId 逐个用 all 取详情，把 站名->坐标 写入 outMap（主路径数据来源）；
     * 同时写入两路兜底 map：括号宽度归一化名（parenNormCoordMap）、去括号名（stripCoordMap）。 */
    private void fetchMatchedDirectionDetails(List<String> lineIds, String city,
                                              Map<String, LatLonPoint> outMap,
                                              Map<String, LatLonPoint> parenNormCoordMap,
                                              Map<String, LatLonPoint> stripCoordMap,
                                              Runnable onDone) {
        if (lineIds == null || lineIds.isEmpty()) {
            onDone.run();
            return;
        }
        final AtomicInteger pending = new AtomicInteger(lineIds.size());
        for (final String lid : lineIds) {
            BusLineQuery dq = new BusLineQuery(lid, BusLineQuery.SearchType.BY_LINE_ID, city);
            dq.setPageSize(20);
            dq.setPageNumber(1);
            dq.setExtensions("all");
            final BusLineSearch ds;
            try {
                ds = new BusLineSearch(this, dq);
            } catch (AMapException e) {
                Log.e(TAG, "高德坐标覆盖[详情] 构造搜索失败 lineId=" + lid, e);
                if (pending.decrementAndGet() == 0) onDone.run();
                continue;
            }
            ds.setOnBusLineSearchListener((dres, drCode) -> {
                if (drCode == 1000 && dres != null && dres.getBusLines() != null
                        && !dres.getBusLines().isEmpty()) {
                    BusLineItem d = dres.getBusLines().get(0);
                    List<BusStationItem> sts = d.getBusStations();
                    int got = 0;
                    if (sts != null) {
                        for (BusStationItem st : sts) {
                            LatLonPoint p = st.getLatLonPoint();
                            String sname = st.getBusStationName();
                            if (sname != null && p != null) {
                                outMap.put(sname, p);
                                got++;
                                String pn = normalizeParen(sname);
                                if (pn != null && !pn.equals(sname)) {
                                    parenNormCoordMap.putIfAbsent(pn, p);
                                }
                                String sn = stripParen(sname);
                                if (sn != null && !sn.equals(sname)) {
                                    stripCoordMap.putIfAbsent(sn, p);
                                }
                            }
                        }
                    }
                    Log.i(TAG, "高德坐标覆盖[详情] lineId=" + lid
                            + " 站点数=" + (sts == null ? 0 : sts.size()) + " 入库坐标=" + got);
                } else {
                    Log.w(TAG, "高德坐标覆盖[详情] lineId=" + lid + " 失败 rCode=" + drCode);
                }
                if (pending.decrementAndGet() == 0) onDone.run();
            });
            ds.searchBusLineAsyn();
        }
    }

    /**
     * 解析单个方向所有站点的高德坐标，匹配优先级：
     * ① 精确名；② 统一括号宽度（全角<->半角，保留消歧文字）；③ 去括号（仅当本方向内无同名碰撞）。
     * 仍匹配不上的站点保持原接口坐标（不反查），并打印未匹配站名。
     */
    private void resolveDirectionCoords(BusApiClient.BusLineDirection d, int dirIndex,
                                        Map<String, LatLonPoint> directCoordMap,
                                        Map<String, LatLonPoint> parenNormCoordMap,
                                        Map<String, LatLonPoint> stripCoordMap,
                                        AtomicInteger dirPending) {
        if (d.stationList == null || d.stationList.isEmpty()) {
            amapCoordCache.put(dirIndex, new ArrayList<>());
            if (dirPending.decrementAndGet() == 0) onAllDirectionsResolved();
            return;
        }
        final int n = d.stationList.size();
        final List<LatLonPoint> points = new ArrayList<>(Collections.nCopies(n, (LatLonPoint) null));
        int directHit = 0, parenHit = 0, stripHit = 0, unmatchedCount = 0;
        List<String> unmatchedNames = new ArrayList<>();
        // 归一化匹配开关：false=仅精确名匹配；true=启用括号/去括号兜底（默认开，用于对齐高德半角括号与省后缀写法）
        final boolean normalizeEnabled = true;
        for (int i = 0; i < n; i++) {
            final String name = d.stationList.get(i).stationName;
            if (name == null || name.isEmpty()) continue;
            LatLonPoint p = directCoordMap.get(name);
            if (p != null) {
                points.set(i, p);
                directHit++;
                continue;
            }
            // 归一化兜底：括号宽度归一化（全角↔半角）+ 去括号（覆盖高德本身无括号的情形）
            if (normalizeEnabled) {
                // 第1层：括号宽度归一化（保留消歧文字，如 千禧路(大侣西路口)）
                String pn = normalizeParen(name);
                p = (pn != null) ? parenNormCoordMap.get(pn) : null;
                if (p != null) {
                    points.set(i, p);
                    parenHit++;
                    continue;
                }
                // 第2层：去括号（仅当本方向内无同名碰撞，避免 南/北、不同路口 被合成一点）；
                // 同时覆盖两种情形：① 高德本身带括号（查 stripCoordMap）；② 高德无括号、官方有括号
                //    （如 大东南（千禧路）↔高德 大东南，查 directCoordMap 原始名）。
                String sn = stripParen(name);
                if (sn != null && !sn.equals(name)) {
                    p = stripCoordMap.get(sn);
                    if (p == null) p = directCoordMap.get(sn);
                    if (p != null) {
                        boolean collide = false;
                        for (int j = 0; j < n; j++) {
                            if (j == i) continue;
                            String o = d.stationList.get(j).stationName;
                            if (o != null && sn.equals(stripParen(o))) {
                                collide = true;
                                break;
                            }
                        }
                        if (!collide) {
                            points.set(i, p);
                            stripHit++;
                            continue;
                        }
                    }
                }
            }
            unmatchedCount++;
            unmatchedNames.add(name);
        }
        int coveredDir = directHit + parenHit + stripHit;
        Log.d(TAG, "高德坐标覆盖[方向 " + dirIndex + "] 覆盖 " + coveredDir + "/" + n
                + " 站（精确 " + directHit + " 括号 " + parenHit + " 去括号 " + stripHit
                + " 未匹配 " + unmatchedCount + "）");
        if (unmatchedCount > 0) {
            // 打印未匹配的官方站名，以及高德返回的原始站名（用于核对搜索结果是否选对了线路）
            Log.d(TAG, "高德坐标覆盖[方向 " + dirIndex + "] 未匹配官方站名: " + unmatchedNames);
            Log.d(TAG, "高德坐标覆盖[方向 " + dirIndex + "] 高德原始站名(" + directCoordMap.size()
                    + "): " + new ArrayList<>(directCoordMap.keySet()));
        }
        amapCoordCache.put(dirIndex, points);
        if (dirPending.decrementAndGet() == 0) onAllDirectionsResolved();
    }

    /** 两个方向都解析完成后：标记启用，立即应用当前方向 */
    private void onAllDirectionsResolved() {
        amapCoordEnabled = true;
        final int applied = applyCurrentAmapCoordInternal();
        int covered = 0, total = 0;
        for (List<LatLonPoint> ps : amapCoordCache.values()) {
            total += ps.size();
            for (LatLonPoint p : ps) if (p != null) covered++;
        }
        Log.d(TAG, "高德坐标双向缓存完成：覆盖 " + covered + "/" + total
                + " 站，当前方向应用 " + applied + " 站");
        List<LatLonPoint> curPts = amapCoordCache.get(currentDirection);
        int curTotal = (curPts == null) ? 0 : curPts.size();
        int curKeep = curTotal - applied;
        String tip = "已应用高德坐标（本方向覆盖 " + applied + "/" + curTotal + " 站"
                + (curKeep > 0 ? "，" + curKeep + " 站保持原坐标" : "") + "）";
        runOnUiThread(() -> Toast.makeText(BusLineDetailActivity.this, tip, Toast.LENGTH_SHORT).show());
    }


    /** 把当前方向的缓存坐标套用到 realTimeManager（切换方向时调用，无需重新查询） */
    private int applyCurrentAmapCoordInternal() {
        if (!amapCoordEnabled) return 0;
        List<LatLonPoint> pts = amapCoordCache.get(currentDirection);
        if (pts == null || realTimeManager == null) return 0;
        int applied = realTimeManager.applyAmapCoordOverride(pts);
        redrawCurrentLine();
        refreshStationMarkers();
        if (moreFragment != null) moreFragment.setAmapCoordActive(true);
        return applied;
    }

    /**
     * 在地图上叠加显示站点位置用于对比：
     * 红色=官方原始坐标；覆盖点配色区分来源——
     * 高德=深蓝「（高德）」+ 橙色偏移连线，暨阳行=天蓝「（暨阳行）」+ 品红偏移连线（互斥，同一时间只有一种叠加）。
     * 仅当 stationMarkerEnabled（站点坐标标记开关）开启时才绘制，否则清除。
     */
    private void refreshStationMarkers() {
        if (navigationMainFragment == null || realTimeManager == null) return;
        if (!stationMarkerEnabled) {
            // 站点坐标标记开关关闭：清除地图上的站点对比 marker
            navigationMainFragment.drawStationMarkers(null, null, null);
            return;
        }
        BusApiClient.BusLineDirection dir = getCurrentLineDirection();
        if (dir == null || dir.stationList == null) return;

        List<LatLonPoint> officialPts = officialCoordSnapshot.get(currentDirection);
        if (officialPts == null && realTimeManager != null) {
            officialPts = realTimeManager.getOfficialStationCoords(); // 兜底
        }
        if (officialPts == null) officialPts = new ArrayList<>();
        int n = Math.min(officialPts.size(), dir.stationList.size());

        List<com.amap.api.maps.model.LatLng> officialLatLng = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            LatLonPoint p = officialPts.get(i);
            officialLatLng.add(p != null
                    ? new com.amap.api.maps.model.LatLng(p.getLatitude(), p.getLongitude()) : null);
            names.add(dir.stationList.get(i).stationName);
        }

        List<com.amap.api.maps.model.LatLng> amapLatLng = null;
        // 蓝点=覆盖坐标；暨阳行/高德覆盖互斥，按当前生效来源取缓存
        List<LatLonPoint> overridePts = jyxCoordEnabled
                ? jyxCoordCache.get(currentDirection)
                : (amapCoordEnabled ? amapCoordCache.get(currentDirection) : null);
        if (overridePts != null) {
            amapLatLng = new ArrayList<>();
            for (LatLonPoint p : overridePts) {
                amapLatLng.add(p != null
                        ? new com.amap.api.maps.model.LatLng(p.getLatitude(), p.getLongitude()) : null);
            }
        }
        // 覆盖点来源标志：暨阳行/高德互斥，按当前生效来源传给地图层（决定配色与标题）
        navigationMainFragment.drawStationMarkers(officialLatLng, names, amapLatLng, jyxCoordEnabled);
    }

    // ==================== 暨阳行（ibuscloud）坐标来源切换实现 ====================

    /** 归一化站名：统一括号为半角、去空格（端点匹配/站名匹配共用） */
    private static String normNameForJyx(String s) {
        if (s == null) return "";
        return s.replace("（", "(").replace("）", ")").replace(" ", "").trim();
    }

    /** 去掉括号及其内容（站名三级匹配的二次兜底） */
    private static String stripParensForJyx(String s) {
        String n = normNameForJyx(s);
        int i = n.indexOf('(');
        return i >= 0 ? n.substring(0, i) : n;
    }

    /** 静默关闭暨阳行覆盖并恢复官方坐标（不弹提示，供切换到高德覆盖前调用） */
    private void revertJyxCoordSilently() {
        if (!jyxCoordEnabled) return;
        if (realTimeManager != null) realTimeManager.revertAmapCoordOverride();
        jyxCoordEnabled = false;
        jyxCoordCache.clear();
        if (moreFragment != null) moreFragment.setJyxCoordActive(false);
    }

    /** 暨阳行坐标来源按钮：已启用则恢复诸暨官方，未启用则拉取暨阳行数据并按方向匹配缓存 */
    public void toggleJyxCoordSource() {
        if (fromAmap) {
            Toast.makeText(this, "仅诸暨官方接口线路支持暨阳行坐标", Toast.LENGTH_SHORT).show();
            return;
        }
        if (realTimeManager == null) {
            Toast.makeText(this, "尚未加载线路，无法切换坐标源", Toast.LENGTH_SHORT).show();
            return;
        }
        if (jyxCoordEnabled) {
            realTimeManager.revertAmapCoordOverride();
            jyxCoordEnabled = false;
            jyxCoordCache.clear();
            redrawCurrentLine();
            refreshStationMarkers();
            if (moreFragment != null) moreFragment.setJyxCoordActive(false);
            Toast.makeText(this, "已恢复诸暨官方坐标", Toast.LENGTH_SHORT).show();
            return;
        }
        enableJyxCoord();
    }

    /** 启用暨阳行坐标：拉取线路概要 -> 两个方向详情 -> 站名对齐 -> 应用当前方向 */
    private void enableJyxCoord() {
        if (cachedResponse == null || cachedResponse.data == null) {
            Toast.makeText(this, "线路数据未加载", Toast.LENGTH_SHORT).show();
            return;
        }
        // 地域门禁：暨阳行平台仅覆盖诸暨（按钮入口已按区域隐藏，这里二次校验）
        BusRegion region = new RegionManager(this).getSelectedRegion();
        if (region == null || region.adCode == null || !region.adCode.startsWith("330681")) {
            Toast.makeText(this, "暨阳行坐标仅诸暨可用", Toast.LENGTH_SHORT).show();
            return;
        }
        // 高德覆盖与暨阳行覆盖共用官方坐标备份通道：启用暨阳行前先关闭高德覆盖
        if (amapCoordEnabled) {
            if (realTimeManager != null) realTimeManager.revertAmapCoordOverride();
            amapCoordEnabled = false;
            amapCoordCache.clear();
            if (moreFragment != null) moreFragment.setAmapCoordActive(false);
        }
        final String rawLineName = cachedResponse.data.lineName;
        // 查询名候选依次尝试：完整线路名（"28路"）→ 去掉"路"（"28"）→ 纯数字，
        // 首个能查到概要的候选生效（实测 "28路" 与 "28" 均可，兼容不同线路命名）
        final List<String> candidates = new ArrayList<>();
        String raw = rawLineName == null ? "" : rawLineName.trim();
        if (!raw.isEmpty()) candidates.add(raw);
        String stripped = raw.endsWith("路") ? raw.substring(0, raw.length() - 1) : raw;
        if (!stripped.isEmpty() && !candidates.contains(stripped)) candidates.add(stripped);
        String digits = stripped.replaceAll("[^0-9]", "");
        if (!digits.isEmpty() && !candidates.contains(digits)) candidates.add(digits);
        if (candidates.isEmpty()) {
            Toast.makeText(this, "线路名无法转换为暨阳行查询名", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "正在获取暨阳行坐标…", Toast.LENGTH_SHORT).show();
        Log.i(TAG, "暨阳行坐标覆盖开始：lineName=" + rawLineName + " 候选=" + candidates);
        final IBusCloudApiClient client = new IBusCloudApiClient();
        tryCandidatesSequentially(client, candidates, 0);
    }

    /** 依次尝试线路名候选（"28路"→"28"）；首个查到概要的候选进入方向拉取 */
    private void tryCandidatesSequentially(final IBusCloudApiClient client,
                                           final List<String> candidates, final int idx) {
        if (idx >= candidates.size()) {
            runOnUiThread(() -> Toast.makeText(BusLineDetailActivity.this,
                    "暨阳行平台未找到该线路", Toast.LENGTH_SHORT).show());
            return;
        }
        client.findRoutesByName(candidates.get(idx),
                new IBusCloudApiClient.ApiCallback<List<IBusCloudApiClient.RouteBrief>>() {
                    @Override
                    public void onSuccess(List<IBusCloudApiClient.RouteBrief> routes) {
                        if (routes == null || routes.isEmpty()) {
                            tryCandidatesSequentially(client, candidates, idx + 1);
                            return;
                        }
                        fetchAndApplyJyxCoords(client, routes);
                    }

                    @Override
                    public void onError(String message) {
                        runOnUiThread(() -> Toast.makeText(BusLineDetailActivity.this,
                                "获取暨阳行坐标失败：" + message, Toast.LENGTH_SHORT).show());
                    }
                });
    }

    /**
     * 概要到手后：把 ibuscloud direction(4/5) 与官方 up/down 按起终点重合度贪心配对，
     * 逐方向拉取详情站点坐标，全部完成后按站名对齐官方站点序并应用。
     */
    private void fetchAndApplyJyxCoords(final IBusCloudApiClient client,
                                        final List<IBusCloudApiClient.RouteBrief> routes) {
        final BusApiClient.BusLineDetailData data = cachedResponse.data;
        final Map<Integer, IBusCloudApiClient.RouteBrief> briefByDir = new HashMap<>();
        final List<IBusCloudApiClient.RouteBrief> pool = new ArrayList<>(routes);
        for (int officialDir = 1; officialDir <= 2; officialDir++) {
            BusApiClient.BusLineDirection od = (officialDir == 1) ? data.up : data.down;
            if (od == null) continue;
            IBusCloudApiClient.RouteBrief best = null;
            int bestScore = -1;
            for (IBusCloudApiClient.RouteBrief b : pool) {
                int score = 0;
                if (normNameForJyx(b.origin).equals(normNameForJyx(od.startStation))) score++;
                if (normNameForJyx(b.terminal).equals(normNameForJyx(od.endStation))) score++;
                if (score > bestScore) {
                    bestScore = score;
                    best = b;
                }
            }
            if (best != null) {
                briefByDir.put(officialDir, best);
                pool.remove(best);
            }
        }
        if (briefByDir.isEmpty()) {
            runOnUiThread(() -> Toast.makeText(BusLineDetailActivity.this,
                    "暨阳行线路方向无法与官方上下行匹配", Toast.LENGTH_SHORT).show());
            return;
        }
        final AtomicInteger pending = new AtomicInteger(briefByDir.size());
        final Map<Integer, IBusCloudApiClient.RouteStops> stopsByDir = new HashMap<>();
        for (final Map.Entry<Integer, IBusCloudApiClient.RouteBrief> e : briefByDir.entrySet()) {
            client.getRouteStops(e.getValue().routeNo, e.getValue().direction,
                    new IBusCloudApiClient.ApiCallback<IBusCloudApiClient.RouteStops>() {
                        @Override
                        public void onSuccess(IBusCloudApiClient.RouteStops result) {
                            stopsByDir.put(e.getKey(), result);
                            if (pending.decrementAndGet() == 0) {
                                buildAndApplyJyxCoords(data, briefByDir, stopsByDir);
                            }
                        }

                        @Override
                        public void onError(String message) {
                            Log.e(TAG, "暨阳行坐标覆盖[方向" + e.getValue().direction + "] 拉取失败：" + message);
                            if (pending.decrementAndGet() == 0) {
                                buildAndApplyJyxCoords(data, briefByDir, stopsByDir);
                            }
                        }
                    });
        }
    }

    /** 两个方向都取完后：按站名把暨阳行坐标对齐到官方站点序，缓存并应用当前方向 */
    private void buildAndApplyJyxCoords(BusApiClient.BusLineDetailData data,
                                        Map<Integer, IBusCloudApiClient.RouteBrief> briefByDir,
                                        Map<Integer, IBusCloudApiClient.RouteStops> stopsByDir) {
        jyxCoordCache.clear();
        int covered = 0, total = 0;
        for (Map.Entry<Integer, IBusCloudApiClient.RouteBrief> e : briefByDir.entrySet()) {
            BusApiClient.BusLineDirection od = (e.getKey() == 1) ? data.up : data.down;
            IBusCloudApiClient.RouteStops stops = stopsByDir.get(e.getKey());
            if (od == null || od.stationList == null || stops == null || stops.stops.isEmpty()) continue;
            List<LatLonPoint> pts = alignJyxStopsToOfficial(od.stationList, stops.stops);
            jyxCoordCache.put(e.getKey(), pts);
            total += pts.size();
            for (LatLonPoint p : pts) if (p != null) covered++;
        }
        if (jyxCoordCache.isEmpty()) {
            runOnUiThread(() -> Toast.makeText(BusLineDetailActivity.this,
                    "暨阳行站点数据为空，未应用坐标", Toast.LENGTH_SHORT).show());
            return;
        }
        jyxCoordEnabled = true;
        List<LatLonPoint> curPts = jyxCoordCache.get(currentDirection);
        int applied = 0;
        if (curPts != null && realTimeManager != null) {
            applied = realTimeManager.applyJyxCoordOverride(curPts);
            redrawCurrentLine();
            refreshStationMarkers();
        }
        if (moreFragment != null) moreFragment.setJyxCoordActive(true);
        Log.d(TAG, "暨阳行坐标双向缓存完成：覆盖 " + covered + "/" + total
                + " 站，当前方向应用 " + applied + " 站");
        final int curTotal = (curPts == null) ? 0 : curPts.size();
        final int curKeep = curTotal - applied;
        final int fApplied = applied;
        runOnUiThread(() -> Toast.makeText(BusLineDetailActivity.this,
                "已应用暨阳行坐标（本方向覆盖 " + fApplied + "/" + curTotal + " 站"
                        + (curKeep > 0 ? "，" + curKeep + " 站保持原坐标" : "") + "）",
                Toast.LENGTH_SHORT).show());
    }

    /**
     * 按站名把暨阳行站点坐标对齐到官方 stationList 顺序（三级匹配，与高德覆盖同思路）：
     * ① 原始名精确；② 归一化名（统一括号宽度/去空格）；③ 去括号（仅当本方向无同名碰撞）。
     * 匹配不上的站输出 null（保持原接口坐标），输出顺序与 officialList 一致。
     */
    private static List<LatLonPoint> alignJyxStopsToOfficial(List<BusApiClient.BusLineStation> officialList,
                                                             List<IBusCloudApiClient.RouteStop> jyxStops) {
        Map<String, IBusCloudApiClient.RouteStop> exactMap = new HashMap<>();
        Map<String, IBusCloudApiClient.RouteStop> normMap = new HashMap<>();
        Map<String, IBusCloudApiClient.RouteStop> stripMap = new HashMap<>();
        Map<String, Integer> stripCount = new HashMap<>();
        for (IBusCloudApiClient.RouteStop st : jyxStops) {
            if (st == null || st.stopName == null) continue;
            exactMap.putIfAbsent(st.stopName, st);
            normMap.putIfAbsent(normNameForJyx(st.stopName), st);
            String sp = stripParensForJyx(st.stopName);
            if (!sp.isEmpty()) {
                stripCount.merge(sp, 1, Integer::sum);
                stripMap.putIfAbsent(sp, st);
            }
        }
        List<LatLonPoint> out = new ArrayList<>(Collections.nCopies(officialList.size(), (LatLonPoint) null));
        int directHit = 0, normHit = 0, stripHit = 0;
        List<String> unmatched = new ArrayList<>();
        for (int i = 0; i < officialList.size(); i++) {
            String name = officialList.get(i).stationName;
            if (name == null || name.isEmpty()) continue;
            IBusCloudApiClient.RouteStop hit = exactMap.get(name);
            if (hit != null) {
                directHit++;
            } else {
                hit = normMap.get(normNameForJyx(name));
                if (hit != null) {
                    normHit++;
                } else {
                    String sp = stripParensForJyx(name);
                    if (!sp.isEmpty() && stripCount.getOrDefault(sp, 0) == 1) {
                        hit = stripMap.get(sp);
                        if (hit != null) stripHit++;
                    }
                }
            }
            if (hit != null) {
                out.set(i, new LatLonPoint(hit.lat, hit.lng));
            } else {
                unmatched.add(name);
            }
        }
        Log.i(TAG, "暨阳行坐标覆盖[匹配] 直接命中=" + directHit
                + "，归一化命中=" + normHit + "，去括号命中=" + stripHit
                + "，未匹配=" + unmatched.size()
                + (unmatched.isEmpty() ? "" : "：" + unmatched));
        return out;
    }

    private static final double STATION_PROXIMITY_THRESHOLD_METERS = 50.0;
    // ⭐ 高德/GPS 专属：GPS 在线路沿线但未进入任一站点半径时，站点列表仍显示车标（贴最近站点），
    //    保证整段行程车标可见（与车机一致）；离站/进站逻辑优先级更高。仅当到最近站直线/沿线距离小于此阈值才显示。
    private static final double ON_ROUTE_DISPLAY_THRESHOLD_M = 300.0;
    // 距离比"进站后的最小距离"增大多少米，才算"车辆已越过最近点、开始驶离站点"。
    // 用"最小距离 + 余量"而不是"上一帧 < 当前帧"，是为了抗 GPS 抖动造成的单帧回跳。
    private static final double EXIT_MOVING_AWAY_METERS = 5.0;

    private double lastLocationLat = 0;
    private double lastLocationLon = 0;
    private long lastLocationTimeForSpeed = 0;
    private int locationUpdateCount = 0;

    private static final long SPEED_TIMEOUT_MS = 2000;
    private static final int SPEED_WINDOW_SIZE = 3;
    private static final float MAX_VALID_SPEED_KMH = 120.0f;
    private static final float MIN_VALID_SPEED_KMH = 0.5f;
    // 预计到达时间的最低有效速度：低于该速度时"预计"改为显示距离。
    // 用 0.5km/h 这种极低门槛时，车辆刚起步/近乎停车会算出"30分钟"之类的离谱预计时间。
    private static final float ETA_MIN_SPEED_KMH = 3.0f;
    private final ArrayList<Float> speedWindow = new ArrayList<>();
    private float currentSmoothedSpeedKmh = 0f;
    private Handler speedTimeoutHandler = new Handler();
    private Runnable speedTimeoutRunnable;
    // 保护 calculateRealTimeSpeed 涉及的字段：后台 HandlerThread 与主线程并发读写
    private final Object speedLock = new Object();
    /** 消息图标 */
    private LinearLayout navIconMessage;
    public enum DistanceMode {
        ALONG_ROUTE("沿线距离"),
        STRAIGHT_LINE("直线距离");

        private final String displayName;
        DistanceMode(String displayName) {
            this.displayName = displayName;
        }
        public String getDisplayName() {
            return displayName;
        }
    }
    // 报站判定用的距离口径：默认"沿线距离"（车辆沿线路实际要走的里程）。
    // GPS 计算跑在后台 HandlerThread、滑块/点击在主线程改，故加 volatile 保证可见性
    private volatile DistanceMode currentDistanceMode = DistanceMode.ALONG_ROUTE;

    public enum CoordConvertMode {
        WGS_TO_GCJ("WGS→GCJ-02"),
        GCJ_TO_WGS("GCJ-02→WGS"),
        NO_CONVERT("不转换");

        private final String displayName;
        CoordConvertMode(String displayName) {
            this.displayName = displayName;
        }
        public String getDisplayName() {
            return displayName;
        }
    }
    // 高德定位SDK返回GCJ-02坐标，无需转换
    private CoordConvertMode currentCoordConvertMode = CoordConvertMode.NO_CONVERT;

    private static final int TIPS_INTERVAL = 3000;
    private static final String[] TIPS_TEXT_BASE = {"文明排队   上下有序", "严禁携带危险物品上车"};
    private static final String[] TIPS_EN_TEXT_BASE = {"Queue in order Board in turn", "Dangerous items strictly prohibited"};
    private static final int[] TIPS_COLOR_BASE = {0xFFFFFF00, 0xFF00FFFF};
    private static final int TIPS_COLOR_PURPLE = 0xFFAA00FF;
    // GPS 模式报站文案：中英双语"扫码评价"提示
    private static final String QR_HINT_CN = "        欢迎扫车内二维码对本次乘车服务进行评价。";
    private static final String QR_HINT_EN = "    Scan the QR code on board to rate your ride. Thank you!";
    private String[] currentTipsText = TIPS_TEXT_BASE;
    private String[] currentTipsEnText = TIPS_EN_TEXT_BASE;
    private int[] currentTipsColor = TIPS_COLOR_BASE;
    private Handler tipsHandler = new Handler();
    private int tipsAnimationIndex = 0;


    /** 当前是否显示喊话页 */
    private boolean isShowingSpeak = false;
    /** 当前是否显示更多应用页 */
    private boolean isShowingMore = false;

    /** 喊话图标 */
    private android.widget.ImageView navIconSpeakImg;
    private android.widget.TextView navIconSpeakText;

    /** 更多应用图标 */
    private android.widget.ImageView navIconMoreImg;
    private final Runnable tipsRunnable = new Runnable() {
        @Override
        public void run() {
            tipsAnimationIndex = (tipsAnimationIndex + 1) % currentTipsText.length;
            tips.setText(currentTipsText[tipsAnimationIndex]);
            tips.setTextColor(currentTipsColor[tipsAnimationIndex]);
            if (enTips != null) {
                enTips.setText(currentTipsEnText[tipsAnimationIndex]);
                enTips.setTextColor(currentTipsColor[tipsAnimationIndex]);
            }
            tipsHandler.postDelayed(this, TIPS_INTERVAL);
        }
    };

    private void startTipsAnimation() {
        tipsHandler.removeCallbacksAndMessages(null);
        tipsAnimationIndex = 0;
        tips.setText(currentTipsText[0]);
        tips.setTextColor(currentTipsColor[0]);
        if (enTips != null) {
            enTips.setText(currentTipsEnText[0]);
            enTips.setTextColor(currentTipsColor[0]);
        }
        tipsHandler.postDelayed(tipsRunnable, TIPS_INTERVAL);
    }

    private String formatDistance(double distance) {
        if (distance >= 1000) {
            return String.format(Locale.CHINA, "%.1fkm", distance / 1000);
        } else {
            return String.format(Locale.CHINA, "%.0fm", distance);
        }
    }

    private void showAnnounceModeDialog() {
        String[] modes = {"网络模式", "GPS模式"};
        int selectedIndex = currentAnnounceMode == AnnounceMode.NETWORK ? 0 : 1;
        new AlertDialog.Builder(this)
                .setTitle("选择报站模式")
                .setSingleChoiceItems(modes, selectedIndex, (dialog, which) -> {
                    AnnounceMode newMode = (which == 0) ? AnnounceMode.NETWORK : AnnounceMode.GPS;
                    if (newMode != currentAnnounceMode) {
                        currentAnnounceMode = newMode;
                        updateAnnounceModeState();
                    }
                    dialog.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showCoordConvertModeDialog() {
        String[] modes = {
                CoordConvertMode.WGS_TO_GCJ.getDisplayName(),
                CoordConvertMode.GCJ_TO_WGS.getDisplayName(),
                CoordConvertMode.NO_CONVERT.getDisplayName()
        };
        int selectedIndex;
        switch (currentCoordConvertMode) {
            case GCJ_TO_WGS:
                selectedIndex = 1;
                break;
            case NO_CONVERT:
                selectedIndex = 2;
                break;
            default:
                selectedIndex = 0;
        }
        new AlertDialog.Builder(this)
                .setTitle("选择坐标转换模式")
                .setSingleChoiceItems(modes, selectedIndex, (dialog, which) -> {
                    CoordConvertMode newMode;
                    switch (which) {
                        case 1:
                            newMode = CoordConvertMode.GCJ_TO_WGS;
                            break;
                        case 2:
                            newMode = CoordConvertMode.NO_CONVERT;
                            break;
                        default:
                            newMode = CoordConvertMode.WGS_TO_GCJ;
                    }
                    if (newMode != currentCoordConvertMode) {
                        currentCoordConvertMode = newMode;
                        updateCoordConvertModeState();
                    }
                    dialog.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void updateCoordConvertModeState() {
        Log.d(TAG, "坐标转换模式已切换为: " + currentCoordConvertMode.getDisplayName());
        updateCoordConvertModeDisplay();
    }

    private void updateCoordConvertModeDisplay() {
        Log.d(TAG, "坐标转换模式显示: " + currentCoordConvertMode.getDisplayName());
    }

    private void updateAnnounceModeState() {
        if (currentAnnounceMode == AnnounceMode.GPS) {
            Log.d(TAG, "updateAnnounceModeState: GPS 分支, hasPermission="
                    + PermissionUtils.hasLocationPermission(this));
            if (!PermissionUtils.hasLocationPermission(this)) {
                PermissionUtils.requestLocationPermission(this, new PermissionUtils.PermissionCallback() {
                    @Override
                    public void onPermissionGranted() {
                        updateAnnounceModeState();
                    }

                    @Override
                    public void onPermissionDenied() {
                        Log.d(TAG, "updateAnnounceModeState: 权限被拒 -> 切回 NETWORK");
                        currentAnnounceMode = AnnounceMode.NETWORK;
                        updateAnnounceModeDisplay();
                        Toast.makeText(BusLineDetailActivity.this, "没有位置权限，GPS模式不可用", Toast.LENGTH_SHORT).show();
                    }
                });
                return;
            }
            TTSUtils.getInstance(this).stopAll();
            lastVoiceStationOrder = -1;
            lastAnnouncedStationIndex = -1;
            isInsideStationRadius = false;
            lastInsideStationIndex = -1;
            insideStationMinDistance = Double.MAX_VALUE;
            hasLeftTerminalStation = false;
            gpsCurrentStationIndex = -1;
            committedStationIndex = -1;
            synchronized (speedLock) {
                lastLocationTimeForSpeed = 0;
                lastLocationLat = 0;
                lastLocationLon = 0;
                locationUpdateCount = 0;
                speedWindow.clear();
                currentSmoothedSpeedKmh = 0f;
            }
            stopSpeedTimeout();
            if (realTimeManager != null) {
                realTimeManager.stopTracking();
            }
            clearEtaItems();
            if (busLineView != null) {
                busLineView.resetAllStations();
                busLineView.setGpsMode(true);
            }
            GpsWarmingUp.startWarmingUp(this);
            GpsWarmingUp.addListener(gpsActivityListener);
            GpsWarmingUp.addSatelliteListener(satelliteCountListener);
            Location lastLocation = GpsWarmingUp.getLastKnownLocation();
            if (lastLocation != null) {
                // post 到 GPS 后台线程，避免重计算阻塞主线程
                final Location snapshot = lastLocation;
                GpsWarmingUp.postToGpsThread(() -> handleGpsLocation(snapshot));
            }
            checkGpsProviderStatus();
            startGpsTimeUpdate();
            // GPS 模式：停掉网络模式刷新倒计时
            stopNetworkRefreshCountdown();
            // GPS 模式：显示 SpeakFragment 中的 GPS 信息
            if (speakFragment != null) {
                speakFragment.setGpsVisible(true);
            }
            // ⭐ GPS 模式：开启地图罗盘模式（3D 贴地视角）
            if (navigationMainFragment != null) {
                navigationMainFragment.setGpsMode(true);
                // GPS 模式下清除目标站点位置
                if (navigationMainFragment.getNavigation() != null) {
                    navigationMainFragment.getNavigation().clearTargetStation();
                }
            }
        } else {
            GpsWarmingUp.removeListener(gpsActivityListener);
            GpsWarmingUp.removeSatelliteListener(satelliteCountListener);
            GpsWarmingUp.stopWarmingUp();
            lastAnnouncedStationIndex = -1;
            isInsideStationRadius = false;
            lastInsideStationIndex = -1;
            insideStationMinDistance = Double.MAX_VALUE;
            hasLeftTerminalStation = false;
            gpsCurrentStationIndex = -1;
            committedStationIndex = -1;
            // ⭐ 网络模式：关闭地图罗盘模式，保持自由视角
            if (navigationMainFragment != null) {
                navigationMainFragment.setGpsMode(false);
            }
            if (realTimeManager != null && !fromAmap) {
                realTimeManager.startTracking(getCurrentDirectionId(), this);
            }
            if (busLineView != null) {
                busLineView.setGpsMode(false);
            }
            stopGpsTimeUpdate();
            // ⭐ 网络模式：启动 10 秒刷新倒计时
            startNetworkRefreshCountdown();
            // GPS 模式：隐藏 SpeakFragment 中的 GPS 信息
            if (speakFragment != null) {
                speakFragment.setGpsVisible(false);
            }
        }
        updateAnnounceModeDisplay();
    }

    private void checkGpsProviderStatus() {
        LocationManager locationManager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        boolean isGpsEnabled = false;
        if (locationManager != null) {
            try {
                LocationProvider gpsProvider = locationManager.getProvider(LocationManager.GPS_PROVIDER);
                if (gpsProvider != null) {
                    List<String> enabledProviders = locationManager.getProviders(true);
                    for (String provider : enabledProviders) {
                        if (LocationManager.GPS_PROVIDER.equals(provider)) {
                            isGpsEnabled = true;
                            break;
                        }
                    }
                }
            } catch (Exception e) {
                Log.e("BusLineDetailActivity", "检查GPS状态失败", e);
            }
        }
        updateNetworkStatusIndicator(isGpsEnabled);
    }

    private void updateAnnounceModeDisplay() {
        Log.d(TAG, "updateAnnounceModeDisplay() currentAnnounceMode=" + currentAnnounceMode
                + " fromAmap=" + fromAmap);
        if (currentAnnounceMode == AnnounceMode.GPS) {
            // GPS 模式：模式文字标"GPS"（红色高亮），状态灯变绿
            // GPS 模式：显示卫星数（缓存值）
            int used = GpsWarmingUp.getSatelliteCount();
            int total = GpsWarmingUp.getTotalSatelliteCount();
            if (navigationMainFragment != null) {
                navigationMainFragment.setModeText("GPS " + String.format(Locale.getDefault(), "%02d", used)
                        + "/" + String.format(Locale.getDefault(), "%02d", total), 0xFFFF0000);
            }
            // GPS 模式默认认为信号正常（GPS 未启动时 updateNetworkStatusIndicator 会置灰）
            isGpsSignalNormal = true;
            updateNetworkStatusIndicator(true);
            if (navigationMainFragment != null) {
                navigationMainFragment.setGpsMode(true);
            }
        } else {
            // 网络模式：模式文字标"网络"（蓝色高亮），网络 状态灯变绿/灰
            if (navigationMainFragment != null) {
                navigationMainFragment.setModeText("网络", 0xFF00FFFF);
            }
            isGpsSignalNormal = false;
            updateNetworkStatusIndicator(false);
            if (navigationMainFragment != null) {
                navigationMainFragment.setGpsMode(false);
            }
        }
    }

    private void startGpsTimeUpdate() {
        // GPS 模式下 networkModeText 由 satelliteCountListener 实时驱动，不再需要每秒 tick
        stopGpsTimeUpdate();
    }

    private void stopGpsTimeUpdate() {
        if (gpsTimeRunnable != null) {
            gpsTimeHandler.removeCallbacks(gpsTimeRunnable);
            gpsTimeRunnable = null;
        }
    }

    private final LocationListener gpsActivityListener = new LocationListener() {
        @Override
        public void onLocationChanged(Location location) {
            handleGpsLocation(location);
        }

        @Override
        public void onStatusChanged(String provider, int status, Bundle extras) {}

        @Override
        public void onProviderEnabled(String provider) {}

        @Override
        public void onProviderDisabled(String provider) {}
    };

    private final GpsWarmingUp.SatelliteCountListener satelliteCountListener = (usedCount, totalCount) -> {
        runOnUiThread(() -> {
            // GPS 模式：显示卫星数
            if (currentAnnounceMode == AnnounceMode.GPS && navigationMainFragment != null) {
                navigationMainFragment.setModeText("GPS " + String.format(Locale.getDefault(), "%02d", usedCount)
                        + "/" + String.format(Locale.getDefault(), "%02d", totalCount), 0xFFFF0000);
            }
        });
    };

    private void handleGpsLocation(Location location) {
        // 此方法由 GpsWarmingUp 的后台 HandlerThread 调用，重计算全在后台跑，UI 写入统一在主线程。
        if (currentAnnounceMode != AnnounceMode.GPS) {
            return;
        }
        if (realTimeManager == null || realTimeManager.getStationList() == null) {
            return;
        }

        // 坐标转换（纯计算）
        currentGpsLat = location.getLatitude();
        currentGpsLon = location.getLongitude();
        double gcjLat = currentGpsLat;
        double gcjLon = currentGpsLon;

        switch (currentCoordConvertMode) {
            case WGS_TO_GCJ:
                io.sgr.geometry.Coordinate wgsCoord = new io.sgr.geometry.Coordinate(currentGpsLat, currentGpsLon);
                io.sgr.geometry.Coordinate gcjCoordFromWgs = GeometryUtils.wgs2gcj(wgsCoord);
                gcjLat = gcjCoordFromWgs.getLat();
                gcjLon = gcjCoordFromWgs.getLng();
                break;
            case GCJ_TO_WGS:
                io.sgr.geometry.Coordinate gcjCoordForWgs = new io.sgr.geometry.Coordinate(currentGpsLat, currentGpsLon);
                io.sgr.geometry.Coordinate wgsCoordFromGcj = GeometryUtils.gcj2wgs(gcjCoordForWgs);
                gcjLat = wgsCoordFromGcj.getLat();
                gcjLon = wgsCoordFromGcj.getLng();
                break;
            case NO_CONVERT:
            default:
                break;
        }

        // 速度计算（纯计算）
        float speedKmh = calculateRealTimeSpeed(location, gcjLat, gcjLon);

        // 更新高德地图位置（后台线程调用，AmapNavigationView 内部已使用 LocationSource 回调）
        if (navigationMainFragment != null) {
            float bearing = location.hasBearing() ? location.getBearing() : 0f;
            navigationMainFragment.updateMyLocation(gcjLat, gcjLon, bearing);
        }

        // 主线程：更新"信号正常"指示、速度显示、坐标
        final double finalGcjLat = gcjLat;
        final double finalGcjLon = gcjLon;
        final float finalSpeedKmh = speedKmh;
        runOnUiThread(() -> {
            if (currentAnnounceMode != AnnounceMode.GPS) {
                return;
            }
            isGpsSignalNormal = true;
            updateNetworkStatusIndicator(true);
            if (navigationMainFragment != null) {
                navigationMainFragment.updateSpeed(finalSpeedKmh);
            }
            // 坐标信息
            if (speakFragment != null) {
                String coordSystemLabel;
                switch (currentCoordConvertMode) {
                    case NO_CONVERT:
                        coordSystemLabel = "原始";
                        break;
                    case GCJ_TO_WGS:
                        coordSystemLabel = "WGS";
                        break;
                    default:
                        coordSystemLabel = "GCJ-02";
                }
                speakFragment.updateGpsLocation(finalGcjLat, finalGcjLon, coordSystemLabel);
            }
        });

        // 快照当前状态（后台线程读，主线程可能并发改，volatile 已保证可见性）
        final boolean wasInsideStation = isInsideStationRadius;
        final int snapshotLastAnnounced = lastAnnouncedStationIndex;
        final int snapshotLastInside = lastInsideStationIndex;
        final boolean snapshotHasLeftTerminal = hasLeftTerminalStation;
        final int snapshotGpsCurrent = gpsCurrentStationIndex;

        // 遍历所有站点（重计算）
        List<BusApiClient.BusLineStation> stations = realTimeManager.getStationList();
        nearestStationName = "";
        nearestStationDistance = -1;
        nearestStationDirectDistance = -1;
        int nearestStationIndex = -1;
        boolean isInsideRadius = false;
        boolean isBeyondExitRadius = false;
        int currentInsideStationIndex = -1;
        int leavingStationFinal = -1;
        boolean isLeavingTerminal = false;

        final float[] tmpResults = new float[1];
        double insideCandidateDistance = -1;
        for (int i = 0; i < stations.size(); i++) {
            BusApiClient.BusLineStation station = stations.get(i);
            double stationLat = station.poiOriginLat;
            double stationLon = station.poiOriginLon;
            if (stationLat == 0 && stationLon == 0) {
                continue;
            }

            // 先用直线距离做一次 cheap 过滤
            Location.distanceBetween(gcjLat, gcjLon, stationLat, stationLon, tmpResults);
            double straightDistance = tmpResults[0];
            double directDistance = straightDistance;
            double alongRouteDist = -1;
            double gpsToRouteDist = -1;
            double distance = straightDistance;

            boolean needAlongRoute = routePoints != null && !routePoints.isEmpty();
            // 剪枝条件：
            //   1) 直线距离 <= enterStationRadius（候选进站点）
            //   2) i 是上一帧 inside 的站点且直线距离 <= 2*exitStationRadius（候选离站点，放大以兜底"沿线近但直线远"）
            //   3) 直线距离 <= STATION_PROXIMITY_THRESHOLD_METERS 且需要 EAT 修正
            boolean isCandidate = straightDistance <= enterStationRadius
                    || (i == snapshotLastInside && straightDistance <= exitStationRadius * 2)
                    || straightDistance <= STATION_PROXIMITY_THRESHOLD_METERS;

            if (needAlongRoute && isCandidate) {
                io.sgr.geometry.utils.RouteGeometryUtils.RouteDistanceResult distResult =
                        io.sgr.geometry.utils.RouteGeometryUtils.calculateDistances(
                                gcjLat, gcjLon, stationLat, stationLon, routePoints);
                directDistance = distResult.directDistance;
                alongRouteDist = distResult.alongRouteDistance;
                gpsToRouteDist = distResult.gpsToRouteDistance;
                distance = alongRouteDist >= 0 ? alongRouteDist : directDistance;
            }

            double distanceForCompare;
            if (currentDistanceMode == DistanceMode.ALONG_ROUTE && needAlongRoute) {
                distanceForCompare = alongRouteDist >= 0 ? alongRouteDist : directDistance;
            } else {
                distanceForCompare = directDistance;
            }
            if (nearestStationDistance < 0 || distanceForCompare < nearestStationDistance) {
                nearestStationDistance = distanceForCompare;
                nearestStationName = station.stationName;
                nearestStationDirectDistance = directDistance;
                nearestStationIndex = i;
            }

            // ⭐ 出站判定：只针对"上一帧还在站内"的那个站点，且必须同时满足：
            //   ① 距离已由减小转为增大（车辆越过最近点、开始驶离该站）——用"进站后的最小距离 + 余量"判断，
            //      比"上一帧 < 当前帧"更抗 GPS 抖动；
            //   ② 距离超过【出站半径】。
            //    缺①时（例如进站80/出站40），车辆还在接近、距离落在 40~80 就已经满足②，
            //    于是刚报完进站立刻又报出站；加上①后，只有车辆驶过该站再往外走才会报出站。
            if (i == snapshotLastInside) {
                if (distanceForCompare < insideStationMinDistance) {
                    insideStationMinDistance = distanceForCompare;
                }
                boolean movingAway = distanceForCompare >= insideStationMinDistance + EXIT_MOVING_AWAY_METERS;
                if (movingAway && distanceForCompare > exitStationRadius) {
                    isBeyondExitRadius = true;
                    continue;
                }
            }

            // 进站判定：取【站内最近】的一站（不再一命中就 break）。
            // 一命中就 break 会带来两个问题：
            //   1) 前方紧挨着的下一站会被前一站遮住（两站间距小于进站半径时），永远进不了站 → 漏报；
            //   2) "最近站点/距离"只统计到 break 之前，显示的距离可能不是真正最近的那站。
            if (distanceForCompare <= enterStationRadius
                    && (insideCandidateDistance < 0 || distanceForCompare < insideCandidateDistance)) {
                insideCandidateDistance = distanceForCompare;
                isInsideRadius = true;
                currentInsideStationIndex = i;
            }
        }

        if (isBeyondExitRadius && snapshotLastInside != -1) {
            int leavingIndex = snapshotLastInside;
            int totalStations = stations.size();
            boolean isTerminalStation = leavingIndex >= totalStations - 1;

            if (isTerminalStation) {
                isLeavingTerminal = true;
            }

            leavingStationFinal = leavingIndex;
        } else if (isInsideRadius) {
            int totalStations = stations.size();
            boolean isTerminalStation = currentInsideStationIndex >= totalStations - 1;

            if (currentInsideStationIndex >= 0 && !isTerminalStation) {
                // 普通进站会重置 hasLeftTerminalStation
            }
        }

        // EAT 计算
        int eatRefIndex = currentInsideStationIndex >= 0 ? currentInsideStationIndex :
                (leavingStationFinal >= 0 ? leavingStationFinal : snapshotGpsCurrent);
        String eatText = calculateGpsEatText(stations, currentInsideStationIndex, leavingStationFinal, speedKmh, eatRefIndex);

        // 把后台计算的所有结果打成 final 快照
        final String resultNearestName = nearestStationName;
        final double resultNearestDistance = nearestStationDistance;
        final double resultNearestDirect = nearestStationDirectDistance;
        final int finalNearestStationIndex = nearestStationIndex;
        final String resultEatText = eatText;
        final boolean finalIsInsideRadius = isInsideRadius;
        final boolean finalIsBeyondExitRadius = isBeyondExitRadius;
        final int finalCurrentInsideStationIndex = currentInsideStationIndex;
        final int finalLeavingStationFinal = leavingStationFinal;
        final boolean finalIsLeavingTerminal = isLeavingTerminal;

        // 主线程：状态变量写、报站触发、View 更新
        runOnUiThread(() -> {
            if (currentAnnounceMode != AnnounceMode.GPS) {
                return;
            }
            int totalStations = stations.size();
            // ⭐ GPS 回跳抑制标记：当本帧"进站"是因坐标跳变回退到已离开的站点时置 true，
            //    用于跳过重复报站与 View 跳变（见下方 finalIsInsideRadius 分支及 View 更新）。
            boolean isBackwardJump = false;

            // ---- 状态变量更新 ----
            if (finalIsBeyondExitRadius && snapshotLastInside != -1) {
                int leavingIndex = snapshotLastInside;
                boolean isTerminalStation = leavingIndex >= totalStations - 1;
                boolean isStartStation = leavingIndex == 0;

                if (isTerminalStation) {
                    hasLeftTerminalStation = true;
                }
                isInsideStationRadius = false;
                lastInsideStationIndex = -1;
                insideStationMinDistance = Double.MAX_VALUE; // 已离站：重置最小距离，下一站重新统计
                gpsCurrentStationIndex = leavingIndex;
                // ⭐ 已离开该站，推进 committed，后续回跳到该站或之前站点均视为跳变噪声
                committedStationIndex = leavingIndex;

                if (isStartStation) {
                    lastAnnouncedStationIndex = leavingIndex;
                    // 诸暨：起点站发车途中播"欢迎词+下一站"（原格式，不在进站时播报）；
                    // 自定义：发车途中播"起点站途中格式"，其"在起点站格式"由进站分支负责播报。
                    if (AnnouncementFormatManager.getInstance(this).getMode() == AnnouncementFormatManager.Mode.CUSTOM) {
                        announceLeavingStation(stations.get(leavingIndex).stationName, leavingIndex, totalStations);
                    } else {
                        announceStation(stations.get(leavingIndex).stationName, leavingIndex, totalStations);
                    }
                    Log.d(TAG, "起点站离开触发报站: " + stations.get(leavingIndex).stationName);
                } else if (!isTerminalStation) {
                    announceLeavingStation(stations.get(leavingIndex).stationName, leavingIndex, totalStations);
                    Log.d(TAG, "已触发离站报站: " + stations.get(leavingIndex).stationName);
                } else {
                    Log.d(TAG, "已离开终点站，不报站: " + stations.get(leavingIndex).stationName);
                }
            } else if (finalIsInsideRadius) {
                boolean isTerminalStation = finalCurrentInsideStationIndex >= totalStations - 1;
                boolean isStartStation = finalCurrentInsideStationIndex == 0;
                // ⭐ GPS 回跳抑制：一旦已离开某站（committedStationIndex 推进到该站），
                //    回跳到该站或之前站点的"进站"事件视为 GPS 跳变噪声，直接忽略，避免重复报站。
                //    说明：仅"已离开该站之后"才会触发忽略；同一站内停留仍由 isInsideStationRadius 守卫，
                //    正常前向进站（索引 > committed）不受影响。代价：真实掉头/逆向行驶会被一并抑制。
                isBackwardJump = finalCurrentInsideStationIndex <= committedStationIndex;

                if (isBackwardJump) {
                    // 忽略 GPS 回跳/跳变：不报站、不更新进站状态，保持"途中"状态
                    Log.d(TAG, "忽略GPS回跳进站(跳变噪声): " + stations.get(finalCurrentInsideStationIndex).stationName
                            + " index=" + finalCurrentInsideStationIndex + " committed=" + committedStationIndex);
                } else if (isTerminalStation && snapshotHasLeftTerminal) {
                    // 已离开终点站后再次进入终点站：忽略
                } else if (isStartStation) {
                    // 自定义：起点站进站播"在起点站格式"；诸暨不在进站时播报（仅在发车途中播欢迎词+下一站）。
                    if (AnnouncementFormatManager.getInstance(this).getMode() == AnnouncementFormatManager.Mode.CUSTOM
                            && snapshotLastAnnounced != finalCurrentInsideStationIndex) {
                        lastAnnouncedStationIndex = finalCurrentInsideStationIndex;
                        announceStation(stations.get(finalCurrentInsideStationIndex).stationName, finalCurrentInsideStationIndex, totalStations);
                        Log.d(TAG, "起点站进站触发报站(在起点站格式): " + stations.get(finalCurrentInsideStationIndex).stationName);
                    } else {
                        Log.d(TAG, "起点站进站，诸暨模式不播报，等待离开起点站时再播: " + stations.get(finalCurrentInsideStationIndex).stationName);
                    }
                } else {
                    if (!isInsideStationRadius || snapshotLastAnnounced != finalCurrentInsideStationIndex) {
                        isInsideStationRadius = true;
                        lastAnnouncedStationIndex = finalCurrentInsideStationIndex;
                        announceStation(stations.get(finalCurrentInsideStationIndex).stationName, finalCurrentInsideStationIndex, totalStations);
                        Log.d(TAG, "已触发报站: " + stations.get(finalCurrentInsideStationIndex).stationName);
                    }
                }
                // 仅在有效进站（非回跳）时更新引用状态
                if (!isBackwardJump) {
                    if (finalCurrentInsideStationIndex >= 0 && !isTerminalStation) {
                        hasLeftTerminalStation = false;
                    }
                    if (finalCurrentInsideStationIndex >= 0) {
                        gpsCurrentStationIndex = finalCurrentInsideStationIndex;
                    }
                    if (!(isTerminalStation && snapshotHasLeftTerminal)) {
                        // 进站/换站时重置"进站后的最小距离"，确保出站判定按本站的"先减小后增大"来判断
                        if (!wasInsideStation || snapshotLastInside != finalCurrentInsideStationIndex) {
                            insideStationMinDistance = Double.MAX_VALUE;
                        }
                        lastInsideStationIndex = finalCurrentInsideStationIndex;
                    }
                }
            }

            // ---- View 更新 ----
            // 转发到 SpeakFragment
            if (speakFragment != null) {
                boolean gpsVisible = currentAnnounceMode == AnnounceMode.GPS;
                speakFragment.setGpsVisible(gpsVisible);
                if (resultNearestDistance >= 0) {
                    speakFragment.updateNearestStation(resultNearestName, resultNearestDistance, resultNearestDirect);
                }
                speakFragment.updateEstimatedInfo(resultEatText);
                speakFragment.setDistanceMode(currentDistanceMode == DistanceMode.STRAIGHT_LINE);
            }

            // ========== 计算站点列表（BusLineView / NavigationMainFragment）要展示的 GPS 位置 ==========
            // 优先级：离终点 > 进站(到站内) > 离站(站间) > 沿线未进站（贴最近站点，保证全程可见）
            int listGpsIndex = -1;
            boolean listGpsArriving = false;
            // ⭐ 模拟报站时，合成位置本就保证在路线上，强制显示车标（避免沿线阈值/无卫星导致看不到）
            boolean simulating = navigationMainFragment != null
                    && navigationMainFragment.getNavigation() != null
                    && navigationMainFragment.getNavigation().isSimulating();
            if (finalIsLeavingTerminal) {
                listGpsIndex = -1;
            } else if (finalIsInsideRadius && !isBackwardJump && finalCurrentInsideStationIndex >= 0) {
                // ⭐ 回跳跳变时不把标记吸附到站内，保持"途中"显示，避免反复横跳
                listGpsIndex = finalCurrentInsideStationIndex;
                listGpsArriving = true;
            } else if (!finalIsInsideRadius && finalLeavingStationFinal >= 0) {
                listGpsIndex = finalLeavingStationFinal;
                listGpsArriving = false;
            } else if (!isBackwardJump
                    && (simulating
                        || (routePoints != null && !routePoints.isEmpty()
                            && resultNearestDistance >= 0
                            && (resultNearestDistance < ON_ROUTE_DISPLAY_THRESHOLD_M
                                || resultNearestDirect < ON_ROUTE_DISPLAY_THRESHOLD_M)))) {
                // ⭐ 沿线行驶、不在进站半径内时，车标定位取"当前/最近离开站" gpsCurrentStationIndex（=X），
                //    而不是几何最近站：否则临近下一站 X+1 时几何最近站变 X+1，车标被错误画到 X+1~X+2 段。
                //    同时修正"离站/途中触发过早"：车标是否"在该站"取决于是否仍在【出站半径】内，
                //    与语音"出站"判定（超过出站半径）保持一致——未超出站范围就停在 X 站(到站)，
                //    超过出站范围才切到 X~X+1 之间(途中)。仅当 gpsCurrentStationIndex 无效时回退几何最近站。
                int cur = gpsCurrentStationIndex;
                if (cur >= 0 && cur < totalStations) {
                    double distToCur = -1;
                    BusApiClient.BusLineStation curStation = stations.get(cur);
                    if (curStation.poiOriginLat != 0 || curStation.poiOriginLon != 0) {
                        float[] tmp = new float[1];
                        Location.distanceBetween(finalGcjLat, finalGcjLon,
                                curStation.poiOriginLat, curStation.poiOriginLon, tmp);
                        distToCur = tmp[0];
                    }
                    listGpsIndex = cur;
                    // 仍在出站半径内 => 视为"在该站"（图标落在 X 站）；超过出站半径 => "途中"（X~X+1 之间）
                    listGpsArriving = !(distToCur >= 0 && distToCur > exitStationRadius);
                } else {
                    listGpsIndex = finalNearestStationIndex;
                    listGpsArriving = false;
                }
            }

            // 更新原有的 BusLineView
            if (busLineView != null) {
                busLineView.updateGpsPosition(listGpsIndex, listGpsArriving);
            }

            // ========== 同步 GPS 位置到 NavigationMainFragment ==========
            if (navigationMainFragment != null) {
                navigationMainFragment.updateGpsPosition(listGpsIndex, listGpsArriving);
            }
            // ============================================================

            if (finalIsLeavingTerminal) {
                // nothing
            } else if (finalIsInsideRadius && !isBackwardJump) {
                if (!wasInsideStation) {
                    isInsideStationRadius = true;
                }
            } else if (!finalIsInsideRadius && !isBackwardJump) {
                if (wasInsideStation) {
                    isInsideStationRadius = false;
                }
            }
        });
    }

    private String calculateGpsEatText(List<BusApiClient.BusLineStation> stations, int currentInsideStationIndex, int leavingStationIndex, float speedKmh, int gpsCurrentStationIndex) {
        if (stations == null || stations.isEmpty()) {
            return "";
        }

        int totalStations = stations.size();
        int nextStationIndex = -1;

        if (currentInsideStationIndex >= 0) {
            if (currentInsideStationIndex + 1 < totalStations) {
                nextStationIndex = currentInsideStationIndex + 1;
            }
        } else if (leavingStationIndex >= 0) {
            if (leavingStationIndex + 1 < totalStations) {
                nextStationIndex = leavingStationIndex + 1;
            }
        } else if (gpsCurrentStationIndex >= 0) {
            if (gpsCurrentStationIndex + 1 < totalStations) {
                nextStationIndex = gpsCurrentStationIndex + 1;
            }
        } else {
            for (int i = 0; i < totalStations; i++) {
                BusApiClient.BusLineStation s = stations.get(i);
                if (s.stationName != null && s.stationName.equals(nearestStationName)) {
                    if (i + 1 < totalStations) {
                        nextStationIndex = i + 1;
                    }
                    break;
                }
            }
        }

        double distanceToNext = 0;
        double distanceToNextDirect = 0;
        int currentStationIndex = -1;
        for (int i = 0; i < totalStations; i++) {
            BusApiClient.BusLineStation s = stations.get(i);
            if (s.stationName != null && s.stationName.equals(nearestStationName)) {
                currentStationIndex = i;
                break;
            }
        }
        if (nextStationIndex >= 0) {
            BusApiClient.BusLineStation nextStation = stations.get(nextStationIndex);
            double stationLat = nextStation.poiOriginLat;
            double stationLon = nextStation.poiOriginLon;
            double segmentDistance = 0;
            if (currentStationIndex >= 0 && currentStationIndex < totalStations - 1) {
                BusApiClient.BusLineStation currentStation = stations.get(currentStationIndex);
                double currentLat = currentStation.poiOriginLat;
                double currentLon = currentStation.poiOriginLon;
                if (routePoints != null && !routePoints.isEmpty()) {
                    io.sgr.geometry.utils.RouteGeometryUtils.RouteDistanceResult segResult =
                            io.sgr.geometry.utils.RouteGeometryUtils.calculateDistances(
                                    currentLat, currentLon, stationLat, stationLon, routePoints);
                    segmentDistance = segResult.alongRouteDistance >= 0 ? segResult.alongRouteDistance : segResult.directDistance;
                } else {
                    float[] results = new float[1];
                    Location.distanceBetween(currentLat, currentLon, stationLat, stationLon, results);
                    segmentDistance = results[0];
                }
            }
            if (routePoints != null && !routePoints.isEmpty()) {
                io.sgr.geometry.utils.RouteGeometryUtils.RouteDistanceResult distResult =
                        io.sgr.geometry.utils.RouteGeometryUtils.calculateDistances(
                                currentGpsLat, currentGpsLon, stationLat, stationLon, routePoints);
                distanceToNext = distResult.alongRouteDistance >= 0 ? distResult.alongRouteDistance : distResult.directDistance;
                distanceToNextDirect = distResult.directDistance;
                Log.d(TAG, String.format(Locale.CHINA, "EAT计算: 下一站[%d]%s 沿线=%.0fm, 直线=%.0fm, gpsToRoute=%.0fm",
                        nextStationIndex, nextStation.stationName, distResult.alongRouteDistance,
                        distResult.directDistance, distResult.gpsToRouteDistance));
            } else {
                float[] results = new float[1];
                Location.distanceBetween(currentGpsLat, currentGpsLon, stationLat, stationLon, results);
                distanceToNext = results[0];
                distanceToNextDirect = distanceToNext;
                Log.d(TAG, String.format(Locale.CHINA, "EAT计算: 下一站[%d]%s 直线=%.0fm (无沿线数据)",
                        nextStationIndex, nextStation.stationName, distanceToNext));
            }
            // ⭐ 到下一站的距离：
            //   ① 有沿线数据时，直接用上面算出的「当前位置 → 下一站」沿线距离（最准，不再被覆盖）；
            //   ② 没有沿线数据时，用「本站到下一站的站间距离 - 当前位置到本站的距离」估算（车辆在本站与下一站之间时成立）；
            //   ③ 估算不出时保留上面按直线算出的距离。
            // 原实现把「到最近站点的距离」直接当成「到下一站的距离」（最近站点常常在车辆后方），
            // 又用 segmentDistance - nearestStationDistance - 100 这类混合站点的经验值覆盖沿线距离，
            // 会让「预计到达时间」明显失真（偏大或偏小）。
            if (routePoints == null || routePoints.isEmpty()) {
                double estimatedDistance = segmentDistance - Math.max(0, nearestStationDistance);
                if (segmentDistance > 0 && estimatedDistance > 0) {
                    distanceToNext = estimatedDistance;
                    Log.d(TAG, String.format(Locale.CHINA, "EAT估算: 站间距离=%.0fm, 当前位置到站点=%.0fm, 估算到下一站=%.0fm",
                            segmentDistance, nearestStationDistance, distanceToNext));
                }
            }
            if (nearestStationDistance >= 0 && nearestStationDistance < enterStationRadius) {
                // 已停靠在站内：到下一站的距离按 0 处理（此处不显示"预计时间"）
                distanceToNext = 0;
                Log.d(TAG, String.format(Locale.CHINA, "EAT修正: 在站点[%d]%s停靠中，忽略到下一站距离",
                        currentStationIndex, nearestStationName));
            }
        } else {
            Log.d(TAG, "EAT计算: 未找到有效的nextStationIndex");
        }

        double distanceToTerminal = 0;
        if (nextStationIndex >= 0) {
            distanceToTerminal = distanceToNext;
            if (routePoints != null && !routePoints.isEmpty()) {
                for (int i = nextStationIndex + 1; i < totalStations; i++) {
                    BusApiClient.BusLineStation station = stations.get(i);
                    double stationLat = station.poiOriginLat;
                    double stationLon = station.poiOriginLon;
                    if (i > 0) {
                        BusApiClient.BusLineStation prevStation = stations.get(i - 1);
                        double prevLat = prevStation.poiOriginLat;
                        double prevLon = prevStation.poiOriginLon;
                        io.sgr.geometry.utils.RouteGeometryUtils.RouteDistanceResult distResult =
                                io.sgr.geometry.utils.RouteGeometryUtils.calculateDistances(
                                        prevLat, prevLon, stationLat, stationLon, routePoints);
                        double segmentDist = distResult.alongRouteDistance >= 0 ? distResult.alongRouteDistance : distResult.directDistance;
                        distanceToTerminal += segmentDist;
                        Log.d(TAG, String.format(Locale.CHINA, "EAT计算: 段[%d]%s->[%d]%s 沿线=%.0fm, 直线=%.0fm",
                                i - 1, prevStation.stationName, i, station.stationName,
                                distResult.alongRouteDistance, distResult.directDistance));
                    }
                }
            } else {
                for (int i = nextStationIndex; i < totalStations - 1; i++) {
                    BusApiClient.BusLineStation station = stations.get(i);
                    if (station.distanceToNext > 0) {
                        distanceToTerminal += station.distanceToNext;
                    }
                }
                if (distanceToTerminal == 0 && distanceToNext > 0) {
                    distanceToTerminal = distanceToNext;
                    for (int i = nextStationIndex + 1; i < totalStations; i++) {
                        BusApiClient.BusLineStation station = stations.get(i);
                        if (station.distanceToNext > 0) {
                            distanceToTerminal += station.distanceToNext;
                        } else if (i > 0) {
                            BusApiClient.BusLineStation prev = stations.get(i - 1);
                            if (prev.distanceToNext > 0) {
                                distanceToTerminal += prev.distanceToNext;
                            }
                        }
                    }
                }
            }
        }

        Log.d(TAG, String.format(Locale.CHINA, "EAT计算: distanceToNext=%.0fm, distanceToTerminal=%.0fm",
                distanceToNext, distanceToTerminal));
        Log.d(TAG,String.format(Locale.CHINA, "最近站点: %s (沿线%s/直线%s)",
                nearestStationName, formatDistance(nearestStationDistance), formatDistance(nearestStationDirectDistance)));
        String nextEat = "--";
        String terminalEat = "--";
        Log.d(TAG, String.format(Locale.CHINA, "当前站到下一站沿线距离: %s", formatDistance(distanceToNext)));

        if (speedKmh > ETA_MIN_SPEED_KMH) {
            double speedMps = speedKmh / 3.6;
            if (distanceToNext > 0) {
                int secondsNext = (int) (distanceToNext / speedMps);
                nextEat = formatEtaTime(secondsNext);
            }
            if (distanceToTerminal > 0) {
                int secondsTerminal = (int) (distanceToTerminal / speedMps);
                terminalEat = formatEtaTime(secondsTerminal);
            }
        } else {
            if (distanceToNext > 0) {
                nextEat = formatDistance(distanceToNext);
            }
            if (distanceToTerminal > 0) {
                terminalEat = formatDistance(distanceToTerminal);
            }
        }

        String result = String.format(Locale.CHINA, "预计：下一站 %s，终点 %s", nextEat, terminalEat);
        Log.d(TAG, "EAT计算结果: " + result);
        return result;
    }

    private String formatEtaTime(int totalSeconds) {
        if (totalSeconds < 60) {
            return totalSeconds + "秒";
        } else if (totalSeconds < 3600) {
            int minutes = totalSeconds / 60;
            int seconds = totalSeconds % 60;
            if (seconds > 0) {
                return minutes + "分" + seconds + "秒";
            } else {
                return minutes + "分钟";
            }
        } else {
            int hours = totalSeconds / 3600;
            int minutes = (totalSeconds % 3600) / 60;
            if (minutes > 0) {
                return hours + "时" + minutes + "分";
            } else {
                return hours + "小时";
            }
        }
    }

    private float calculateRealTimeSpeed(Location location, double gcjLat, double gcjLon) {
        // 整个方法体在 speedLock 内执行，确保后台 HandlerThread 跑计算时与主线程 reset/clear 互斥
        synchronized (speedLock) {
            long currentTime = System.currentTimeMillis();
            float speedKmh = 0f;

            boolean hasGpsSpeed = location.hasSpeed();
            float gpsSpeedMps = hasGpsSpeed ? location.getSpeed() : 0f;
            float gpsSpeedKmh = gpsSpeedMps * 3.6f;

            float computedSpeedKmh = 0f;
            boolean hasComputedSpeed = false;
            if (locationUpdateCount >= 1 && lastLocationTimeForSpeed > 0) {
                long timeDiff = currentTime - lastLocationTimeForSpeed;
                if (timeDiff > 0 && timeDiff < 10000) {
                    float[] results = new float[1];
                    android.location.Location.distanceBetween(lastLocationLat, lastLocationLon, gcjLat, gcjLon, results);
                    double distanceMoved = results[0];
                    if (distanceMoved < 0.5) {
                        computedSpeedKmh = 0f;
                        hasComputedSpeed = true;
                    } else {
                        computedSpeedKmh = (float) (distanceMoved / (timeDiff / 1000.0)) * 3.6f;
                        hasComputedSpeed = true;
                    }
                }
            }
            locationUpdateCount++;
            lastLocationLat = gcjLat;
            lastLocationLon = gcjLon;
            lastLocationTimeForSpeed = currentTime;

            if (hasGpsSpeed) {
                if (hasComputedSpeed && computedSpeedKmh < MIN_VALID_SPEED_KMH && gpsSpeedKmh < MIN_VALID_SPEED_KMH) {
                    speedKmh = 0f;
                } else {
                    speedKmh = gpsSpeedKmh;
                }
            } else if (hasComputedSpeed) {
                speedKmh = computedSpeedKmh;
            }

            if (speedKmh < MIN_VALID_SPEED_KMH) {
                speedKmh = 0f;
            }

            speedWindow.add(speedKmh);
            if (speedWindow.size() > SPEED_WINDOW_SIZE) {
                speedWindow.remove(0);
            }
            if (!speedWindow.isEmpty()) {
                float sum = 0f;
                for (float s : speedWindow) {
                    sum += s;
                }
                currentSmoothedSpeedKmh = sum / speedWindow.size();
            } else {
                currentSmoothedSpeedKmh = speedKmh;
            }
        }

        startSpeedTimeout();

        return currentSmoothedSpeedKmh;
    }

    private void startSpeedTimeout() {
        stopSpeedTimeout();
        speedTimeoutRunnable = () -> {
            synchronized (speedLock) {
                currentSmoothedSpeedKmh = 0f;
                speedWindow.clear();
            }
            if (navigationMainFragment != null) {
                navigationMainFragment.resetSpeed();
            }
            Log.d(TAG, "速度超时未更新，归零");
        };
        speedTimeoutHandler.postDelayed(speedTimeoutRunnable, SPEED_TIMEOUT_MS);
    }

    private void stopSpeedTimeout() {
        if (speedTimeoutRunnable != null) {
            speedTimeoutHandler.removeCallbacks(speedTimeoutRunnable);
            speedTimeoutRunnable = null;
        }
    }

    private void announceStation(String stationName, int stationIndex, int totalStations) {
        TTSUtils tts = TTSUtils.getInstance(this);
        boolean isStartStation = stationIndex == 0;
        boolean isTerminalStation = stationIndex == totalStations - 1;

        // 自定义格式：按场景走用户模板（含语音包目录、变量替换）
        if (AnnouncementFormatManager.getInstance(this).getMode() == AnnouncementFormatManager.Mode.CUSTOM) {
            AnnouncementFormatter.VariableContext ctx = buildAnnounceContext(stationName, stationIndex, totalStations);
            AnnouncementFormatManager.Scenario scenario = isStartStation ? AnnouncementFormatManager.Scenario.START_STATION
                    : (isTerminalStation ? AnnouncementFormatManager.Scenario.ARRIVED_TERMINAL
                    : AnnouncementFormatManager.Scenario.ARRIVED);
            tts.playFormattedAnnouncement(scenario, ctx);
            setNextStationInfoText(ctx, scenario);
            return;
        }

        if (isStartStation) {
            String nextStationName = "";
            if (stationIndex + 1 < totalStations) {
                List<BusApiClient.BusLineStation> stations = realTimeManager.getStationList();
                nextStationName = stations.get(stationIndex + 1).stationName;
            }
            tts.playGpsStartStationAnnouncement(lineName, startStation, endStation, nextStationName);
            setNextStationInfoText(nextStationName, AnnouncementFormatManager.Scenario.START_STATION);
        } else if (isTerminalStation) {
            tts.playGpsTerminalStationAnnouncement(stationName);
            nextStationInfo.setText(stationName + " 到了！  We are now at " + VoicePackManager.getInstance(this).getStationEnglish(stationName) + " !");
        } else {
            tts.playGpsMiddleStationAnnouncement(stationName);
            nextStationInfo.setText(stationName + " 到了！  We are now at " + VoicePackManager.getInstance(this).getStationEnglish(stationName) + " !");
        }
    }

    private void announceLeavingStation(String stationName, int stationIndex, int totalStations) {
        TTSUtils tts = TTSUtils.getInstance(this);
        boolean isStartStation = stationIndex == 0;
        boolean isTerminalStation = stationIndex + 1 >= totalStations - 1;

        // 自定义格式：按场景走用户模板（含语音包目录、变量替换）
        if (AnnouncementFormatManager.getInstance(this).getMode() == AnnouncementFormatManager.Mode.CUSTOM) {
            AnnouncementFormatter.VariableContext ctx = buildAnnounceContext(stationName, stationIndex, totalStations);
            AnnouncementFormatManager.Scenario scenario = isStartStation
                    ? AnnouncementFormatManager.Scenario.START_EN_ROUTE
                    : (isTerminalStation
                        ? AnnouncementFormatManager.Scenario.NEXT_IS_TERMINAL
                        : AnnouncementFormatManager.Scenario.NEXT_STATION);
            tts.playFormattedAnnouncement(scenario, ctx);
            setNextStationInfoText(ctx, scenario);
            return;
        }

        String nextStationName = "";
        if (stationIndex + 1 < totalStations) {
            List<BusApiClient.BusLineStation> stations = realTimeManager.getStationList();
            nextStationName = stations.get(stationIndex + 1).stationName;
        }
        tts.playGpsLeavingStationAnnouncement(nextStationName, isTerminalStation);
        setNextStationInfoText(nextStationName, AnnouncementFormatManager.Scenario.NEXT_STATION);
    }

    /** 按当前线路字段 + 指定站点序号构造报站变量上下文（供自定义格式真实报站使用）。 */
    private AnnouncementFormatter.VariableContext buildAnnounceContext(String stationName, int stationIndex, int totalStations) {
        AnnouncementFormatter.VariableContext ctx = new AnnouncementFormatter.VariableContext();
        ctx.lineName = lineName;
        ctx.startStation = startStation;
        ctx.endStation = endStation;
        ctx.currentStation = stationName;
        ctx.price = priceText;
        ctx.direction = (currentDirection == 1) ? "上行" : "下行";
        List<BusApiClient.BusLineStation> stations = (realTimeManager != null) ? realTimeManager.getStationList() : null;
        if (stations != null && !stations.isEmpty()) {
            int nextIdx = stationIndex + 1;
            if (nextIdx < stations.size()) {
                ctx.nextStation = stations.get(nextIdx).stationName;
            }
        }
        return ctx;
    }

    /**
     * 设置 LED 文本（next_station_info），按报站格式模式分流：
     * - 诸暨格式：沿用内置文本（含中英双语与"扫码评价"提示），与旧版一致；
     * - 自定义格式：读取与 scenario 对齐的 LED 模板（scenario 为 null 表示"默认状态"），仅文本；
     *   若对应 LED 模板未设置内容，则显示"请在报站设置中添加滚动模版"。
     */
    private void setNextStationInfoText(AnnouncementFormatter.VariableContext ctx, AnnouncementFormatManager.Scenario scenario) {
        if (ctx == null) return;
        AnnouncementFormatManager fmt = AnnouncementFormatManager.getInstance(this);
        String text = null;
        if (fmt.getLedMode() == AnnouncementFormatManager.Mode.ZHUJI) {
            // 诸暨格式：内置文本（保留旧版"下一站：XXX" + 中英双语 + 扫码评价提示）
            String stationName = ctx.nextStation;
            if (stationName == null) {
                // 默认/欢迎状态：用内置欢迎语
                applyWelcomeTextBuiltin();
                return;
            }
            String en = VoicePackManager.getInstance(this).getStationEnglish(stationName);
            if (en == null) en = "";
            if (currentAnnounceMode == AnnounceMode.GPS) {
                text = "下一站：" + stationName + QR_HINT_CN + "    Next Station:" + en + QR_HINT_EN;
            } else {
                text = "下一站：" + stationName + "    Next Station:" + en;
            }
        } else {
            // 自定义格式：读取与场景对齐的 LED 模板（仅文本）
            if (scenario == null) {
                // 默认状态：未设置则提示
                String def = fmt.getLedDefaultFormat();
                if (def == null || def.trim().isEmpty()) {
                    text = "请在报站设置中添加滚动模版";
                } else {
                    text = AnnouncementFormatter.formatTextOnly(def, ctx);
                }
            } else {
                // 其他状态：未设置内容则不响应（不改变 LED 文本）
                String led = fmt.getLedFormat(scenario);
                if (led != null && !led.trim().isEmpty()) {
                    text = AnnouncementFormatter.formatTextOnly(led, ctx);
                }
            }
        }
        if (text != null) {
            nextStationInfo.setText(text);
        }
        if (navigationMainFragment != null && ctx.nextStation != null) {
            navigationMainFragment.updateNextStation(ctx.nextStation);
        }
    }

    /** 兼容旧调用：仅已知下一站名时，用线路字段构造上下文后走模板渲染。 */
    private void setNextStationInfoText(String stationName, AnnouncementFormatManager.Scenario scenario) {
        if (stationName == null) return;
        AnnouncementFormatter.VariableContext ctx = new AnnouncementFormatter.VariableContext();
        ctx.lineName = lineName;
        ctx.startStation = startStation;
        ctx.endStation = endStation;
        ctx.direction = (currentDirection == 1) ? "上行" : "下行";
        ctx.nextStation = stationName;
        setNextStationInfoText(ctx, scenario);
    }

    /** 是否普通公交：诸暨线路恒为 true；高德线路仅当 lineTypeName 明确为「普通公交」时为 true，其余类型（地铁/机场大巴等）为 false */
    private boolean isNormalBusLine() {
        if (!fromAmap) return true;
        BusApiClient.BusLineDirection dir = getCurrentDirectionData();
        String t = dir != null ? dir.lineTypeName : null;
        return t == null || "普通公交".equals(t);
    }

    /** 依据线路类型设置 LED 欢迎语（默认状态）：诸暨用内置；自定义读「默认状态」LED 模板（未设置则提示）。 */
    private void applyWelcomeText() {
        if (nextStationInfo == null || lineName == null) return;
        AnnouncementFormatManager fmt = AnnouncementFormatManager.getInstance(this);
        if (fmt.getLedMode() == AnnouncementFormatManager.Mode.ZHUJI) {
            applyWelcomeTextBuiltin();
        } else {
            String led = fmt.getLedDefaultFormat();
            if (led == null || led.trim().isEmpty()) {
                nextStationInfo.setText("请在报站设置中添加滚动模版");
            } else {
                AnnouncementFormatter.VariableContext ctx = new AnnouncementFormatter.VariableContext();
                ctx.lineName = lineName;
                ctx.startStation = startStation;
                ctx.endStation = endStation;
                ctx.direction = (currentDirection == 1) ? "上行" : "下行";
                nextStationInfo.setText(AnnouncementFormatter.formatTextOnly(led, ctx));
            }
        }
    }

    /** 内置欢迎语（诸暨格式）：非普通公交只去掉中文「公交车」，英文欢迎语保留。 */
    private void applyWelcomeTextBuiltin() {
        if (nextStationInfo == null || lineName == null) return;
        if (isNormalBusLine()) {
            nextStationInfo.setText("欢迎乘坐 " + lineName + " 公交车"
                    + "    " + "Welcome aboard the " + TTSUtils.getEnLineName(lineName));
        } else {
            nextStationInfo.setText("欢迎乘坐 " + lineName
                    + "    " + "Welcome aboard the " + TTSUtils.getEnLineName(lineName));
        }
    }

    private void updatePriceTips(BusApiClient.BusLineDirection lineDirection) {
        // 非诸暨（高德/fromAmap）地区：不清楚当地票价/刷卡策略，直接去掉票价与上下车刷卡提示，仅保留两条基础提示。
        // 诸暨线路：非普通公交（地铁/机场大巴等）也不显示票价与刷卡提示。
        boolean showPriceTips = !fromAmap && isNormalBusLine();
        String[] priceTips = showPriceTips ? buildPriceTips(lineDirection) : null;
        String[] priceTipsEn = showPriceTips ? buildPriceTipsEn(lineDirection) : null;
        Log.d(TAG, "票价提示: totalPrice=" + (lineDirection == null ? "null" : lineDirection.totalPrice)
                + ", lineType=" + (lineDirection == null ? -1 : lineDirection.lineType)
                + ", lineTypeName=" + (lineDirection == null ? "null" : lineDirection.lineTypeName)
                + ", tips=" + java.util.Arrays.toString(priceTips));
        if (priceTips == null || priceTips.length == 0) {
            currentTipsText = TIPS_TEXT_BASE;
            currentTipsColor = TIPS_COLOR_BASE;
            currentTipsEnText = TIPS_EN_TEXT_BASE;
            return;
        }

        // 中英两套按索引一一对应；英文缺条目时用中文兜底，
        // 避免轮播数组里出现 null 条目（现象就是轮播到那一条时一片空白）
        int priceCount = priceTips.length;
        int baseCount = TIPS_TEXT_BASE.length;
        currentTipsText = new String[priceCount + baseCount];
        currentTipsColor = new int[priceCount + baseCount];
        currentTipsEnText = new String[priceCount + baseCount];

        for (int i = 0; i < priceCount; i++) {
            currentTipsText[i] = priceTips[i];
            currentTipsColor[i] = TIPS_COLOR_PURPLE;
            currentTipsEnText[i] = (priceTipsEn != null && i < priceTipsEn.length) ? priceTipsEn[i] : priceTips[i];
        }
        System.arraycopy(TIPS_TEXT_BASE, 0, currentTipsText, priceCount, baseCount);
        System.arraycopy(TIPS_COLOR_BASE, 0, currentTipsColor, priceCount, baseCount);
        System.arraycopy(TIPS_EN_TEXT_BASE, 0, currentTipsEnText, priceCount, baseCount);
    }

    private String toChineseNumber(double number) {
        if (number == 1.0) return "一";
        if (number == 2.0) return "二";
        if (number == 3.0) return "三";
        if (number == 4.0) return "四";
        if (number == 5.0) return "五";
        if (number == 6.0) return "六";
        if (number == 7.0) return "七";
        if (number == 8.0) return "八";
        if (number == 9.0) return "九";
        if (number == 10.0) return "十";
        return formatPrice(number);
    }

    /**
     * 票价提示文案（会拼进"轮播文本"循环播放）。
     * <p>
     * 规则：
     * <ul>
     *   <li>接口没有返回票价（totalPrice &lt;= 0）：返回 null，不加票价提示（不猜票价）；</li>
     *   <li>城乡公交且票价 &gt; 2 元：多票制，提示上下车均需刷卡扫码；</li>
     *   <li>其余有票价的情况（城市公交、城乡 1/2 元一票制）：无人售票单一票价。</li>
     * </ul>
     * ⚠️ 返回数组长度必须与 {@link #buildPriceTipsEn} 完全对应：updatePriceTips 是把两者
     * 按各自长度拼进轮播数组的，长度不一致会导致轮播越界或出现空条目。
     */
    private String[] buildPriceTips(BusApiClient.BusLineDirection lineDirection) {
        if (lineDirection == null) return null;
        double price = lineDirection.totalPrice;
        if (price <= 0) return null;   // 接口未返回票价：不显示票价提示

        if (isIntercityMultiFareLine(lineDirection)) {
            return new String[]{"多票制二~" + toChineseNumber(price) + "元", "上下车均需刷卡扫码"};
        }
        return new String[]{"无人售票   票价" + toChineseNumber(price) + "元"};
    }

    /** 与 buildPriceTips 平行：返回价格提示的英文翻译，索引与中文一一对应 */
    private String[] buildPriceTipsEn(BusApiClient.BusLineDirection lineDirection) {
        if (lineDirection == null) return null;
        double price = lineDirection.totalPrice;
        if (price <= 0) return null;   // 接口未返回票价：不显示票价提示

        if (isIntercityMultiFareLine(lineDirection)) {
            return new String[]{"Multi-fare system Fare: 2~" + formatPrice(price) + " yuan", "Tap or scan on both entry and exit"};
        }
        return new String[]{"No conductor    Fare: " + formatPrice(price) + " yuan"};
    }

    /**
     * 是否「城乡公交 + 多票制」（票价 &gt; 2 元）：这类线路上下车都要刷卡扫码。
     * 中英文两套文案共用这一处判断，避免两边各写一套条件后出现长度/内容不一致。
     */
    private boolean isIntercityMultiFareLine(BusApiClient.BusLineDirection lineDirection) {
        if (lineDirection == null || lineDirection.totalPrice <= 2.0) return false;
        int lineType = lineDirection.lineType;
        String lineTypeName = lineDirection.lineTypeName;
        // 接口返回的类型名是"城市公交/城乡公交"这类带后缀的文案，
        // 原来用 "城市".equals(lineTypeName) 匹配不上，只能用 lineType==1 兜底
        boolean isCityBus = (lineType == 1 || (lineTypeName != null && lineTypeName.contains("城市")));
        boolean isIntercityBus = (lineTypeName != null && lineTypeName.contains("城乡"));
        if (!isCityBus && !isIntercityBus) {
            return true;   // 类型缺失：>2 元按多票制处理（与原逻辑一致）
        }
        return isIntercityBus;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // ⭐ 保存当前实例的静态引用（用于POV模式）
        currentInstance = this;
        setContentView(R.layout.activity_bus_line_details);
        // Android 15+ 强制 Edge-to-Edge，动态避让状态栏，防止顶部 UI 重叠
        SystemBarUtils.fitSystemBars(this);
        applySquareNavigationLayout(0.8f);
        Intent intent = getIntent();
        if (intent != null) {
            lineID = intent.getStringExtra("line_id");
            lineName = intent.getStringExtra("line_name");
            startStation = intent.getStringExtra("start_station");
            endStation = intent.getStringExtra("end_station");
            // 高德（非诸暨）线路：详情页需按 lineId 二次查询，而非走诸暨官方接口
            fromAmap = intent.getBooleanExtra("from_amap", false);
            amapLineId = intent.getStringExtra("amap_line_id");
            amapCity = intent.getStringExtra("amap_city");
            initViews(savedInstanceState);
            setupListeners();
            if (lineName == null) {
                Toast.makeText(this, "线路信息获取失败", Toast.LENGTH_SHORT).show();
                finish();
            } else {
                initData();
            }
        }
    }

    /**
     * 车机布局:把 activity_navigation 的 <include> 高度强制为宽度(任意分辨率下保持方形布局)。
     * <p>父布局(ScrollView 等)给的是 wrap_content/0dp 时,高度=宽度保证图片中三列布局比例不被破坏。
     */
    /**
     * 车机布局:把 activity_navigation 的 <include> 高度设置为宽度的指定比例
     * @param ratio 比例值，如 0.5f 表示高度=宽度×0.5
     */
    private void applySquareNavigationLayout(float ratio) {
        final View navigationSection = findViewById(R.id.navigation_section);
        if (navigationSection == null) return;

        navigationSection.post(new Runnable() {
            @Override
            public void run() {
                int width = navigationSection.getWidth();
                if (width <= 0) {
                    navigationSection.postDelayed(this, 50L);
                    return;
                }

                // 高度 = 宽度 × 比例
                int height = (int) (width * ratio);

                ViewGroup.LayoutParams params = navigationSection.getLayoutParams();
                if (params.height != height) {
                    params.height = height;
                    navigationSection.setLayoutParams(params);
                    Log.d(TAG, "车机布局:宽度=" + width + "px, 高度=宽度×" + ratio + "=" + height + "px");
                }
            }
        });
    }

    private int findStationPositionById(String stationId) {
        if (realTimeManager != null && realTimeManager.getStationList() != null) {
            for (int i = 0; i < realTimeManager.getStationList().size(); i++) {
                if (stationId.equals(String.valueOf(realTimeManager.getStationList().get(i).id))) {
                    return i;
                }
            }
        }
        return -1;
    }

    private void initViews(Bundle savedInstanceState) {

        routeNumber = findViewById(R.id.route_number);
        routeNumber.setText(lineName);
        routeNumber.setTextColor(0xFF00FF00);
        routeNumber.setGravity(0);
        routeNumber.setScrollSpeed(180f);
        Typeface dottedSongti = Typeface.createFromAsset(getAssets(), "fonts/DottedSongtiCircleRegular.otf");
        routeNumber.setTypeface(dottedSongti);
        int maxWidth = (int) (150 * getResources().getDisplayMetrics().density);
        int textWidth = (int) routeNumber.getTextWidth();
        if (textWidth > 0 && textWidth < maxWidth) {
            routeNumber.getLayoutParams().width = textWidth + 10;
        }
        routeEnNumber = findViewById(R.id.route_en_number);
        routeEnNumber.setText(TTSUtils.getEnLineName(lineName));
        routeEnNumber.setTextColor(0xFF00FF00);
        routeEnNumber.setGravity(0);
        routeEnNumber.setScrollSpeed(150f);
        routeEnNumber.setTypeface(dottedSongti);
        textWidth = (int) routeEnNumber.getTextWidth();
        if (textWidth > 0 && textWidth < maxWidth) {
            routeEnNumber.getLayoutParams().width = textWidth + 20;
        }
        LinearLayout noticeBar = findViewById(R.id.notice_bar);
        navHasNotification = findViewById(R.id.nav_has_notification);
        navHasNotification.setText("0");
        navHasNotification.setVisibility(View.GONE);
        noticeText = findViewById(R.id.notice_text);
        noticeBar.setVisibility(View.GONE);
        endStationNameView = findViewById(R.id.end_station_name);
        endStationNameView.setGravity(2);
        endStationNameView.setText(endStation);
        endStationNameView.setTypeface(dottedSongti);
        endStationNameView.setScrollSpeed(180f);
        // 终点站英文名：通过语音包获取，站名为空时返回 null，兜底显示空串
        endStationEnNameView = findViewById(R.id.end_station_en_name);
        if (endStationEnNameView != null) {
            endStationEnNameView.setGravity(2);
            endStationEnNameView.setTypeface(dottedSongti);
            String enName = VoicePackManager.getInstance(this).getStationEnglish(endStation);
            endStationEnNameView.setText(enName != null ? enName : "");
        }
        tips = findViewById(R.id.tips);
        tips.setGravity(1);
        tips.setTypeface(dottedSongti);
        enTips = findViewById(R.id.en_tips);
        enTips.setGravity(1);
        enTips.setTypeface(dottedSongti);
        startTipsAnimation();
        nextStationInfo = findViewById(R.id.next_station_info);
        nextStationInfo.setTextColor(0xFFFF0000);
        nextStationInfo.setTextSize(30f);
        // 欢迎语同样使用圆点点阵效果（与线路号/站名保持一致）
        nextStationInfo.setTypeface(dottedSongti);
        applyWelcomeText();
        nextStationInfo.setScrollSpeed(180f);
        accessibilityIcon = findViewById(R.id.accessibility_icon);
        accessibilityIcon.setVisibility(View.GONE);
        updateTicketPrice();
        // ⭐ 初始化导航模块：旧版在 Activity 内 findViewById，
        // 现已迁移到 NavigationMainFragment，由 FragmentManager 加载并通过公开 API 交互。
        setupNavigationContent();
        // ⭐ 高德地图初始化已迁移到 NavigationMainFragment.onViewCreated()，
        //   这里不再需要手动创建 AmapNavigationView 和注册 layout listener。

        // ⭐ 错误指示图标已迁移到 NavigationMainFragment（位于网络信号上方），
        // 视图就绪后再从 fragment 视图中绑定（见 bindErrorIndicator，含懒绑定兜底）
        bindErrorIndicator();

        updateAnnounceModeDisplay();
        // ⭐ gpsSpeedText 已迁移到 NavigationMainFragment，字体设置在 fragment.onViewCreated() 中完成

        // 语音包状态条
        llVoicepackStatus = findViewById(R.id.ll_voicepack_status);
        tvVoicepackStatus = findViewById(R.id.tv_voicepack_status);
        btnVoicepackDetail = findViewById(R.id.btn_voicepack_detail);
        if (btnVoicepackDetail != null) {
            btnVoicepackDetail.setOnClickListener(v -> showVoicepackDetailDialog());
        }

        startErrorBlinkAnimation();
    }

    private void setupListeners() {
        navigationMainFragment.setSwapOrientation(v -> swapDirection());
        // 报站模式切换 UI 已迁移到 NavigationMainFragment：把状态切换逻辑交给 Fragment 的按钮，
        // 并让 Fragment 视图就绪后回调一次以刷新初始显示。
        if (fromAmap) {
            // 高德（非诸暨）线路：网络模式无实时数据源，禁用切换并提示「仅支持GPS」，强制 GPS 模式
            Log.d(TAG, "setupListeners: fromAmap=true -> lockAnnounceModeToGps");
            navigationMainFragment.lockAnnounceModeToGps();
            navigationMainFragment.setModeDisplayReadyListener(() -> updateAnnounceModeDisplay());
            currentAnnounceMode = AnnounceMode.GPS;
            updateAnnounceModeState();
        } else {
            navigationMainFragment.setAnnounceModeToggleListener(() -> {
                if (currentAnnounceMode == AnnounceMode.GPS) {
                    currentAnnounceMode = AnnounceMode.NETWORK;
                } else {
                    currentAnnounceMode = AnnounceMode.GPS;
                }
                updateAnnounceModeState();
            });
            navigationMainFragment.setModeDisplayReadyListener(() -> updateAnnounceModeDisplay());
        }
    }
    // 添加一个辅助方法来处理线路名称
    private String formatLineNameForEnglish(String lineName) {
        if (lineName == null || lineName.isEmpty()) {
            return lineName;
        }
        // 正则匹配：以数字结尾，后面跟"路"，然后可能还有内容
        // 匹配模式：数字 + "路"
        java.util.regex.Pattern pattern = java.util.regex.Pattern.compile("^(\\d+)路(.*)$");
        java.util.regex.Matcher matcher = pattern.matcher(lineName);

        if (matcher.find()) {
            // 如果是数字+路的格式，去掉"路"，保留数字和后面的内容
            String number = matcher.group(1);  // 数字部分
            String rest = matcher.group(2);     // 后面的内容（如"公交车"等）
            return number + rest;
        }
        return lineName;
    }
    /**
     * 加载导航内容：
     *   - NavigationMainFragment 一次性添加，**常驻**（不销毁，保持地图状态）
     *   - MapSettingsFragment **按需添加**（用户首次进入设置页时才创建）
     *   - 退出设置页时**移除**该 fragment（避免内存堆积）
     * <p>
     * 主页（NavigationMainFragment） = 地图显示区 + 下方线路信息 + 右侧信息栏
     * 地图设置页（MapSettingsFragment） = 占位页
     */
    private void setupNavigationContent() {
        // 1. 一次性添加主页 fragment（用 add，常驻不销毁）
        //    ⚠️ 若 Activity 因旋转/系统重建已恢复了 FragmentManager，"NAV_MAIN" 会被自动还原，
        //    这里不能再 add 一份，否则同一容器里会出现两个 NavigationMainFragment、
        //    两个高德 TextureMapView —— 高德 SDK 同进程内不支持两个 MapView 同时存活，
        //    新地图会渲染成黑屏（只显示 logo/指南针）。
        navigationMainFragment = (NavigationMainFragment) getSupportFragmentManager()
                .findFragmentByTag("NAV_MAIN");
        if (navigationMainFragment == null) {
            navigationMainFragment = NavigationMainFragment.newInstance(lineName, endStation);
            getSupportFragmentManager().beginTransaction()
                    .add(R.id.nav_content_container, navigationMainFragment, "NAV_MAIN")
                    .commit();
        }

        // 2. 绑定左侧"地图"图标点击
        View navIconMap = findViewById(R.id.nav_icon_map);
        navIconMapImg = findViewById(R.id.nav_icon_map_img);
        navIconMapText = findViewById(R.id.nav_icon_map_text);
        if (navIconMap != null) {
            navIconMap.setOnClickListener(v -> toggleNavigationPage());
        }

        // 3. 绑定左侧"排班"图标点击
        View navIconSchedule = findViewById(R.id.nav_icon_schedule);
        navIconScheduleImg = findViewById(R.id.nav_icon_schedule_img);
        navIconScheduleText = findViewById(R.id.nav_icon_schedule_text);
        if (navIconSchedule != null) {
            navIconSchedule.setOnClickListener(v -> toggleSchedulePage());
        }
        // 4. 绑定左侧"消息"图标点击
        View navIconMessageView = findViewById(R.id.nav_icon_message);
        if (navIconMessageView != null) {
            navIconMessageImg = navIconMessageView.findViewById(R.id.nav_icon_message_img);
            navIconMessageText = navIconMessageView.findViewById(R.id.nav_icon_message_text);
            navIconMessageView.setOnClickListener(v -> toggleMessagePage());
        }
        // 5. 绑定左侧"喊话"图标点击
        View navIconSpeakView = findViewById(R.id.nav_icon_speak);
        if (navIconSpeakView != null) {
            navIconSpeakImg = navIconSpeakView.findViewById(R.id.nav_icon_speak_img);
            navIconSpeakText = navIconSpeakView.findViewById(R.id.nav_icon_speak_text);
            navIconSpeakView.setOnClickListener(v -> toggleSpeakPage());
        }

        // 6. 绑定左侧"拍POV"图标点击
        View navIconPov = findViewById(R.id.nav_icon_pov);
        if (navIconPov != null) {
            navIconPov.setOnClickListener(v -> {
                Intent intent = new Intent(this, CameraActivity.class);
                intent.putExtra("line_id", lineID);
                intent.putExtra("line_name", lineName);
                intent.putExtra("start_station", startStation);
                intent.putExtra("end_station", endStation);
                intent.putExtra("direction", currentDirection);
                // 透传高德来源参数，供后续 POV 接入高德数据（当前 POV 仍走诸暨通道，等待实现）
                intent.putExtra("from_amap", fromAmap);
                intent.putExtra("amap_line_id", amapLineId);
                intent.putExtra("amap_city", amapCity);
                startActivity(intent);
            });
        }

        // 7. 绑定左侧"更多应用"图标点击
        View navIconMoreView = findViewById(R.id.nav_icon_more);
        if (navIconMoreView != null) {
            navIconMoreImg = navIconMoreView.findViewById(R.id.nav_icon_more_img);
            navIconMoreView.setOnClickListener(v -> toggleMorePage());
        }
        View hideSwitch = findViewById(R.id.hide_switch);
        TextView hideSwitchText = findViewById(R.id.hide_switch_text);
        // 置于侧栏面板之上，确保“隐藏”文字不被 nav_icon_bar（后声明、有背景）遮挡且可正常点击
        hideSwitch.bringToFront();
        View navIconContainer = findViewById(R.id.nav_icon_container);
        View navContentContainer = findViewById(R.id.nav_content_container);
        View navIconBar = findViewById(R.id.nav_icon_bar);
        // 注意：activity_navigation 是通过 <include android:id="@+id/navigation_section"> 嵌入的，
        // include 会覆盖根节点 id，因此根布局实际 id 是 navigation_section 而非 navigation_root
        View navRoot = findViewById(R.id.navigation_section);
        // 隐藏/显示：收起左侧菜单栏与右侧内容，root 收缩为只包住“显示”按钮（钉在顶部）
        hideSwitch.setOnClickListener(v -> {
            ConstraintLayout.LayoutParams barLp =
                    (ConstraintLayout.LayoutParams) navIconBar.getLayoutParams();
            ViewGroup.LayoutParams rootLp = navRoot.getLayoutParams();
            if (!isNavHidden) {
                // 收起：先快照当前（运行时动态赋值的）真实高度，再隐藏菜单与地图内容
                navRootSavedHeight = navRoot.getLayoutParams().height;
                navIconContainer.setVisibility(View.GONE);
                navContentContainer.setVisibility(View.GONE);
                // 侧栏高度收缩为只包住“显示”按钮，并钉在顶部（去掉底部约束 + wrap_content）
                barLp.height = ConstraintLayout.LayoutParams.WRAP_CONTENT;
                barLp.bottomToBottom = ConstraintLayout.LayoutParams.UNSET;
                navIconBar.setLayoutParams(barLp);
                // root 同时收缩，使整体高度变小（不再铺满全屏）
                rootLp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                navRoot.setLayoutParams(rootLp);
                if (hideSwitchText != null) hideSwitchText.setText("显示");
                isNavHidden = true;
            } else {
                // 恢复：菜单图标 + 地图内容重新显示
                navIconContainer.setVisibility(View.VISIBLE);
                navContentContainer.setVisibility(View.VISIBLE);
                barLp.height = 0;
                barLp.bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID;
                navIconBar.setLayoutParams(barLp);
                // root 恢复为隐藏前快照的真实运行高度（不要用 MATCH_PARENT，以免被 LinearLayout 压成 0）
                rootLp.height = navRootSavedHeight;
                navRoot.setLayoutParams(rootLp);
                if (hideSwitchText != null) hideSwitchText.setText("隐藏");
                isNavHidden = false;
            }
        });
    }

    /**
     * 切换更多应用页：显示/隐藏 MoreFragment
     */
    private void toggleMorePage() {
        FragmentManager fm = getSupportFragmentManager();
        Fragment mainFrag = fm.findFragmentByTag("NAV_MAIN");
        if (mainFrag == null) {
            Log.w(TAG, "toggleMorePage: main fragment missing, abort");
            return;
        }
        FragmentTransaction tx = fm.beginTransaction();

        // 如果当前在更多应用页，则关闭它
        if (isShowingMore) {
            Fragment moreFrag = fm.findFragmentByTag("MORE");
            if (moreFrag != null) {
                tx.remove(moreFrag);
            }
            isShowingMore = false;
            // 恢复更多应用图标
            if (navIconMoreImg != null) navIconMoreImg.setImageResource(R.drawable.yingyong);

            // 同时清理其他非主页页面
            cleanupOtherPages(tx);

            tx.show(mainFrag);
            tx.commit();
        } else {
            // 不在更多应用页：先处理其他非主页页面
            cleanupOtherPages(tx);

            // 隐藏主页
            tx.hide(mainFrag);
            // 创建更多应用页
            moreFragment = MoreFragment.newInstance();
            moreFragment.updatePriceText(priceText);
            tx.add(R.id.nav_content_container, moreFragment, "MORE");
            // 更多应用图标变为主页图标
            if (navIconMoreImg != null) navIconMoreImg.setImageResource(R.drawable.ic_nav_home);
            isShowingMore = true;
            tx.commit();
        }
    }
    /**
     * 清理所有非主页页面（地图设置页、排班页、消息页、喊话页、更多应用页）
     */
    private void cleanupOtherPages(FragmentTransaction tx) {
        // 清理地图设置页
        if (isShowingMapSettings) {
            Fragment settingsFrag = getSupportFragmentManager().findFragmentByTag("MAP_SETTINGS");
            if (settingsFrag != null) {
                tx.remove(settingsFrag);
            }
            if (navIconMapImg != null) navIconMapImg.setImageResource(R.drawable.huibao);
            if (navIconMapText != null) navIconMapText.setText("地图");
            isShowingMapSettings = false;
        }
        // 清理排班页
        if (isShowingSchedule) {
            Fragment scheduleFrag = getSupportFragmentManager().findFragmentByTag("SCHEDULE");
            if (scheduleFrag != null) {
                tx.remove(scheduleFrag);
            }
            if (navIconScheduleImg != null) navIconScheduleImg.setImageResource(R.drawable.paiban);
            if (navIconScheduleText != null) navIconScheduleText.setText("排班");
            isShowingSchedule = false;
        }
        // 清理消息页
        if (isShowingMessage) {
            Fragment messageFrag = getSupportFragmentManager().findFragmentByTag("MESSAGE");
            if (messageFrag != null) {
                tx.remove(messageFrag);
            }
            if (navIconMessageImg != null) navIconMessageImg.setImageResource(R.drawable.xiaoxi);
            if (navIconMessageText != null) navIconMessageText.setText("消息");
            isShowingMessage = false;
        }
        // 清理喊话页
        if (isShowingSpeak) {
            Fragment speakFrag = getSupportFragmentManager().findFragmentByTag("SPEAK");
            if (speakFrag != null) {
                tx.remove(speakFrag);
            }
            if (navIconSpeakImg != null) navIconSpeakImg.setImageResource(R.drawable.hanhua);
            if (navIconSpeakText != null) navIconSpeakText.setText("报站");
            isShowingSpeak = false;
        }
        // 清理更多应用页
        if (isShowingMore) {
            Fragment moreFrag = getSupportFragmentManager().findFragmentByTag("MORE");
            if (moreFrag != null) {
                tx.remove(moreFrag);
            }
            if (navIconMoreImg != null) navIconMoreImg.setImageResource(R.drawable.yingyong);
            isShowingMore = false;
        }
    }
    /**
     * 切换喊话页：显示/隐藏 SpeakFragment
     */
    private void toggleSpeakPage() {
        FragmentManager fm = getSupportFragmentManager();
        Fragment mainFrag = fm.findFragmentByTag("NAV_MAIN");
        if (mainFrag == null) {
            Log.w(TAG, "toggleSpeakPage: main fragment missing, abort");
            return;
        }
        FragmentTransaction tx = fm.beginTransaction();

        // 如果当前在喊话页，则关闭它
        if (isShowingSpeak) {
            Fragment speakFrag = fm.findFragmentByTag("SPEAK");
            if (speakFrag != null) {
                tx.remove(speakFrag);
                speakFragment = null;
            }
            isShowingSpeak = false;
            // 恢复喊话图标
            if (navIconSpeakImg != null) navIconSpeakImg.setImageResource(R.drawable.hanhua);
            if (navIconSpeakText != null) navIconSpeakText.setText("报站");

            // 同时清理其他非主页页面
            cleanupOtherPages(tx);

            tx.show(mainFrag);
            tx.commit();
        } else {
            // 不在喊话页：先处理其他非主页页面
            cleanupOtherPages(tx);

            // 隐藏主页
            tx.hide(mainFrag);
            // 创建喊话页
            speakFragment = SpeakFragment.newInstance();
            tx.add(R.id.nav_content_container, speakFragment, "SPEAK");
            // 同步半径值到 Fragment
            speakFragment.setEnterStationRadius((float) enterStationRadius);
            speakFragment.setExitStationRadius((float) exitStationRadius);
            // 监听半径变化，同步回 Activity
            speakFragment.setOnRadiusChangedListener(new SpeakFragment.OnRadiusChangedListener() {
                @Override
                public void onEnterRadiusChanged(float radius) {
                    enterStationRadius = radius;
                }

                @Override
                public void onExitRadiusChanged(float radius) {
                    exitStationRadius = radius;
                }
            });
            // 监听距离模式点击
            speakFragment.initDistanceModeToggle(isStraightLine -> {
                currentDistanceMode = isStraightLine ? DistanceMode.STRAIGHT_LINE : DistanceMode.ALONG_ROUTE;
            });
            // 喊话图标变为主页图标
            if (navIconSpeakImg != null) navIconSpeakImg.setImageResource(R.drawable.ic_nav_home);
            if (navIconSpeakText != null) navIconSpeakText.setText("主页");
            isShowingSpeak = true;
            tx.commit();
        }
    }

    /** 当前是否显示消息页 */
    private boolean isShowingMessage = false;

    /**
     * 切换消息页：显示/隐藏 MessageFragment
     */
    private void toggleMessagePage() {
        FragmentManager fm = getSupportFragmentManager();
        Fragment mainFrag = fm.findFragmentByTag("NAV_MAIN");
        if (mainFrag == null) {
            Log.w(TAG, "toggleMessagePage: main fragment missing, abort");
            return;
        }
        FragmentTransaction tx = fm.beginTransaction();

        if (isShowingMessage) {
            // 关闭消息页
            Fragment messageFrag = fm.findFragmentByTag("MESSAGE");
            if (messageFrag != null) {
                tx.remove(messageFrag);
            }
            isShowingMessage = false;
            if (navIconMessageImg != null) navIconMessageImg.setImageResource(R.drawable.xiaoxi);
            if (navIconMessageText != null) navIconMessageText.setText("消息");

            // ✅ 清理所有其他页面
            cleanupOtherPages(tx);

            tx.show(mainFrag);
            tx.commitNow();
        } else {
            // 打开消息页前先清理所有其他页面
            cleanupOtherPages(tx);

            tx.hide(mainFrag);
            MessageFragment messageFragment = MessageFragment.newInstance(currentNotificationText);
            tx.add(R.id.nav_content_container, messageFragment, "MESSAGE");
            if (navIconMessageImg != null) navIconMessageImg.setImageResource(R.drawable.ic_nav_home);
            if (navIconMessageText != null) navIconMessageText.setText("主页");
            isShowingMessage = true;
            tx.commitNow();
        }
    }

    private void toggleNavigationPage() {
        FragmentManager fm = getSupportFragmentManager();
        Fragment mainFrag = fm.findFragmentByTag("NAV_MAIN");
        if (mainFrag == null) {
            Log.w(TAG, "toggleNavigationPage: main fragment missing, abort");
            return;
        }
        FragmentTransaction tx = fm.beginTransaction();

        if (isShowingMapSettings) {
            // 切回主页
            Fragment settingsFrag = fm.findFragmentByTag("MAP_SETTINGS");
            if (settingsFrag != null) {
                tx.remove(settingsFrag);
            }
            tx.show(mainFrag);
            // 恢复地图图标
            if (navIconMapImg != null) navIconMapImg.setImageResource(R.drawable.huibao);
            if (navIconMapText != null) navIconMapText.setText("地图");
            isShowingMapSettings = false;
        } else {
            // 先清理其他非主页页面
            cleanupOtherPages(tx);

            // 切到地图设置页
            tx.hide(mainFrag);
            MapSettingsFragment mapSettingsFragment = new MapSettingsFragment();
            tx.add(R.id.nav_content_container, mapSettingsFragment, "MAP_SETTINGS");
            // 地图图标变为主页图标
            if (navIconMapImg != null) navIconMapImg.setImageResource(R.drawable.ic_nav_home);
            if (navIconMapText != null) navIconMapText.setText("主页");
            isShowingMapSettings = true;
        }
        tx.commit();
    }
    /** 当前线路公告内容 */
    private String currentNotificationText = null;
    /**
     * 切换排班页：显示/隐藏 ScheduleFragment
     */
    private void toggleSchedulePage() {
        FragmentManager fm = getSupportFragmentManager();
        Fragment mainFrag = fm.findFragmentByTag("NAV_MAIN");
        if (mainFrag == null) {
            Log.w(TAG, "toggleSchedulePage: main fragment missing, abort");
            return;
        }
        FragmentTransaction tx = fm.beginTransaction();

        if (isShowingSchedule) {
            // 当前在排班页：销毁排班页，显示主页，恢复排班图标
            Fragment scheduleFrag = fm.findFragmentByTag("SCHEDULE");
            if (scheduleFrag != null) {
                tx.remove(scheduleFrag);
            }
            tx.show(mainFrag);
            // 恢复排班图标
            if (navIconScheduleImg != null) navIconScheduleImg.setImageResource(R.drawable.paiban);
            if (navIconScheduleText != null) navIconScheduleText.setText("排班");
            isShowingSchedule = false;
            tx.commit();
        } else {
            // 先清理其他非主页页面
            cleanupOtherPages(tx);

            // 隐藏主页
            tx.hide(mainFrag);
            ScheduleFragment scheduleFragment = ScheduleFragment.newInstance();
            tx.add(R.id.nav_content_container, scheduleFragment, "SCHEDULE");
            // 排班图标变为主页图标
            if (navIconScheduleImg != null) navIconScheduleImg.setImageResource(R.drawable.ic_nav_home);
            if (navIconScheduleText != null) navIconScheduleText.setText("主页");
            isShowingSchedule = true;
            // 执行事务
            tx.commit();
            // 确保 Fragment 视图创建后加载数据
            fm.executePendingTransactions();
            scheduleFragment.loadData(busApiClient, getCurrentDirectionData(), lineName);
        }
    }

    private void initData() {
        busApiClient = new BusApiClient();

        // 查询线路通知（高德线路无对应官方公告，跳过）
        if (!fromAmap) {
            queryLineNotification();
        }

        // 查询公交线路详情：高德来源走二次 lineId 查询，其余走诸暨官方接口
        if (fromAmap && amapLineId != null && !amapLineId.isEmpty()) {
            queryAmapBusLineDetail();
        } else {
            queryBusLineDetail();
        }
    }

    private void queryLineNotification() {
        try {
            busApiClient.queryLineNotification(lineName, new BusApiClient.ApiCallback<>() {
                @Override
                public void onSuccess(BusApiClient.LineNotificationResponse response) {
                    try {
                        if (response == null || response.data == null) {
                            Log.e(TAG + "-BusInfo-", "公告-无数据");
                            return;
                        }
                        if (!"200".equals(response.code)) {
                            Log.e(TAG + "-BusInfo-", "公告-状态码错误：" + response.code);
                            return;
                        }
                        // 保存公告内容
                        currentNotificationText = response.data.text;
                        if (response.data.hasNotification) {
                            navHasNotification.setText("1");
                            navHasNotification.setVisibility(View.VISIBLE);
                            runOnUiThread(() -> {
                                try {
                                    LinearLayout noticeBar = findViewById(R.id.notice_bar);
                                    noticeBar.setVisibility(View.VISIBLE);
                                    noticeText.setText(HtmlParser.htmlToFormattedText(response.data.text));
                                    noticeBar.setOnClickListener(v -> {
                                        try {
                                            showFullNoticeDialog(response.data.text);
                                        } catch (Exception e) {
                                            Log.e(TAG, "显示公告详情失败", e);
                                        }
                                    });
                                } catch (Exception e) {
                                    Log.e(TAG, "更新公告UI失败", e);
                                }
                            });
                        }
                    } catch (Exception e) {
                        Log.e(TAG + "-BusInfo-", "处理公告数据失败", e);
                    }
                }

                @Override
                public void onError(BusApiClient.BusApiException e) {
                    Log.e(TAG + "-BusInfo-", "公告-网络请求失败：" + e.getMessage(), e);
                }
            });
        } catch (Exception e) {
            Log.e(TAG, "查询线路通知异常", e);
        }
    }

    private void queryBusLineDetail() {
        try {
            if (lineID != null && lineID.startsWith("test_line_")) {
                loadTestData();
                return;
            }

            busApiClient.queryBusLineDetail(lineName, 1, new BusApiClient.ApiCallback<>() {
                @Override
                public void onSuccess(BusApiClient.BusLineDetailResponse response) {
                    try {
                        cachedResponse = response;
                        officialCoordSnapshot.clear();

                        if (response == null || response.data == null) {
                            Log.e(TAG + "-BusInfo-", "公交线路-无数据");
                            return;
                        }
                        if (!"200".equals(response.code)) {
                            Log.e(TAG + "-BusInfo-", "公交线路-状态码错误：" + response.code);
                            return;
                        }

                        isTwoWayLine = (response.data.up != null && response.data.down != null);

                        if (lineID != null) {
                            if (response.data.up != null && lineID.equals(response.data.up.id)) {
                                currentDirection = 1;
                            } else if (response.data.down != null && lineID.equals(response.data.down.id)) {
                                currentDirection = 2;
                            }
                        } else if (isTwoWayLine && startStation != null && endStation != null) {
                            if (startStation.equals(response.data.up.startStation) && endStation.equals(response.data.up.endStation)) {
                                currentDirection = 1;
                            } else if (startStation.equals(response.data.down.startStation) && endStation.equals(response.data.down.endStation)) {
                                currentDirection = 2;
                            }
                        } else if (!isTwoWayLine) {
                            if (response.data.up != null) {
                                currentDirection = 1;
                            } else if (response.data.down != null) {
                                currentDirection = 2;
                            }
                        }

                        runOnUiThread(() -> {
                            try {
                                // 诸暨沿用原规则：单向线路视为环线展示（高德分支已单独判定）
                                boolean isLoop = !isTwoWayLine;
                                navigationMainFragment.setLoopLine(isLoop);
                                navigationMainFragment.setCanSwapDirection(isTwoWayLine);
                                if (isLoop) {
                                    navigationMainFragment.updateRouteNo(lineName + "（环线）");
                                }

                                showDirection();
                            } catch (Exception e) {
                                Log.e(TAG, "更新线路详情UI失败", e);
                            }
                        });
                    } catch (Exception e) {
                        Log.e(TAG + "-BusInfo-", "处理公交线路数据失败", e);
                    }
                }

                @Override
                public void onError(BusApiClient.BusApiException e) {
                    Log.e(TAG + "-BusInfo-", "获取公交线路失败: " + e.getMessage(), e);
                }
            });
        } catch (Exception e) {
            Log.e(TAG, "查询公交线路详情异常", e);
        }
    }

    /**
     * 高德（非诸暨）线路详情：按 lineId 二次查询（BY_LINE_ID, extensions=all），
     * 将 BusLineItem 映射进统一的 BusLineDetailResponse 模型（data.up/down），
     * 使下游 showDirection / realTimeManager / busLineView / NavigationMainFragment 无需改动即可复用。
     * <p>单向线路不展示环线标记（环线需起终点站名相同才判定），满足「单向≠环线」的需求；
     * 双向线路（起终点站名不同）合成下行=上行反序，支持换向。
     * 实时车位置为诸暨专属接口，高德线路无对应源，故不启动实时追踪（配不到的数据先空着）。</p>
     */
    private void queryAmapBusLineDetail() {
        try {
            try {
                ServiceSettings.updatePrivacyShow(this, true, true);
                ServiceSettings.updatePrivacyAgree(this, true);
            } catch (Throwable t) {
                Log.e(TAG, "高德隐私协议设置失败", t);
            }

            // 高德按「线路名」(BY_LINE_NAME) 查询才会一次返回往返两个方向；
            // BY_LINE_ID 只返回当前这一个方向（之前日志看到 size()=1 正是这个原因）。
            // 用线路基础名（去掉 "(起点--终点)" 后缀）查询，extensions="all" 时每个方向都带完整站点与坐标。
            // lineName 不可用时退回按 ID 查询（仅单方向）。
            String queryName = (lineName != null) ? lineName.replaceAll("\\(.*\\)", "").trim() : "";
            BusLineQuery query;
            if (!queryName.isEmpty()) {
                query = new BusLineQuery(queryName, BusLineQuery.SearchType.BY_LINE_NAME, amapCity);
            } else {
                query = new BusLineQuery(amapLineId, BusLineQuery.SearchType.BY_LINE_ID, amapCity);
            }
            query.setPageSize(20);
            // 高德搜索 SDK 自 5.2.1 起页码从 1 开始（当前 9.5.0），传 0 会返回空结果
            query.setPageNumber(1);
            // extensions="all" 才会返回站点列表（getBusStations）与路线坐标（getDirectionsCoordinates）
            query.setExtensions("all");

            final BusLineSearch search;
            try {
                search = new BusLineSearch(this, query);
            } catch (AMapException e) {
                Log.e(TAG + "-BusInfo-", "高德详情搜索构造失败", e);
                runOnUiThread(() -> Toast.makeText(this, "高德线路加载失败", Toast.LENGTH_SHORT).show());
                return;
            }

            search.setOnBusLineSearchListener((result, rCode) -> {
                if (rCode != 1000 || result == null || result.getBusLines() == null || result.getBusLines().isEmpty()) {
                    Log.e(TAG + "-BusInfo-", "高德线路详情查询失败 rCode=" + rCode + " amapLineId=" + amapLineId);
                    runOnUiThread(() -> Toast.makeText(BusLineDetailActivity.this, "高德线路加载失败", Toast.LENGTH_SHORT).show());
                    return;
                }
                // 高德按线路名查询会一次返回该线路往返两个方向（各自带完整站点与坐标），
                // 分别作为上行/下行；仅 1 个则为单向（环线或单方向）。
                List<BusLineItem> lines = result.getBusLines();
                // 关键日志：确认高德返回的方向数量及每个方向的 id/起终点
                Log.i(TAG + "-BusInfo-", "高德返回方向数量 busLines.size()=" + lines.size()
                        + " amapLineId=" + amapLineId);
                for (int k = 0; k < lines.size(); k++) {
                    BusLineItem it = lines.get(k);
                    Log.i(TAG + "-BusInfo-", "  方向[" + k + "] id=" + safe(it.getBusLineId())
                            + " name=" + safe(it.getBusLineName())
                            + " 起点=" + safe(it.getOriginatingStation())
                            + " 终点=" + safe(it.getTerminalStation())
                            + " 站点数=" + (it.getBusStations() != null ? it.getBusStations().size() : 0));
                }

                BusLineItem upItem, downItem;
                if (lines.size() >= 2) {
                    upItem = lines.get(0);
                    downItem = lines.get(1);
                } else {
                    upItem = lines.get(0);
                    downItem = null;
                }
                cachedResponse = buildAmapResponse(upItem, downItem);
                if (cachedResponse == null || cachedResponse.data == null) {
                    Log.e(TAG + "-BusInfo-", "高德线路映射结果为空");
                    return;
                }

                // 环线判定：只有一个方向且其起终点站名相同；否则有下行即双向，可换向。
                // 单向非环线不显示环线标记、也不可换向。
                boolean hasDown = downItem != null;
                String oSt = upItem.getOriginatingStation();
                String tSt = upItem.getTerminalStation();
                boolean isLoop = !hasDown && oSt != null && tSt != null && oSt.equals(tSt);
                isTwoWayLine = !isLoop && hasDown;

                // 默认方向：优先用点击的 amapLineId 命中具体方向，其次用传入起终点匹配，再否则上行。
                if (amapLineId != null && downItem != null && amapLineId.equals(downItem.getBusLineId())) {
                    currentDirection = 2;
                } else if (startStation != null && endStation != null && isTwoWayLine) {
                    BusApiClient.BusLineDirection up = cachedResponse.data.up;
                    BusApiClient.BusLineDirection down = cachedResponse.data.down;
                    if (up != null && startStation.equals(up.startStation) && endStation.equals(up.endStation)) {
                        currentDirection = 1;
                    } else if (down != null && startStation.equals(down.startStation) && endStation.equals(down.endStation)) {
                        currentDirection = 2;
                    } else {
                        currentDirection = 1;
                    }
                } else {
                    currentDirection = 1;
                }

                // 同步 lineID，供换向后 POV 跳转等场景使用
                lineID = getCurrentDirectionId();

                runOnUiThread(() -> {
                    try {
                        if (navigationMainFragment != null) {
                            navigationMainFragment.setLoopLine(isLoop);
                            navigationMainFragment.setCanSwapDirection(isTwoWayLine);
                            if (isLoop) {
                                navigationMainFragment.updateRouteNo(lineName + "（环线）");
                            }
                        }
                        showDirection();
                    } catch (Exception e) {
                        Log.e(TAG, "更新高德线路UI失败", e);
                    }
                });
            });
            search.searchBusLineAsyn();
        } catch (Exception e) {
            Log.e(TAG, "查询高德线路详情异常", e);
        }
    }

    /**
     * 将高德单个 BusLineItem（一个方向）映射为统一的 BusLineDirection。
     * 高德搜索同一条线路会分别返回上行/下行两个 BusLineItem，各自带完整的站点与路线坐标，
     * 直接映射即可，无需反排合成。
     */
    private BusApiClient.BusLineDirection mapAmapItemToDirection(BusLineItem item, String dirIdSuffix) {
        if (item == null) return null;

        // 高德 getBusStations() 已按途经顺序（起点 -> 终点）返回，直接 1 基编号，不做反排。
        List<BusApiClient.BusLineStation> stations = mapAmapStations(item.getBusStations());
        String geometry = buildGeometry(item.getDirectionsCoordinates());
        String first = formatAmapTime(item.getFirstBusTime());
        String last = formatAmapTime(item.getLastBusTime());
        float price = 0f;
        try {
            price = item.getTotalPrice();
        } catch (Throwable ignore) {
        }
        // 高德 getDistance() 返回单位即为公里（实测 ~16.207 对应 16 公里线路），
        // lineLength 约定为公里整数，直接四舍五入即可。
        int lengthM = 0;
        try {
            lengthM = (int) Math.round(item.getDistance());
        } catch (Throwable ignore) {
        }

        BusApiClient.BusLineDirection dir = new BusApiClient.BusLineDirection();
        // 用高德该方向真实线路 ID（BY_LINE_NAME 会返回两个独立方向的各自 ID），便于 POV/坐标匹配；
        // 取不到时退回合成 ID。
        String realId = safe(item.getBusLineId());
        dir.id = realId.isEmpty() ? ((amapLineId != null ? amapLineId : "") + dirIdSuffix) : realId;
        dir.startStation = safe(item.getOriginatingStation());
        dir.endStation = safe(item.getTerminalStation());
        dir.startFirst = first;
        dir.startLast = last;
        dir.totalPrice = price;
        dir.lineLength = lengthM;
        dir.hasCj = 0;
        dir.geometry = geometry;
        dir.stationList = stations;
        // 高德线路类型（中文，如「普通公交」「地铁」「机场大巴」等）；非诸暨线路据此判断是否普通公交
        String busType = "";
        try {
            busType = item.getBusLineType();
        } catch (Throwable ignore) {
        }
        dir.lineTypeName = safe(busType);
        return dir;
    }

    /** 将两个方向的高德 BusLineItem 组装为统一的 BusLineDetailResponse（无下行时 down=null）。 */
    private BusApiClient.BusLineDetailResponse buildAmapResponse(BusLineItem upItem, BusLineItem downItem) {
        BusApiClient.BusLineDetailResponse resp = new BusApiClient.BusLineDetailResponse();
        resp.code = "200";
        resp.data = new BusApiClient.BusLineDetailData();
        resp.data.lineName = lineName != null ? lineName : safe(upItem.getBusLineName());
        resp.data.areaCode = safe(upItem.getCityCode());
        resp.data.up = mapAmapItemToDirection(upItem, "_1");
        resp.data.down = (downItem != null) ? mapAmapItemToDirection(downItem, "_2") : null;
        return resp;
    }

    /** 高德站点列表 -> 统一 BusLineStation 列表（坐标取高德 GCJ-02，与地图一致）。 */
    private static List<BusApiClient.BusLineStation> mapAmapStations(List<BusStationItem> src) {
        List<BusApiClient.BusLineStation> out = new ArrayList<>();
        if (src == null) return out;
        int order = 0;
        for (BusStationItem st : src) {
            if (st == null) continue;
            BusApiClient.BusLineStation s = new BusApiClient.BusLineStation();
            s.stationName = st.getBusStationName();
            s.id = String.valueOf(order + 1);
            s.stationOrder = order + 1;
            LatLonPoint p = st.getLatLonPoint();
            double lat = p != null ? p.getLatitude() : 0;
            double lon = p != null ? p.getLongitude() : 0;
            s.lat = lat;
            s.lng = lon;
            // poiOrigin* 作为「官方原始坐标」供地图叠加；高德来源即其自身坐标
            s.poiOriginLat = lat;
            s.poiOriginLon = lon;
            out.add(s);
            order++;
        }
        return out;
    }

    /** 将高德路线坐标点（GCJ-02）拼成 geometry 字符串：lng,lat;lng,lat;... */
    private static String buildGeometry(List<LatLonPoint> pts) {
        if (pts == null || pts.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (LatLonPoint p : pts) {
            if (p == null) continue;
            sb.append(p.getLongitude()).append(',').append(p.getLatitude()).append(';');
        }
        return sb.toString();
    }

    /** 高德首/末班车时间为 Date 类型，格式化为 "HH:mm:ss" 以兼容现有解析逻辑。 */
    private static String formatAmapTime(Date date) {
        if (date == null) return "";
        SimpleDateFormat sdf = new SimpleDateFormat("HH:mm:ss", Locale.CHINA);
        return sdf.format(date);
    }

    private static String safe(String s) {
        return s != null ? s : "";
    }

    private void swapDirection() {
        if (!isTwoWayLine) return;

        currentDirection = (currentDirection == 1) ? 2 : 1;
        // ⭐ 换向后同步更新 lineID，否则启动 CameraActivity 时 putExtra("line_id", lineID)
        //    传的还是旧方向 id，POV 页面 selectCurrentDirection() 会用 lineId 匹配回旧方向
        lineID = getCurrentDirectionId();
        trackedVehiclePlate = null;
        // ⭐ 换向后重置 fragment 显示状态
        lastFragmentDisplayStationOrder = -2;
        lastFragmentDisplayIsArrived = false;
        // ⭐ 换向后停止地图跟随（下一次 refresh 会基于新方向重新设）
        if (navigationMainFragment != null && navigationMainFragment.getNavigation() != null) {
            navigationMainFragment.getNavigation().clearFollowedVehicle();
        }
        Log.e(TAG + "-BusInfo-", "切换方向到: " + (currentDirection == 1 ? "上行" : "下行"));
        updateStartEndStations();
        showDirection();

        applyWelcomeText();

        if (currentAnnounceMode == AnnounceMode.GPS) {
            GpsWarmingUp.removeListener(gpsActivityListener);
            lastAnnouncedStationIndex = -1;
            isInsideStationRadius = false;
            lastInsideStationIndex = -1;
            insideStationMinDistance = Double.MAX_VALUE;
            gpsCurrentStationIndex = -1;
            committedStationIndex = -1;
            realTimeManager.stopTracking();
            if (!fromAmap) {
                realTimeManager.startTracking(getCurrentDirectionId(), this);
            }
            GpsWarmingUp.addListener(gpsActivityListener);
            GpsWarmingUp.addSatelliteListener(satelliteCountListener);
            Location lastLocation = GpsWarmingUp.getLastKnownLocation();
            if (lastLocation != null) {
                // post 到 GPS 后台线程，避免重计算阻塞主线程
                final Location snapshot = lastLocation;
                GpsWarmingUp.postToGpsThread(() -> handleGpsLocation(snapshot));
            }
        }
    }

    private void updateStartEndStations() {
        if (cachedResponse == null || cachedResponse.data == null) return;

        BusApiClient.BusLineDirection lineDirection = getCurrentDirectionData();

        if (lineDirection != null) {
            runOnUiThread(() -> {
                if (endStationNameView != null) {
                    endStationNameView.setText(lineDirection.endStation);
                }
                if (endStationEnNameView != null) {
                    String enName = VoicePackManager.getInstance(this)
                            .getStationEnglish(lineDirection.endStation);
                    endStationEnNameView.setText(enName != null ? enName : "");
                }
                startStation = lineDirection.startStation;
                endStation = lineDirection.endStation;
                if (navigationMainFragment != null) {
                    navigationMainFragment.updateDirection(lineDirection.endStation);
                }
            });
        }
    }

    private BusApiClient.BusLineDirection getCurrentDirectionData() {
        Log.d(TAG, "getCurrentDirectionData: currentDirection=" + currentDirection);

        if (cachedResponse == null || cachedResponse.data == null) {
            Log.w(TAG, "getCurrentDirectionData: cachedResponse或data为null");
            return null;
        }

        if (currentDirection == 1 && cachedResponse.data.up != null) {
            Log.d(TAG, "返回上行数据，stationList size=" +
                    (cachedResponse.data.up.stationList == null ? "null" : cachedResponse.data.up.stationList.size()));
            return cachedResponse.data.up;
        } else if (currentDirection == 2 && cachedResponse.data.down != null) {
            Log.d(TAG, "返回下行数据，stationList size=" +
                    (cachedResponse.data.down.stationList == null ? "null" : cachedResponse.data.down.stationList.size()));
            return cachedResponse.data.down;
        }

        Log.w(TAG, "getCurrentDirectionData: 未找到对应方向的数据");
        return null;
    }

    @SuppressLint("SetTextI18n")
    private void showDirection() {
        BusApiClient.BusLineDirection lineDirection = getCurrentDirectionData();
        // 添加日志
        Log.d(TAG, "=== showDirection 开始 ===");
        Log.d(TAG, "currentDirection = " + currentDirection);
        Log.d(TAG, "cachedResponse = " + (cachedResponse == null ? "null" : "not null"));
        if (lineDirection == null) {
            Log.e(TAG + "-BusInfo-", "显示方向失败: 方向数据为空");
            Log.d(TAG, "cachedResponse.data.up = " + (cachedResponse != null && cachedResponse.data.up != null ? "not null" : "null"));
            Log.d(TAG, "cachedResponse.data.down = " + (cachedResponse != null && cachedResponse.data.down != null ? "not null" : "null"));
            return;
        }
        Log.d(TAG, "lineDirection.id = " + lineDirection.id);
        Log.d(TAG, "lineDirection.stationList size = " + (lineDirection.stationList == null ? "null" : lineDirection.stationList.size()));

        // ⭐ 先把票价提示拼进轮播并立刻显示首页文案：放在最前面，
        //    避免后面的 UI 更新（地图、站点列表等）一旦抛异常就把轮播文案一起跳过。
        updatePriceTips(lineDirection);
        startTipsAnimation();
        applyWelcomeText();

        if (navigationMainFragment != null) {
            navigationMainFragment.setLineData(lineDirection, isTwoWayLine, currentDirection);
        }
        // 更新导航卡片的方向（终点站）
        if (navigationMainFragment != null && lineDirection.endStation != null) {
            navigationMainFragment.updateDirection(lineDirection.endStation);
        }

        if (realTimeManager != null) {
            realTimeManager.stopTracking();
        }

        routePoints = io.sgr.geometry.utils.RouteGeometryUtils.parseGeometry(lineDirection.geometry);

        // 在高德地图上绘制路线（GCJ-02 坐标，与高德原生坐标系一致）
        if (navigationMainFragment != null && routePoints != null && !routePoints.isEmpty()) {
            java.util.List<com.amap.api.maps.model.LatLng> mapPoints = new java.util.ArrayList<>();
            for (io.sgr.geometry.Coordinate c : routePoints) {
                // routePoints 已经是 GCJ-02 坐标，可直接使用
                mapPoints.add(new com.amap.api.maps.model.LatLng(c.getLat(), c.getLng()));
            }
            if (navigationMainFragment != null) {
                navigationMainFragment.drawRoute(mapPoints);
            }
        }

        updateAccessibilityTag(lineDirection);
        updateBusTimes(lineDirection);
        updateRouteSummary(lineDirection);
        updateTicketPrice();
        setupStationList(lineDirection);
        Log.d(TAG, "setupStationList 调用完成");
    }

    private void showScheduleForDirection(BusApiClient.BusLineDirection lineDirection) {
        try {
            busApiClient.getBusLinePlanTime(lineDirection.id, new BusApiClient.ApiCallback<BusApiClient.BusLinePlanTimeResponse>() {
                @Override
                public void onSuccess(BusApiClient.BusLinePlanTimeResponse response) {
                    try {
                        if (response == null || response.data == null) {
                            Log.e(TAG + "-BusInfo-", "时刻表-无数据");
                            runOnUiThread(() -> Toast.makeText(BusLineDetailActivity.this, "时刻表数据为空", Toast.LENGTH_SHORT).show());
                            return;
                        }
                        if (!"200".equals(response.code)) {
                            Log.e(TAG + "-BusInfo-", "时刻表-状态码错误：" + response.code);
                            runOnUiThread(() -> Toast.makeText(BusLineDetailActivity.this, "时刻表获取失败：" + response.code, Toast.LENGTH_SHORT).show());
                            return;
                        }
                        runOnUiThread(() -> {
                            try {
                                showScheduleDialog(response.data);
                            } catch (Exception e) {
                                Log.e(TAG, "显示时刻表失败", e);
                                Toast.makeText(BusLineDetailActivity.this, "显示时刻表失败", Toast.LENGTH_SHORT).show();
                            }
                        });
                    } catch (Exception e) {
                        Log.e(TAG + "-BusInfo-", "处理时刻表数据失败", e);
                        runOnUiThread(() -> Toast.makeText(BusLineDetailActivity.this, "处理时刻表数据失败", Toast.LENGTH_SHORT).show());
                    }
                }

                @Override
                public void onError(BusApiClient.BusApiException e) {
                    Log.e(TAG + "-BusInfo-", "时刻表-请求失败：" + e.getMessage(), e);
                    runOnUiThread(() -> Toast.makeText(BusLineDetailActivity.this, "时刻表请求失败：" + e.getMessage(), Toast.LENGTH_SHORT).show());
                }
            });
        } catch (Exception e) {
            Log.e(TAG, "获取时刻表异常", e);
        }
    }

    private void updateAccessibilityTag(BusApiClient.BusLineDirection lineDirection) {
        runOnUiThread(() -> {
            if (lineDirection.hasCj == 1) {
                accessibilityIcon.setVisibility(View.VISIBLE);
            } else {
                accessibilityIcon.setVisibility(View.GONE);
            }
        });
    }

    private void updateBusTimes(BusApiClient.BusLineDirection lineDirection) {
        // 不再需要 findViewById，改为通过 Fragment 更新
        try {
            // 解析原始时间 00:00:00
            SimpleDateFormat inputFormat = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
            // 输出格式 00:00
            SimpleDateFormat outputFormat = new SimpleDateFormat("HH:mm", Locale.getDefault());

            Date firstDate = inputFormat.parse(lineDirection.startFirst);
            Date lastDate = inputFormat.parse(lineDirection.startLast);

            String firstBusTimeStr = outputFormat.format(firstDate);
            String lastBusTimeStr = outputFormat.format(lastDate);

            // 通过 Fragment 更新首末班车时间
            if (navigationMainFragment != null) {
                navigationMainFragment.updateFirstBusTime(firstBusTimeStr);
                navigationMainFragment.updateLastBusTime(lastBusTimeStr);
            }
        } catch (ParseException e) {
            e.printStackTrace();
            // 解析失败时使用原值或截取
            if (navigationMainFragment != null) {
                navigationMainFragment.updateFirstBusTime(lineDirection.startFirst);
                navigationMainFragment.updateLastBusTime(lineDirection.startLast);
            }
        }
    }

    private void updateRouteSummary(BusApiClient.BusLineDirection lineDirection) {
        // 通过 Fragment 更新总里程
        if (navigationMainFragment != null && lineDirection.lineLength > 0) {
            navigationMainFragment.updateRouteSummary(String.valueOf(lineDirection.lineLength));
        }
    }

    private void updateTicketPrice() {
        BusApiClient.BusLineDirection lineDirection = getCurrentDirectionData();
        // 接口没返回票价（totalPrice <= 0）时不猜数值，车机直接显示 "--"
        double price = lineDirection == null ? 0 : lineDirection.totalPrice;
        priceText = price > 0 ? String.format(Locale.getDefault(), "%.2f", price) : "--";
        if (navigationMainFragment != null) {
            navigationMainFragment.updatePriceText(priceText);
        }
    }

    private void setupStationList(BusApiClient.BusLineDirection lineDirection) {
        // 添加日志1: 检查传入数据
        Log.d(TAG, "=== setupStationList 开始 ===");
        Log.d(TAG, "lineDirection = " + (lineDirection == null ? "null" : "not null"));

        if (lineDirection == null) {
            Log.e(TAG, "setupStationList: lineDirection 为 null");
            return;
        }

        Log.d(TAG, "lineDirection.id = " + lineDirection.id);
        Log.d(TAG, "lineDirection.stationList = " + (lineDirection.stationList == null ? "null" : "size=" + lineDirection.stationList.size()));

        if (lineDirection.stationList == null || lineDirection.stationList.isEmpty()) {
            Log.w(TAG + "-BusInfo-", "无站点数据，stationList size=" +
                    (lineDirection.stationList == null ? "null" : lineDirection.stationList.size()));
            return;
        }

        runOnUiThread(() -> {
            try {
                Log.d(TAG, "runOnUiThread: 开始更新UI");

                busLineView = findViewById(R.id.bus_line_view);
                stationScrollView = findViewById(R.id.station_scroll_view);

                Log.d(TAG, "busLineView = " + busLineView);
                Log.d(TAG, "stationScrollView = " + stationScrollView);

                if (busLineView == null) {
                    Log.e(TAG, "busLineView 为 null，请检查布局文件 activity_bus_line_details.xml");
                } else {
                    // ⭐ 补应用 GPS/网络模式：busLineView 在 setupStationList 才 findViewById，
                    // 而 updateAnnounceModeState（设 GPS 模式）在它初始化前就已执行，
                    // 当时 busLineView==null 被跳过，导致垂直列表进不了 GPS 模式（点站点仍变红）。
                    // 这里绑定后立即按当前模式补应用一次（与 NavigationMainFragment.onViewCreated 的
                    // 补应用逻辑保持一致），后续方向切换也靠此保持模式正确。
                    boolean gps = (currentAnnounceMode == AnnounceMode.GPS);
                    busLineView.setGpsMode(gps);
                }
                if (stationScrollView == null) {
                    Log.e(TAG, "stationScrollView 为 null，请检查布局文件 activity_bus_line_details.xml");
                }

                // 打印前3个站点信息
                for (int i = 0; i < Math.min(3, lineDirection.stationList.size()); i++) {
                    BusApiClient.BusLineStation station = lineDirection.stationList.get(i);
                    Log.d(TAG, String.format("站点[%d]: id=%s, name=%s, lat=%f, lon=%f, order=%d",
                            i, station.id, station.stationName, station.poiOriginLat, station.poiOriginLon, station.stationOrder));
                }

                busLineView.setStations(lineDirection.stationList);
                Log.d(TAG, "busLineView.setStations 完成");
                busLineView.post(() -> {
                    Log.d(TAG, "post: 强制重新测量布局");

                    // 方法1: 请求重新布局
                    stationScrollView.requestLayout();
                    busLineView.requestLayout();

                    // 方法2: 强制测量
                    int widthSpec = View.MeasureSpec.makeMeasureSpec(stationScrollView.getWidth(), View.MeasureSpec.EXACTLY);
                    int heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
                    busLineView.measure(widthSpec, heightSpec);

                    Log.d(TAG, "post完成: busLineView测量高度=" + busLineView.getMeasuredHeight());

                    // 方法3: 如果高度还是0，尝试使用WRAP_CONTENT
                    if (busLineView.getMeasuredHeight() == 0) {
                        Log.w(TAG, "busLineView高度为0，尝试设置LayoutParams");
                        android.view.ViewGroup.LayoutParams params = busLineView.getLayoutParams();
                        if (params != null) {
                            params.height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
                            busLineView.setLayoutParams(params);
                            busLineView.requestLayout();
                        }
                    }
                });
                busLineView.setOnStationClickListener(this::showStationDetails);
                busLineView.setOnGpsArrivalListener(this::scrollToStation);

                realTimeManager = new BusRealTimeManager(handler, lineDirection.stationList);
                // 实时车位置为诸暨专属接口；高德来源无对应实时源，不启动追踪（配不到的数据先空着）
                if (!fromAmap) {
                    realTimeManager.startTracking(lineDirection.id, BusLineDetailActivity.this);
                }
                // 首次进入该方向（覆盖应用前）快照官方原始坐标，供地图对比叠加；
                // 之后切回已覆盖方向时不再被就地改写影响
                if (!officialCoordSnapshot.containsKey(currentDirection) && lineDirection.stationList != null) {
                    List<LatLonPoint> snap = new ArrayList<>();
                    for (BusApiClient.BusLineStation s : lineDirection.stationList) {
                        snap.add(new LatLonPoint(s.poiOriginLat, s.poiOriginLon));
                    }
                    officialCoordSnapshot.put(currentDirection, snap);
                }
                // 若已启用高德坐标覆盖：直接套用该方向缓存，无需重新查询
                if (amapCoordEnabled) {
                    List<LatLonPoint> pts = amapCoordCache.get(currentDirection);
                    if (pts != null) realTimeManager.applyAmapCoordOverride(pts);
                }
                // 若已启用暨阳行坐标覆盖：直接套用该方向缓存，无需重新查询
                if (jyxCoordEnabled) {
                    List<LatLonPoint> pts = jyxCoordCache.get(currentDirection);
                    if (pts != null) realTimeManager.applyJyxCoordOverride(pts);
                }
                // 在地图上叠加站点位置（官方 + 高德覆盖对比）
                refreshStationMarkers();
                // 初始加载：启动 10 秒刷新倒计时（GPS 模式由 toggle 切到 GPS 时再处理）
                // 高德来源无实时车接口，不启动网络刷新
                if (!fromAmap && currentAnnounceMode == AnnounceMode.NETWORK) {
                    startNetworkRefreshCountdown();
                }

                // 初始化导航卡片的下一站
                if (navigationMainFragment != null && lineDirection.stationList != null && !lineDirection.stationList.isEmpty()) {
                    String firstStation = lineDirection.stationList.get(0).stationName;
                    if (firstStation != null) {
                        navigationMainFragment.updateNextStation(firstStation);
                        Log.d(TAG, "更新下一站: " + firstStation);
                    }
                }

                // 初始化导航卡片的方向（终点站）
                if (navigationMainFragment != null && lineDirection.endStation != null) {
                    navigationMainFragment.updateDirection(lineDirection.endStation);
                    Log.d(TAG, "更新方向(终点站): " + lineDirection.endStation);
                }

                String stationId = getIntent().getStringExtra("station_id");
                if (stationId != null && !stationId.isEmpty()) {
                    int position = findStationPositionById(stationId);
                    if (position != -1) {
                        busLineView.setSelectedPosition(position);
                        busLineView.post(() -> {
                            int stationHeight = 120;
                            int scrollY = position * stationHeight - busLineView.getHeight() / 2;
                            stationScrollView.smoothScrollTo(0, scrollY);
                        });
                        Log.d(TAG, "定位到指定站点: position=" + position + ", stationId=" + stationId);
                    }
                }
                if (navigationMainFragment != null) {
                    navigationMainFragment.setOnStationClickListener(this::showStationDetails);
                    navigationMainFragment.setOnGpsArrivalListener(this::scrollToStation);

                    // 如果有指定站点，选中它
                    stationId = getIntent().getStringExtra("station_id");
                    if (stationId != null && !stationId.isEmpty()) {
                        int position = findStationPositionById(stationId);
                        if (position != -1) {
                            navigationMainFragment.setSelectedPosition(position);
                        }
                    }
                }
                setupEtaList();
                Log.d(TAG, "=== setupStationList 完成 ===");
                checkLineVoicepackStatus();

            } catch (Exception e) {
                Log.e(TAG, "设置站点列表失败", e);
            }
        });
    }

    private void setupEtaList() {
        RecyclerView rvLiveVehicles = findViewById(R.id.rv_live_vehicles);
        rvLiveVehicles.setLayoutManager(new LinearLayoutManager(
                this,
                LinearLayoutManager.HORIZONTAL,
                false
        ));
        rvLiveVehicles.addItemDecoration(new RecyclerView.ItemDecoration() {
            @Override
            public void getItemOffsets(@NonNull Rect outRect, @NonNull View view, @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
                outRect.right = 12;
            }
        });
        busEtaAdapter = new BusEtaAdapter(etaItems, item -> {
        });
        rvLiveVehicles.setAdapter(busEtaAdapter);
    }

    // ==================== 语音包缺失检查与下载 ====================

    /**
     * 检查当前线路缺失语音包数量并更新状态条。
     * 在站点列表加载完成后调用。classifyMissing 涉及磁盘 md5 校验，放后台线程。
     * 已就绪时整个状态条隐藏，不显示"已就绪"。
     */
    private void checkLineVoicepackStatus() {
        if (llVoicepackStatus == null || tvVoicepackStatus == null) return;
        // 非诸暨（高德/fromAmap）地区：不展示语音包缺失/状态提示，整个状态条隐藏
        if (fromAmap) {
            llVoicepackStatus.setVisibility(View.GONE);
            if (btnVoicepackDetail != null) btnVoicepackDetail.setVisibility(View.GONE);
            return;
        }
        if (realTimeManager == null || realTimeManager.getStationList() == null) return;

        List<String> names = new ArrayList<>();
        for (BusApiClient.BusLineStation s : realTimeManager.getStationList()) {
            if (s != null && s.stationName != null && !s.stationName.isEmpty()) {
                names.add(s.stationName);
            }
        }
        voicepackStationNames = names;

        // 显示状态条：检查中
        llVoicepackStatus.setVisibility(View.VISIBLE);
        if (btnVoicepackDetail != null) btnVoicepackDetail.setVisibility(View.GONE);
        tvVoicepackStatus.setText("🔊 检查语音包中...");
        tvVoicepackStatus.setOnClickListener(null);

        // 注册统一状态监听（幂等）+ 主动触发拉取。状态机的重试/失败判定在事件回调中驱动刷新，
        // 覆盖"源遍历中不判失败、成功后即时统计、重试耗尽才判失败"。
        VoicePackManager vpm = VoicePackManager.getInstance(this);
        ensureVoicepackConfigListener(vpm);
        vpm.ensureConfigLoading();
    }

    /**
     * 注册配置状态监听（幂等）。统一入口：所有状态（LOADING/READY/FAILED）都在此刷新，
     * 由 VoicePackManager 状态机驱动，本页面不再自行轮询/重试。
     */
    private void ensureVoicepackConfigListener(VoicePackManager vpm) {
        if (voicepackConfigListener != null) return;
        voicepackConfigListener = state -> {
            // 回调在后台线程（executor/scheduler/注册线程），切回主线程
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                switch (state) {
                    case LOADING:
                        // 源遍历中/重试等待中：绝不显示失败，一直保持"加载中"
                        if (tvVoicepackStatus != null) {
                            tvVoicepackStatus.setText("🔊 语音包配置加载中...");
                        }
                        break;
                    case READY:
                        // 配置就绪：反注册一次性监听，走正常统计
                        unregisterVoicepackConfigListener(vpm);
                        renderLineVoicepackReady(vpm);
                        break;
                    case FAILED:
                        // 所有源遍历完且重试已耗尽：显示失败
                        if (tvVoicepackStatus != null) {
                            tvVoicepackStatus.setText("⚠️ 语音包配置加载失败");
                        }
                        break;
                }
            });
        };
        vpm.addConfigStateListener(voicepackConfigListener);
    }

    /** 反注册配置状态监听 */
    private void unregisterVoicepackConfigListener(VoicePackManager vpm) {
        if (voicepackConfigListener != null) {
            vpm.removeConfigStateListener(voicepackConfigListener);
            voicepackConfigListener = null;
        }
    }

    /** 配置就绪后渲染线路语音包统计（后台线程做磁盘 md5 校验） */
    private void renderLineVoicepackReady(VoicePackManager vpm) {
        final List<String> names = voicepackStationNames;
        if (names == null || names.isEmpty()) {
            if (tvVoicepackStatus != null) {
                tvVoicepackStatus.setText("🔊 线路暂无站点");
            }
            return;
        }
        new Thread(() -> {
            VoicePackManager.MissingStat stat = vpm.classifyMissing(names);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (stat == null) {
                    if (tvVoicepackStatus != null) {
                        tvVoicepackStatus.setText("⚠️ 语音包配置未就绪");
                    }
                    return;
                }
                lastMissingStat = stat;
                int missing = stat.notInRemote.size() + stat.notDownloaded.size() + stat.needUpdate.size();
                lastMissingCount = missing;
                if (missing == 0) {
                    // 已就绪：整个状态条隐藏
                    llVoicepackStatus.setVisibility(View.GONE);
                } else {
                    // 单行精简文案，详细分类放到"详情"对话框
                    String summary;
                    if (stat.notInRemote.size() > 0) {
                        summary = "⚠️ 缺 " + missing + " 个语音包（含 " + stat.notInRemote.size() + " 个远程未收录）";
                    } else {
                        summary = "⚠️ 缺 " + missing + " 个语音包（未下载 " + stat.notDownloaded.size()
                                + " · 需更新 " + stat.needUpdate.size() + "）";
                    }
                    tvVoicepackStatus.setText(summary);
                    tvVoicepackStatus.setOnClickListener(null);
                    // 仅在缺少语音包时显示详情按钮（下载入口已移入详情弹窗）
                    if (btnVoicepackDetail != null) btnVoicepackDetail.setVisibility(View.VISIBLE);
                }
            });
        }).start();
    }

    /**
     * 弹出语音包详情（现代底部弹窗）。
     * 顶部统计卡片 + 三分类明细 + 底部「下载全部缺失语音包」按钮（含进度条）。
     * 下载按钮已从此前的状态条移入本弹窗。
     */
    private void showVoicepackDetailDialog() {
        if (lastMissingStat == null) {
            Toast.makeText(this, "暂无详情", Toast.LENGTH_SHORT).show();
            return;
        }
        final VoicePackManager.MissingStat stat = lastMissingStat;
        final int total = stat.notInRemote.size() + stat.notDownloaded.size() + stat.needUpdate.size();

        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_voicepack_detail, null);
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        dialog.setContentView(dialogView);

        TextView tvTotal = dialogView.findViewById(R.id.tv_total_missing);
        TextView tvNotDownloaded = dialogView.findViewById(R.id.tv_not_downloaded);
        TextView tvNeedUpdate = dialogView.findViewById(R.id.tv_need_update);
        LinearLayout llGroups = dialogView.findViewById(R.id.ll_detail_groups);
        MaterialButton btnDownload = dialogView.findViewById(R.id.btn_download_all);
        ProgressBar pbDownload = dialogView.findViewById(R.id.pb_download);
        TextView tvHint = dialogView.findViewById(R.id.tv_download_hint);
        ImageButton btnClose = dialogView.findViewById(R.id.iv_close);

        tvTotal.setText(String.valueOf(total));
        tvNotDownloaded.setText(String.valueOf(stat.notDownloaded.size()));
        tvNeedUpdate.setText(String.valueOf(stat.needUpdate.size()));

        // 三分类卡片：仅展示非空分类
        addDetailGroup(llGroups, "未下载", stat.notDownloaded, "#1976D2");
        addDetailGroup(llGroups, "有更新", stat.needUpdate, "#FB8C00");
        addDetailGroup(llGroups, "远程不存在", stat.notInRemote, "#757575");

        // 含远程未收录项时，下载不可行，给出提示并禁用下载按钮
        final boolean hasUnavailable = !stat.notInRemote.isEmpty();
        if (hasUnavailable) {
            tvHint.setVisibility(View.VISIBLE);
            btnDownload.setText("无法下载（含远程未收录项）");
            btnDownload.setEnabled(false);
        }

        btnClose.setOnClickListener(v -> dialog.dismiss());
        btnDownload.setOnClickListener(v -> {
            if (voicepackDownloadingLine) return;
            startDownloadLineVoicepack(dialog, pbDownload, btnDownload);
        });

        dialog.show();
    }

    /** 在弹窗内追加一个分类卡片（标题 + 站名列表），分类为空则不添加 */
    private void addDetailGroup(LinearLayout parent, String title, List<String> names,
                                String titleColor) {
        if (parent == null || names == null || names.isEmpty()) return;

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(0, 0, 0, 10);
        card.setLayoutParams(cardLp);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        card.setBackgroundResource(R.drawable.bg_detail_group);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(title + "（" + names.size() + "）");
        tvTitle.setTextSize(14);
        tvTitle.setTextColor(Color.parseColor(titleColor));
        tvTitle.setTypeface(null, Typeface.BOLD);
        card.addView(tvTitle);

        TextView tvNames = new TextView(this);
        tvNames.setText(joinStationNames(names));
        tvNames.setTextSize(13);
        tvNames.setTextColor(ContextCompat.getColor(this, R.color.text_secondary));
        tvNames.setLineSpacing(dp(2), 1.0f);
        LinearLayout.LayoutParams namesLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        namesLp.setMargins(0, dp(4), 0, 0);
        tvNames.setLayoutParams(namesLp);
        card.addView(tvNames);

        parent.addView(card);
    }

    /** 用顿号拼接站名列表 */
    private String joinStationNames(List<String> names) {
        if (names == null || names.isEmpty()) return "无";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) sb.append("、");
            sb.append(names.get(i));
        }
        return sb.toString();
    }

    /**
     * 在详情弹窗内启动批量下载，进度回写弹窗里的 ProgressBar。
     * 下载按钮已从此前的状态条移动至此。
     */
    private void startDownloadLineVoicepack(BottomSheetDialog dialog, ProgressBar pbDownload,
                                            MaterialButton btnDownload) {
        if (voicepackStationNames.isEmpty()) {
            Toast.makeText(this, "未获取到站点信息", Toast.LENGTH_SHORT).show();
            return;
        }
        voicepackDownloadingLine = true;
        btnDownload.setEnabled(false);
        btnDownload.setText("下载中... 0%");
        pbDownload.setVisibility(View.VISIBLE);
        pbDownload.setProgress(0);

        VoicePackManager.getInstance(this).downloadBatchAsync(voicepackStationNames,
                new VoicePackManager.BatchProgressCallback() {
                    @Override
                    public void onFileFailed(String stationName, boolean notFound) {
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            // 404（语音包不存在）已通过 confirmedNotInRemote 归入详情页「远程不存在」卡片展示，
                            // 不再用 Toast 打扰。仅对网络/其他失败做短暂提示，便于排查。
                            if (!notFound) {
                                Toast.makeText(BusLineDetailActivity.this,
                                        "下载失败：" + stationName, Toast.LENGTH_LONG).show();
                            }
                        });
                    }

                    @Override
                    public void onProgress(int done, int total) {
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            int p = total > 0 ? done * 100 / total : 0;
                            pbDownload.setProgress(p);
                            btnDownload.setText("下载中... " + p + "%");
                        });
                    }

                    @Override
                    public void onComplete(boolean success) {
                        runOnUiThread(() -> {
                            // 关键：无论页面是否已销毁，都解锁下载标志，
                            // 否则离开页面后 onComplete 被提前 return，标志永远停在 true，
                            // 重新进入页面点「下载」会因 voicepackDownloadingLine 判断直接 return 而无反应。
                            if (isFinishing() || isDestroyed()) {
                                voicepackDownloadingLine = false;
                                return;
                            }
                            voicepackDownloadingLine = false;
                            pbDownload.setVisibility(View.GONE);
                            Toast.makeText(BusLineDetailActivity.this,
                                    success ? "下载完成" : "下载结束（部分可能失败）",
                                    Toast.LENGTH_SHORT).show();
                            if (dialog.isShowing()) dialog.dismiss();
                            // 重新检查状态
                            checkLineVoicepackStatus();
                        });
                    }
                });
    }

    private void showFullNoticeDialog(String noticeContent) {
        AlertDialog.Builder builder = new AlertDialog.Builder(this, R.style.ModalDialogTheme);
        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_notice, null);
        builder.setView(dialogView);

        AlertDialog dialog = builder.create();
        dialog.setCanceledOnTouchOutside(true);

        TextView noticeTextView = dialogView.findViewById(R.id.notice_content);
        Spanned html = Html.fromHtml(noticeContent, Html.FROM_HTML_MODE_COMPACT);
        noticeTextView.setText(html);

        dialog.setOnShowListener(d -> {
            Window window = dialog.getWindow();
            if (window != null) {
                window.setDimAmount(0.4f);
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
                lp.copyFrom(window.getAttributes());
                lp.width = (getResources().getDisplayMetrics().widthPixels);
                lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
                window.setAttributes(lp);
            }
        });

        dialog.show();
    }

    private void showScheduleDialog(List<String> scheduleTimes) {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_bus_schedule, null);
        builder.setView(dialogView);
        AlertDialog dialog = builder.create();

        TextView scheduleText = dialogView.findViewById(R.id.schedule_text);
        scheduleText.setTypeface(Typeface.MONOSPACE);
        SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm", Locale.getDefault());
        Date currentTime = new Date();
        int currentHour = currentTime.getHours();
        int currentMinute = currentTime.getMinutes();
        int currentTimeInMinutes = currentHour * 60 + currentMinute;

        int lastBusTimeInMinutes = -1;
        if (!scheduleTimes.isEmpty()) {
            try {
                String lastBusTime = scheduleTimes.get(scheduleTimes.size() - 1);
                String[] parts = lastBusTime.split(":");
                if (parts.length == 2) {
                    lastBusTimeInMinutes = Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]);
                }
            } catch (Exception e) {
                Log.e(TAG, "解析末班车时间失败", e);
            }
        }

        boolean isAfterLastBus = lastBusTimeInMinutes != -1 && currentTimeInMinutes > lastBusTimeInMinutes;

        int itemsPerRow = 3;
        String timePadding = "   ";

        SpannableStringBuilder spannableBuilder = new SpannableStringBuilder();
        int itemsInCurrentRow = 0;
        boolean nextBusFound = false;
        int nextBusIndex = -1;

        for (int i = 0; i < scheduleTimes.size(); i++) {
            String timeStr = scheduleTimes.get(i);
            int startIndex = spannableBuilder.length();
            spannableBuilder.append(timeStr);

            if (!isAfterLastBus) {
                try {
                    String[] parts = timeStr.split(":");
                    if (parts.length == 2) {
                        int busTimeInMinutes = Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]);
                        if (busTimeInMinutes < currentTimeInMinutes) {
                            spannableBuilder.setSpan(
                                    new ForegroundColorSpan(Color.GRAY),
                                    startIndex,
                                    spannableBuilder.length(),
                                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            );
                        } else if (!nextBusFound) {
                            nextBusFound = true;
                            nextBusIndex = i;
                            spannableBuilder.setSpan(
                                    new ForegroundColorSpan(Color.RED),
                                    startIndex,
                                    spannableBuilder.length(),
                                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            );
                            spannableBuilder.setSpan(
                                    new StyleSpan(Typeface.BOLD),
                                    startIndex,
                                    spannableBuilder.length(),
                                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            );
                        }
                    }
                } catch (Exception e) {
                    Log.e(TAG, "解析时间失败", e);
                }
            }

            itemsInCurrentRow++;

            if (itemsInCurrentRow < itemsPerRow && i < scheduleTimes.size() - 1) {
                spannableBuilder.append(timePadding);
            }

            if (itemsInCurrentRow == itemsPerRow && i < scheduleTimes.size() - 1) {
                spannableBuilder.append("\n");
                itemsInCurrentRow = 0;
            }
        }

        scheduleText.setText(spannableBuilder);
        dialog.show();
    }

    private void scrollToStation(int stationIndex) {
        if (stationScrollView != null && stationIndex >= 0) {
            stationScrollView.post(() -> {
                int startY = 60;
                int stationHeight = 150;
                int stationCenterY = startY + stationIndex * stationHeight + stationHeight / 2;
                int scrollViewHeight = stationScrollView.getHeight();
                int scrollY = stationCenterY - scrollViewHeight / 2;
                int childHeight = stationScrollView.getChildAt(0) != null ? stationScrollView.getChildAt(0).getHeight() : 0;
                int maxScrollY = childHeight - scrollViewHeight;
                scrollY = Math.max(0, Math.min(scrollY, maxScrollY));
                stationScrollView.smoothScrollTo(0, scrollY);
            });
        }
    }

    private void showStationDetails(BusApiClient.BusLineStation station, int position) {
        if (busLineView != null) {
            busLineView.setSelectedPosition(position);
        }
        trackedVehiclePlate = null;
        // ⭐ 重置"已到达/下一站"显示状态记忆，让新选的站能立刻显示对应的车
        lastFragmentDisplayStationOrder = -2;
        lastFragmentDisplayIsArrived = false;
        // ⭐ 换选了站：先清掉旧的跟随，下一次 refresh 会基于新 nearestVehicle 重新设置
        if (navigationMainFragment != null && navigationMainFragment.getNavigation() != null) {
            navigationMainFragment.getNavigation().clearFollowedVehicle();
        }
    }

    @SuppressLint("DefaultLocale")
    private String formatPrice(double price) {
        if (price == (long) price) {
            return String.format("%d", (long) price);
        } else {
            String formatted = String.format("%.2f", price);
            return formatted.replaceAll("0*$", "").replaceAll("\\.$", "");
        }
    }

    private String formatPrice(Double price) {
        if (price == null) {
            return "未知";
        }
        return formatPrice(price.doubleValue());
    }

    @Override
    public void onBusPositionsUpdated(List<BusApiClient.BusPosition> positions) {
        if (currentAnnounceMode == AnnounceMode.GPS) {
            return;
        }
        runOnUiThread(() -> {
            // ⭐ 防止 race：post 期间用户已切到 GPS 模式，跳过本次更新
            if (currentAnnounceMode != AnnounceMode.NETWORK) {
                return;
            }
            hideErrorIndicator();
            // 网络模式：拉数据成功 → 把倒计时重置回 10
            resetNetworkRefreshCountdown();
            updateNetworkStatusIndicator(true);

            if (!positions.isEmpty()) {
                if (navigationMainFragment != null) {
                    navigationMainFragment.updateBusPositions(positions);
                }
                if (busLineView != null) {
                    busLineView.updateBusPositions(positions);
                }
                int selectedStationIndex = busLineView != null ? busLineView.getSelectedPosition() : -1;
                if (selectedStationIndex != -1) {
                    // 设置目标站点位置（用于网络模式下计算最近车辆的速度）
                    List<BusApiClient.BusLineStation> stations = realTimeManager.getStationList();
                    if (stations != null && selectedStationIndex < stations.size()) {
                        BusApiClient.BusLineStation station = stations.get(selectedStationIndex);
                        if (station.poiOriginLat != 0 && station.poiOriginLon != 0) {
                            if (navigationMainFragment != null && navigationMainFragment.getNavigation() != null) {
                                navigationMainFragment.getNavigation().setTargetStation(station.poiOriginLat, station.poiOriginLon, selectedStationIndex);
                            }
                        }
                    }

                    if (trackedVehiclePlate == null) {
                        for (BusApiClient.BusPosition vehicle : positions) {
                            int vehicleStationIndex = vehicle.currentStationOrder - 1;
                            if (vehicleStationIndex == selectedStationIndex) {
                                trackedVehiclePlate = vehicle.plateNumber;
                                break;
                            }
                        }
                    }
                    if (trackedVehiclePlate != null) {
                        for (BusApiClient.BusPosition vehicle : positions) {
                            if (trackedVehiclePlate.equals(vehicle.plateNumber)) {
                                int vehicleStationIndex = vehicle.currentStationOrder - 1;
                                if (vehicleStationIndex != selectedStationIndex) {
                                    busLineView.setSelectedPosition(vehicleStationIndex);
                                    selectedStationIndex = vehicleStationIndex;
                                }
                                break;
                            }
                        }
                    }
                    updateEtaItems(positions, selectedStationIndex);
                    checkAndAnnounceArrival(positions, selectedStationIndex);
                }
            }
        });
    }

    // ============================================================
    //  网络模式刷新倒计时
    //  - 进入网络模式时启动，从 NETWORK_REFRESH_COUNTDOWN_SEC 倒数到 0
    //  - 收到成功数据时重置为初始值
    //  - 刷新失败时直接显示"刷新失败"，停止递减
    //  - 进入 GPS 模式时停掉
    // ============================================================

    /**
     * 启动 / 重置倒计时。
     * <p>
     * 会立即刷新一次显示（避免用户看到一帧 0 才跳到 10）。
     */
    private void startNetworkRefreshCountdown() {
        networkRefreshFailed = false;
        refreshCountdownSec = NETWORK_REFRESH_COUNTDOWN_SEC;
        renderRefreshCountdownText();
        scheduleNextCountdownTick();
    }

    /** 成功拉到数据 → 重置倒计时回 10 */
    private void resetNetworkRefreshCountdown() {
        networkRefreshFailed = false;
        refreshCountdownSec = NETWORK_REFRESH_COUNTDOWN_SEC;
        renderRefreshCountdownText();
        // 关键：旧 tick 在 0 时已经 return，必须重新排一轮
        scheduleNextCountdownTick();
    }

    /** 刷新失败 → 显示"失败"，但继续倒计时刷新 */
    private void markNetworkRefreshFailed() {
        networkRefreshFailed = true;
        // 不停止倒计时，继续每10秒刷新
        refreshCountdownSec = NETWORK_REFRESH_COUNTDOWN_SEC;
        renderRefreshCountdownText();
        scheduleNextCountdownTick();
    }

    /** 停掉定时器（切到 GPS 模式 / Activity 退出时用） */
    private void stopNetworkRefreshCountdown() {
        stopNetworkRefreshCountdownTick();
        refreshCountdownSec = 0;
        networkRefreshFailed = false;
    }

    private void stopNetworkRefreshCountdownTick() {
        if (refreshCountdownRunnable != null) {
            refreshCountdownHandler.removeCallbacks(refreshCountdownRunnable);
        }
    }

    private void scheduleNextCountdownTick() {
        stopNetworkRefreshCountdownTick();
        if (refreshCountdownRunnable == null) {
            refreshCountdownRunnable = new Runnable() {
                @Override
                public void run() {
                    refreshCountdownSec--;
                    if (refreshCountdownSec <= 0) {
                        // 倒数到 0 → 主动触发刷新，统一刷新节奏
                        if (navigationMainFragment != null) {
                            navigationMainFragment.setModeText("网络 --", 0xFFFF0000);
                        }
                        if (realTimeManager != null) {
                            realTimeManager.refreshNow();
                        }
                        // 本轮结束，等响应回来后 onBusPositionsUpdated / onError
                        // 会通过 resetNetworkRefreshCountdown / markNetworkRefreshFailed 处理
                        return;
                    }
                    renderRefreshCountdownText();
                    refreshCountdownHandler.postDelayed(this, GPS_TIME_UPDATE_INTERVAL);
                }
            };
        }
        refreshCountdownHandler.postDelayed(refreshCountdownRunnable, GPS_TIME_UPDATE_INTERVAL);
    }

    private void renderRefreshCountdownText() {
        if (navigationMainFragment == null) return;
        if (networkRefreshFailed) {
            navigationMainFragment.setModeText("失败 " + String.format(Locale.getDefault(), "%02d", refreshCountdownSec), 0xFFFF0000);
        } else {
            navigationMainFragment.setModeText("网络 " + String.format(Locale.getDefault(), "%02d", refreshCountdownSec), 0xFFFF0000);
        }
    }

    private void clearEtaItems() {
        if (busEtaAdapter == null) {
            return;
        }
        etaItems.clear();
        busEtaAdapter.notifyDataSetChanged();
    }

    private void updateEtaItems(List<BusApiClient.BusPosition> positions, int selectedStationIndex) {
        if (busEtaAdapter == null) {
            return;
        }

        etaItems.clear();
        List<BusEtaItem> tempList = new ArrayList<>();

        for (BusApiClient.BusPosition vehicle : positions) {
            int vehicleStationIndex = vehicle.currentStationOrder - 1;

            if (vehicleStationIndex < 0 || vehicleStationIndex >= realTimeManager.getStationList().size()) {
                continue;
            }
            Log.w(TAG, vehicleStationIndex + "/" + selectedStationIndex);
            if (vehicleStationIndex < selectedStationIndex) {
                int totalDistanceMeters = vehicle.distanceToNext;
                for (int stationIndex = vehicleStationIndex + 1; stationIndex < selectedStationIndex + 1; stationIndex++) {
                    if (stationIndex < realTimeManager.getStationList().size()) {
                        totalDistanceMeters += realTimeManager.getStationList().get(stationIndex).lastDistance;
                    }
                }
                int etaMinutes = realTimeManager.busAverageSpeed > 0 ?
                        Math.round((float) totalDistanceMeters / realTimeManager.busAverageSpeed) : 0;

                tempList.add(new BusEtaItem(selectedStationIndex - vehicleStationIndex, etaMinutes, totalDistanceMeters, vehicle.isArrived, vehicle.plateNumber));
            }
        }

        Collections.reverse(tempList);
        etaItems.addAll(tempList);
        busEtaAdapter.notifyDataSetChanged();
    }

    @SuppressLint("SetTextI18n")
    private void checkAndAnnounceArrival(List<BusApiClient.BusPosition> positions, int selectedStationIndex) {
        // networkModeText 已在 onBusPositionsUpdated 顶部重置为 10 秒倒计时，这里不再覆盖
        BusApiClient.BusPosition nearestVehicle = null;
        for (BusApiClient.BusPosition vehicle : positions) {
            if (selectedStationIndex >= vehicle.currentStationOrder) {
                nearestVehicle = vehicle;
            }
        }
        if (nearestVehicle != null && lastVoiceStationOrder > 0 && (nearestVehicle.currentStationOrder - lastVoiceStationOrder) > 1) {
            boolean shouldAnnounceSkip = false;

            if (lastVehicleWasArrived && !nearestVehicle.isArrived) {
                shouldAnnounceSkip = true;
            }

            if (shouldAnnounceSkip) {
                String skipStationCn = "因网络延迟导致站点更新跳站，请注意确认车辆位置。";
                String skipStationEn = "Due to network delay, station updates may skip. Please verify vehicle location.";
                String skipStationCombined = skipStationCn + " " + skipStationEn;

                TTSUtils tts = TTSUtils.getInstance(this);
                tts.speak(skipStationCombined, "skip_announcement");
                
            }
        }

        if (nearestVehicle != null) {
            lastVehicleWasArrived = nearestVehicle.isArrived;
        }

        // ⭐ 地图跟随：让地图跟 nearestVehicle 的 SmoothMoveMarker 走（不向目标坐标移动）
        if (navigationMainFragment != null && navigationMainFragment.getNavigation() != null) {
            if (nearestVehicle != null && nearestVehicle.plateNumber != null && !nearestVehicle.plateNumber.isEmpty()) {
                navigationMainFragment.getNavigation().setFollowedVehicle(nearestVehicle.plateNumber);
            } else {
                // 所有车都已越过选站 → 停止跟随
                navigationMainFragment.getNavigation().clearFollowedVehicle();
            }
        }

        if (nearestVehicle != null && lastVoiceStationOrder != nearestVehicle.currentStationOrder) {
            int nextStationIndex = nearestVehicle.currentStationOrder + 1;
            if (nextStationIndex > 0 && nextStationIndex <= realTimeManager.getStationList().size()) {
                BusApiClient.BusLineStation nextStation = realTimeManager.getStationList().get(nextStationIndex - 1);
                TTSUtils tts = TTSUtils.getInstance(this);
                tts.playLineDetailAnnouncement(lineName, startStation, endStation, nextStation.stationName);
                setNextStationInfoText(nextStation.stationName, AnnouncementFormatManager.Scenario.NEXT_STATION);
                lastVoiceStationOrder = nearestVehicle.currentStationOrder;
            }
        }

        // ⭐ fragment 端"下一站/已到达"显示（与 next_station_info 同源，但带 isArrived 分支）
        // 独立状态记忆，确保 isArrived 切换（如车刚到站）也能立即反映
        if (nearestVehicle != null && (lastFragmentDisplayStationOrder != nearestVehicle.currentStationOrder
                || lastFragmentDisplayIsArrived != nearestVehicle.isArrived)) {
            List<BusApiClient.BusLineStation> stations = realTimeManager.getStationList();
            String displayName = null;
            boolean isArrived = nearestVehicle.isArrived;
            boolean isTerminal = false;
            if (isArrived) {
                // 已到站：显示"已到达 [当前站]"
                int arrivedIdx = nearestVehicle.currentStationOrder - 1;
                if (arrivedIdx >= 0 && arrivedIdx < stations.size()) {
                    displayName = stations.get(arrivedIdx).stationName;
                }
            } else {
                // 未到站：显示"下一站: [next]"
                int nextIdx = nearestVehicle.currentStationOrder;  // currentStationOrder 是 1-indexed,数组 0-indexed
                if (nextIdx >= 0 && nextIdx < stations.size()) {
                    displayName = stations.get(nextIdx).stationName;
                } else {
                    isTerminal = true;
                }
            }
            if (navigationMainFragment != null) {
                navigationMainFragment.setNextStationForNetwork(displayName, isArrived, isTerminal);
            }
            lastFragmentDisplayStationOrder = nearestVehicle.currentStationOrder;
            lastFragmentDisplayIsArrived = isArrived;
        }

    }

    int lastVoiceStationOrder;
    boolean lastVehicleWasArrived = false;
    private String trackedVehiclePlate = null;
    // ⭐ fragment 端"下一站/已到达"显示状态记忆（独立于 lastVoiceStationOrder）
    private int lastFragmentDisplayStationOrder = -2;
    private boolean lastFragmentDisplayIsArrived = false;

    /** 从 NavigationMainFragment 的视图中绑定错误指示图标并设置点击（懒绑定：fragment 视图就绪前可安全重复调用） */
    private void bindErrorIndicator() {
        if (navigationMainFragment == null) return;
        View root = navigationMainFragment.getView();
        if (root == null) return;
        errorIndicator = root.findViewById(R.id.error_indicator);
        if (errorIndicator != null) {
            errorIndicator.setOnClickListener(v -> {
                if (lastErrorDetail != null && !lastErrorDetail.isEmpty()) {
                    showErrorDetailDialog(lastErrorDetail);
                } else if (lastErrorMessage != null && !lastErrorMessage.isEmpty()) {
                    showErrorDetailDialog(lastErrorMessage);
                }
            });
        }
    }

    private void startErrorBlinkAnimation() {
        errorBlinkAnimator = ValueAnimator.ofFloat(0f, 1f);
        errorBlinkAnimator.setDuration(1000);
        errorBlinkAnimator.setRepeatCount(ValueAnimator.INFINITE);
        errorBlinkAnimator.setRepeatMode(ValueAnimator.RESTART);
        errorBlinkAnimator.addUpdateListener(animation -> {
            if (errorIndicator == null) return;
            float progress = (float) animation.getAnimatedValue();
            if (errorIndicator.getVisibility() == View.VISIBLE) {
                float alpha = progress < 0.5f ? 1f : 0f;
                errorIndicator.setAlpha(alpha);
            }
        });
        errorBlinkAnimator.start();
    }

    private void showErrorIndicator() {
        bindErrorIndicator(); // 确保图标已绑定（fragment 视图可能晚于 activity onCreate 就绪）
        if (errorIndicator != null) {
            errorIndicator.setVisibility(View.VISIBLE);
            errorIndicator.setAlpha(1f);
        }
        updateNetworkStatusIndicator(false);
    }

    private void hideErrorIndicator() {
        if (errorIndicator != null) {
            errorIndicator.setVisibility(View.GONE);
        }
    }

    private void updateNetworkStatusIndicator(boolean isOnline) {
        if (navigationMainFragment == null) {
            return;
        }
        stopGpsBlinkAnimation();
        if (currentAnnounceMode == AnnounceMode.GPS) {
            // GPS 模式：信号好=绿色，差=闪烁
            if (isOnline && isGpsSignalNormal) {
                navigationMainFragment.setNetworkStatusIndicatorColor(0xFF00FF00);
            } else {
                startGpsBlinkAnimation();
            }
        } else {
            // 网络模式：在线=蓝色，离线=灰
            if (isOnline) {
                navigationMainFragment.setNetworkStatusIndicatorColor(0xFF37D4F4);
            } else {
                // 失败/离线：用醒目红色，避免在深色背景上因深灰而看不清
                navigationMainFragment.setNetworkStatusIndicatorColor(0xFFFF5252);
            }
        }
    }

    private void startGpsBlinkAnimation() {
        if (gpsBlinkAnimator != null) {
            gpsBlinkAnimator.cancel();
        }
        gpsBlinkAnimator = ValueAnimator.ofFloat(0f, 1f);
        gpsBlinkAnimator.setDuration(500);
        gpsBlinkAnimator.setRepeatCount(ValueAnimator.INFINITE);
        gpsBlinkAnimator.setRepeatMode(ValueAnimator.RESTART);
        gpsBlinkAnimator.addUpdateListener(animation -> {
            float progress = (float) animation.getAnimatedValue();
            float alpha = progress < 0.5f ? 1f : 0f;
            if (navigationMainFragment != null) {
                navigationMainFragment.setNetworkStatusIndicatorAlpha(alpha);
            }
        });
        gpsBlinkAnimator.start();
    }

    private void stopGpsBlinkAnimation() {
        if (gpsBlinkAnimator != null) {
            gpsBlinkAnimator.cancel();
            gpsBlinkAnimator = null;
        }
        if (navigationMainFragment != null) {
            navigationMainFragment.setNetworkStatusIndicatorAlpha(1f);
        }
    }

    @Override
    public void onError(String message) {
        String userMessage = extractUserFriendlyMessage(message);
        String detailMessage = buildDetailMessage(message, getCurrentDirectionData());

        runOnUiThread(() -> {
            lastErrorMessage = userMessage;
            lastErrorDetail = detailMessage;
            showErrorIndicator();
            // 刷新失败 → networkModeText 显示"检查网络"（GPS 模式不动）
            if (currentAnnounceMode == AnnounceMode.NETWORK) {
                markNetworkRefreshFailed();
            }
        });
    }

    private String extractUserFriendlyMessage(String message) {
        if (message == null) return "未知错误";
        if (message.contains("SocketTimeoutException") || message.contains("timeout")) {
            return "网络超时，请检查网络连接";
        }
        if (message.contains("UnknownHostException")) {
            return "无法解析服务器地址";
        }
        if (message.contains("ConnectException")) {
            return "无法连接到服务器";
        }
        if (message.contains("UnrecognizedPropertyException") || message.contains("JSON")) {
            return "数据解析错误";
        }
        if (message.contains("API调用失败")) {
            return "API请求失败";
        }
        if (message.contains("HTTP错误")) {
            return "服务器响应错误";
        }
        return "获取实时数据失败";
    }

    private String buildDetailMessage(String message, BusApiClient.BusLineDirection lineDirection) {
        StringBuilder sb = new StringBuilder();
        sb.append("技术详情:\n");
        sb.append(message).append("\n\n");
        if (lineDirection != null) {
            sb.append("线路ID: ").append(lineDirection.id);
        }
        // 注意：不追加 cachedResponse（那是初始加载线路详情的成功响应），
        // 与本次实时数据请求失败无关，避免出现「失败却显示成功」的误导信息。
        return sb.toString();
    }

    /** 错误详情弹窗（现代深色卡片风格）：图标 + 标题 + 可滚动详情 + 确定按钮 */
    private void showErrorDetailDialog(String content) {
        android.app.Dialog dialog = new android.app.Dialog(this);
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_error_detail, null);
        dialog.setContentView(view);
        dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        dialog.getWindow().setLayout(
                (int) (getResources().getDisplayMetrics().widthPixels * 0.85f),
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);

        TextView messageView = view.findViewById(R.id.error_detail_message);
        messageView.setText(content);
        view.findViewById(R.id.error_detail_ok).setOnClickListener(v -> dialog.dismiss());
        dialog.show();
    }

    private void loadTestData() {
        try {
            List<BusApiClient.BusLineStation> testStations = new ArrayList<>();
            for (int i = 1; i <= 20; i++) {
                BusApiClient.BusLineStation station = new BusApiClient.BusLineStation();
                station.id = "test_station_" + String.format("%03d", i);
                station.stationName = "测试站点" + i + "号";
                station.stationOrder = i;
                station.lastDistance = 500;

                if (i == 4) {
                    station.status = BusApiClient.BusLineStation.StationStatus.NEXT_STATION;
                    station.plateNumber = "京A12345";
                } else if (i < 4) {
                    station.status = BusApiClient.BusLineStation.StationStatus.PASSED;
                } else {
                    station.status = BusApiClient.BusLineStation.StationStatus.NORMAL;
                }

                testStations.add(station);
            }

            runOnUiThread(() -> {
                try {
                    routeNumber.setText(lineName);
                    HorizontalScrollTextView endStationName = findViewById(R.id.end_station_name);
                    endStationName.setText(endStation);
                    busLineView = findViewById(R.id.bus_line_view);
                    stationScrollView = findViewById(R.id.station_scroll_view);

                    busLineView.setStations(testStations);
                    busLineView.setOnStationClickListener(this::showStationDetails);

                    realTimeManager = new BusRealTimeManager(handler, testStations);
                    realTimeManager.startTracking("test_line_001", BusLineDetailActivity.this);

                    // 初始化导航卡片的下一站
                    if (navigationMainFragment != null && !testStations.isEmpty()) {
                        String firstStation = testStations.get(0).stationName;
                        if (firstStation != null) {
                            navigationMainFragment.updateNextStation(firstStation);
                        }
                    }

                    // 初始化导航卡片的方向（终点站）
                    if (navigationMainFragment != null && endStation != null) {
                        navigationMainFragment.updateDirection(endStation);
                    }

                    String stationId = getIntent().getStringExtra("station_id");
                    if (stationId != null && !stationId.isEmpty()) {
                        int position = 4;
                        busLineView.setSelectedPosition(position);
                    }

                    setupEtaList();
                } catch (Exception e) {
                    Log.e(TAG, "加载测试数据失败", e);
                }
            });
        } catch (Exception e) {
            Log.e(TAG, "创建测试数据失败", e);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        isActivityResumed = true;
        // ⭐ Fragment.onResume() 内部会自动调用 tencentNavigation.onResume()，
        //   这里不再需要 Activity 手动转发。
        if (navigationMainFragment != null) {
            navigationMainFragment.notifyHostResumed(true);
        }
        if (currentAnnounceMode == AnnounceMode.NETWORK && realTimeManager != null && !fromAmap) {
            realTimeManager.startTracking(getCurrentDirectionId(), this);
            // onResume → 重新进入网络模式，重启倒计时
            startNetworkRefreshCountdown();
        }
        if (currentAnnounceMode == AnnounceMode.GPS) {
            GpsWarmingUp.addListener(gpsActivityListener);
            GpsWarmingUp.addSatelliteListener(satelliteCountListener);
            // GPS 模式：显示缓存的卫星数
            if (navigationMainFragment != null) {
                navigationMainFragment.setModeText("GPS " + String.format(Locale.getDefault(), "%02d", GpsWarmingUp.getSatelliteCount())
                        + "/" + String.format(Locale.getDefault(), "%02d", GpsWarmingUp.getTotalSatelliteCount()), 0xFFFF0000);
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        isActivityResumed = false;
        if (navigationMainFragment != null) {
            navigationMainFragment.notifyHostResumed(false);
        }
        if (realTimeManager != null) {
            //realTimeManager.stopTracking();
        }
        if (currentAnnounceMode == AnnounceMode.GPS) {
            GpsWarmingUp.removeListener(gpsActivityListener);
            GpsWarmingUp.removeSatelliteListener(satelliteCountListener);
        }
        // ⭐ tencentNavigation.onPause() 由 Fragment.onPause() 自动调用
    }

    @Override
    protected void onSaveInstanceState(android.os.Bundle outState) {
        super.onSaveInstanceState(outState);
        // ⭐ Fragment.onSaveInstanceState() 已自动调用 tencentNavigation.onSaveInstanceState()
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        // ⭐ Fragment.onLowMemory() 已自动调用 tencentNavigation.onLowMemory()
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // 反注册语音包配置状态监听，避免 Activity 泄漏
        if (voicepackConfigListener != null) {
            VoicePackManager.getInstance(this).removeConfigStateListener(voicepackConfigListener);
            voicepackConfigListener = null;
        }
        // 停掉网络模式刷新倒计时，防止 Handler 引用泄漏
        stopNetworkRefreshCountdown();
        if (errorBlinkAnimator != null) {
            errorBlinkAnimator.cancel();
            errorBlinkAnimator = null;
        }
        if (gpsBlinkAnimator != null) {
            gpsBlinkAnimator.cancel();
            gpsBlinkAnimator = null;
        }
        if(realTimeManager != null){
            realTimeManager.stopTracking();
        }
        GpsWarmingUp.removeListener(gpsActivityListener);
        GpsWarmingUp.removeSatelliteListener(satelliteCountListener);
        GpsWarmingUp.stopWarmingUp();
        // ⭐ 停止模拟报站并恢复真实 GPS：模拟期间 pauseLocation 暂停了真实定位，
        //    若不在此停止模拟，simExecutor 线程会在页面销毁后继续向 GpsWarmingUp 注入模拟位置，
        //    导致下次进入页面直接处于模拟状态（模拟线程泄漏）。
        if (navigationMainFragment != null && navigationMainFragment.getNavigation() != null) {
            navigationMainFragment.getNavigation().stopLocationSimulation();
        }
        GpsWarmingUp.resumeLocation();
        realTimeManager = null;
        if (tipsHandler != null) {
            tipsHandler.removeCallbacksAndMessages(null);
        }
        stopSpeedTimeout();
        if (speedTimeoutHandler != null) {
            speedTimeoutHandler.removeCallbacksAndMessages(null);
        }
        // 取消所有网络请求
        if (busApiClient != null) {
            busApiClient.cancelAllRequests();
        }
        // 页面销毁时强制解锁语音包下载标志，避免重建后点「下载」因标志残留而毫无反应
        voicepackDownloadingLine = false;
        // ⭐ Fragment.onDestroyView() 会自动调用 tencentNavigation.onDestroy() 并清空实例引用
        navigationMainFragment = null;
        // ⭐ 清除静态引用
        currentInstance = null;
    }

    private String getCurrentDirectionId() {
        BusApiClient.BusLineDirection direction = getCurrentDirectionData();
        return direction != null ? direction.id : "";
    }

    // ===== POV模式暂停/恢复业务 =====

    /**
     * ⭐ 进入POV时暂停其他业务
     * 停止线路网络更新、GPS定位更新等，避免与CameraActivity的定位冲突
     */
    public static void pauseForPOV() {
        Log.d(TAG, "进入POV模式，暂停其他业务");
        if (currentInstance == null) {
            Log.w(TAG, "pauseForPOV: 当前Activity实例为空");
            return;
        }

        // ⭐ 停止 BusRealTimeManager 的更新
        if (currentInstance.realTimeManager != null) {
            currentInstance.realTimeManager.stopTracking();
            Log.d(TAG, "POV: 已停止 BusRealTimeManager 更新");
        }

        // ⭐ 停止网络刷新倒计时
        currentInstance.stopNetworkRefreshCountdown();
        Log.d(TAG, "POV: 已停止网络刷新倒计时");

        // ⭐ 不停止 GpsWarmingUp —— 让GPS站判断(handleGpsLocation)继续运行
        // CameraActivity的POV面板需要读取 isInsideStationRadius/gpsCurrentStationIndex
        // GpsWarmingUp 的定位和 BusLineDetailActivity 的 handleGpsLocation 互不冲突
        Log.d(TAG, "POV: 保持GpsWarmingUp运行（供POV面板读取站判断状态）");

        // ⭐ 暂停 AmapNavigationView 的定位
        if (currentInstance.navigationMainFragment != null
                && currentInstance.navigationMainFragment.getNavigation() != null) {
            currentInstance.navigationMainFragment.getNavigation().pauseLocationForPOV();
            Log.d(TAG, "POV: 已暂停 AmapNavigationView 定位");
        }
    }

    /**
     * ⭐ 退出POV时恢复其他业务
     * 恢复线路网络更新、GPS定位更新等
     */
    public static void resumeAfterPOV() {
        Log.d(TAG, "退出POV模式，恢复其他业务");
        if (currentInstance == null) {
            Log.w(TAG, "resumeAfterPOV: 当前Activity实例为空");
            return;
        }

        // ⭐ 恢复 AmapNavigationView 的定位
        if (currentInstance.navigationMainFragment != null
                && currentInstance.navigationMainFragment.getNavigation() != null) {
            currentInstance.navigationMainFragment.getNavigation().resumeLocationAfterPOV();
            Log.d(TAG, "POV: 已恢复 AmapNavigationView 定位");
        }

        // ⭐ 恢复 GPS 定位（GpsWarmingUp）会在 Activity.onResume() 中自动执行
        // 不需要手动恢复，因为 GpsWarmingUp.startWarmingUp() 在 onResume 中会被调用

        // ⭐ 恢复网络刷新倒计时会在 Activity.onResume() 中自动执行
        // startNetworkRefreshCountdown() 在 onResume 中会被调用

        Log.d(TAG, "POV: 业务恢复完成（定位和网络刷新将在 onResume 中自动恢复）");
    }
}