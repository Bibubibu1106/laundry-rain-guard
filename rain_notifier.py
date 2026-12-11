#!/usr/bin/env python3
"""
露天晾衣防雨卫士 · 后台实时巡检与手机强提醒服务
默认监测位置：上海市黄浦区人民广场 (31.2304°N, 121.4737°E)

支持两种核心提醒：
1. 【快下雨了紧急收衣提醒】：实时监测当前及未来 2 小时 15分钟级/逐小时降水，一旦有雨立即提醒收衣服
2. 【未来 7 天降雨与洗晒决策提醒】：提前告知未来哪几天会下雨（切勿晾衣）、哪几天晴好干燥（推荐把衣服晾出去）
"""

import argparse
import json
import os
import subprocess
import time
import urllib.parse
import urllib.request
from datetime import datetime
from http.server import SimpleHTTPRequestHandler, HTTPServer

DEFAULT_LOCATION = {
    "name": "上海市黄浦区人民广场",
    "lat": 31.2304,
    "lon": 121.4737,
}


def fetch_jingan_weather(lat=DEFAULT_LOCATION["lat"], lon=DEFAULT_LOCATION["lon"]):
    url = (
        f"https://api.open-meteo.com/v1/forecast"
        f"?latitude={lat}&longitude={lon}"
        f"&current=temperature_2m,relative_humidity_2m,precipitation,rain,weather_code,wind_speed_10m"
        f"&minutely_15=precipitation,rain"
        f"&hourly=temperature_2m,relative_humidity_2m,precipitation_probability,precipitation,weather_code"
        f"&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum,precipitation_hours,precipitation_probability_max,wind_speed_10m_max"
        f"&timezone=Asia%2FShanghai&forecast_days=7&forecast_minutely_15=8"
    )
    req = urllib.request.Request(url, headers={"User-Agent": "LaundryRainGuard/1.0"})
    with urllib.request.urlopen(req, timeout=15) as resp:
        return json.loads(resp.read().decode("utf-8"))


def analyze_rain_and_laundry(data):
    curr = data.get("current", {})
    min15 = data.get("minutely_15", {})
    daily = data.get("daily", {})

    curr_rain = curr.get("precipitation", 0.0) or 0.0
    curr_temp = curr.get("temperature_2m", 0.0)
    curr_hum = curr.get("relative_humidity_2m", 0)

    next_2h_rains = min15.get("precipitation", [])[:8]
    next_2h_times = min15.get("time", [])[:8]
    max_2h_rain = max(next_2h_rains) if next_2h_rains else 0.0

    # 1. Check immediate rain / approaching rain within 2 hours
    urgent_collect = False
    urgent_title = ""
    urgent_body = ""

    if curr_rain > 0:
        urgent_collect = True
        urgent_title = f"🚨【立即收衣】{DEFAULT_LOCATION['name']}正在下雨！"
        urgent_body = (
            f"当前实测降水量 {curr_rain}mm，湿度 {curr_hum}%，气温 {curr_temp}°C。"
            f"如果衣服还在外面晾着，请立刻收进屋内！"
        )
    elif max_2h_rain > 0:
        first_idx = next((i for i, v in enumerate(next_2h_rains) if v > 0), 0)
        rain_time = next_2h_times[first_idx].split("T")[-1] if first_idx < len(next_2h_times) else "即将"
        urgent_collect = True
        urgent_title = f"🚨【快下雨了·快收衣】{DEFAULT_LOCATION['name']} {rain_time} 将降雨！"
        urgent_body = (
            f"雷达预测 {rain_time} 起有降水（峰值 {max_2h_rain}mm），当前湿度 {curr_hum}%。"
            f"请趁下雨前赶紧把外面的衣服收回来！"
        )

    # 2. Analyze next 7 days: which days will rain vs which days to hang clothes out
    rainy_days = []
    good_days = []
    dates = daily.get("time", [])
    probs = daily.get("precipitation_probability_max", [])
    sums = daily.get("precipitation_sum", [])
    hours = daily.get("precipitation_hours", [])

    weekday_names = ["周一", "周二", "周三", "周四", "周五", "周六", "周日"]

    for idx, d_str in enumerate(dates):
        dt = datetime.strptime(d_str, "%Y-%m-%d")
        wk = weekday_names[dt.weekday()]
        short_d = dt.strftime("%m/%d")
        label = f"今天({short_d})" if idx == 0 else (f"明天({short_d} {wk})" if idx == 1 else f"{short_d}({wk})")

        p = probs[idx] if idx < len(probs) else 0
        s = sums[idx] if idx < len(sums) else 0.0
        h = hours[idx] if idx < len(hours) else 0.0

        if s >= 1.0 or p >= 45:
            rainy_days.append(f"{label}[雨量{s}mm/概率{p}%]")
        elif s == 0.0 and p <= 20:
            good_days.append(f"{label}[无雨适宜晾晒]")

    plan_title = f"📅【未来7天降雨&洗晒指南】{DEFAULT_LOCATION['name']}"
    rain_part = "、".join(rainy_days) if rainy_days else "未来7天暂无明显降雨"
    good_part = "、".join(good_days) if good_days else "近期湿度偏高请视情况短晒"
    plan_body = f"⚠️ 有雨切勿外晾：{rain_part}\n✅ 推荐把衣服晾出去：{good_part}"

    return {
        "urgent_collect": urgent_collect,
        "urgent_title": urgent_title,
        "urgent_body": urgent_body,
        "plan_title": plan_title,
        "plan_body": plan_body,
    }


def send_macos_notification(title, body, speak=False):
    try:
        safe_title = title.replace('"', '\\"')
        safe_body = body.replace('"', '\\"').replace("\n", " ")
        script = f'display notification "{safe_body}" with title "{safe_title}" sound name "Glass"'
        subprocess.run(["osascript", "-e", script], check=False)
        if speak:
            subprocess.run(["say", "-v", "Tingting", f"{title}。{body}"], check=False)
    except Exception:
        pass


def send_remote_pushes(title, body, bark_key="", wechat_key="", ntfy_topic=""):
    results = []
    # 1. Bark (iOS)
    if bark_key:
        try:
            base = bark_key if bark_key.startswith("http") else f"https://api.day.app/{bark_key.strip('/')}"
            url = f"{base.rstrip('/')}/{urllib.parse.quote(title)}/{urllib.parse.quote(body)}?level=timeSensitive&sound=alarm"
            urllib.request.urlopen(url, timeout=8)
            results.append("Bark推送成功")
        except Exception as e:
            results.append(f"Bark失败:{e}")

    # 2. ServerChan / PushPlus (WeChat)
    if wechat_key:
        try:
            if wechat_key.startswith("SCT"):
                url = f"https://sctapi.ftqq.com/{wechat_key}.send"
                payload = urllib.parse.urlencode({"title": title, "desp": body}).encode("utf-8")
                urllib.request.urlopen(url, data=payload, timeout=8)
            else:
                url = "https://www.pushplus.plus/send"
                payload = json.dumps({"token": wechat_key, "title": title, "content": body}).encode("utf-8")
                req = urllib.request.Request(url, data=payload, headers={"Content-Type": "application/json"})
                urllib.request.urlopen(req, timeout=8)
            results.append("微信推送成功")
        except Exception as e:
            results.append(f"微信推送失败:{e}")

    # 3. Ntfy
    if ntfy_topic:
        try:
            url = f"https://ntfy.sh/{ntfy_topic.strip()}"
            req = urllib.request.Request(
                url,
                data=body.encode("utf-8"),
                headers={"Title": title.encode("utf-8"), "Priority": "high"},
            )
            urllib.request.urlopen(req, timeout=8)
            results.append("Ntfy推送成功")
        except Exception as e:
            results.append(f"Ntfy失败:{e}")

    return results


def main():
    parser = argparse.ArgumentParser(description="露天晾衣防雨卫士 - 上海市黄浦区人民广场")
    parser.add_argument("--check-once", action="store_true", help="立即执行一次实时降雨与未来7天晾晒诊断")
    parser.add_argument("--notify-mac", action="store_true", help="发送 macOS 原生系统通知弹窗")
    parser.add_argument("--bark", default=os.environ.get("BARK_KEY", ""), help="iOS Bark 推送 Key")
    parser.add_argument("--wechat", default=os.environ.get("WECHAT_KEY", ""), help="微信 PushPlus/Server酱 Key")
    parser.add_argument("--ntfy", default=os.environ.get("NTFY_TOPIC", ""), help="Ntfy 订阅主题")
    args = parser.parse_args()

    data = fetch_jingan_weather()
    report = analyze_rain_and_laundry(data)

    print("=" * 64)
    print(f"📍 监测点：{DEFAULT_LOCATION['name']} ({DEFAULT_LOCATION['lat']}°N, {DEFAULT_LOCATION['lon']}°E)")
    print("=" * 64)
    if report["urgent_collect"]:
        print(report["urgent_title"])
        print(report["urgent_body"])
        if args.notify_mac:
            send_macos_notification(report["urgent_title"], report["urgent_body"])
        send_remote_pushes(report["urgent_title"], report["urgent_body"], args.bark, args.wechat, args.ntfy)
    else:
        print("✅ 当前及未来 2 小时暂无降雨，室外晾衣安全。")

    print("-" * 64)
    print(report["plan_title"])
    print(report["plan_body"])
    print("=" * 64)

    if args.notify_mac:
        send_macos_notification(report["plan_title"], report["plan_body"])


if __name__ == "__main__":
    main()
