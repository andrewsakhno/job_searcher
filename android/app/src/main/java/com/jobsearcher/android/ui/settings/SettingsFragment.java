package com.jobsearcher.android.ui.settings;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.EditText;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.jobsearcher.android.R;
import com.jobsearcher.android.network.SyncApiService;
import com.jobsearcher.android.network.SyncManager;
import com.jobsearcher.android.prefs.SyncPreferences;
import com.jobsearcher.android.util.LogExporter;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import retrofit2.Response;

public class SettingsFragment extends Fragment {

    private SyncPreferences prefs;
    private SyncManager syncManager;
    private ExecutorService networkExecutor;
    private static final long EXPIRY_SYNC_DEBOUNCE_MS = 1000L;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable pendingExpirySync = () -> {
        if (networkExecutor != null && !networkExecutor.isShutdown()) networkExecutor.execute(() -> syncManager.syncNow());
    };

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_settings, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        prefs = new SyncPreferences(requireContext());
        syncManager = new SyncManager(requireContext());
        networkExecutor = Executors.newSingleThreadExecutor();

        setupLanguageSpinner(view.findViewById(R.id.spinner_language));
        setupSwipeDirectionSpinner(view.findViewById(R.id.spinner_swipe_direction));
        setupRecommendedExpiryInput(view.findViewById(R.id.et_recommended_expiry_days));
        setupShareLogButton(view.findViewById(R.id.btn_share_log));
    }

    /**
     * The value is stored immediately and rides along on every sync; a debounced {@code syncNow()} pushes
     * it right away so the webapp applies it (and re-runs its expiry job) without waiting for the next tick.
     */
    private void setupRecommendedExpiryInput(EditText input) {
        input.setText(String.valueOf(prefs.getRecommendedExpiryDays()));
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                int days;
                try {
                    days = Integer.parseInt(s.toString().trim());
                } catch (NumberFormatException e) {
                    return;
                }
                if (days <= 0 || days == prefs.getRecommendedExpiryDays()) return;
                prefs.setRecommendedExpiryDays(days);
                uiHandler.removeCallbacks(pendingExpirySync);
                uiHandler.postDelayed(pendingExpirySync, EXPIRY_SYNC_DEBOUNCE_MS);
            }
        });
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        uiHandler.removeCallbacks(pendingExpirySync);
        networkExecutor.shutdownNow();
    }

    /** Captures this app's logcat and uploads it to the webapp's sync port, where it becomes downloadable in a browser at {@code /device-log}. */
    private void setupShareLogButton(View button) {
        button.setOnClickListener(v -> networkExecutor.execute(() -> {
            String host = syncManager.resolveHost();
            if (host == null) {
                toastOnUi(getString(R.string.toast_webapp_unreachable));
                return;
            }
            try {
                File logFile = LogExporter.exportToCacheFile(requireContext());
                RequestBody fileBody = RequestBody.create(logFile, MediaType.parse("text/plain"));
                MultipartBody.Part part = MultipartBody.Part.createFormData("file", logFile.getName(), fileBody);
                SyncApiService api = syncManager.apiFor(host);
                Response<Void> resp = api.uploadLog(part).execute();
                if (resp.isSuccessful()) {
                    LogExporter.clearLogcatBuffer();
                    logFile.delete();
                    toastOnUi(getString(R.string.toast_log_shared));
                } else {
                    toastOnUi(getString(R.string.toast_webapp_error_code, resp.code()));
                }
            } catch (Exception e) {
                toastOnUi(getString(R.string.toast_error_generic, e.getMessage()));
            }
        }));
    }

    private void runOnUi(Runnable r) {
        if (!isAdded()) return;
        requireActivity().runOnUiThread(() -> {
            if (isAdded()) r.run();
        });
    }

    private void toastOnUi(String message) {
        runOnUi(() -> {
            if (getContext() != null) Toast.makeText(getContext(), message, Toast.LENGTH_LONG).show();
        });
    }

    /** Changing this restarts the Activity (via attachBaseContext) so every resource resolves against the new locale. */
    private void setupLanguageSpinner(Spinner spinner) {
        String[] codes = {"en", "ru"};
        String[] labels = {getString(R.string.language_name_en), getString(R.string.language_name_ru)};
        ArrayAdapter<String> adapter = new ArrayAdapter<>(requireContext(),
            android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);

        String current = prefs.getAppLanguage();
        spinner.setSelection("ru".equals(current) ? 1 : 0, false);

        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            boolean firstCall = true;

            @Override
            public void onItemSelected(AdapterView<?> parent, View v, int position, long id) {
                if (firstCall) { firstCall = false; return; }
                String newLang = codes[position];
                if (!newLang.equals(prefs.getAppLanguage())) {
                    prefs.setAppLanguage(newLang);
                    requireActivity().recreate();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
    }

    /** Read live by VacanciesFragment's ItemTouchHelper.getSwipeDirs(), so this takes effect immediately, no restart needed. */
    private void setupSwipeDirectionSpinner(Spinner spinner) {
        String[] codes = {"LEFT", "RIGHT"};
        String[] labels = {getString(R.string.settings_swipe_left), getString(R.string.settings_swipe_right)};
        ArrayAdapter<String> adapter = new ArrayAdapter<>(requireContext(),
            android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);

        String current = prefs.getDismissSwipeDirection();
        spinner.setSelection("RIGHT".equals(current) ? 1 : 0, false);

        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            boolean firstCall = true;

            @Override
            public void onItemSelected(AdapterView<?> parent, View v, int position, long id) {
                if (firstCall) { firstCall = false; return; }
                prefs.setDismissSwipeDirection(codes[position]);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
    }
}
