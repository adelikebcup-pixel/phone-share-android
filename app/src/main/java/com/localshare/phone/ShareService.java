package com.localshare.phone;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

public final class ShareService extends Service {
    public static final String STOP = "com.localshare.phone.STOP";
    public static volatile boolean running;
    public static volatile String lastError = "";
    private HttpServer server;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private String notifiedUrl = "";
    private final Runnable addressPoll = new Runnable() {
        public void run() {
            if (!running) return;
            String url = NetworkAddress.primaryUrl(AppState.port(ShareService.this));
            if (!url.equals(notifiedUrl)) {
                notifiedUrl = url;
                ((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).notify(104, notification());
            }
            handler.postDelayed(this, 5000);
        }
    };
    public void onCreate() {
        super.onCreate();
        NotificationChannel channel = new NotificationChannel("sharing", "文件共享服务", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("手机正在通过局域网共享你选择的文件，可随时停止");
        ((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(channel);
    }
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) { stopSelf(); return START_NOT_STICKY; }
        if (Build.VERSION.SDK_INT >= 34) startForeground(104, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(104, notification());
        if (server != null && server.isRunning()) return START_STICKY;
        try {
            lastError = "";
            server = new HttpServer(this, AppState.store(this), () -> handler.post(this::stopSelf));
            server.start(AppState.port(this));
            running = true;
            PowerManager power = (PowerManager)getSystemService(POWER_SERVICE);
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PhoneShare:server");
            wakeLock.acquire();
            WifiManager wifi = (WifiManager)getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wifi != null) { wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "PhoneShare:network"); wifiLock.acquire(); }
            handler.post(addressPoll);
        } catch (Exception error) {
            lastError = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            stopSelf();
        }
        return START_STICKY;
    }
    private Notification notification() {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent content = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, ShareService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String url = NetworkAddress.primaryUrl(AppState.port(this));
        return new Notification.Builder(this, "sharing").setSmallIcon(R.drawable.ic_stat_share)
                .setContentTitle("手机共享服务已开启")
                .setContentText(url.isEmpty() ? "连接 Wi-Fi 后可在浏览器访问" : url)
                .setContentIntent(content).setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "停止共享", stop).build()).build();
    }
    public void onDestroy() {
        running = false;
        handler.removeCallbacksAndMessages(null);
        if (server != null) { server.stop(); server = null; }
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
    public IBinder onBind(Intent intent) { return null; }
}
