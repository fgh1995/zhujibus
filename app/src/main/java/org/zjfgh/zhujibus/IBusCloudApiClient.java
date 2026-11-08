package org.zjfgh.zhujibus;

import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * ibuscloud（公交云/暨阳行小程序）API 客户端。
 * <p>
 * 签名算法（2026-11 实测验证，详见工作区 ibuscloud_暨阳行秘钥+签名算法+搜索路线接口.py）：
 * <pre>
 *   signature   = Base64( HMAC-SHA256( appSecret + "&", canonical ) )
 *   canonical   = METHOD & enc("/") & enc( 按参数名排序后的 "k=v&k=v..." )
 *   enc()       = URLEncoder.encode(s,"UTF-8") 后 空格→%20、*→%2A、%7E→~
 * </pre>
 * 注意：空值参数也参与签名；signature 本身不参与；Base64 结果需再 URL 编码后拼进查询串。
 * 签名按「路径+业务参数」缓存复用，仅在服务端判定失效（result=10001）或超龄时重新生成。
 * <p>
 * 两个接口（均 GET，https://app.ibuscloud.com）：
 * <ul>
 *   <li>/v2/bus/findRouteByName?routeName=28 —— 按线路名查线路概要（routeNo / direction 4,5 / 起终点）</li>
 *   <li>/v2/bus/getNewBusPositionByRouteNo?routeNo=..&direction=.. —— 线路详情：站点坐标（routeStop.lng/lat）、车辆、轨迹</li>
 * </ul>
 * 线路名支持带"路"字（如 "28路"，URL 编码后传输）与纯数字（"28"），调用方按候选依次尝试。
 * 坐标与高德同为 GCJ-02，可直接用于高德地图。
 */
public class IBusCloudApiClient {
    private static final String TAG = "IBusCloudApiClient";
    /** 暨阳行小程序 app-service.js 内嵌的 appSecret */
    private static final String APP_SECRET = "23c2f22fadf46f3b28b6adddd242959e";
    private static final String BASE_URL = "https://app.ibuscloud.com";
    private static final String ACCESS_ID = "ptapp";
    /** 诸暨城市码（暨阳行仅覆盖诸暨） */
    public static final String ZHUJI_CITY_CODE = "199926";
    private static final int TIMEOUT_SECONDS = 15;

    private final OkHttpClient httpClient = new OkHttpClient.Builder()
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build();
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    // ==================== 签名缓存 ====================
    // 签名覆盖全部参数（公共 uuid/timestamp + 业务参数），按「路径+业务参数」维度缓存复用；
    // 仅当服务端判定签名失效（result=10001"系统时间不准确"）或超过保守有效期时才重新生成。
    private final Map<String, CachedSignature> signatureCache = new HashMap<>();
    /** 签名主动失效阈值：超龄后不再复用（避免必然失败的请求）；10001 重试机制兜底 */
    private static final long SIGNATURE_MAX_AGE_MS = 4 * 60 * 1000L;

    /** 一次签名产物：uuid/timestamp/signature 三元组 + 生成时间 */
    private static class CachedSignature {
        final String uuid;
        final String timestamp;
        final String signature;
        final long createdMillis;

        CachedSignature(String uuid, String timestamp, String signature, long createdMillis) {
            this.uuid = uuid;
            this.timestamp = timestamp;
            this.signature = signature;
            this.createdMillis = createdMillis;
        }
    }

    /** 一次 HTTP 请求结果 */
    private static class HttpResult {
        final boolean ok;       // result==0
        final int resultCode;   // 服务端 result 字段（-1=HTTP 失败/解析失败）
        final String message;
        final JsonNode root;

        HttpResult(boolean ok, int resultCode, String message, JsonNode root) {
            this.ok = ok;
            this.resultCode = resultCode;
            this.message = message;
            this.root = root;
        }
    }

    /** 通用回调（结果回主线程） */
    public interface ApiCallback<T> {
        void onSuccess(T result);

        void onError(String message);
    }

    /** 线路概要（findRouteByName 的 routes[] 条目） */
    public static class RouteBrief {
        public long routeId;
        public long routeNo;
        public String routeName;
        public String amapName;
        /** 方向号（4/5），同一 routeNo 的两个方向各占一条 */
        public int direction;
        public String origin;
        public String terminal;
        public int stationCnt;
    }

    /** 站点坐标（getNewBusPositionByRouteNo 的 stops[].routeStop 条目） */
    public static class RouteStop {
        public int seqNo;
        public String stopName;
        public double lng;
        public double lat;
    }

    /** 线路详情（指定方向）：amapName + 按 seqNo 升序的站点坐标列表 */
    public static class RouteStops {
        public int direction;
        public String amapName;
        public List<RouteStop> stops = new ArrayList<>();
    }

    /**
     * 按线路名查线路概要（routeName 传纯数字/名称部分，如 "28"，不带"路"）。
     * 返回 items[0].routes[] 的全部方向。
     */
    public void findRoutesByName(String routeName, final ApiCallback<List<RouteBrief>> callback) {
        Map<String, String> business = new TreeMap<>();
        business.put("routeName", routeName == null ? "" : routeName);
        asyncGet("/v2/bus/findRouteByName", business, new ApiCallback<JsonNode>() {
            @Override
            public void onSuccess(JsonNode root) {
                List<RouteBrief> list = new ArrayList<>();
                try {
                    JsonNode items = root.path("items");
                    if (items.isArray()) {
                        for (JsonNode item : items) {
                            JsonNode routes = item.path("routes");
                            if (routes.isArray()) {
                                for (JsonNode r : routes) {
                                    RouteBrief b = new RouteBrief();
                                    b.routeId = r.path("routeId").asLong(0);
                                    b.routeNo = r.path("routeNo").asLong(0);
                                    b.routeName = r.path("routeName").asText("");
                                    b.amapName = r.path("amapName").asText("");
                                    b.direction = r.path("direction").asInt(0);
                                    b.origin = r.path("origin").asText("");
                                    b.terminal = r.path("terminal").asText("");
                                    b.stationCnt = r.path("stationCnt").asInt(0);
                                    list.add(b);
                                }
                            }
                        }
                    }
                } catch (Exception e) {
                    Log.e(TAG, "解析 findRouteByName 响应失败", e);
                    callback.onError("解析暨阳行线路数据失败: " + e.getMessage());
                    return;
                }
                callback.onSuccess(list);
            }

            @Override
            public void onError(String message) {
                callback.onError(message);
            }
        });
    }

    /**
     * 取指定方向（4/5）的线路详情站点坐标，按 seqNo 升序返回。
     */
    public void getRouteStops(final long routeNo, final int direction,
                              final ApiCallback<RouteStops> callback) {
        Map<String, String> business = new TreeMap<>();
        business.put("routeNo", String.valueOf(routeNo));
        business.put("direction", String.valueOf(direction));
        business.put("userLng", "120.198496");
        business.put("userLat", "29.789852");
        business.put("amapRouteId", "");
        business.put("deviceId", "");
        business.put("platform", "");
        asyncGet("/v2/bus/getNewBusPositionByRouteNo", business, new ApiCallback<JsonNode>() {
            @Override
            public void onSuccess(JsonNode root) {
                RouteStops result = new RouteStops();
                result.direction = direction;
                try {
                    JsonNode routes = root.path("items").path(0).path("routes");
                    if (!routes.isArray() || routes.size() == 0) {
                        callback.onError("暨阳行未返回该方向线路详情");
                        return;
                    }
                    JsonNode r = routes.get(0);
                    result.amapName = r.path("route").path("amapName").asText("");
                    JsonNode stops = r.path("stops");
                    if (stops.isArray()) {
                        for (JsonNode s : stops) {
                            JsonNode rs = s.path("routeStop");
                            RouteStop st = new RouteStop();
                            st.seqNo = rs.path("seqNo").asInt(0);
                            st.stopName = rs.path("stopName").asText("");
                            st.lng = rs.path("lng").asDouble(0);
                            st.lat = rs.path("lat").asDouble(0);
                            if (st.stopName != null && !st.stopName.isEmpty()
                                    && (st.lng != 0 || st.lat != 0)) {
                                result.stops.add(st);
                            }
                        }
                    }
                } catch (Exception e) {
                    Log.e(TAG, "解析 getNewBusPositionByRouteNo 响应失败", e);
                    callback.onError("解析暨阳行站点数据失败: " + e.getMessage());
                    return;
                }
                callback.onSuccess(result);
            }

            @Override
            public void onError(String message) {
                callback.onError(message);
            }
        });
    }

    // ==================== 内部：签名请求 ====================

    /**
     * 后台线程发起签名 GET，result==0 时把整个 JSON 交给 callback（主线程）。
     * <p>
     * 签名策略：优先复用缓存签名（key = 路径 + 业务参数）；仅当服务端返回
     * 10001（签名失效/"系统时间不准确"）或签名超过 {@link #SIGNATURE_MAX_AGE_MS}
     * 时重新生成，10001 后立即用新签名重试一次。所有缓存操作都收敛在单线程池内。
     */
    private void asyncGet(final String path, final Map<String, String> business,
                          final ApiCallback<JsonNode> callback) {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                // 业务参数副本（TreeMap 保证签名/缓存键按参数名排序）
                Map<String, String> biz = new TreeMap<>();
                if (business != null) biz.putAll(business);
                String cacheKey = path + "|" + joinParams(biz);

                CachedSignature sig = signatureCache.get(cacheKey);
                if (sig == null
                        || System.currentTimeMillis() - sig.createdMillis >= SIGNATURE_MAX_AGE_MS) {
                    sig = generateSignature(biz);
                    signatureCache.put(cacheKey, sig);
                }

                HttpResult r = executeSignedGet(path, buildSignedQuery(biz, sig));
                if (r.resultCode == 10001) {
                    // 签名失效：重新生成并立即重试一次
                    Log.i(TAG, "签名失效，重新生成后重试: " + path);
                    sig = generateSignature(biz);
                    signatureCache.put(cacheKey, sig);
                    r = executeSignedGet(path, buildSignedQuery(biz, sig));
                }

                if (r.ok) {
                    postSuccess(callback, r.root);
                } else {
                    if (r.resultCode != 0 && r.root != null) {
                        postError(callback, "暨阳行接口返回错误 " + r.resultCode + "：" + r.message);
                    } else {
                        postError(callback, r.message);
                    }
                }
            }
        });
    }

    /** 生成一组新签名（新 uuid + 当前毫秒时间戳 + HMAC 签名） */
    private CachedSignature generateSignature(Map<String, String> biz) {
        Map<String, String> params = buildFullParams(biz);
        String uuid = params.get("uuid");
        String timestamp = params.get("timestamp");
        String signature;
        try {
            signature = makeSignature(params, "GET");
        } catch (Exception e) {
            // HMAC 构造失败极少见（JVM 缺算法），包成空签名让上层走 HTTP 错误路径
            Log.e(TAG, "生成签名失败", e);
            signature = "";
        }
        return new CachedSignature(uuid, timestamp, signature, System.currentTimeMillis());
    }

    /** 公共参数 + 业务参数（TreeMap 保证签名按参数名排序） */
    private Map<String, String> buildFullParams(Map<String, String> biz) {
        Map<String, String> params = new TreeMap<>();
        params.put("uuid", UUID.randomUUID().toString());
        params.put("timestamp", String.valueOf(System.currentTimeMillis()));
        params.put("access_id", ACCESS_ID);
        params.put("sourceIp", "");
        params.put("advCityCode", ZHUJI_CITY_CODE);
        params.put("advSectionType", "4");
        params.put("city", ZHUJI_CITY_CODE);
        params.put("appSource", "com.ibuscloud.zhujibus");
        params.put("userId", "");
        if (biz != null) params.putAll(biz);
        return params;
    }

    /** 用缓存签名拼完整查询串（签名不重新计算） */
    private String buildSignedQuery(Map<String, String> biz, CachedSignature sig) {
        Map<String, String> params = new TreeMap<>();
        params.put("uuid", sig.uuid);
        params.put("timestamp", sig.timestamp);
        params.put("access_id", ACCESS_ID);
        params.put("sourceIp", "");
        params.put("advCityCode", ZHUJI_CITY_CODE);
        params.put("advSectionType", "4");
        params.put("city", ZHUJI_CITY_CODE);
        params.put("appSource", "com.ibuscloud.zhujibus");
        params.put("userId", "");
        if (biz != null) params.putAll(biz);

        StringBuilder qs = new StringBuilder();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (qs.length() > 0) qs.append('&');
            qs.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
        }
        // Base64 签名里的 +/= 必须再 URL 编码
        try {
            qs.append("&signature=").append(URLEncoder.encode(sig.signature, "UTF-8"));
        } catch (UnsupportedEncodingException e) {
            qs.append("&signature=").append(enc(sig.signature));
        }
        return qs.toString();
    }

    /** 排序后的 "k=v&k=v"（缓存键用） */
    private static String joinParams(Map<String, String> biz) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : new TreeMap<>(biz).entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    /** 执行签名 GET 并解析 result 字段（网络异常/HTTP 错误统一包装进 HttpResult） */
    private HttpResult executeSignedGet(String path, String qs) {
        try {
            Request request = new Request.Builder()
                    .url(BASE_URL + path + "?" + qs)
                    .header("User-Agent", "Mozilla/5.0")
                    .get()
                    .build();
            Response response = httpClient.newCall(request).execute();
            String body;
            try {
                body = response.body() != null ? response.body().string() : "";
            } finally {
                response.close();
            }
            if (!response.isSuccessful()) {
                return new HttpResult(false, -1, "HTTP " + response.code() + "：" + path, null);
            }
            JsonNode root = objectMapper.readTree(body);
            int result = root.path("result").asInt(-1);
            // 10001=签名失效（后端包装成"系统时间不准确"）
            return new HttpResult(result == 0, result, root.path("message").asText(""), root);
        } catch (Exception e) {
            Log.e(TAG, "请求 ibuscloud 失败: " + path, e);
            return new HttpResult(false, -1, "请求暨阳行接口失败: " + e.getMessage(), null);
        }
    }

    /** 签名：Base64( HMAC-SHA256( secret+"&", "GET&%2F&" + enc(sorted k=v&...) ) ) */
    private String makeSignature(Map<String, String> params, String method) throws Exception {
        StringBuilder inner = new StringBuilder();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (e.getKey().equals("signature")) continue;
            if (inner.length() > 0) inner.append('&');
            inner.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
        }
        String canonical = method + "&" + enc("/") + "&" + enc(inner.toString());
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec((APP_SECRET + "&").getBytes("UTF-8"), "HmacSHA256"));
        byte[] raw = mac.doFinal(canonical.getBytes("UTF-8"));
        return Base64.encodeToString(raw, Base64.NO_WRAP);
    }

    /** 与 Python 脚本 enc() 等价：URLEncoder 后 空格→%20、*→%2A、%7E→~ */
    private static String enc(String s) {
        if (s == null) return "";
        try {
            return URLEncoder.encode(s, "UTF-8")
                    .replace("+", "%20")
                    .replace("*", "%2A")
                    .replace("%7E", "~");
        } catch (UnsupportedEncodingException e) {
            return s;
        }
    }

    private <T> void postSuccess(final ApiCallback<T> callback, final T result) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                callback.onSuccess(result);
            }
        });
    }

    private <T> void postError(final ApiCallback<T> callback, final String message) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                callback.onError(message);
            }
        });
    }
}
