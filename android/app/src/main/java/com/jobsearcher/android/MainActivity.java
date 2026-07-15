package com.jobsearcher.android;

import android.Manifest;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.MenuItem;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.navigation.NavigationBarView;
import com.jobsearcher.android.network.SyncManager;
import com.jobsearcher.android.network.SyncScheduler;
import com.jobsearcher.android.prefs.SyncPreferences;
import com.jobsearcher.android.ui.filters.FiltersFragment;
import com.jobsearcher.android.ui.notes.NotesFragment;
import com.jobsearcher.android.ui.vacancies.VacanciesFragment;

public class MainActivity extends AppCompatActivity implements SyncManager.SyncListener {

    private SyncManager syncManager;
    private TextView tvSyncStatus;

    private final ActivityResultLauncher<String> notificationPermissionLauncher =
        registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {});

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        applyWindowInsets();
        requestNotificationPermission();

        tvSyncStatus = findViewById(R.id.tv_sync_status);

        BottomNavigationView bottomNav = findViewById(R.id.bottom_navigation);
        bottomNav.setOnItemSelectedListener(item -> {
            Fragment fragment = null;
            int id = item.getItemId();
            if (id == R.id.nav_vacancies) fragment = new VacanciesFragment();
            else if (id == R.id.nav_filters) fragment = new FiltersFragment();
            else if (id == R.id.nav_notes)   fragment = new NotesFragment();
            if (fragment != null) {
                getSupportFragmentManager().beginTransaction()
                    .replace(R.id.fragment_container, fragment)
                    .commit();
                return true;
            }
            return false;
        });

        // Initial fragment
        getSupportFragmentManager().beginTransaction()
            .replace(R.id.fragment_container, new VacanciesFragment())
            .commit();

        syncManager = new SyncManager(this);
        syncManager.setListener(this);

        // Adaptive background sync loop (ping every 15 min on WiFi → sync; backoff 30/30/60 on failure).
        SyncScheduler.ensureScheduled(this);

        registerWifiCallback();

        // Manual sync button in toolbar
        findViewById(R.id.btn_sync).setOnClickListener(v -> {
            Toast.makeText(this, "Starting sync…", Toast.LENGTH_SHORT).show();
            requestSync();
        });

        // Long-press the sync status to configure a Tailscale fallback host, used when the
        // subnet scan can't find the webapp (e.g. away from home on mobile data).
        tvSyncStatus.setOnLongClickListener(v -> {
            showTailscaleHostDialog();
            return true;
        });
    }

    private void showTailscaleHostDialog() {
        SyncPreferences prefs = new SyncPreferences(this);

        EditText input = new EditText(this);
        input.setHint("e.g. 100.x.y.z or host.tailnet.ts.net");
        String current = prefs.getTailscaleHost();
        if (current != null) input.setText(current);

        int pad = Math.round(16 * getResources().getDisplayMetrics().density);
        input.setPadding(pad, pad, pad, pad);

        new AlertDialog.Builder(this)
            .setTitle("Tailscale fallback host")
            .setMessage("Used to reach the webapp when it's not found on the local network "
                + "(e.g. this phone is on mobile data, away from home).")
            .setView(input)
            .setPositiveButton("Save", (dialog, which) -> {
                String value = input.getText().toString().trim();
                prefs.setTailscaleHost(TextUtils.isEmpty(value) ? null : value);
            })
            .setNeutralButton("Clear", (dialog, which) -> prefs.setTailscaleHost(null))
            .setNegativeButton("Cancel", null)
            .show();
    }

    /**
     * Target API 35 forces edge-to-edge, so content draws under the status bar (covering
     * the notification panel) and the navigation bar. Pad the toolbar down by the status-bar
     * inset and the bottom nav up by the navigation-bar inset. The inset is 0 on devices that
     * don't draw edge-to-edge, so the original 8dp toolbar padding is preserved there.
     */
    private void applyWindowInsets() {
        final int basePad = Math.round(8 * getResources().getDisplayMetrics().density);

        View toolbar = findViewById(R.id.toolbar_area);
        ViewCompat.setOnApplyWindowInsetsListener(toolbar, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(basePad, bars.top + basePad, basePad, basePad);
            return insets;
        });

        View bottomNav = findViewById(R.id.bottom_navigation);
        ViewCompat.setOnApplyWindowInsetsListener(bottomNav, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), bars.bottom);
            return insets;
        });
    }

    /** Android 13+ requires runtime consent before any notification (incl. new-vacancies alerts) can show. */
    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ActivityCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
        }
    }

    private void registerWifiCallback() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        cm.registerNetworkCallback(
            new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build(),
            new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(@NonNull Network network) {
                    requestSync();
                }
            }
        );
    }

    /** Triggers a sync on a background thread; status flows back via {@link #onStatusChanged}. */
    public void requestSync() {
        new Thread(() -> syncManager.startSync()).start();
    }

    @Override
    public void onStatusChanged(SyncManager.SyncStatus status, String message) {
        runOnUiThread(() -> {
            tvSyncStatus.setText(message);
            switch (status) {
                case SUCCESS:         tvSyncStatus.setTextColor(getColor(R.color.sync_ok)); break;
                case SCANNING:
                case SYNCING:        tvSyncStatus.setTextColor(getColor(R.color.sync_progress)); break;
                case ERROR_NO_WEBAPP:
                case ERROR_SYNC_FAILED: tvSyncStatus.setTextColor(getColor(R.color.sync_error)); break;
                default:             tvSyncStatus.setTextColor(getColor(R.color.sync_idle)); break;
            }
        });
    }

    @Override
    public void onNewVacanciesFound(int count) {
        runOnUiThread(() -> {
            Fragment f = getSupportFragmentManager().findFragmentById(R.id.fragment_container);
            if (f instanceof VacanciesFragment) {
                ((VacanciesFragment) f).showNewVacanciesBanner();
            }
        });
    }
}
