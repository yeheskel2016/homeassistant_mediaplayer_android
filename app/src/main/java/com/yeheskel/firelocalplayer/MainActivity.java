package com.yeheskel.firelocalplayer;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

public class MainActivity extends AppCompatActivity {

    private TextView statusText;
    private TextView serverText;
    private TextView playerText;
    private TextView uptimeText;
    private TextView requestText;
    private Button startServiceButton;
    private Button stopServiceButton;

    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable statusUpdater = new Runnable() {
        @Override
        public void run() {
            updateStatus();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        startServiceButton = findViewById(R.id.startServiceButton);
        stopServiceButton = findViewById(R.id.stopServiceButton);
        statusText = findViewById(R.id.statusText);
        serverText = findViewById(R.id.serverText);
        playerText = findViewById(R.id.playerText);
        uptimeText = findViewById(R.id.uptimeText);
        requestText = findViewById(R.id.requestText);

        startServiceButton.setOnClickListener(v -> {
            startService(new Intent(MainActivity.this, PlayerService.class));
            updateStatus();
        });

        stopServiceButton.setOnClickListener(v -> {
            stopService(new Intent(MainActivity.this, PlayerService.class));
            updateStatus();
        });

        startService(new Intent(this, PlayerService.class));
        updateStatus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(statusUpdater);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(statusUpdater);
    }

    private void updateStatus() {
        boolean serviceRunning = PlayerService.isServiceRunning();

        statusText.setText("Service: " + (serviceRunning ? "running" : "stopped"));
        serverText.setText("HTTP server: use /status for live state");
        playerText.setText("Player: " + PlayerService.getPlayerState());
        uptimeText.setText("Uptime: " + PlayerService.getFormattedUptime());
        requestText.setText("Last request: " + PlayerService.getFormattedLastRequest());

        startServiceButton.setEnabled(!serviceRunning);
        stopServiceButton.setEnabled(serviceRunning);
    }
}