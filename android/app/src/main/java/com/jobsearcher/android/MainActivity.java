package com.jobsearcher.android;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.content.res.Configuration;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.MenuItem;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.fragment.app.Fragment;
import androidx.core.view.GravityCompat;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.navigation.NavigationBarView;
import com.google.android.material.navigation.NavigationView;
import com.jobsearcher.android.network.SyncManager;
import com.jobsearcher.android.network.SyncScheduler;
import com.jobsearcher.android.notifications.FcmService;
import com.jobsearcher.android.prefs.SyncPreferences;
import com.jobsearcher.android.ui.aiassistant.AiAssistantFragment;
import com.jobsearcher.android.ui.applications.ApplicationsFragment;
import com.jobsearcher.android.ui.fbgroups.FacebookPostsFragment;
import com.jobsearcher.android.ui.filters.FiltersFragment;
import com.jobsearcher.android.ui.notes.NotesFragment;
import com.jobsearcher.android.ui.notifications.LinkedinNotificationsFragment;
import com.jobsearcher.android.ui.settings.SettingsFragment;
import com.jobsearcher.android.ui.vacancies.VacanciesFragment;
import com.jobsearcher.android.util.LocaleHelper;

public class MainActivity extends AppCompatActivity implements SyncManager.SyncListener {

    private SyncManager syncManager;
    private TextView tvSyncStatus;

    private final ActivityResultLauncher<String> notificationPermissionLauncher =
        registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {});

    @Override
    protected void attachBaseContext(Context newBase) {
        String language = new SyncPreferences(newBase).getAppLanguage();
        super.attachBaseContext(LocaleHelper.wrap(newBase, language));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        applyWindowInsets();
        applyStatusBarIconAppearance();
        requestNotificationPermission();

        tvSyncStatus = findViewById(R.id.tv_sync_status);

        DrawerLayout drawerLayout = findViewById(R.id.drawer_layout);
        NavigationView navView = findViewById(R.id.nav_view);

        BottomNavigationView bottomNav = findViewById(R.id.bottom_navigation);
        bottomNav.setOnItemSelectedListener(item -> {
            Fragment fragment = null;
            int id = item.getItemId();
            if (id == R.id.nav_vacancies) fragment = new VacanciesFragment();
            else if (id == R.id.nav_ai_assistant) fragment = new AiAssistantFragment();
            else if (id == R.id.nav_linkedin_notifications) fragment = new LinkedinNotificationsFragment();
            else if (id == R.id.nav_fbgroups) fragment = new FacebookPostsFragment();
            if (fragment != null) {
                getSupportFragmentManager().beginTransaction()
                    .replace(R.id.fragment_container, fragment)
                    .commit();
                return true;
            }
            return false;
        });

        ImageButton btnMenu = findViewById(R.id.btn_menu);
        btnMenu.setOnClickListener(v -> drawerLayout.openDrawer(GravityCompat.START));

        navView.setNavigationItemSelectedListener(item -> {
            Fragment fragment = null;
            int id = item.getItemId();
            if (id == R.id.nav_filters) fragment = new FiltersFragment();
            else if (id == R.id.nav_notes) fragment = new NotesFragment();
            else if (id == R.id.nav_applications) fragment = new ApplicationsFragment();
            else if (id == R.id.nav_settings) fragment = new SettingsFragment();
            if (fragment != null) {
                getSupportFragmentManager().beginTransaction()
                    .replace(R.id.fragment_container, fragment)
                    .commit();
            }
            drawerLayout.closeDrawer(GravityCompat.START);
            return fragment != null;
        });

        // Initial fragment — a tap on the LinkedIn ready-draft push notification (FcmService) opens
        // straight to the LinkedIn Notifications tab with that draft scrolled into view, bypassing Vacancies.
        long openLinkedinDraftId = getIntent().getLongExtra(FcmService.EXTRA_OPEN_LINKEDIN_DRAFT_ID, -1);
        Fragment initialFragment = openLinkedinDraftId >= 0
            ? LinkedinNotificationsFragment.newInstance(openLinkedinDraftId)
            : new VacanciesFragment();
        // Reflects the tab in the bottom nav's own highlight without re-triggering its
        // OnItemSelectedListener (which would replace fragment_container with a fresh instance,
        // losing the deep-linked draft id set above).
        if (openLinkedinDraftId >= 0) {
            bottomNav.getMenu().findItem(R.id.nav_linkedin_notifications).setChecked(true);
        }
        getSupportFragmentManager().beginTransaction()
            .replace(R.id.fragment_container, initialFragment)
            .commit();

        // Back always lands on Vacancies first (closing the drawer if it's open along the way);
        // only a back press already on Vacancies exits the app.
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (drawerLayout.isDrawerOpen(GravityCompat.START)) {
                    drawerLayout.closeDrawer(GravityCompat.START);
                    return;
                }
                Fragment current = getSupportFragmentManager().findFragmentById(R.id.fragment_container);
                if (current instanceof VacanciesFragment) {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                } else {
                    bottomNav.setSelectedItemId(R.id.nav_vacancies);
                }
            }
        });

        syncManager = new SyncManager(this);
        syncManager.setListener(this);

        // Adaptive background sync loop (ping every 15 min on WiFi → sync; backoff 30/30/60 on failure).
        SyncScheduler.ensureScheduled(this);

        registerWifiCallback();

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
        input.setHint(R.string.tailscale_host_hint);
        String current = prefs.getTailscaleHost();
        if (current != null) input.setText(current);

        int pad = Math.round(16 * getResources().getDisplayMetrics().density);
        input.setPadding(pad, pad, pad, pad);

        new AlertDialog.Builder(this)
            .setTitle(R.string.tailscale_host_title)
            .setMessage(R.string.tailscale_host_message)
            .setView(input)
            .setPositiveButton(R.string.action_save, (dialog, which) -> {
                String value = input.getText().toString().trim();
                prefs.setTailscaleHost(TextUtils.isEmpty(value) ? null : value);
            })
            .setNeutralButton(R.string.action_clear, (dialog, which) -> prefs.setTailscaleHost(null))
            .setNegativeButton(R.string.action_cancel, null)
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

        // Edge-to-edge (forced on target SDK 35) makes the decor stop fitting system windows on
        // its own, so android:windowSoftInputMode="adjustResize" no longer has anything to
        // resize automatically. Shrink the fragment host by the IME height ourselves so on-screen
        // content (e.g. the AI assistant's input row) isn't hidden behind the keyboard.
        View fragmentContainer = findViewById(R.id.fragment_container);
        ViewCompat.setOnApplyWindowInsetsListener(fragmentContainer, (v, insets) -> {
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), ime.bottom);
            return insets;
        });
    }

    /**
     * Material3 DayNight doesn't set {@code windowLightStatusBar} on its own once insets are
     * handled manually, so on a light background the status-bar icons stayed light-on-light
     * (effectively invisible). Match icon color to the current night mode instead.
     */
    private void applyStatusBarIconAppearance() {
        boolean nightMode = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        controller.setAppearanceLightStatusBars(!nightMode);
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

    /**
     * Runs a sync synchronously on a background thread and invokes {@code onComplete} on the UI
     * thread once it finishes (success or failure) — used by pull-to-refresh so the refresh
     * spinner and vacancy list only update once the webapp round-trip is done.
     */
    public void requestSync(Runnable onComplete) {
        new Thread(() -> {
            syncManager.syncNow();
            runOnUiThread(onComplete);
        }).start();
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
