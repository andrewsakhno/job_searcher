package com.jobsearcher.android.ui.aiassistant;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.TooltipCompat;
import androidx.fragment.app.Fragment;

import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.jobsearcher.android.R;
import com.jobsearcher.android.ai.GeminiDialogueEngine;
import com.jobsearcher.android.db.AppDatabase;
import com.jobsearcher.android.db.entity.KnowledgeBankEntryEntity;
import com.jobsearcher.android.notifications.AiAssistantBubbleHelper;
import com.jobsearcher.android.prefs.SyncPreferences;
import com.jobsearcher.android.ui.BackgroundPriorityExecutors;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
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

    private static final String TAG = "AiAssistantFragment";

    /** Set when this instance is hosted by {@link AiAssistantBubbleActivity} — hides the redundant "minimize to bubble" action. */
    private static final String ARG_BUBBLE_HOST = "bubble_host";

    /** Instance to run inside {@link AiAssistantBubbleActivity}'s floating bubble window. */
    public static AiAssistantFragment newBubbleInstance() {
        AiAssistantFragment fragment = new AiAssistantFragment();
        Bundle args = new Bundle();
        args.putBoolean(ARG_BUBBLE_HOST, true);
        fragment.setArguments(args);
        return fragment;
    }

    private AppDatabase db;
    private SyncPreferences prefs;
    private GeminiDialogueEngine engine;

    private View llQueue, llDialogue;
    private TextView tvEmpty, tvQueuePrompt, tvDialogueTitle;
    private ChipGroup cgQueue;
    private ScrollView svQueue;
    private ScrollView svThread;
    private LinearLayout llThread;
    private ViewGroup flFooter;

    private KnowledgeBankEntryEntity current;
    private boolean busy;
    private ExecutorService bgExecutor;

    // Draft-queue chips are built lazily, same pattern/rationale as FiltersFragment (see
    // android/ARCHITECTURE.md's "List loading principle") — this queue is usually small but is an
    // unbounded query (KnowledgeBankEntryDao#draftQueueLive has no LIMIT), so it follows the same
    // rule as every other manually-populated (non-RecyclerView) list in the app.
    private static final int QUEUE_INITIAL_BATCH_SIZE = 60;
    private static final int QUEUE_LOAD_MORE_BATCH_SIZE = 40;
    private final ExecutorService lazyLoadExecutor =
        BackgroundPriorityExecutors.newSingleThread("ai-assistant-lazy-load");
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private List<KnowledgeBankEntryEntity> queueEntries = List.of();
    private int queueLoadedCount = 0;
    private boolean queueLoading = false;
    private ViewTreeObserver.OnGlobalLayoutListener queueLayoutListener;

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
        svQueue = view.findViewById(R.id.kb_queue_scroll);
        svQueue.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> maybeLoadMoreQueue());
        queueLayoutListener = this::maybeLoadMoreQueue;
        cgQueue.getViewTreeObserver().addOnGlobalLayoutListener(queueLayoutListener);
        tvDialogueTitle = view.findViewById(R.id.tv_kb_dialogue_title);
        svThread = view.findViewById(R.id.sv_kb_thread);
        llThread = view.findViewById(R.id.ll_kb_thread);
        flFooter = view.findViewById(R.id.fl_kb_footer);

        db.knowledgeBankEntryDao().draftQueueLive().observe(getViewLifecycleOwner(), drafts -> renderQueue(drafts));

        view.findViewById(R.id.btn_kb_back).setOnClickListener(v -> closeDialogue());

        ImageButton btnBubble = view.findViewById(R.id.btn_kb_bubble);
        boolean isBubbleHost = getArguments() != null && getArguments().getBoolean(ARG_BUBBLE_HOST, false);
        if (isBubbleHost) {
            btnBubble.setVisibility(View.GONE);
        } else {
            btnBubble.setOnClickListener(v -> AiAssistantBubbleHelper.showBubble(requireContext()));
        }

        restoreOpenDialogueIfAny();
    }

    /**
     * Re-opens whatever dialogue was on screen before this fragment got torn down — e.g. the user
     * switched to another bottom-nav tab or drawer page and came back — instead of dropping them
     * back to the queue mid-conversation. {@link #openDialogue} re-populates the thread from the
     * persisted transcript, so this only needs to know which entry to fetch.
     */
    private void restoreOpenDialogueIfAny() {
        long openId = prefs.getOpenKbEntryId();
        if (openId == SyncPreferences.NO_OPEN_KB_ENTRY) return;
        bgExecutor.execute(() -> {
            KnowledgeBankEntryEntity entry = db.knowledgeBankEntryDao().findById(openId);
            boolean stillDialoguable = entry != null
                && ("DRAFT".equals(entry.status) || "IN_PROGRESS".equals(entry.status) || "LEARNT".equals(entry.status));
            postUi(() -> {
                if (stillDialoguable) {
                    openDialogue(entry);
                } else {
                    prefs.setOpenKbEntryId(SyncPreferences.NO_OPEN_KB_ENTRY);
                }
            });
        });
    }

    /**
     * Pending drafts as pills — one per skill — so the candidate picks which to interview about
     * next. Built lazily in batches off the UI thread, same mechanism as FiltersFragment (see
     * {@link #loadNextQueueBatch}): an initial batch shows immediately, the rest load in as the
     * candidate scrolls.
     */
    private void renderQueue(List<KnowledgeBankEntryEntity> drafts) {
        boolean empty = drafts == null || drafts.isEmpty();
        tvEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        tvEmpty.setText(getString(R.string.kb_queue_empty));
        tvQueuePrompt.setVisibility(empty ? View.GONE : View.VISIBLE);

        cgQueue.removeAllViews();
        queueEntries = empty ? List.of() : drafts;
        queueLoadedCount = 0;
        queueLoading = false;
        if (empty) return;
        loadNextQueueBatch(QUEUE_INITIAL_BATCH_SIZE);
    }

    /**
     * Builds the next batch of queue chips on {@link #lazyLoadExecutor} (background OS priority,
     * see {@link BackgroundPriorityExecutors}) and attaches them on the main thread once ready —
     * mirrors FiltersFragment#loadNextBatch; see android/ARCHITECTURE.md's "List loading
     * principle" for why every manually-populated list in this app follows this shape.
     */
    private void loadNextQueueBatch(int batchSize) {
        if (getContext() == null) return;
        if (queueLoading || queueLoadedCount >= queueEntries.size()) return;
        queueLoading = true;

        int from = queueLoadedCount;
        int to = Math.min(from + batchSize, queueEntries.size());
        List<KnowledgeBankEntryEntity> batch = new ArrayList<>(queueEntries.subList(from, to));
        Context ctx = requireContext();

        lazyLoadExecutor.execute(() -> {
            List<Chip> built = new ArrayList<>(batch.size());
            for (KnowledgeBankEntryEntity entry : batch) {
                Chip chip = new Chip(ctx);
                chip.setText((entry.project != null ? entry.project : "") + " · " + (entry.skill != null ? entry.skill : ""));
                // Real status, mirrored verbatim from the server (SyncManager#applyKnowledgeBankDrafts) —
                // distinguishes an unfinished interview from an untrained skill gap (GAP, offers a training
                // hand-off instead) and one ready for its post-training quiz (LEARNT).
                if ("GAP".equals(entry.status)) {
                    chip.setChipBackgroundColor(ColorStateList.valueOf(Color.parseColor("#6F42C1")));
                    chip.setTextColor(Color.WHITE);
                    TooltipCompat.setTooltipText(chip, getString(R.string.kb_gap_hint));
                } else if ("LEARNT".equals(entry.status)) {
                    chip.setChipBackgroundColor(ColorStateList.valueOf(Color.parseColor("#198754")));
                    chip.setTextColor(Color.WHITE);
                    TooltipCompat.setTooltipText(chip, getString(R.string.kb_learnt_hint));
                } else if ("IN_PROGRESS".equals(entry.status) || readTranscript(entry.dialogueTranscript).length() > 0) {
                    chip.setChipBackgroundColor(ColorStateList.valueOf(Color.parseColor("#FD7E14")));
                    chip.setTextColor(Color.WHITE);
                    TooltipCompat.setTooltipText(chip, getString(R.string.kb_in_progress_hint));
                }
                built.add(chip);
            }
            mainHandler.post(() -> {
                if (getView() == null) return;
                for (int i = 0; i < built.size(); i++) {
                    Chip chip = built.get(i);
                    KnowledgeBankEntryEntity entry = batch.get(i);
                    chip.setOnClickListener(v -> {
                        if ("GAP".equals(entry.status)) {
                            showTrainingDialog(entry);
                        } else {
                            openDialogue(entry);
                        }
                    });
                    cgQueue.addView(chip);
                }
                queueLoadedCount = to;
                queueLoading = false;
                // Small queues / tall screens may not produce a scrollable area at all — keep
                // topping up automatically so there's always a bit more to reveal.
                maybeLoadMoreQueue();
            });
        });
    }

    /** Scroll-driven infinite loading for the draft queue, same threshold logic as
     *  FiltersFragment#maybeLoadMoreOnScroll. */
    private void maybeLoadMoreQueue() {
        if (svQueue == null || queueLoadedCount >= queueEntries.size()) return;
        int viewportHeight = svQueue.getHeight();
        int scrollY = svQueue.getScrollY();
        int contentHeight = cgQueue.getHeight();
        if (contentHeight - (scrollY + viewportHeight) > viewportHeight) return;
        loadNextQueueBatch(QUEUE_LOAD_MORE_BATCH_SIZE);
    }

    // ---- GAP → training hand-off → LEARNT ----

    /** Android package of the Gemini app — targeted directly so the lecture prompt opens straight in a chat, falling back to a chooser if it's not installed. */
    private static final String GEMINI_PACKAGE = "com.google.android.apps.bard";

    /** Tapping a GAP chip offers the training hand-off instead of the usual interview dialogue — the skill has no fact to interview about yet, just a gap to learn. */
    private void showTrainingDialog(KnowledgeBankEntryEntity entry) {
        new AlertDialog.Builder(requireContext())
            .setTitle(entry.skill)
            .setMessage(getString(R.string.kb_gap_dialog_message, entry.skill))
            .setPositiveButton(R.string.kb_start_training, (dialog, which) -> launchTraining(entry))
            .setNeutralButton(R.string.kb_mark_learnt, (dialog, which) -> confirmMarkLearnt(entry))
            .setNegativeButton(R.string.action_cancel, null)
            .show();
    }

    /** Shares a lecture-request prompt to the Gemini app (explicit package, so it opens straight into a new chat) — falls back to a chooser if Gemini isn't installed. */
    private void launchTraining(KnowledgeBankEntryEntity entry) {
        String prompt = getString(R.string.kb_training_prompt_template, entry.skill);
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT, prompt);

        Intent targeted = new Intent(send).setPackage(GEMINI_PACKAGE);
        PackageManager pm = requireContext().getPackageManager();
        try {
            if (targeted.resolveActivity(pm) != null) {
                startActivity(targeted);
            } else {
                startActivity(Intent.createChooser(send, getString(R.string.kb_start_training)));
            }
        } catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(requireContext(), R.string.kb_no_training_app, Toast.LENGTH_LONG).show();
        }
    }

    private void confirmMarkLearnt(KnowledgeBankEntryEntity entry) {
        new AlertDialog.Builder(requireContext())
            .setMessage(getString(R.string.kb_mark_learnt_confirm, entry.skill))
            .setPositiveButton(R.string.kb_mark_learnt, (dialog, which) -> markLearnt(entry))
            .setNegativeButton(R.string.action_cancel, null)
            .show();
    }

    /** Flips a GAP entry to LEARNT once the candidate confirms they finished the training lecture — queues it for sync exactly like {@link #confirmEntry}/{@link #confirmSkipEntry}, and the broadened {@code draftQueueLive} query picks it straight back up as a quiz-ready chip. */
    private void markLearnt(KnowledgeBankEntryEntity entry) {
        entry.status = "LEARNT";
        entry.pendingResolution = true;
        bgExecutor.execute(() -> db.knowledgeBankEntryDao().update(entry));
    }

    private void openDialogue(KnowledgeBankEntryEntity entry) {
        current = entry;
        prefs.setOpenKbEntryId(entry.id);
        llQueue.setVisibility(View.GONE);
        llDialogue.setVisibility(View.VISIBLE);
        tvDialogueTitle.setText((entry.project != null ? entry.project : "") + " · " + (entry.skill != null ? entry.skill : ""));
        llThread.removeAllViews();

        if (!hasGeminiConfig(entry)) {
            renderMessage(getString(R.string.kb_not_synced));
            return;
        }

        // Transcript JSON is parsed on bgExecutor (background-work rule), then rendered on the UI thread.
        bgExecutor.execute(() -> {
            JSONArray transcript = readTranscript(entry.dialogueTranscript);
            postUi(() -> {
                // The candidate may have closed or switched dialogues while the transcript was parsing.
                if (current != entry) return;
                renderTranscript(entry, transcript);
            });
        });
    }

    private void renderTranscript(KnowledgeBankEntryEntity entry, JSONArray transcript) {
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
        prefs.setOpenKbEntryId(SyncPreferences.NO_OPEN_KB_ENTRY);
        llDialogue.setVisibility(View.GONE);
        llQueue.setVisibility(View.VISIBLE);
    }

    private boolean hasGeminiConfig(KnowledgeBankEntryEntity entry) {
        boolean hasPaid = !prefs.getGeminiApiKey().isEmpty() && !prefs.getGeminiModels().isEmpty();
        boolean hasFree = !prefs.getGeminiFreeApiKey().isEmpty() && !prefs.getGeminiFreeModels().isEmpty();
        return (hasPaid || hasFree) && !promptFor(entry).isEmpty();
    }

    /** The interview prompt for every status except LEARNT, which instead runs the post-training reinforcement quiz. */
    private String promptFor(KnowledgeBankEntryEntity entry) {
        return "LEARNT".equals(entry.status) ? prefs.getKbQuizPrompt() : prefs.getKbDialoguePrompt();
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
                    entry, answer, skipped, prefs.getGeminiApiKey(), prefs.getGeminiModels(),
                    prefs.getGeminiFreeApiKey(), prefs.getGeminiFreeModels(), promptFor(entry));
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
                Log.e(TAG, "runTurnAsync: dialogue turn failed for entry " + entry.id, e);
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
        focusAndShowKeyboard(answer);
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
        svThread.post(() -> svThread.fullScroll(View.FOCUS_DOWN));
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

    private void focusAndShowKeyboard(EditText et) {
        et.requestFocus();
        InputMethodManager imm = (InputMethodManager) requireContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT);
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
        if (queueLayoutListener != null) {
            cgQueue.getViewTreeObserver().removeOnGlobalLayoutListener(queueLayoutListener);
        }
        mainHandler.removeCallbacksAndMessages(null);
        bgExecutor.shutdownNow();
        lazyLoadExecutor.shutdownNow();
    }
}
