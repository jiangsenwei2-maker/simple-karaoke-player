package com.local.karaoke.http;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import com.local.karaoke.R;
import com.local.karaoke.data.LibraryRepository;
import com.local.karaoke.data.Prefs;
import com.local.karaoke.ui.SettingsActivity;

/**
 * 前台服务：承载网页传歌 HTTP 服务，息屏/后台仍可上传。
 */
public class HttpService extends Service {

    private static final String TAG = "KaraokeHttp";
    public static final String ACTION_START = "com.local.karaoke.http.START";
    public static final String ACTION_STOP = "com.local.karaoke.http.STOP";

    private static final String CHANNEL_ID = "karaoke_http";
    private static final int NOTIF_ID = 1201;

    private static volatile boolean running = false;
    private static volatile int port = HttpServer.PORT;

    public static boolean isRunning() {
        return running;
    }

    /** 形如 http://192.168.1.10:8080，未连接 Wi-Fi 时为 null。 */
    @Nullable
    public static String getAddress() {
        if (!running) return null;
        String ip = HttpServer.localIp();
        return ip == null ? null : "http://" + ip + ":" + port;
    }

    private HttpServer server;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable rescanTask = () -> LibraryRepository.get(this).scan();

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        }

        startForegroundCompat(buildNotification(getString(R.string.http_starting)));

        if (running) {
            updateNotification();
            return START_STICKY;
        }
        if (!Prefs.hasFolder(this)) {
            Toast.makeText(getApplicationContext(), R.string.http_need_folder,
                    Toast.LENGTH_LONG).show();
            stopForegroundCompat();
            stopSelf();
            return START_NOT_STICKY;
        }

        try {
            server = new HttpServer(this, this::scheduleRescan);
            server.start();
            running = true;
            port = server.getPort();
            updateNotification();
            Log.d(TAG, "service started, address=" + getAddress());
        } catch (Throwable t) {
            Log.w(TAG, "start failed", t);
            running = false;
            Toast.makeText(getApplicationContext(),
                    getString(R.string.http_start_failed) + "：" + t.getClass().getSimpleName(),
                    Toast.LENGTH_LONG).show();
            stopForegroundCompat();
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (server != null) {
            server.stop();
            server = null;
        }
        running = false;
        main.removeCallbacks(rescanTask);
        Log.d(TAG, "service destroyed");
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void scheduleRescan() {
        main.removeCallbacks(rescanTask);
        main.postDelayed(rescanTask, 1500L);
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null) return;
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, getString(R.string.http_channel),
                    NotificationManager.IMPORTANCE_LOW);
            channel.setDescription(getString(R.string.http_title));
            nm.createNotificationChannel(channel);
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, SettingsActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0, open, flags);

        Intent stop = new Intent(this, HttpService.class).setAction(ACTION_STOP);
        PendingIntent stopIntent = PendingIntent.getService(this, 1, stop, flags);

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_music)
                .setContentTitle(getString(R.string.http_notification_title))
                .setContentText(text)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(contentIntent)
                .addAction(0, getString(R.string.http_stop), stopIntent)
                .build();
    }

    private void updateNotification() {
        String addr = getAddress();
        String text = addr != null ? addr : getString(R.string.http_no_wifi);
        startForegroundCompat(buildNotification(text));
    }

    private void startForegroundCompat(Notification n) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private void stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }
    }
}
