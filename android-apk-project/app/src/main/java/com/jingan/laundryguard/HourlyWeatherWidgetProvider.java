package com.jingan.laundryguard;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Calendar;

public class HourlyWeatherWidgetProvider extends AppWidgetProvider {
    public static final String ACTION_REFRESH_WIDGET = "com.jingan.laundryguard.ACTION_REFRESH_WIDGET";
    public static final String PREFS_NAME = "jingan_laundry_widget_prefs";

    private static String getTomorrowWeekdayName() {
        String[] wks = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_YEAR, 1);
        int idx = cal.get(Calendar.DAY_OF_WEEK) - 1;
        if (idx < 0 || idx >= wks.length) return "明天";
        return "明天(" + wks[idx] + ")";
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        updateAllWidgets(context);
        fetchLatestForWidgetAsync(context);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent != null && ACTION_REFRESH_WIDGET.equals(intent.getAction())) {
            fetchLatestForWidgetAsync(context);
        }
    }

    public static void updateAllWidgets(Context context) {
        try {
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            ComponentName cn = new ComponentName(context, HourlyWeatherWidgetProvider.class);
            int[] ids = manager.getAppWidgetIds(cn);
            if (ids == null || ids.length == 0) return;

            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String locName = prefs.getString("loc_name", "上海市黄浦区人民广场");
            String savedLat = prefs.getString("lat", "31.2304");
            if (locName == null || "31.2335".equals(savedLat)) {
                locName = "上海市黄浦区人民广场";
            }
            String statusBadge = prefs.getString("status_badge", "☀️ 适宜晾晒");
            boolean isSafe = prefs.getBoolean("is_safe", true);
            String defaultFooter = "💡 正在实时监测降雨 · " + getTomorrowWeekdayName() + "天气已同步";
            String footerText = prefs.getString("footer_text", defaultFooter);
            String hoursJson = prefs.getString("hours_json", "");

            for (int appWidgetId : ids) {
                RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_hourly_weather);
                views.setTextViewText(R.id.widget_location, "📍 " + locName);
                views.setTextViewText(R.id.widget_status_badge, statusBadge);
                views.setTextColor(R.id.widget_status_badge, isSafe ? Color.parseColor("#6EE7B7") : Color.parseColor("#FCA5A5"));
                views.setTextViewText(R.id.widget_footer, footerText);

                if (hoursJson != null && !hoursJson.isEmpty()) {
                    JSONArray arr = new JSONArray(hoursJson);
                    int[] timeIds = {R.id.h0_time, R.id.h1_time, R.id.h2_time, R.id.h3_time, R.id.h4_time, R.id.h5_time};
                    int[] iconIds = {R.id.h0_icon, R.id.h1_icon, R.id.h2_icon, R.id.h3_icon, R.id.h4_icon, R.id.h5_icon};
                    int[] tempIds = {R.id.h0_temp, R.id.h1_temp, R.id.h2_temp, R.id.h3_temp, R.id.h4_temp, R.id.h5_temp};
                    int[] probIds = {R.id.h0_prob, R.id.h1_prob, R.id.h2_prob, R.id.h3_prob, R.id.h4_prob, R.id.h5_prob};

                    for (int i = 0; i < 6 && i < arr.length(); i++) {
                        JSONObject item = arr.getJSONObject(i);
                        views.setTextViewText(timeIds[i], item.optString("time", "--:--"));
                        views.setTextViewText(iconIds[i], item.optString("icon", "⛅"));
                        views.setTextViewText(tempIds[i], item.optString("temp", "--°"));
                        int prob = item.optInt("prob", 0);
                        views.setTextViewText(probIds[i], "💧" + prob + "%");
                        views.setTextColor(probIds[i], prob >= 50 ? Color.parseColor("#FCA5A5") : Color.parseColor("#7DD3FC"));
                    }
                }

                Intent openIntent = new Intent(context, MainActivity.class);
                PendingIntent openPi = PendingIntent.getActivity(
                    context, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                );
                views.setOnClickPendingIntent(R.id.widget_root, openPi);

                Intent refreshIntent = new Intent(context, HourlyWeatherWidgetProvider.class);
                refreshIntent.setAction(ACTION_REFRESH_WIDGET);
                PendingIntent refreshPi = PendingIntent.getBroadcast(
                    context, 1, refreshIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                );
                views.setOnClickPendingIntent(R.id.widget_btn_refresh, refreshPi);

                manager.updateAppWidget(appWidgetId, views);
            }
        } catch (Exception ignored) {
        }
    }

    public static void fetchLatestForWidgetAsync(final Context context) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                    String lat = prefs.getString("lat", "31.2304");
                    String lon = prefs.getString("lon", "121.4737");
                    if ("31.2335".equals(lat)) {
                        lat = "31.2304";
                        lon = "121.4737";
                    }

                    String cyUrl = "https://api.caiyunapp.com/v2.6/Z3Q4JdHvdlphC5BV/" + lon + "," + lat + "/weather?dailysteps=3&hourlysteps=6";
                    URL url = new URL(cyUrl);
                    HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(8000);
                    BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null) sb.append(line);
                    reader.close();

                    JSONObject json = new JSONObject(sb.toString());
                    if ("ok".equals(json.optString("status"))) {
                        JSONObject res = json.optJSONObject("result");
                        String keypoint = res != null ? res.optString("forecast_keypoint", "") : "";
                        JSONObject hourly = res != null ? res.optJSONObject("hourly") : null;
                        JSONObject daily = res != null ? res.optJSONObject("daily") : null;

                        String tomorrowTip = "";
                        if (daily != null) {
                            JSONArray dPrecip = daily.optJSONArray("precipitation");
                            JSONArray dSky = daily.optJSONArray("skycon");
                            if (dPrecip != null && dPrecip.length() > 1 && dSky != null && dSky.length() > 1) {
                                int tProb = (int) Math.round(dPrecip.getJSONObject(1).optDouble("probability", 0));
                                String tSky = dSky.getJSONObject(1).optString("value", "");
                                boolean tRain = tSky.contains("RAIN") || tProb >= 50;
                                tomorrowTip = " · " + getTomorrowWeekdayName() + (tRain ? "有雨勿晾(" + tProb + "%)" : "无雨适宜晾晒");
                            }
                        }

                        if (hourly != null) {
                            JSONArray precipArr = hourly.optJSONArray("precipitation");
                            JSONArray tempArr = hourly.optJSONArray("temperature");
                            JSONArray skyArr = hourly.optJSONArray("skycon");
                            JSONArray outArr = new JSONArray();
                            int maxProb2h = 0;

                            for (int i = 0; i < 6 && precipArr != null && i < precipArr.length(); i++) {
                                JSONObject pObj = precipArr.getJSONObject(i);
                                JSONObject tObj = tempArr.getJSONObject(i);
                                JSONObject sObj = skyArr.getJSONObject(i);

                                String dt = pObj.optString("datetime", "");
                                String tShort = i == 0 ? "现在" : (dt.length() >= 16 ? dt.substring(11, 16) : dt);
                                int prob = (int) Math.round(pObj.optDouble("probability", 0));
                                int temp = (int) Math.round(tObj.optDouble("value", 18.0));
                                String sky = sObj.optString("value", "CLOUDY");
                                if (i <= 2 && prob > maxProb2h) maxProb2h = prob;

                                String icon = sky.contains("RAIN") ? "🌧️" : (sky.contains("CLEAR") ? "☀️" : "⛅");
                                JSONObject item = new JSONObject();
                                item.put("time", tShort);
                                item.put("icon", icon);
                                item.put("temp", temp + "°");
                                item.put("prob", prob);
                                outArr.put(item);
                            }

                            boolean safe = maxProb2h < 50;
                            String footer = "💡 " + (keypoint.isEmpty() ? "实时守护中" : keypoint) + tomorrowTip;
                            prefs.edit()
                                .putString("hours_json", outArr.toString())
                                .putBoolean("is_safe", safe)
                                .putString("status_badge", safe ? "☀️ 适宜晾晒" : "🌧️ 快收衣(" + maxProb2h + "%)")
                                .putString("footer_text", footer)
                                .apply();

                            updateAllWidgets(context);
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        }).start();
    }
}
