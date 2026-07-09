package com.jobsearcher.android.network;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public class SubnetScanner {

    private static final String TAG = "SubnetScanner";
    private static final int SYNC_PORT = 8765;
    private static final int CONNECT_TIMEOUT_MS = 250;
    private static final int VERIFY_TIMEOUT_MS = 1500;

    private final Context context;

    public SubnetScanner(Context context) {
        this.context = context.getApplicationContext();
    }

    public String findWebapp() {
        String localIp = getLocalIpString();
        if (localIp == null) {
            Log.w(TAG, "Could not determine local IP");
            return null;
        }

        String subnet = localIp.substring(0, localIp.lastIndexOf('.') + 1);
        Log.d(TAG, "Scanning subnet " + subnet + "0/24 for port " + SYNC_PORT);

        ExecutorService executor = Executors.newFixedThreadPool(50);
        List<Future<String>> futures = new ArrayList<>();

        for (int i = 1; i <= 254; i++) {
            final String target = subnet + i;
            futures.add(executor.submit(() -> {
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress(target, SYNC_PORT), CONNECT_TIMEOUT_MS);
                    return target;
                } catch (Exception e) {
                    return null;
                }
            }));
        }

        executor.shutdown();

        try {
            executor.awaitTermination(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        for (Future<String> future : futures) {
            try {
                String ip = future.isDone() ? future.get() : null;
                if (ip != null && verifyWebapp(ip)) {
                    Log.i(TAG, "Found webapp at " + ip);
                    return ip;
                }
            } catch (Exception ignored) {}
        }

        Log.w(TAG, "Webapp not found on subnet " + subnet + "0/24");
        return null;
    }

    private boolean verifyWebapp(String ip) {
        try {
            HttpURLConnection conn = (HttpURLConnection)
                new URL("http://" + ip + ":" + SYNC_PORT + "/api/sync/ping").openConnection();
            conn.setConnectTimeout(VERIFY_TIMEOUT_MS);
            conn.setReadTimeout(VERIFY_TIMEOUT_MS);
            conn.setRequestMethod("GET");
            if (conn.getResponseCode() == 200) {
                BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream()));
                String body = reader.readLine();
                reader.close();
                return body != null && body.contains("job-searcher");
            }
        } catch (Exception e) {
            Log.d(TAG, "Verify failed for " + ip + ": " + e.getMessage());
        }
        return false;
    }

    private String getLocalIpString() {
        try {
            WifiManager wifiManager = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
            int ip = wifiManager.getConnectionInfo().getIpAddress();
            if (ip == 0) return null;
            return (ip & 0xFF) + "." + ((ip >> 8) & 0xFF) + "." + ((ip >> 16) & 0xFF) + "." + ((ip >> 24) & 0xFF);
        } catch (Exception e) {
            Log.e(TAG, "Failed to get local IP", e);
            return null;
        }
    }
}
