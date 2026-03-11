package com.yeheskel.firelocalplayer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;

import androidx.core.app.NotificationCompat;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;

public class PlayerService extends Service {

    private static final String TAG = "FireLocalPlayer";
    private static final int PORT = 8099;
    private static final int NOTIFICATION_ID = 8099;
    private static final String CHANNEL_ID = "fire_local_player_channel";
    private static final String PREFS_NAME = "fire_local_player_prefs";
    private static final String PREF_DEVICE_ID = "device_id";
    private static final String PREF_DEVICE_NAME = "device_name";

    private static volatile boolean serviceRunning = false;
    private static volatile String playerState = "idle";
    private static volatile long serviceStartTime = 0L;
    private static volatile long lastRequestTime = 0L;
    private static volatile long lastPlayStartedTime = 0L;

    private Thread serverThread;
    private ServerSocket serverSocket;
    private MediaPlayer mediaPlayer;
    private AudioManager audioManager;
    private PowerManager.WakeLock wakeLock;

    private volatile String currentUrl = "";

    private String deviceId;
    private String deviceName;
    private String appVersion;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public static boolean isServiceRunning() {
        return serviceRunning;
    }

    public static String getPlayerState() {
        return playerState;
    }

    public static String getFormattedUptime() {
        if (!serviceRunning || serviceStartTime <= 0) return "stopped";
        long seconds = (System.currentTimeMillis() - serviceStartTime) / 1000L;
        long hours = seconds / 3600;
        long minutes = (seconds % 3600) / 60;
        long secs = seconds % 60;
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, secs);
    }

    public static String getFormattedLastRequest() {
        if (lastRequestTime <= 0) return "none";
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                .format(new Date(lastRequestTime));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Log.i(TAG, "Service onCreate");

        serviceRunning = true;
        serviceStartTime = System.currentTimeMillis();

        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);

        loadOrCreateDeviceIdentity();
        loadAppVersion();

        createNotificationChannel();
        startForeground(NOTIFICATION_ID, buildNotification("Idle"));

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FireLocalPlayer:WakeLock");
            wakeLock.setReferenceCounted(false);
            try {
                wakeLock.acquire();
            } catch (Exception e) {
                Log.e(TAG, "Failed to acquire wakelock", e);
            }
        }

        startHttpServer();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Log.i(TAG, "Service onStartCommand");
        serviceRunning = true;

        if (!isServerActuallyRunning()) {
            startHttpServer();
        }

        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        Log.i(TAG, "Service onDestroy");
        serviceRunning = false;

        stopHttpServer();
        stopAndReleasePlayer();

        if (wakeLock != null && wakeLock.isHeld()) {
            try {
                wakeLock.release();
            } catch (Exception e) {
                Log.e(TAG, "Failed to release wakelock", e);
            }
        }

        super.onDestroy();

        mainHandler.postDelayed(() -> {
            try {
                Intent restartIntent = new Intent(getApplicationContext(), PlayerService.class);
                startService(restartIntent);
            } catch (Exception e) {
                Log.e(TAG, "Failed to restart service after destroy", e);
            }
        }, 1500);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void loadOrCreateDeviceIdentity() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);

        deviceId = prefs.getString(PREF_DEVICE_ID, null);
        if (deviceId == null || deviceId.trim().isEmpty()) {
            String androidId;
            try {
                androidId = Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID);
            } catch (Exception e) {
                androidId = null;
            }

            if (androidId != null && !androidId.trim().isEmpty()) {
                deviceId = "flp-" + androidId;
            } else {
                deviceId = "flp-" + UUID.randomUUID().toString();
            }

            prefs.edit().putString(PREF_DEVICE_ID, deviceId).apply();
        }

        deviceName = prefs.getString(PREF_DEVICE_NAME, null);
        if (deviceName == null || deviceName.trim().isEmpty()) {
            String model = Build.MODEL != null ? Build.MODEL : "Fire Device";
            deviceName = model;
            prefs.edit().putString(PREF_DEVICE_NAME, deviceName).apply();
        }
    }

    private void loadAppVersion() {
        try {
            PackageInfo pInfo = getPackageManager().getPackageInfo(getPackageName(), 0);
            appVersion = pInfo.versionName;
        } catch (Exception e) {
            appVersion = "unknown";
        }
    }

    public boolean isServerActuallyRunning() {
        try {
            return serverSocket != null && !serverSocket.isClosed() && serverSocket.isBound();
        } catch (Exception e) {
            Log.e(TAG, "isServerActuallyRunning error", e);
            return false;
        }
    }

    public float getActualVolumeNormalized() {
        try {
            if (audioManager == null) return 0f;
            int current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            if (max <= 0) return 0f;
            return (float) current / (float) max;
        } catch (Exception e) {
            Log.e(TAG, "getActualVolumeNormalized error", e);
            return 0f;
        }
    }

    private String getLocalIpAddress() {
        try {
            for (NetworkInterface intf : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (InetAddress addr : Collections.list(intf.getInetAddresses())) {
                    if (!addr.isLoopbackAddress() && addr instanceof Inet4Address) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "getLocalIpAddress error", e);
        }
        return "";
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_ID,
                        "Fire Local Player",
                        NotificationManager.IMPORTANCE_LOW
                );
                channel.setDescription("Keeps Fire Local Player running");
                nm.createNotificationChannel(channel);
            }
        }
    }

    private Notification buildNotification(String stateText) {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(
                this,
                0,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT
        );

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(deviceName)
                .setContentText("State: " + stateText)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setOngoing(true)
                .setContentIntent(pi)
                .build();
    }

    private void updateNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIFICATION_ID, buildNotification(playerState));
            }
        } catch (Exception e) {
            Log.e(TAG, "updateNotification error", e);
        }
    }

    private synchronized void startHttpServer() {
        if (isServerActuallyRunning()) return;

        serverThread = new Thread(() -> {
            try {
                serverSocket = new ServerSocket(PORT);
                Log.i(TAG, "HTTP server started on port " + PORT);

                while (!Thread.currentThread().isInterrupted() && serverSocket != null && !serverSocket.isClosed()) {
                    Socket client = serverSocket.accept();
                    handleClient(client);
                }
            } catch (Exception e) {
                Log.e(TAG, "Server error", e);
            } finally {
                Log.i(TAG, "HTTP server stopped");
            }
        });

        serverThread.setName("FireLocalPlayerServer");
        serverThread.start();
    }

    private synchronized void stopHttpServer() {
        try {
            if (serverSocket != null) {
                serverSocket.close();
            }
        } catch (Exception e) {
            Log.e(TAG, "Error closing server socket", e);
        }

        if (serverThread != null) {
            serverThread.interrupt();
        }

        serverSocket = null;
        serverThread = null;
    }

    private void handleClient(Socket client) {
        try (
                Socket socket = client;
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                BufferedWriter writer = new BufferedWriter(
                        new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))
        ) {
            lastRequestTime = System.currentTimeMillis();

            String requestLine = reader.readLine();
            if (requestLine == null || requestLine.trim().isEmpty()) {
                return;
            }

            Log.i(TAG, "Request: " + requestLine);

            String method = "";
            String path = "";
            String[] parts = requestLine.split(" ");
            if (parts.length >= 2) {
                method = parts[0].trim();
                path = parts[1].trim();
            }

            int contentLength = 0;
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                String lower = line.toLowerCase(Locale.US);
                if (lower.startsWith("content-length:")) {
                    try {
                        contentLength = Integer.parseInt(line.substring(line.indexOf(":") + 1).trim());
                    } catch (Exception ignored) {
                    }
                }
            }

            String body = "";
            if (contentLength > 0) {
                char[] buf = new char[contentLength];
                int totalRead = 0;
                while (totalRead < contentLength) {
                    int read = reader.read(buf, totalRead, contentLength - totalRead);
                    if (read == -1) break;
                    totalRead += read;
                }
                body = new String(buf, 0, totalRead);
            }

            if ("GET".equalsIgnoreCase(method) && "/ping".equals(path)) {
                JSONObject res = new JSONObject();
                res.put("status", "ok");
                res.put("device_id", deviceId);
                writeJsonResponse(writer, 200, res.toString());
                return;
            }

            if ("GET".equalsIgnoreCase(method) && "/status".equals(path)) {
                JSONObject res = new JSONObject();
                res.put("status", "ok");
                res.put("device_id", deviceId);
                res.put("device_name", deviceName);
                res.put("manufacturer", Build.MANUFACTURER);
                res.put("model", Build.MODEL);
                res.put("app_version", appVersion);
                res.put("ip", getLocalIpAddress());
                res.put("service_running", serviceRunning);
                res.put("server_running", true);
                res.put("state", playerState);
                res.put("volume", getActualVolumeNormalized());
                res.put("muted", isMuted());
                res.put("url", currentUrl);
                res.put("uptime_ms", serviceRunning ? (System.currentTimeMillis() - serviceStartTime) : 0);
                res.put("last_request_ms", lastRequestTime);
                res.put("last_play_started_ms", lastPlayStartedTime);
                writeJsonResponse(writer, 200, res.toString());
                return;
            }

            if ("POST".equalsIgnoreCase(method) && "/stop".equals(path)) {
                stopPlayback();
                JSONObject res = new JSONObject();
                res.put("status", "ok");
                res.put("state", playerState);
                writeJsonResponse(writer, 200, res.toString());
                return;
            }

            if ("POST".equalsIgnoreCase(method) && "/mute".equals(path)) {
                JSONObject req = new JSONObject(body);
                boolean muted = req.optBoolean("muted", false);
                setMuted(muted);

                JSONObject res = new JSONObject();
                res.put("status", "ok");
                res.put("muted", isMuted());
                res.put("volume", getActualVolumeNormalized());
                writeJsonResponse(writer, 200, res.toString());
                return;
            }

            if ("POST".equalsIgnoreCase(method) && "/restart_service".equals(path)) {
                stopSelf();
                JSONObject res = new JSONObject();
                res.put("status", "ok");
                res.put("message", "restart requested");
                writeJsonResponse(writer, 200, res.toString());
                return;
            }

            if ("POST".equalsIgnoreCase(method) && "/volume".equals(path)) {
                JSONObject req = new JSONObject(body);
                float volume = (float) req.optDouble("level", 1.0);
                setDeviceVolume(volume);
                JSONObject res = new JSONObject();
                res.put("status", "ok");
                res.put("volume", getActualVolumeNormalized());
                writeJsonResponse(writer, 200, res.toString());
                return;
            }

            if ("POST".equalsIgnoreCase(method) && "/play".equals(path)) {
                JSONObject req = new JSONObject(body);
                String url = req.optString("url", "");
                Float volume = req.has("volume") ? (float) req.optDouble("volume", 1.0) : null;

                if (url == null || url.trim().isEmpty()) {
                    JSONObject res = new JSONObject();
                    res.put("status", "error");
                    res.put("message", "Missing url");
                    writeJsonResponse(writer, 400, res.toString());
                    return;
                }

                playUrl(url, volume);

                JSONObject res = new JSONObject();
                res.put("status", "ok");
                res.put("state", playerState);
                res.put("url", currentUrl);
                res.put("volume", getActualVolumeNormalized());
                writeJsonResponse(writer, 200, res.toString());
                return;
            }

            JSONObject res = new JSONObject();
            res.put("status", "error");
            res.put("message", "Not found");
            writeJsonResponse(writer, 404, res.toString());

        } catch (Exception e) {
            Log.e(TAG, "Client handling error", e);
        }
    }

    private void writeJsonResponse(BufferedWriter writer, int code, String json) throws Exception {
        String statusText = "OK";
        if (code == 400) statusText = "Bad Request";
        else if (code == 404) statusText = "Not Found";
        else if (code == 500) statusText = "Internal Server Error";

        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);

        writer.write("HTTP/1.1 " + code + " " + statusText + "\r\n");
        writer.write("Content-Type: application/json; charset=utf-8\r\n");
        writer.write("Content-Length: " + bytes.length + "\r\n");
        writer.write("Connection: close\r\n");
        writer.write("\r\n");
        writer.write(json);
        writer.flush();
    }

    private synchronized void playUrl(String url, Float volume) {
        try {
            stopAndReleasePlayer();

            if (volume != null) {
                setDeviceVolume(volume);
            }

            mediaPlayer = new MediaPlayer();
            mediaPlayer.setAudioStreamType(AudioManager.STREAM_MUSIC);
            mediaPlayer.setDataSource(url);

            currentUrl = url;
            playerState = "buffering";
            updateNotification();

            mediaPlayer.setOnPreparedListener(mp -> {
                try {
                    lastPlayStartedTime = System.currentTimeMillis();
                    mp.start();
                    playerState = "playing";
                    updateNotification();
                    Log.i(TAG, "Playback started");
                } catch (Exception e) {
                    playerState = "error";
                    currentUrl = "";
                    updateNotification();
                    Log.e(TAG, "Error starting playback", e);
                }
            });

            mediaPlayer.setOnCompletionListener(mp -> {
                playerState = "idle";
                currentUrl = "";
                updateNotification();
                Log.i(TAG, "Playback completed");
            });

            mediaPlayer.setOnErrorListener((mp, what, extra) -> {
                playerState = "error";
                currentUrl = "";
                updateNotification();
                Log.e(TAG, "MediaPlayer error what=" + what + " extra=" + extra);
                return false;
            });

            mediaPlayer.prepareAsync();

        } catch (Exception e) {
            playerState = "error";
            currentUrl = "";
            updateNotification();
            Log.e(TAG, "playUrl failed", e);
        }
    }

    private boolean isMuted() {
        try {
            if (audioManager == null) return false;
            return audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) == 0;
        } catch (Exception e) {
            Log.e(TAG, "isMuted error", e);
            return false;
        }
    }

    private synchronized void setMuted(boolean muted) {
        try {
            if (audioManager == null) return;
            if (muted) {
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
            } else {
                int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                int target = Math.max(1, Math.round(0.3f * max));
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
            }
        } catch (Exception e) {
            Log.e(TAG, "setMuted error", e);
        }
    }

    private synchronized void stopPlayback() {
        try {
            if (mediaPlayer != null && mediaPlayer.isPlaying()) {
                mediaPlayer.stop();
            }
        } catch (Exception e) {
            Log.e(TAG, "stopPlayback error", e);
        } finally {
            stopAndReleasePlayer();
            playerState = "idle";
            currentUrl = "";
            updateNotification();
        }
    }

    private synchronized void setDeviceVolume(float level) {
        try {
            if (audioManager != null) {
                float clamped = clamp(level);
                int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                int target = Math.round(clamped * max);
                if (target < 0) target = 0;
                if (target > max) target = max;
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
            }
        } catch (Exception e) {
            Log.e(TAG, "setDeviceVolume error", e);
        }
    }

    private synchronized void stopAndReleasePlayer() {
        try {
            if (mediaPlayer != null) {
                try {
                    mediaPlayer.reset();
                } catch (Exception ignored) {
                }
                try {
                    mediaPlayer.release();
                } catch (Exception ignored) {
                }
                mediaPlayer = null;
            }
        } catch (Exception e) {
            Log.e(TAG, "stopAndReleasePlayer error", e);
        }
    }

    private float clamp(float v) {
        if (v < 0f) return 0f;
        if (v > 1f) return 1f;
        return v;
    }
}