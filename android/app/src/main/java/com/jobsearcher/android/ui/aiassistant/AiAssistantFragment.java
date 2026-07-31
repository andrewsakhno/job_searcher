package com.jobsearcher.android.ui.aiassistant;

import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.jobsearcher.android.R;
import com.jobsearcher.android.ai.GeminiDialogueEngine;
import com.jobsearcher.android.db.AppDatabase;
import com.jobsearcher.android.db.entity.KnowledgeBankEntryEntity;
import com.jobsearcher.android.prefs.SyncPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * "AI assistant" tab — native port of the webapp's corner widget (see {@code ai-assistant.js}):
 * walks the mirrored DRAFT knowledge-bank queue through a {@link GeminiDialogueEngine} dialogue,
 * one entry at a time, calling Gemini directly from the phone with the credentials/prompt cached
 * from the last sync ({@link SyncPreferences}) — works whether or not the webapp is reachable.
 * Confirm/skip write {@code pendingResolution} locally (see {@code SyncManager}), pushed back to
 * the webapp on the next successful sync.
 */
public class AiAssistantFragment extends Fragment {

    private AppDatabase db;
    private SyncPreferences prefs;
    private GeminiDialogueEngine engine;

    private View llQueue, llDialogue;
    private TextView tvEmpty, tvQueuePrompt, tvDialogueTitle;
    private ChipGroup cgQueue;
    private LinearLayout llThread;
    private ViewGroup flFooter;

    private KnowledgeBankEntryEntity current;
    private boolean busy;
    private ExecutorService bgExecutor;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                              @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_ai_assistant, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        db = AppDatabase.get(requireContext());
        prefs = new SyncPreferences(requireContext());
        engine = new GeminiDialogueEngine();
        bgExecutor = Executors.newSingleThreadExecutor();

        llQueue = view.findViewById(R.id.ll_kb_queue);
        llDialogue = view.findViewById(R.id.ll_kb_dialogue);
        tvEmpty = view.findViewById(R.id.tv_kb_empty);
        tvQueuePrompt = view.findViewById(R.id.tv_kb_queue_prompt);
        cgQueue = view.findViewById(R.id.cg_kb_queue);
        tvDialogueTitle = view.findViewById(R.id.tv_kb_dialogue_title);
        llThread = view.findViewById(R.id.ll_kb_thread);
        flFooter = view.findViewById(R.id.fl_kb_footer);

        db.knowledgeBankEntryDao().draftQueueLive().observe(getViewLifecycleOwner(), drafts -> renderQueue(drafts));

        view.findViewById(R.id.btn_kb_back).setOnClickListener(v -> closeDialogue());
    }

    /** Pending drafts as pills — one per skill — so the candidate picks which to interview about next. */
    private void renderQueue(List<KnowledgeBankEntryEntity> drafts) {
        boolean empty = drafts == null || drafts.isEmpty();
        tvEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        tvEmpty.setText(getString(R.string.kb_queue_empty));
        tvQueuePrompt.setVisibility(empty ? View.GONE : View.VISIBLE);

        cgQueue.removeAllViews();
        if (empty) return;
        for (KnowledgeBankEntryEntity entry : drafts) {
            Chip chip = new Chip(requireContext());
            chip.setText((entry.project != null ? entry.project : "") + " · " + (entry.skill != null ? entry.skill : ""));
            chip.setOnClickListener(v -> openDialogue(entry));
            cgQueue.addView(chip);
        }
    }

    private void openDialogue(KnowledgeBankEntryEntity entry) {
        current = entry;
        llQueue.setVisibility(View.GONE);
        llDialogue.setVisibility(View.VISIBLE);
        tvDialogueTitle.setText((entry.project != null ? entry.project : "") + " · " + (entry.skill != null ? entry.skill : ""));
        llThread.removeAllViews();

        if (!hasGeminiConfig()) {
            renderMessage(getString(R.string.kb_not_synced));
            return;
        }

        JSONArray transcript = readTranscript(entry.dialogueTranscript);
        if (transcript.length() == 0) {
            addBubble(false, entry.description);
            runTurnAsync(null, false);
            return;
        }
        for (int i = 0; i < transcript.length(); i++) {
            JSONObject turn = transcript.optJSONObject(i);
            if (turn == null) continue;
            boolean bot = "bot".equals(turn.optString("role"));
            addBubble(bot, turn.optString("text", ""));
        }
        String lastQuestion = lastBotText(transcript);
        if (lastQuestion != null) {
            renderAnswerForm();
        } else {
            runTurnAsync(null, false);
        }
    }

    private void closeDialogue() {
        current = null;
        llDialogue.setVisibility(View.GONE);
        llQueue.setVisibility(View.VISIBLE);
    }

    private boolean hasGeminiConfig() {
        return !prefs.getGeminiApiKey().isEmpty()
            && !prefs.getGeminiModels().isEmpty()
            && !prefs.getKbDialoguePrompt().isEmpty();
    }

    // ---- Dialogue turns ----

    private void runTurnAsync(String answer, boolean skipped) {
        if (current == null || busy) return;
        busy = true;
        renderThinking();
        final KnowledgeBankEntryEntity entry = current;
        bgExecutor.execute(() -> {
            try {
                GeminiDialogueEngine.TurnResult result = engine.runTurn(
                    entry, answer, skipped, prefs.getGeminiApiKey(), prefs.getGeminiModels(), prefs.getKbDialoguePrompt());
                entry.dialogueTranscript = result.updatedTranscript;
                db.knowledgeBankEntryDao().update(entry);
                postUi(() -> {
                    busy = false;
                    if (current != entry) return; // dialogue was closed/switched meanwhile
                    if (result.needsInput) {
                        addBubble(true, result.question);
                        renderAnswerForm();
                    } else {
                        renderSummary(result.summary);
                    }
                });
            } catch (IOException e) {
                postUi(() -> {
                    busy = false;
                    if (current == entry) renderMessage(getString(R.string.kb_error, e.getMessage()));
                });
            }
        });
    }

    // ---- Footer states ----

    private void renderThinking() {
        flFooter.removeAllViews();
        LinearLayout row = new LinearLayout(requireContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ProgressBar spinner = new ProgressBar(requireContext());
        row.addView(spinner);
        TextView label = new TextView(requireContext());
        label.setText(R.string.kb_thinking);
        label.setPadding(dp(8), 0, 0, 0);
        row.addView(label);
        flFooter.addView(row);
    }

    private void renderMessage(String message) {
        flFooter.removeAllViews();
        TextView tv = new TextView(requireContext());
        tv.setText(message);
        tv.setTextColor(Color.parseColor("#6C757D"));
        flFooter.addView(tv);
    }

    private void renderAnswerForm() {
        flFooter.removeAllViews();
        LinearLayout root = new LinearLayout(requireContext());
        root.setOrientation(LinearLayout.VERTICAL);

        EditText answer = new EditText(requireContext());
        answer.setHint(R.string.kb_answer_hint);
        answer.setMinLines(2);
        root.addView(answer);

        LinearLayout row = new LinearLayout(requireContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.END);
        row.setPadding(0, dp(8), 0, 0);

        Button skipTurn = pillButton(false);
        skipTurn.setText(R.string.kb_skip_turn);
        skipTurn.setOnClickListener(v -> {
            addBubble(false, getString(R.string.kb_turn_skipped));
            runTurnAsync(null, true);
        });
        row.addView(skipTurn);

        Button send = pillButton(true);
        send.setText(R.string.kb_send);
        LinearLayout.LayoutParams sendParams = (LinearLayout.LayoutParams) send.getLayoutParams();
        sendParams.leftMargin = dp(8);
        send.setOnClickListener(v -> {
            String val = answer.getText().toString().trim();
            if (val.isEmpty()) return;
            addBubble(false, val);
            runTurnAsync(val, false);
        });
        row.addView(send);
        root.addView(row);

        Button skipEntry = pillButton(false);
        skipEntry.setText(R.string.kb_skip_entry);
        LinearLayout.LayoutParams skipEntryParams = (LinearLayout.LayoutParams) skipEntry.getLayoutParams();
        skipEntryParams.gravity = Gravity.END;
        skipEntryParams.topMargin = dp(4);
        skipEntry.setOnClickListener(v -> confirmSkipEntry());
        root.addView(skipEntry);

        flFooter.addView(root);
    }

    private void renderSummary(String summary) {
        flFooter.removeAllViews();
        LinearLayout root = new LinearLayout(requireContext());
        root.setOrientation(LinearLayout.VERTICAL);

        EditText summaryBox = new EditText(requireContext());
        summaryBox.setText(summary);
        summaryBox.setMinLines(3);
        root.addView(summaryBox);

        Button save = pillButton(true);
        save.setText(R.string.kb_save);
        LinearLayout.LayoutParams saveParams = (LinearLayout.LayoutParams) save.getLayoutParams();
        saveParams.gravity = Gravity.END;
        saveParams.topMargin = dp(4);
        save.setOnClickListener(v -> {
            String finalText = summaryBox.getText().toString().trim();
            if (finalText.isEmpty()) return;
            confirmEntry(finalText);
        });
        root.addView(save);

        EditText continueBox = new EditText(requireContext());
        continueBox.setHint(R.string.kb_continue_hint);
        continueBox.setMinLines(2);
        LinearLayout.LayoutParams continueParams = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        continueParams.topMargin = dp(8);
        continueBox.setLayoutParams(continueParams);
        root.addView(continueBox);

        Button continueBtn = pillButton(true);
        continueBtn.setText(R.string.kb_send);
        LinearLayout.LayoutParams continueBtnParams = (LinearLayout.LayoutParams) continueBtn.getLayoutParams();
        continueBtnParams.gravity = Gravity.END;
        continueBtnParams.topMargin = dp(4);
        continueBtn.setOnClickListener(v -> {
            String val = continueBox.getText().toString().trim();
            if (val.isEmpty()) return;
            addBubble(false, val);
            runTurnAsync(val, false);
        });
        root.addView(continueBtn);

        flFooter.addView(root);
    }

    // ---- Terminal actions ----

    private void confirmEntry(String finalText) {
        if (current == null) return;
        final KnowledgeBankEntryEntity entry = current;
        entry.status = "CONFIRMED";
        entry.aiAssistantResult = finalText;
        entry.pendingResolution = true;
        bgExecutor.execute(() -> {
            db.knowledgeBankEntryDao().update(entry);
            postUi(this::closeDialogue);
        });
    }

    private void confirmSkipEntry() {
        if (current == null) return;
        new AlertDialog.Builder(requireContext())
            .setMessage(R.string.kb_skip_entry_confirm)
            .setPositiveButton(R.string.kb_skip_entry, (dialog, which) -> {
                final KnowledgeBankEntryEntity entry = current;
                if (entry == null) return;
                entry.status = "SKIPPED";
                entry.pendingResolution = true;
                bgExecutor.execute(() -> {
                    db.knowledgeBankEntryDao().update(entry);
                    postUi(this::closeDialogue);
                });
            })
            .setNegativeButton(R.string.action_cancel, null)
            .show();
    }

    // ---- Chat bubbles ----

    private void addBubble(boolean bot, String text) {
        LinearLayout row = new LinearLayout(requireContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(bot ? Gravity.START : Gravity.END);
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowParams.bottomMargin = dp(6);
        row.setLayoutParams(rowParams);

        TextView bubble = new TextView(requireContext());
        bubble.setText(text);
        bubble.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        if (bot) {
            bg.setColor(Color.parseColor("#F1F3F5"));
            bubble.setTextColor(Color.parseColor("#212529"));
        } else {
            bg.setColor(Color.parseColor("#0D6EFD"));
            bubble.setTextColor(Color.WHITE);
        }
        bubble.setBackground(bg);
        row.addView(bubble);

        llThread.addView(row);
    }

    // ---- Helpers ----

    private JSONArray readTranscript(String json) {
        if (json == null || json.isBlank()) return new JSONArray();
        try {
            return new JSONArray(json);
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    /** The most recent bot turn's text if the transcript's last entry is a bot question — {@code null} if the dialogue is mid-user-turn or empty. */
    private String lastBotText(JSONArray transcript) {
        if (transcript.length() == 0) return null;
        JSONObject last = transcript.optJSONObject(transcript.length() - 1);
        if (last == null || !"bot".equals(last.optString("role"))) return null;
        return last.optString("text", "");
    }

    private void postUi(Runnable r) {
        if (!isAdded()) return;
        requireActivity().runOnUiThread(() -> {
            if (isAdded()) r.run();
        });
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /** Small pill-shaped {@link Button} for the dialogue footer — filled for the primary action, outlined otherwise. */
    private Button pillButton(boolean primary) {
        Button button = new Button(requireContext());
        button.setAllCaps(false);
        button.setTextSize(13);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setStateListAnimator(null);
        button.setElevation(0);
        button.setPadding(dp(16), dp(6), dp(16), dp(6));

        int pillHeight = dp(32);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(pillHeight / 2f);
        if (primary) {
            bg.setColor(Color.parseColor("#0D6EFD"));
            button.setTextColor(Color.WHITE);
        } else {
            bg.setColor(Color.TRANSPARENT);
            bg.setStroke(dp(1), Color.parseColor("#CED4DA"));
            button.setTextColor(Color.parseColor("#495057"));
        }
        button.setBackground(bg);

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, pillHeight);
        button.setLayoutParams(params);
        return button;
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        bgExecutor.shutdownNow();
    }
}
