package com.jobsearcher.android.ui.settings;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Spinner;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.jobsearcher.android.R;
import com.jobsearcher.android.prefs.SyncPreferences;

public class SettingsFragment extends Fragment {

    private SyncPreferences prefs;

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

        setupLanguageSpinner(view.findViewById(R.id.spinner_language));
        setupSwipeDirectionSpinner(view.findViewById(R.id.spinner_swipe_direction));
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
