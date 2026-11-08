package org.zjfgh.zhujibus;

import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.amap.api.maps.TextureMapView;
import com.amap.api.navi.AMapNaviView;
import com.amap.api.maps.model.LatLng;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class NavigationMainFragment extends Fragment {

    private static final String TAG = "NavigationMainFragment";

    private static final String ARG_LINE_NAME = "line_name";
    private static final String ARG_END_STATION = "end_station";

    private String lineName;
    private String endStation;

    // ---- 视图引用 ----
    private TextureMapView naviMapView;  // ⭐ 改回 TextureMapView（官方自定义方式）
    private TextView navTimeHM;
    private TextView navTimeSecond;
    private TextView navDateText;
    private HorizontalScrollTextView navRouteNo;
    private TextView navSwapOrientation;
    /** 是否支持双向换乘（控制换向按钮可见性）；与环线标记 isLoopLine 解耦 */
    private boolean canSwapDirection = false;
    private HorizontalScrollTextView navNextStation;
    private HorizontalScrollTextView navDirection;
    private TextView gpsSpeedText;
    private TextView firstBusTime;
    private TextView lastBusTime;
    private TextView routeSummary;
    private TextView ticket;
    private ImageView iconGpsSignal;
    private ImageView iconNetworkSignal;
    private IBusCloudLineView iBusCloudLineView; // 新增的 IBusCloudLineView

    // ---- 报站模式切换（mode_switch 已从 Activity 迁移到本 Fragment） ----
    private LinearLayout modeSwitch;
    private TextView modeText;
    private TextView modeTips;
    private TextView networkStatusIndicator;
    /** 最近一次状态点颜色，用于让模式文字与左侧点颜色保持一致 */
    private int lastIndicatorColor = 0xFF00FFFF;
    private OnAnnounceModeToggleListener announceModeToggleListener;
    private OnModeDisplayReadyListener modeDisplayReadyListener;
    /** 非诸暨线路：锁定为 GPS 模式（视图创建前也可能被调用，故存标志位延迟应用） */
    private boolean announceModeLockedToGps = false;

    // ---- 地图导航管理 ----
    private AmapNavigationView navigation;
    /** 延迟到布局完成后再初始化地图的监听器（onDestroyView 时需移除，防止残留回调） */
    private ViewTreeObserver.OnGlobalLayoutListener mapInitLayoutListener;

    // ---- 时间更新 ----
    private Handler navigationTimeHandler;
    private Runnable navigationTimeRunnable;
    private Typeface digitalTypeface;

    // ---- 速度平滑处理（EWMA + 变化率限制） ----
    private static final float EWMA_ALPHA = 0.3f;       // EWMA 权重：新值权重 0.3，旧值权重 0.7
    private static final float MAX_SPEED_CHANGE = 5f;   // 最大速度变化率（km/h/帧），防止跳变
    // 低速阈值：低于该速度直接采用原始值，不做 EWMA 平滑。
    // 否则停车时码表会按 4 → 3 → 2 → 1 的方式慢慢衰减，迟迟不归零（EWMA 只会渐近逼近 0）。
    private static final float LOW_SPEED_NO_SMOOTH_KMH = 10f;
    private float smoothedSpeed = 0f;                   // EWMA 平滑后的速度
    private boolean speedInitialized = false;           // 是否已初始化速度

    // ---- 数据 ----
    private List<BusApiClient.BusLineStation> stations;
    private boolean isGpsMode = false;
    private int gpsPositionIndex = -1;
    private boolean isGpsArriving = false;
    private BusRealTimeManager realTimeManager;
    private String currentDirectionId;
    private boolean isTwoWayLine = false;
    private int currentDirection = 1;

    // ⭐ 网络模式下用户选中的跟踪车辆车牌（由 BusLineDetailActivity 回传）— 已废弃，仅保留兼容
    @Deprecated
    private String trackedVehiclePlate = null;

    // ---- 回调 ----
    private OnStationClickListener stationClickListener;
    private OnGpsArrivalListener gpsArrivalListener;
    private View.OnClickListener swapOrientationListener;
    private boolean isLoopLine = false;

    // ---- 交互监听器接口 ----
    public interface OnStationClickListener {
        void onStationClick(BusApiClient.BusLineStation station, int position);
    }

    public interface OnGpsArrivalListener {
        void onGpsArrival(int stationIndex);
    }

    /** 点击模式切换按钮时回调（由 Activity 处理 AnnounceMode 状态切换） */
    public interface OnAnnounceModeToggleListener {
        void onAnnounceModeToggle();
    }

    /** 本 Fragment 视图创建完成、可安全刷新报站模式显示时回调（由 Activity 触发初始显示） */
    public interface OnModeDisplayReadyListener {
        void onModeDisplayReady();
    }

    public static NavigationMainFragment newInstance(String lineName, String endStation) {
        NavigationMainFragment f = new NavigationMainFragment();
        Bundle args = new Bundle();
        if (lineName != null) args.putString(ARG_LINE_NAME, lineName);
        if (endStation != null) args.putString(ARG_END_STATION, endStation);
        f.setArguments(args);
        return f;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Bundle args = getArguments();
        if (args != null) {
            lineName = args.getString(ARG_LINE_NAME);
            endStation = args.getString(ARG_END_STATION);
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater,
                             @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_navigation_main, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        try {
            // 1. 找到所有视图
            naviMapView = view.findViewById(R.id.amap_map_view);
            navTimeHM = view.findViewById(R.id.nav_time_hm);
            navTimeSecond = view.findViewById(R.id.nav_time_second);
            navDateText = view.findViewById(R.id.nav_date_text);
            navRouteNo = view.findViewById(R.id.nav_route_no);
            navSwapOrientation = view.findViewById(R.id.nav_swap_orientation);
            navNextStation = view.findViewById(R.id.nav_next_station);
            navDirection = view.findViewById(R.id.nav_direction);
            gpsSpeedText = view.findViewById(R.id.gps_speed_text);
            iconGpsSignal = view.findViewById(R.id.icon_gps_signal);
            iconNetworkSignal = view.findViewById(R.id.icon_network_signal);
            firstBusTime = view.findViewById(R.id.first_bus_time);
            lastBusTime = view.findViewById(R.id.last_bus_time);
            routeSummary = view.findViewById(R.id.route_summary);
            ticket = view.findViewById(R.id.ticket);
            iBusCloudLineView = view.findViewById(R.id.i_bus_cloud_line_view); // 获取 IBusCloudLineView
            // ⭐ 补应用视图创建前保存的 GPS/网络模式：
            //    Activity（尤其非诸暨"仅支持GPS"线路）可能在 Fragment onViewCreated 之前就调用
            //    setGpsMode(true)，当时 iBusCloudLineView==null 被丢弃，导致站点条一直处于
            //    网络模式、GPS 车标永远不绘制。这里绑定后立即补应用一次。
            if (iBusCloudLineView != null) {
                iBusCloudLineView.setGpsMode(isGpsMode);
            }

            // 8. 绑定报站模式切换（mode_switch 已从 Activity 迁移过来）
            modeSwitch = view.findViewById(R.id.mode_switch);
            modeText = view.findViewById(R.id.mode_text);
            modeTips = view.findViewById(R.id.mode_tips);
            networkStatusIndicator = view.findViewById(R.id.network_status_indicator);

            if (modeSwitch != null && announceModeToggleListener != null) {
                modeSwitch.setOnClickListener(v -> announceModeToggleListener.onAnnounceModeToggle());
            }
            // 视图就绪：若已锁定为 GPS（非诸暨线路），此处生效“仅支持GPS”文字与禁用
            applyAnnounceModeLock();
            // 视图就绪：通知 Activity 刷新一次报站模式显示（首帧字体/状态对齐）
            if (modeDisplayReadyListener != null) {
                modeDisplayReadyListener.onModeDisplayReady();
            }

            // 初始化信号指示器（默认值：GPS 无信号、网络 0 格）
            SignalIndicatorManager.setGpsSignal(iconGpsSignal, false);
            SignalIndicatorManager.setNetworkSignal(iconNetworkSignal, SignalIndicatorManager.NET_LEVEL_0);

            // 2. 加载数码字体
            try {
                digitalTypeface = Typeface.createFromAsset(requireContext().getAssets(), "fonts/DS-DIGIB-2.ttf");
                if (navTimeHM != null) navTimeHM.setTypeface(digitalTypeface);
                if (navTimeSecond != null) navTimeSecond.setTypeface(digitalTypeface);
                if (gpsSpeedText != null) gpsSpeedText.setTypeface(digitalTypeface);
            } catch (Throwable t) {
                Log.w(TAG, "加载数码字体失败: " + t.getMessage());
            }

            // 3. 初始化文本
            if (navRouteNo != null && lineName != null) {
                navRouteNo.setText(lineName);
            }
            if (navNextStation != null) {
                navNextStation.setText("加载中");
            }
            if (navDirection != null && endStation != null) {
                navDirection.setText("往 " + endStation + "方向");
            }

            // 4. 启动时间更新
            navigationTimeHandler = new Handler();
            navigationTimeRunnable = new Runnable() {
                @Override
                public void run() {
                    updateNavigationTime();
                    if (navigationTimeHandler != null) {
                        navigationTimeHandler.postDelayed(this, 1000);
                    }
                }
            };
            navigationTimeHandler.post(navigationTimeRunnable);

            // 5. 设置换向按钮
            if (swapOrientationListener != null && navSwapOrientation != null) {
                navSwapOrientation.setOnClickListener(swapOrientationListener);
            }
            applySwapVisibility();

            // 6. 初始化高德地图
            initMapWhenReady(savedInstanceState);

            // 7. 设置 IBusCloudLineView 监听
            if (iBusCloudLineView != null) {
                iBusCloudLineView.setOnStationClickListener((station, position) -> {
                    if (stationClickListener != null) {
                        stationClickListener.onStationClick(station, position);
                    }
                });
                iBusCloudLineView.setOnGpsArrivalListener(position -> {
                    if (gpsArrivalListener != null) {
                        gpsArrivalListener.onGpsArrival(position);
                    }
                });
            }


        } catch (Exception e) {
            Log.e(TAG, "onViewCreated 失败", e);
        }
    }


    private void initMapWhenReady(Bundle savedInstanceState) {
        if (naviMapView == null) {
            Log.e(TAG, "initMapWhenReady skipped: naviMapView is null");
            return;
        }
        final Bundle finalSavedState = savedInstanceState;
        mapInitLayoutListener = new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override
            public void onGlobalLayout() {
                if (naviMapView.getWidth() <= 0 || naviMapView.getHeight() <= 0) {
                    return;
                }
                naviMapView.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                if (mapInitLayoutListener == this) {
                    mapInitLayoutListener = null;
                }
                try {
                    navigation = new AmapNavigationView(requireContext(), naviMapView);
                    // 设置速度回调，网络模式下显示车辆移动速度
                    navigation.setSpeedChangeListener(speedKmh -> {
                        if (!isGpsMode) {
                            updateSpeed(speedKmh);
                        }
                    });
                    Log.d(TAG, "onGlobalLayout -> start onCreate (w=" +
                            naviMapView.getWidth() + ", h=" + naviMapView.getHeight() + ")");
                    navigation.onCreate(finalSavedState);
                    if (isHostResumed && navigation != null) {
                        navigation.onResume();
                    }
                    // ⭐ 补应用地图创建前保存的 GPS/网络模式：
                    //    Activity 常在地图异步就绪前调用 setGpsMode(true)，当时 navigation==null 被丢弃，
                    //    导致地图一直停留在默认网络模式（2D 俯视、无车标跟随）。
                    navigation.setGpsMode(isGpsMode);
                } catch (Throwable t) {
                    Log.e(TAG, "delayed onCreate failed: " + t.getMessage(), t);
                }
            }
        };
        naviMapView.getViewTreeObserver().addOnGlobalLayoutListener(mapInitLayoutListener);
    }

    // ============================================================
    //  公开 API
    // ============================================================

    public AmapNavigationView getNavigation() {
        return navigation;
    }

    public void setGpsMode(boolean gpsMode) {
        Log.d(TAG, "setGpsMode(" + gpsMode + ") this.isGpsMode=" + this.isGpsMode
                + " nav=" + (navigation != null) + " iBus=" + (iBusCloudLineView != null));
        this.isGpsMode = gpsMode;
        if (navigation != null) navigation.setGpsMode(gpsMode);
        if (iBusCloudLineView != null) {
            iBusCloudLineView.setGpsMode(gpsMode);
            if (!gpsMode) {
                iBusCloudLineView.clearGpsPosition();
            }
        }
        // 切换模式时重置速度窗口
        resetSpeed();
    }

    public void setSwapOrientation(View.OnClickListener listener) {
        this.swapOrientationListener = listener;
        if (navSwapOrientation != null && listener != null) {
            navSwapOrientation.setOnClickListener(listener);
        }
    }

    // ---- 报站模式切换相关公开 API ----

    public void setAnnounceModeToggleListener(OnAnnounceModeToggleListener listener) {
        this.announceModeToggleListener = listener;
        if (modeSwitch != null && listener != null) {
            modeSwitch.setOnClickListener(v -> listener.onAnnounceModeToggle());
        }
    }

    public void setModeDisplayReadyListener(OnModeDisplayReadyListener listener) {
        this.modeDisplayReadyListener = listener;
        // 若视图已绑定（如 Fragment 被恢复、onViewCreated 早于 Activity 设置监听），
        // 立即触发一次，保证初始显示不遗漏。
        if (listener != null && modeText != null) {
            listener.onModeDisplayReady();
        }
    }

    /** 设置模式文字（如 "网络" / "GPS 12/24"）；颜色参数仅为兼容签名，实际颜色始终与左侧状态点保持一致 */
    public void setModeText(CharSequence text, int color) {
        if (modeText != null) {
            modeText.setText(text);
            modeText.setTextColor(lastIndicatorColor);
        }
    }

    /**
     * 锁定为 GPS 模式（非诸暨/高德线路专用）：网络模式无实时数据源，禁用“切换模式”按钮，
     * 并将提示文字改为“仅支持GPS”。调用方需自行把 AnnounceMode 切到 GPS 并刷新显示。
     */
    public void lockAnnounceModeToGps() {
        announceModeLockedToGps = true;
        Log.d(TAG, "lockAnnounceModeToGps() called");
        // ⭐ 锁定时立即进入 GPS 模式（非诸暨/高德线路强制 GPS，不依赖权限门控）。
        //    否则 fragment.isGpsMode 一直处于 false，iBusCloudLineView 也保持非 GPS，
        //    导致站点条可点击变红、且不绘制 GPS 车标。
        setGpsMode(true);
        applyAnnounceModeLock();
    }

    /** 应用锁定状态：视图已就绪则立即生效，否则等 onViewCreated 调用 */
    private void applyAnnounceModeLock() {
        if (!announceModeLockedToGps) return;
        if (modeTips != null) modeTips.setText("仅支持GPS");
        announceModeToggleListener = null;
        if (modeSwitch != null) {
            modeSwitch.setClickable(false);
            modeSwitch.setOnClickListener(null);
        }
    }

    /** 设置网络状态指示灯颜色（绿/蓝/灰），同时同步模式文字颜色保持一致 */
    public void setNetworkStatusIndicatorColor(int color) {
        lastIndicatorColor = color;
        if (networkStatusIndicator != null) {
            networkStatusIndicator.setTextColor(color);
        }
        if (modeText != null) {
            modeText.setTextColor(color);
        }
    }

    /** 设置网络状态指示灯透明度（用于 GPS 信号弱时闪烁） */
    public void setNetworkStatusIndicatorAlpha(float alpha) {
        if (networkStatusIndicator != null) {
            networkStatusIndicator.setAlpha(alpha);
        }
    }

    public void setLoopLine(boolean isLoopLine) {
        this.isLoopLine = isLoopLine;
        applySwapVisibility();
    }

    /** 设置是否支持双向换乘（仅双向线路可换向），独立控制换向按钮可见性 */
    public void setCanSwapDirection(boolean canSwap) {
        this.canSwapDirection = canSwap;
        applySwapVisibility();
    }

    private void applySwapVisibility() {
        if (navSwapOrientation != null) {
            navSwapOrientation.setVisibility(canSwapDirection ? View.VISIBLE : View.GONE);
        }
    }

    public void updateSpeed(float speedKmh) {
        if (gpsSpeedText != null) {
            // speedKmh < 0 表示无有效速度，显示 "--"
            if (speedKmh < 0) {
                gpsSpeedText.setText("--");
                return;
            }

            // 低速段（<10km/h，含停车）直接采用原始值：
            // 不这样做的话，停车后 EWMA 会让码表按 4 → 3 → 2 → 1 缓慢衰减，迟迟不归零。
            if (!speedInitialized
                    || speedKmh < LOW_SPEED_NO_SMOOTH_KMH
                    || smoothedSpeed < LOW_SPEED_NO_SMOOTH_KMH) {
                smoothedSpeed = speedKmh;
                speedInitialized = true;
            } else {
                // EWMA: smoothedSpeed = alpha * newSpeed + (1 - alpha) * oldSpeed
                float ewmaSpeed = EWMA_ALPHA * speedKmh + (1 - EWMA_ALPHA) * smoothedSpeed;

                // 变化率限制：防止速度跳变太快
                float speedChange = ewmaSpeed - smoothedSpeed;
                if (Math.abs(speedChange) > MAX_SPEED_CHANGE) {
                    // 限制变化幅度
                    if (speedChange > 0) {
                        ewmaSpeed = smoothedSpeed + MAX_SPEED_CHANGE;
                    } else {
                        ewmaSpeed = smoothedSpeed - MAX_SPEED_CHANGE;
                    }
                }

                smoothedSpeed = ewmaSpeed;
            }

            // 显示平滑后的速度
            gpsSpeedText.setText(String.format(Locale.CHINA, "%.0f", smoothedSpeed));
        }
    }

    public void resetSpeed() {
        if (gpsSpeedText != null) {
            gpsSpeedText.setText("--");
            // 重置 EWMA 状态
            smoothedSpeed = 0f;
            speedInitialized = false;
        }
    }

    public void updateNextStation(String stationName) {
        if (navNextStation != null) {
            navNextStation.setText("下一站: " + stationName);
        }
    }

    /**
     * ⭐ 网络模式：跟踪车辆已到站时调用，显示"已到达 XXX"
     */
    public void updateArrivedStation(String stationName) {
        if (navNextStation != null) {
            navNextStation.setText("已到达 " + stationName);
        }
    }

    public void updateDirection(String directionEndStation) {
        if (navDirection != null && directionEndStation != null) {
            navDirection.setText("往 " + directionEndStation + "方向");
        }
    }

    public void updateRouteNo(String lineName) {
        if (navRouteNo != null && lineName != null) {
            navRouteNo.setText(lineName);
        }
    }

    public void showEnteringHint() {
        if (navNextStation != null) navNextStation.setText("进场");
    }

    public void updateMyLocation(double gcjLat, double gcjLng, float bearing) {
        if (navigation != null) {
            navigation.updateMyLocation(gcjLat, gcjLng, bearing);
        }
    }

    public void drawRoute(List<LatLng> mapPoints) {
        if (navigation != null) navigation.drawRoute(mapPoints);
    }

    /** 在地图上叠加站点位置（红=官方，蓝=高德覆盖；有偏移时画橙色连线） */
    public void drawStationMarkers(List<LatLng> officialPoints, List<String> names, List<LatLng> amapPoints) {
        drawStationMarkers(officialPoints, names, amapPoints, false);
    }

    /**
     * 在地图上叠加站点位置（红=官方 + 来源覆盖点；有偏移时画连线）。
     * 覆盖点配色区分来源：高德=深蓝「（高德）」+ 橙线；暨阳行=天蓝「（暨阳行）」+ 品红线。
     */
    public void drawStationMarkers(List<LatLng> officialPoints, List<String> names,
                                   List<LatLng> overridePoints, boolean isJyx) {
        if (navigation != null) navigation.drawStationMarkers(officialPoints, names, overridePoints, isJyx);
    }

    /** 清除地图上的站点对比 marker */
    public void clearStationMarkers() {
        if (navigation != null) navigation.clearStationMarkers();
    }

    public void notifyHostResumed(boolean resumed) {
        isHostResumed = resumed;
    }

    // ============================================================
    //  线路数据加载方法（新增）
    // ============================================================

    /**
     * 设置线路数据
     */
    public void setLineData(BusApiClient.BusLineDirection directionData, boolean twoWayLine, int direction) {
        this.currentDirection = direction;
        this.isTwoWayLine = twoWayLine;
        this.currentDirectionId = directionData.id;

        if (directionData == null) {
            Log.e(TAG, "setLineData: directionData is null");
            return;
        }

        this.stations = directionData.stationList;

        // ⭐ 设置公交线路起点和终点（用于GPS导航）
        if (stations != null && !stations.isEmpty() && navigation != null) {
            BusApiClient.BusLineStation startStation = stations.get(0);  // 起点站
            BusApiClient.BusLineStation endStation = stations.get(stations.size() - 1);  // 终点站
            
            if (startStation.poiOriginLat != 0 && startStation.poiOriginLon != 0 &&
                endStation.poiOriginLat != 0 && endStation.poiOriginLon != 0) {
                navigation.setBusLineStartAndEnd(
                        startStation.poiOriginLat, startStation.poiOriginLon,
                        endStation.poiOriginLat, endStation.poiOriginLon
                );
                Log.d(TAG, "[GPS] 已设置导航起点和终点: 起点=" + startStation.stationName + ", 终点=" + endStation.stationName);
            }
        }

        // 0. 切换方向时，先清空旧方向的所有车辆 marker
        //    （避免上一方向的车辆残留在新方向地图上）
        if (navigation != null) {
            navigation.clearBusMarkers();
        }

        // 1. 更新 IBusCloudLineView
        if (iBusCloudLineView != null) {
            iBusCloudLineView.setStations(stations);
        }

        // 2. 更新首末班车
        updateBusTimes(directionData);

        // 3. 更新总里程
        if (directionData.lineLength > 0) {
            updateRouteSummary(String.valueOf(directionData.lineLength));
        }

        // 4. 更新票价：接口没返回票价（totalPrice <= 0）时显示 "--"，不再兜底成 1.00
        double price = directionData.totalPrice;
        updatePriceText(price > 0 ? String.format(Locale.getDefault(), "%.2f", price) : "--");

        // 5. 更新方向
        if (directionData.endStation != null) {
            updateDirection(directionData.endStation);
        }

        // 6. 更新下一站（默认显示第一站）
        if (stations != null && !stations.isEmpty()) {
            String firstStation = stations.get(0).stationName;
            if (firstStation != null) {
                updateNextStation(firstStation);
            }
        }

        // 7. 如果支持双向，更新换向按钮
        applySwapVisibility();

        Log.d(TAG, "setLineData 完成: " + stations.size() + " 个站点");
    }

    /**
     * 更新车辆位置（地图 marker + 站点状态），不再在这里计算"下一站"
     * "下一站"由 Activity 端用 BusLineDetailActivity#checkAndAnnounceArrival 同样的算法算好后
     * 通过 setNextStationForNetwork(...) 喂进来——这样就和 next_station_info 的算法一致。
     */
    public void updateBusPositions(List<BusApiClient.BusPosition> positions) {
        if (iBusCloudLineView != null) {
            iBusCloudLineView.updateBusPositions(positions);
        }
        // 在地图上绘制所有车辆 marker（仅网络模式生效，GPS 模式内部会清空）
        if (navigation != null) {
            navigation.updateBusMarkers(positions);
        }
        // ⚠️ 移除：原 updateNextStationForNetwork 自行选车逻辑——会与 Activity 端算法不一致
    }

    /**
     * ⭐ 网络模式：Activity 用 checkAndAnnounceArrival 同款算法算出 nearestVehicle 后，
     * 把"下一站"或"已到达"通过此方法喂进 fragment 展示。
     *
     * @param stationName nearestVehicle 下一站的站名
     * @param isArrived   nearestVehicle.isArrived（true 时显示"已到达 XXX"）
     * @param isTerminal  nearestVehicle 已经在末站（用"终点站"文案）
     */
    public void setNextStationForNetwork(String stationName, boolean isArrived, boolean isTerminal) {
        if (navNextStation == null) return;
        if (stationName == null || stationName.isEmpty()) {
            navNextStation.setText("加载中");
            return;
        }
        if (isArrived) {
            navNextStation.setText("已到达 " + stationName);
        } else if (isTerminal) {
            navNextStation.setText("下一站: 终点站");
        } else {
            navNextStation.setText("下一站: " + stationName);
        }
    }

    // ---- 以下方法保留兼容旧调用，但已不再用于"网络模式自动选车" ----

    /** @deprecated 由 Activity 端用 checkAndAnnounceArrival 同款算法算出下一站并调用 setNextStationForNetwork */
    @Deprecated
    public void setTrackedVehicle(String plate) {
        this.trackedVehiclePlate = plate;
        Log.w(TAG, "[NAV] setTrackedVehicle 已废弃，请改用 setNextStationForNetwork");
    }

    /** @deprecated 无操作占位（旧的"自选车"逻辑已移除） */
    @Deprecated
    public void clearTrackedVehicle() {
        this.trackedVehiclePlate = null;
    }

    /**
     * 更新 GPS 位置（用于 GPS 报站模式）
     */
    public void updateGpsPosition(int position, boolean isArriving) {
        this.gpsPositionIndex = position;
        this.isGpsArriving = isArriving;
        if (iBusCloudLineView != null) {
            iBusCloudLineView.updateGpsPosition(position, isArriving);
        }
        // 更新下一站
        if (isArriving && stations != null && position >= 0 && position + 1 < stations.size()) {
            String nextStation = stations.get(position + 1).stationName;
            updateNextStation(nextStation);
        }
    }

    public void clearGpsPosition() {
        this.gpsPositionIndex = -1;
        this.isGpsArriving = false;
        if (iBusCloudLineView != null) {
            iBusCloudLineView.clearGpsPosition();
        }
    }

    public void setSelectedPosition(int position) {
        if (iBusCloudLineView != null) {
            iBusCloudLineView.setSelectedPosition(position);
        }
    }

    public int getSelectedPosition() {
        return iBusCloudLineView != null ? iBusCloudLineView.getSelectedPosition() : -1;
    }

    public void setOnStationClickListener(OnStationClickListener listener) {
        this.stationClickListener = listener;
        if (iBusCloudLineView != null) {
            iBusCloudLineView.setOnStationClickListener((station, position) -> {
                if (listener != null) {
                    listener.onStationClick(station, position);
                }
            });
        }
    }

    public void setOnGpsArrivalListener(OnGpsArrivalListener listener) {
        this.gpsArrivalListener = listener;
        if (iBusCloudLineView != null) {
            iBusCloudLineView.setOnGpsArrivalListener(position -> {
                if (listener != null) {
                    listener.onGpsArrival(position);
                }
            });
        }
    }

    public void resetAllStations() {
        if (iBusCloudLineView != null) {
            iBusCloudLineView.resetAllStations();
        }
    }

    // ============================================================
    //  内部方法
    // ============================================================

    private void updateNavigationTime() {
        if (getContext() == null) return;
        try {
            Calendar calendar = Calendar.getInstance();
            int hour = calendar.get(Calendar.HOUR_OF_DAY);
            int minute = calendar.get(Calendar.MINUTE);
            int second = calendar.get(Calendar.SECOND);
            int day = calendar.get(Calendar.DAY_OF_MONTH);
            String[] weekDays = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};
            int weekDay = calendar.get(Calendar.DAY_OF_WEEK) - 1;
            if (weekDay < 0) weekDay = 0;

            if (navTimeHM != null) {
                navTimeHM.setText(String.format(Locale.getDefault(), "%02d:%02d", hour, minute));
            }
            if (navTimeSecond != null) {
                navTimeSecond.setText(String.format(Locale.getDefault(), "%02d", second));
            }
            if (navDateText != null) {
                navDateText.setText(String.format(Locale.getDefault(), "%d月%d日 %s",
                        calendar.get(Calendar.MONTH) + 1, day, weekDays[weekDay]));
            }

            // 顺手刷新信号指示器（每秒都重算 + 重设；manager 内部有去重，不会真的反复切图）
            updateSignalIndicators();
        } catch (Throwable t) {
            Log.w(TAG, "updateNavigationTime failed: " + t.getMessage());
        }
    }

    /**
     * 刷新 GPS / 网络信号图标
     * <p>
     * GPS 判定：5 秒内有过成功定位（errorCode == 0）算"有信号
     */
    private void updateSignalIndicators() {
        if (getContext() == null) return;
        try {
            // GPS
            long lastGps = navigation != null ? navigation.getLastGpsSuccessTimeMs() : 0L;
            SignalIndicatorManager.setGpsSignalByTime(iconGpsSignal, lastGps);

            // 网络
            int netLevel = SignalIndicatorManager.getNetworkSignalLevel(requireContext());
            SignalIndicatorManager.setNetworkSignal(iconNetworkSignal, netLevel);
        } catch (Throwable t) {
            Log.w(TAG, "updateSignalIndicators failed: " + t.getMessage());
        }
    }

    private void updateBusTimes(BusApiClient.BusLineDirection lineDirection) {
        try {
            SimpleDateFormat inputFormat = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
            SimpleDateFormat outputFormat = new SimpleDateFormat("HH:mm", Locale.getDefault());

            Date firstDate = inputFormat.parse(lineDirection.startFirst);
            Date lastDate = inputFormat.parse(lineDirection.startLast);

            String firstBusTimeStr = outputFormat.format(firstDate);
            String lastBusTimeStr = outputFormat.format(lastDate);

            updateFirstBusTime(firstBusTimeStr);
            updateLastBusTime(lastBusTimeStr);
        } catch (ParseException e) {
            e.printStackTrace();
            updateFirstBusTime(lineDirection.startFirst);
            updateLastBusTime(lineDirection.startLast);
        }
    }

    public void updateFirstBusTime(String time) {
        if (firstBusTime != null && time != null) {
            firstBusTime.setText("首：" + time);
        }
    }

    public void updateLastBusTime(String time) {
        if (lastBusTime != null && time != null) {
            lastBusTime.setText("末：" + time);
        }
    }

    public void updateRouteSummary(String mileage) {
        if (routeSummary != null && mileage != null) {
            routeSummary.setText("总里程：" + mileage + " 公里");
        }
    }

    public void updatePriceText(String priceText) {
        if (ticket == null || priceText == null) return;
        // 接口没返回票价时传进来的是 "--"：此时不带"元"字，直接显示"票价：--"
        if ("--".equals(priceText)) {
            ticket.setText("票价：--");
        } else {
            ticket.setText("票价：" + priceText + " 元");
        }
    }

    // ---- Fragment 生命周期 ----

    private boolean isHostResumed = false;

    @Override
    public void onResume() {
        super.onResume();
        isHostResumed = true;
        if (navigation != null) {
            navigation.onResume();
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        isHostResumed = false;
        if (navigation != null) {
            navigation.onPause();
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (navigation != null) {
            navigation.onSaveInstanceState(outState);
        }
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        if (navigation != null) {
            navigation.onLowMemory();
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        if (navigationTimeHandler != null && navigationTimeRunnable != null) {
            navigationTimeHandler.removeCallbacks(navigationTimeRunnable);
        }
        navigationTimeHandler = null;
        navigationTimeRunnable = null;

        if (navigation != null) {
            navigation.onDestroy();
            navigation = null;
        } else if (naviMapView != null && mapInitLayoutListener != null) {
            // 地图尚未初始化就被销毁（例如页面尺寸始终为 0）：移除残留监听，
            // 避免视图销毁后回调再次触发、在失效的 mapView 上创建地图
            try {
                naviMapView.getViewTreeObserver().removeOnGlobalLayoutListener(mapInitLayoutListener);
            } catch (Throwable t) {
                Log.w(TAG, "removeOnGlobalLayoutListener failed: " + t.getMessage());
            }
        }
        mapInitLayoutListener = null;

        naviMapView = null;
        navTimeHM = null;
        navTimeSecond = null;
        navDateText = null;
        navRouteNo = null;
        navNextStation = null;
        navDirection = null;
        gpsSpeedText = null;
        iBusCloudLineView = null;
        modeSwitch = null;
        modeText = null;
        modeTips = null;
        networkStatusIndicator = null;
        announceModeLockedToGps = false;
    }
}