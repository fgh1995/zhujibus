# -*- coding: utf-8 -*-
"""
ibuscloud（公交云/暨阳行）API 签名请求器
=========================================
签名算法（2026-11-05 实测验证通过，详见资料库 ibuscloud_signature 文档第 9 节）：

    signature = Base64( HMAC-SHA256( appSecret + "&" , canonical ) )
    canonical = METHOD & enc("/") & enc( 按参数名排序后的 "k=v&k=v..." )
              → 实际字符串形如 "GET&%2F&access_id%3Dptapp%26..."
    注意：canonical 首段是大写 HTTP 方法（不是路径）；
         空值参数也要参与签名；signature 本身不参与。

双击运行即可，打印完按回车退出，窗口不会消失。
"""
import base64
import hashlib
import hmac
import time
import urllib.parse
import urllib.request
import uuid as uuidlib

# ============================ 配置区 ============================
APP_SECRET = "23c2f22fadf46f3b28b6adddd242959e"   # 暨阳行小程序 app-service.js 内嵌
BASE_URL   = "https://app.ibuscloud.com"
ACCESS_ID  = "ptapp"

# 示例接口：按线路名查线路（routeName=13，诸暨）
# 换接口只需改这两处：路径 + 业务参数（uuid/timestamp/signature 不用管，脚本自动生成）
DEMO_PATH = "/v2/bus/findRouteByName"
DEMO_PARAMS = {
    "sourceIp":       "",
    "routeName":      "13",
    "access_id":      ACCESS_ID,
    "advCityCode":    "199926",
    "advSectionType": "4",
    "city":           "199926",
    "appSource":      "com.ibuscloud.zhujibus",
    "userId":         "",
}
# ===============================================================


def enc(s):
    """等价 Java URLEncoder.encode(s,'UTF-8') + 空格→%20、*→%2A、%7E→~"""
    return urllib.parse.quote(str(s), safe="-._~").replace("*", "%2A")


def make_signature(params, method="GET", secret=APP_SECRET):
    """params: dict（不含 signature）；返回 (signature, canonical)"""
    inner = "&".join(
        "%s=%s" % (enc(k), enc(v))
        for k, v in sorted(params.items())
        if k != "signature"
    )
    canonical = "%s&%s&%s" % (method, enc("/"), enc(inner))
    key = (secret + "&").encode()
    sig = base64.b64encode(
        hmac.new(key, canonical.encode(), hashlib.sha256).digest()
    ).decode()
    return sig, canonical


def request_api(path, business=None, method="GET", secret=APP_SECRET):
    """构造带签名的完整请求并返回响应文本"""
    params = {
        "uuid":      str(uuidlib.uuid4()),          # 带横杠的标准 UUID
        "timestamp": str(int(time.time() * 1000)),  # 毫秒级时间戳
        "access_id": ACCESS_ID,
    }
    if business:
        params.update(business)
    sig, _ = make_signature(params, method, secret)
    params["signature"] = urllib.parse.quote(sig, safe="")  # Base64 需 URL 编码
    qs = "&".join("%s=%s" % (k, v) for k, v in params.items())
    url = BASE_URL + path + "?" + qs
    req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
    try:
        with urllib.request.urlopen(req, timeout=15) as r:
            return r.status, r.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", "replace")


def main():
    print("=" * 64)
    print("ibuscloud API 签名请求演示")
    print("appSecret :", APP_SECRET)
    print("接口      :", DEMO_PATH)
    print("=" * 64)

    params = dict(DEMO_PARAMS)
    params["uuid"] = str(uuidlib.uuid4())
    params["timestamp"] = str(int(time.time() * 1000))
    sig, canonical = make_signature(params, "GET")

    print("\n[1] canonical（前 120 字符）:")
    print("   ", canonical[:120], "...")
    print("\n[2] signature:")
    print("   ", sig)

    print("\n[3] 发起请求 ...")
    status, body = request_api(DEMO_PATH, DEMO_PARAMS)
    print("HTTP", status)
    print(body[:1500])
    print("\n" + "=" * 64)
    print("result=0 即签名验证通过；10001=签名失败（后端包装成“系统时间不准确”）")


if __name__ == "__main__":
    try:
        main()
    except Exception as e:
        print("出错了:", e)
    # 防止双击运行时窗口一闪而过
    print()
    try:
        input("按回车键退出 ...")
    except (EOFError, KeyboardInterrupt):
        pass
