package com.jobsearcher.android.ui.aiassistant;

import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.Fragment;

import com.jobsearcher.android.R;

/**
 * Thin, resizeable host for {@link AiAssistantFragment} (see manifest: {@code resizeableActivity}
 * + {@code allowEmbedded}) so the AI assistant can run inside an Android 17 app bubble instead of
 * only as a bottom-nav tab of {@code MainActivity}. Launched via the {@link android.app.PendingIntent}
 * in {@code AiAssistantBubbleHelper}.
 */
public class AiAssistantBubbleActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ai_assistant_bubble);

        if (savedInstanceState == null) {
            Fragment fragment = AiAssistantFragment.newBubbleInstance();
            getSupportFragmentManager().beginTransaction()
                .replace(R.id.bubble_fragment_container, fragment)
                .commit();
        }
    }
}
