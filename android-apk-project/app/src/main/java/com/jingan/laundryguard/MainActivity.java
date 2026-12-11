package com.jingan.laundryguard;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Icon;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private static final String CHANNEL_URGENT = "jingan_rain_guard_urgent";
    private static final String CHANNEL_SILENT = "jingan_rain_guard_silent";
    private static final String CHANNEL_ONGOING = "jingan_rain_guard_ongoing";
    private static final int ONGOING_NOTIFY_ID = 8801;

    private WebView webView;
    private Handler handler;
    private boolean guardEnabled = false;
    private boolean ongoingBarEnabled = true;
    private boolean dndEnabled = true;
    private int pollMinutes = 10;

    private final Runnable periodicCheckTask = new Runnable() {
        @Override
        public void run() {
            if (webView != null) {
                webView.evaluateJavascript("if(window.runBackgroundPollFromNative){window.runBackgroundPollFromNative();}", null);
            }
            HourlyWeatherWidgetProvider.fetchLatestForWidgetAsync(MainActivity.this);
            if (handler != null) {
                handler.postDelayed(this, pollMinutes * 60 * 1000L);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        createNotificationChannels();
        requestRuntimePermissions();

        getWindow().getDecorView().setBackgroundColor(Color.parseColor("#E0F2FE"));
        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#E0F2FE"));
        setContentView(webView);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        settings.setGeolocationEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);

        webView.setWebViewClient(new WebViewClient());
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
                callback.invoke(origin, true, false);
            }
        });
        webView.addJavascriptInterface(new AndroidBridge(this), "AndroidBridge");

        webView.loadUrl("file:///android_asset/index.html");

        updateOngoingGuardNotification("上海市黄浦区人民广场", "正在守护露天衣物 · 每10分钟自动巡检");
        HourlyWeatherWidgetProvider.updateAllWidgets(this);

        handler = new Handler(Looper.getMainLooper());
        handler.postDelayed(periodicCheckTask, 10 * 60 * 1000L);
    }

    private void requestRuntimePermissions() {
        if (Build.VERSION.SDK_INT >= 23) {
            if (checkSelfPermission("android.permission.ACCESS_FINE_LOCATION") != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{
                    "android.permission.POST_NOTIFICATIONS",
                    "android.permission.ACCESS_FINE_LOCATION",
                    "android.permission.ACCESS_COARSE_LOCATION"
                }, 101);
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 102) {
            fetchAndroidNativeGps();
        }
    }

    private void fetchAndroidNativeGps() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (Build.VERSION.SDK_INT >= 23) {
                        if (checkSelfPermission("android.permission.ACCESS_FINE_LOCATION") != PackageManager.PERMISSION_GRANTED
                            && checkSelfPermission("android.permission.ACCESS_COARSE_LOCATION") != PackageManager.PERMISSION_GRANTED) {
                            requestPermissions(new String[]{
                                "android.permission.ACCESS_FINE_LOCATION",
                                "android.permission.ACCESS_COARSE_LOCATION"
                            }, 102);
                            return;
                        }
                    }
                    final LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
                    if (lm == null) return;

                    String[] providers = new String[]{
                        LocationManager.GPS_PROVIDER,
                        LocationManager.NETWORK_PROVIDER,
                        LocationManager.PASSIVE_PROVIDER
                    };

                    Location bestLoc = null;
                    for (String p : providers) {
                        try {
                            if (lm.isProviderEnabled(p)) {
                                Location loc = lm.getLastKnownLocation(p);
                                if (loc != null) {
                                    if (bestLoc == null || loc.getTime() > bestLoc.getTime()) {
                                        bestLoc = loc;
                                    }
                                }
                            }
                        } catch (Exception ignored) {}
                    }

                    if (bestLoc != null) {
                        deliverGpsToWeb(bestLoc.getLatitude(), bestLoc.getLongitude());
                        return;
                    }

                    final LocationListener listener = new LocationListener() {
                        @Override
                        public void onLocationChanged(Location location) {
                            if (location != null) {
                                try { lm.removeUpdates(this); } catch (Exception ignored) {}
                                deliverGpsToWeb(location.getLatitude(), location.getLongitude());
                            }
                        }
                        @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
                        @Override public void onProviderEnabled(String provider) {}
                        @Override public void onProviderDisabled(String provider) {}
                    };

                    for (String p : providers) {
                        try {
                            if (lm.isProviderEnabled(p)) {
                                lm.requestSingleUpdate(p, listener, Looper.getMainLooper());
                            }
                        } catch (Exception ignored) {}
                    }
                } catch (Exception ignored) {}
            }
        });
    }

    private void deliverGpsToWeb(final double lat, final double lon) {
        if (webView != null) {
            webView.post(new Runnable() {
                @Override
                public void run() {
                    webView.evaluateJavascript("if(window.onNativeGpsResult){window.onNativeGpsResult(" + lat + "," + lon + ");}", null);
                }
            });
        }
    }

    private void createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager == null) return;

            NotificationChannel urgentChannel = new NotificationChannel(
                CHANNEL_URGENT,
                "快下雨收衣与每日7天洗晒强提醒",
                NotificationManager.IMPORTANCE_HIGH
            );
            urgentChannel.setDescription("提前2小时快下雨报警与每晚7点洗晒指南");
            urgentChannel.enableVibration(true);
            manager.createNotificationChannel(urgentChannel);

            NotificationChannel silentChannel = new NotificationChannel(
                CHANNEL_SILENT,
                "夜间免打扰静默通知",
                NotificationManager.IMPORTANCE_LOW
            );
            silentChannel.setDescription("夜间23:00-07:00免打扰时段静默文字通知");
            silentChannel.enableVibration(false);
            silentChannel.setSound(null, null);
            manager.createNotificationChannel(silentChannel);

            NotificationChannel ongoingChannel = new NotificationChannel(
                CHANNEL_ONGOING,
                "露天晾衣守护常驻状态栏（防杀后台）",
                NotificationManager.IMPORTANCE_LOW
            );
            ongoingChannel.setDescription("保持App在后台稳定巡检当前监测地点天气");
            ongoingChannel.enableVibration(false);
            ongoingChannel.setSound(null, null);
            manager.createNotificationChannel(ongoingChannel);
        }
    }

    private boolean isInNightDndWindow() {
        if (!dndEnabled) return false;
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return (hour >= 23 || hour < 7);
    }

    private Bitmap cachedMintIconBmp = null;

    private Bitmap getFreshMintIconBitmap() {
        if (cachedMintIconBmp != null) return cachedMintIconBmp;
        int size = 192;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // 1. 方案 B：奶油晴空蓝圆角渐变底板 (#BAE6FD -> #7DD3FC)
        LinearGradient grad = new LinearGradient(
            0, 0, size, size,
            new int[]{Color.parseColor("#BAE6FD"), Color.parseColor("#7DD3FC")},
            null,
            Shader.TileMode.CLAMP
        );
        p.setShader(grad);
        canvas.drawRoundRect(new RectF(0, 0, size, size), 42f, 42f, p);
        p.setShader(null);

        // 2. 左上方柠檬暖阳（双层柔光圆）
        p.setColor(Color.parseColor("#FEF08A"));
        canvas.drawCircle(68f, 68f, 36f, p);
        p.setColor(Color.parseColor("#FACC15"));
        canvas.drawCircle(68f, 68f, 25f, p);

        // 3. 大朵蓬松白云（无下方琐碎水滴，极简干净）
        p.setColor(Color.WHITE);
        canvas.drawCircle(68f, 108f, 26f, p);
        canvas.drawCircle(102f, 96f, 32f, p);
        canvas.drawCircle(132f, 110f, 24f, p);
        canvas.drawRoundRect(new RectF(46f, 104f, 154f, 134f), 16f, 16f, p);

        cachedMintIconBmp = bmp;
        return bmp;
    }

    private void showSystemNotification(String title, String body, boolean forceSilent) {
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;

        boolean useSilent = forceSilent || isInNightDndWindow();
        String chId = useSilent ? CHANNEL_SILENT : CHANNEL_URGENT;

        Intent intent = new Intent(this, MainActivity.class);
        PendingIntent pendingIntent = PendingIntent.getActivity(
            this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(this, chId);
        } else {
            builder = new Notification.Builder(this);
            builder.setPriority(useSilent ? Notification.PRIORITY_LOW : Notification.PRIORITY_HIGH);
        }

        Bitmap iconBmp = getFreshMintIconBitmap();
        String firstLine = body != null && body.contains("\n") ? body.split("\n")[0] : body;
        builder.setSmallIcon(Icon.createWithBitmap(iconBmp))
               .setLargeIcon(iconBmp)
               .setContentTitle(title)
               .setContentText(firstLine)
               .setStyle(new Notification.BigTextStyle().bigText(body))
               .setContentIntent(pendingIntent)
               .setAutoCancel(true);

        // 固定通知槽位 ID：7天指南使用 8803，防雨/收衣提醒使用 8802，避免重复堆叠多张通知卡片
        int notifyId = (title != null && title.contains("7天")) ? 8803 : 8802;
        manager.notify(notifyId, builder.build());
    }

    private void updateOngoingGuardNotification(String locationName, String statusLine) {
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;

        if (!guardEnabled || !ongoingBarEnabled) {
            manager.cancel(ONGOING_NOTIFY_ID);
            return;
        }

        Intent intent = new Intent(this, MainActivity.class);
        PendingIntent pendingIntent = PendingIntent.getActivity(
            this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(this, CHANNEL_ONGOING);
        } else {
            builder = new Notification.Builder(this);
        }

        Bitmap iconBmp = getFreshMintIconBitmap();
        String shortLoc = locationName != null ? locationName.replace("上海市", "").replace("市辖区", "") : "人民广场";
        String firstLine = statusLine != null && statusLine.contains("\n") ? statusLine.split("\n")[0] : statusLine;
        builder.setSmallIcon(Icon.createWithBitmap(iconBmp))
               .setLargeIcon(iconBmp)
               .setContentTitle("🌤️ 晾衣守护 · " + shortLoc)
               .setContentText(firstLine)
               .setStyle(new Notification.BigTextStyle().bigText(statusLine))
               .setOngoing(true)
               .setContentIntent(pendingIntent);

        manager.notify(ONGOING_NOTIFY_ID, builder.build());
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    public class AndroidBridge {
        private final Context context;

        AndroidBridge(Context ctx) {
            this.context = ctx;
        }

        /**
         * 原生 HTTP GET 请求桥接（彻底绕过 WebView 的 CORS 跨域限制，完美支持彩云天气与和风天气 API）
         */
        @JavascriptInterface
        public String httpGet(String urlStr) {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(urlStr);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(3500);
                conn.setReadTimeout(3500);
                conn.setRequestProperty("User-Agent", "JingAnLaundryGuard/3.5");
                conn.setRequestProperty("Accept", "application/json");

                int code = conn.getResponseCode();
                InputStream is = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
                if (is == null) {
                    return "{\"_httpErrorCode\":" + code + "}";
                }
                String encoding = conn.getContentEncoding();
                if (encoding != null && encoding.toLowerCase().contains("gzip")) {
                    is = new java.util.zip.GZIPInputStream(is);
                }
                BufferedReader reader = new BufferedReader(new InputStreamReader(is, "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line);
                }
                reader.close();
                return sb.toString();
            } catch (Exception e) {
                return "{\"_networkException\":\"" + e.getMessage() + "\"}";
            } finally {
                if (conn != null) conn.disconnect();
            }
        }

        @JavascriptInterface
        public void postNotification(String title, String body) {
            showSystemNotification(title, body, false);
        }

        @JavascriptInterface
        public void syncSettings(boolean guard, boolean ongoingBar, boolean dnd, int intervalMin, String locName, String statusLine) {
            guardEnabled = guard;
            ongoingBarEnabled = ongoingBar;
            dndEnabled = dnd;
            if (intervalMin >= 5) pollMinutes = intervalMin;
            updateOngoingGuardNotification(locName, statusLine);
        }

        @JavascriptInterface
        public void syncWidgetData(String locName, String lat, String lon, String badge, boolean isSafe, String footer, String hoursJson) {
            SharedPreferences prefs = context.getSharedPreferences(HourlyWeatherWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE);
            prefs.edit()
                .putString("loc_name", locName)
                .putString("lat", lat)
                .putString("lon", lon)
                .putString("status_badge", badge)
                .putBoolean("is_safe", isSafe)
                .putString("footer_text", footer)
                .putString("hours_json", hoursJson)
                .apply();
            HourlyWeatherWidgetProvider.updateAllWidgets(context);
            updateOngoingGuardNotification(locName, badge + " · " + footer);
        }

        @JavascriptInterface
        public String geocodeSearch(String query) {
            try {
                Geocoder geocoder = new Geocoder(context, Locale.CHINA);
                List<Address> list = geocoder.getFromLocationName(query, 4);
                JSONArray arr = new JSONArray();
                if (list != null) {
                    for (Address a : list) {
                        if (a.hasLatitude() && a.hasLongitude()) {
                            JSONObject obj = new JSONObject();
                            String city = a.getLocality() != null ? a.getLocality() : (a.getAdminArea() != null ? a.getAdminArea() : "");
                            String sub = a.getSubLocality() != null ? a.getSubLocality() : "";
                            String feat = a.getFeatureName() != null ? a.getFeatureName() : query;
                            String full = (city + sub + (feat.equals(sub) ? "" : feat)).trim();
                            obj.put("name", full.isEmpty() ? query : full);
                            obj.put("detail", a.getAddressLine(0) != null ? a.getAddressLine(0) : (city + " " + sub));
                            obj.put("lat", a.getLatitude());
                            obj.put("lon", a.getLongitude());
                            arr.put(obj);
                        }
                    }
                }
                return arr.toString();
            } catch (Exception e) {
                return "[]";
            }
        }

        @JavascriptInterface
        public String reverseGeocode(double lat, double lon) {
            try {
                Geocoder geocoder = new Geocoder(context, Locale.CHINA);
                List<Address> list = geocoder.getFromLocation(lat, lon, 1);
                if (list != null && !list.isEmpty()) {
                    Address a = list.get(0);
                    String city = a.getLocality() != null ? a.getLocality() : (a.getAdminArea() != null ? a.getAdminArea() : "");
                    String sub = a.getSubLocality() != null ? a.getSubLocality() : "";
                    String road = a.getThoroughfare() != null ? a.getThoroughfare() : (a.getFeatureName() != null ? a.getFeatureName() : "");
                    String res = (city + sub + road).trim();
                    if (!res.isEmpty()) return res;
                }
            } catch (Exception ignored) {}
            return "";
        }

        @JavascriptInterface
        public void requestNativeLocation() {
            fetchAndroidNativeGps();
        }

        @JavascriptInterface
        public void openExternalUrl(String url) {
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            } catch (Exception ignored) {
            }
        }

        @JavascriptInterface
        public void openKeepAliveSettings() {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                    intent.setData(Uri.parse("package:" + getPackageName()));
                    startActivity(intent);
                    return;
                }
            } catch (Exception ignored) {
            }
            try {
                Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            } catch (Exception ignored) {
            }
        }
    }
}
