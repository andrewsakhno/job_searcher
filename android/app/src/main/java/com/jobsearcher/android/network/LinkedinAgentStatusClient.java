package com.jobsearcher.android.network;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.sse.EventSource;
import okhttp3.sse.EventSourceListener;
import okhttp3.sse.EventSources;

/**
 * Mirrors the webapp profile page's LinkedIn Agent live status (backend: {@code
 * LinkedinAgentStatusService}, same {@code agent-stream} SSE endpoint) onto the phone, so the
 * Notification tab's status header updates the instant the phone can reach the webapp directly —
 * no waiting for the periodic sync/FCM round-trip. One connection per caller lifecycle;
 * {@link #close()} must be called when the screen goes away (e.g. onDestroyView).
 */
public class LinkedinAgentStatusClient {

    private static final String TAG = "LinkedinAgentStatus";

    public interface Listener {
        /** {@code stage}: started|drafted|needs-input|sent|error. Called on the main thread. */
        void onStatus(String stage, String contactName, String detail);
    }

    // No read timeout: this is a long-lived SSE stream, not a normal request/response call.
    private final OkHttpClient client = new OkHttpClient.Builder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private EventSource eventSource;

    /** Safe to call from any thread; connecting is async/non-blocking. {@code baseUrl} must end with "/". */
    public void connect(String baseUrl, Listener listener) {
        close();
        Request request = new Request.Builder()
                .url(baseUrl + "api/extension/linkedin-chat/agent-stream")
                .build();
        eventSource = EventSources.createFactory(client).newEventSource(request, new EventSourceListener() {
            @Override
            public void onEvent(EventSource es, String id, String type, String data) {
                if (!"agent-status".equals(type)) return;
                try {
                    JSONObject json = new JSONObject(data);
                    String stage = json.optString("stage", null);
                    String contactName = json.optString("contactName", null);
                    String detail = json.optString("detail", null);
                    mainHandler.post(() -> listener.onStatus(stage, contactName, detail));
                } catch (Exception e) {
                    Log.e(TAG, "Failed to parse agent-status event", e);
                }
            }

            @Override
            public void onFailure(EventSource es, Throwable t, Response response) {
                // Silent — the header just goes stale until reconnect() is retried by the caller.
            }
        });
    }

    public void close() {
        if (eventSource != null) {
            eventSource.cancel();
            eventSource = null;
        }
    }
}
