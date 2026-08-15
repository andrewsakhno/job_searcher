package com.jobsearcher.android.ui.vacancies;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.flexbox.FlexWrap;
import com.google.android.flexbox.FlexboxLayout;
import com.google.android.material.card.MaterialCardView;
import com.jobsearcher.android.R;
import com.jobsearcher.android.db.AppDatabase;
import com.jobsearcher.android.db.entity.FilterEntryEntity;
import com.jobsearcher.android.db.entity.PendingKbInterviewEntity;
import com.jobsearcher.android.db.entity.VacancyEntity;
import com.jobsearcher.android.prefs.SyncPreferences;
import com.jobsearcher.android.ui.FilterTypeLabels;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

public class VacancyAdapter extends RecyclerView.Adapter<VacancyAdapter.VacancyViewHolder> {

    public interface ActionListener {
        void onApply(VacancyEntity vacancy);
        void onDismiss(VacancyEntity vacancy);
        void onMark(VacancyEntity vacancy, boolean marked);
        /** Tap on the "CV" pill — preview/download the generated CV, or request generation. */
        void onCvPill(VacancyEntity vacancy);
        /** Tap on the score pill of a not-yet-scored vacancy — request webapp-side scoring. */
        void onRequestScore(VacancyEntity vacancy);
        /** Long-press menu "Reload" — pulls this vacancy's current data straight from the webapp. */
        void onReload(VacancyEntity vacancy);
    }

    // Pill colors mirror the webapp (vacancies.css).
    private static final int SKILL_BG      = Color.parseColor("#F8F9FA");
    private static final int SKILL_TEXT    = Color.parseColor("#212529");
    private static final int BORDER_DEFAULT = Color.parseColor("#DEE2E6");
    private static final int LANG_BORDER   = Color.parseColor("#FDE68A");
    private static final int NTH_BG        = Color.parseColor("#FFF3CD");
    private static final int NTH_BORDER    = Color.parseColor("#FFC107");
    private static final int NTH_TEXT      = Color.parseColor("#664D03");
    private static final int ROLE_BORDER   = Color.parseColor("#6EA8FE");
    private static final int PREF_BG       = Color.parseColor("#D1E7DD");
    private static final int PREF_BORDER   = Color.parseColor("#A3CFBB");
    private static final int PREF_TEXT     = Color.parseColor("#0A3622");
    private static final int EXC_BG        = Color.parseColor("#FAE1E3");
    private static final int EXC_BORDER    = Color.parseColor("#F1AEB5");
    private static final int EXC_TEXT      = Color.parseColor("#842029");
    private static final int NEUTRAL_BG    = Color.parseColor("#F0F0F0");
    private static final int TITLE_BG      = Color.parseColor("#E9ECEF");
    private static final int TITLE_TEXT    = Color.parseColor("#495057");
    private static final int TITLE_EXC_BG  = Color.parseColor("#F8D7DA");
    private static final int SALARY_BG     = Color.parseColor("#198754");
    private static final int SOURCE_BG     = Color.parseColor("#6C757D");
    private static final int MUTED_TEXT    = Color.parseColor("#6C757D");
    private static final int SCORE_GREEN_BG  = Color.parseColor("#198754");
    private static final int SCORE_YELLOW_BG = Color.parseColor("#FFC107");
    private static final int SCORE_YELLOW_TEXT = Color.parseColor("#212529");
    private static final int SCORE_RED_BG    = Color.parseColor("#DC3545");
    private static final int CV_GEN_BG       = Color.parseColor("#CFE2FF"); // generated — bootstrap primary-subtle
    private static final int CV_GEN_BORDER   = Color.parseColor("#9EC5FE");
    private static final int CV_GEN_TEXT     = Color.parseColor("#052C65");
    private static final int APPLIED_COMPANY_BORDER = Color.parseColor("#FD7E14"); // mirrors .applied-company-badge

    private static final Pattern LANGUAGE_LEVEL = Pattern.compile(":([abc][12]|native)$", Pattern.CASE_INSENSITIVE);

    /** Preferred/excluded filter values derived from filter_entries (matches webapp logic). */
    static class FilterContext {
        final Set<String> prefCompanies = new HashSet<>();
        final Set<String> excCompanies  = new HashSet<>();
        final Set<String> prefLocations = new HashSet<>();
        final Set<String> excLocations  = new HashSet<>();
        final Set<String> prefSkills    = new HashSet<>(); // lowercase
        final Set<String> excSkills     = new HashSet<>(); // lowercase
        final List<String> prefTitles   = new ArrayList<>(); // lowercase patterns
        final List<String> excTitles    = new ArrayList<>(); // lowercase patterns
        final Set<String> includeSources = new HashSet<>();  // include-only filter
        // subSources has no management UI on Android (unlike the other filter types above) — its
        // entries only ever arrive via sync from the webapp's "Sub-sources" filter, but the exclude/
        // preferred-boost logic still applies (mirrors VacancySpecService's subSource handling).
        final Set<String> prefSubSources = new HashSet<>();
        final Set<String> excSubSources  = new HashSet<>();
        final List<String> actionValues = new ArrayList<>(); // "apply"/"delete"/"none"

        static FilterContext from(List<FilterEntryEntity> entries) {
            FilterContext c = new FilterContext();
            if (entries == null) return c;
            for (FilterEntryEntity e : entries) {
                if (e == null || e.value == null) continue;
                if (e.pendingRemove) continue; // locally removed but not yet synced — treat as gone
                String type = e.filterType == null ? "" : e.filterType;
                switch (type) {
                    case "companies":
                        (e.preferred ? c.prefCompanies : c.excCompanies).add(e.value);
                        break;
                    case "locations":
                        (e.preferred ? c.prefLocations : c.excLocations).add(e.value);
                        break;
                    case "skills":
                        (e.preferred ? c.prefSkills : c.excSkills).add(e.value.toLowerCase());
                        break;
                    case "titles":
                        (e.preferred ? c.prefTitles : c.excTitles).add(e.value.toLowerCase());
                        break;
                    case "sources":
                        c.includeSources.add(e.value);
                        break;
                    case "subSources":
                        (e.preferred ? c.prefSubSources : c.excSubSources).add(e.value);
                        break;
                    case "actions":
                        c.actionValues.add(e.value);
                        break;
                    default:
                        break;
                }
            }
            return c;
        }
    }

    private List<VacancyEntity> items = new ArrayList<>();
    private FilterContext filters = new FilterContext();
    // Lowercased companies with at least one applied vacancy elsewhere in the list, set by
    // VacanciesFragment; mirrors the webapp's appliedCompanies-driven dashed company pill.
    private Set<String> appliedCompaniesLower = new HashSet<>();
    private ActionListener actionListener;
    // jobIds whose "%" pill was tapped and the POST /api/jobs/cv-match request succeeded — shown
    // with a yellow background until the score arrives with a later sync (cvMatchScore becomes
    // non-null, at which point the unscored branch below no longer runs for that row).
    private final Set<String> pendingScoreRequests = new HashSet<>();
    // Pill colors depend on `filters` as well as the entity itself, so a filter change must
    // force a rebind of every surviving row even though the VacancyEntity content is unchanged —
    // see setItems().
    private boolean filtersChangedSinceLastBind = false;

    /**
     * Diffs against the currently shown list instead of resetting everything, so RecyclerView's
     * default ItemAnimator can fade out/slide rows that leave (e.g. a newly excluded vacancy)
     * and slide the rest into the freed space, instead of the list just snapping to its new shape.
     */
    public void setItems(List<VacancyEntity> items) {
        List<VacancyEntity> newItems = items != null ? items : new ArrayList<>();
        List<VacancyEntity> oldItems = this.items;
        boolean forceContentRefresh = filtersChangedSinceLastBind;
        filtersChangedSinceLastBind = false;

        DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override
            public int getOldListSize() { return oldItems.size(); }

            @Override
            public int getNewListSize() { return newItems.size(); }

            @Override
            public boolean areItemsTheSame(int oldPos, int newPos) {
                return oldItems.get(oldPos).jobId.equals(newItems.get(newPos).jobId);
            }

            @Override
            public boolean areContentsTheSame(int oldPos, int newPos) {
                return !forceContentRefresh && oldItems.get(oldPos).equals(newItems.get(newPos));
            }
        });
        this.items = newItems;
        diff.dispatchUpdatesTo(this);
    }

    /** Stores the new filters; the rebind they force is folded into the next setItems() diff
     *  pass (always called right after by VacanciesFragment.recompute()) so both the membership
     *  change and the pill-color refresh animate together in one pass. */
    public void setFilters(List<FilterEntryEntity> entries) {
        this.filters = FilterContext.from(entries);
        filtersChangedSinceLastBind = true;
    }

    /** Sets the lowercased "already applied to this company" set; forces a rebind like setFilters(). */
    public void setAppliedCompanies(Set<String> companiesLower) {
        this.appliedCompaniesLower = companiesLower != null ? companiesLower : new HashSet<>();
        filtersChangedSinceLastBind = true;
    }

    public void setActionListener(ActionListener listener) {
        this.actionListener = listener;
    }

    /** Used by VacanciesFragment's swipe-to-dismiss ItemTouchHelper to inspect a row before allowing the swipe. */
    public VacancyEntity getItem(int position) {
        return position >= 0 && position < items.size() ? items.get(position) : null;
    }

    /** Marks a vacancy's "%" pill as request-sent (yellow background) and rebinds its row. */
    public void markScoreRequested(String jobId) {
        pendingScoreRequests.add(jobId);
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).jobId.equals(jobId)) {
                notifyItemChanged(i);
                break;
            }
        }
    }

    @NonNull
    @Override
    public VacancyViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
            .inflate(R.layout.item_vacancy_row, parent, false);
        return new VacancyViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull VacancyViewHolder holder, int position) {
        holder.bind(items.get(position), filters);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    class VacancyViewHolder extends RecyclerView.ViewHolder {
        final FlexboxLayout flTitle, flCompanySource, flLocation, flSalary, flSkills;
        final TextView tvDiscovered, tvStatus, tvApply;
        final View llActions;
        final int defaultCardBg;

        VacancyViewHolder(View itemView) {
            super(itemView);
            flTitle         = itemView.findViewById(R.id.fl_title);
            flCompanySource = itemView.findViewById(R.id.fl_company_source);
            flLocation      = itemView.findViewById(R.id.fl_location);
            flSalary        = itemView.findViewById(R.id.fl_salary);
            flSkills        = itemView.findViewById(R.id.fl_skills);
            tvDiscovered    = itemView.findViewById(R.id.tv_discovered);
            tvStatus        = itemView.findViewById(R.id.tv_status);
            llActions       = itemView.findViewById(R.id.ll_actions);
            tvApply         = itemView.findViewById(R.id.tv_apply);
            defaultCardBg   = ((MaterialCardView) itemView).getCardBackgroundColor().getDefaultColor();
        }

        void bind(VacancyEntity v, FilterContext f) {
            Context ctx = itemView.getContext();
            String titleLower = v.title == null ? "" : v.title.toLowerCase();

            // Title pill
            flTitle.removeAllViews();
            int titleBg = TITLE_BG, titleText = TITLE_TEXT;
            if (matchesAny(titleLower, f.prefTitles)) { titleBg = PREF_BG; titleText = Color.BLACK; }
            else if (matchesAny(titleLower, f.excTitles)) { titleBg = TITLE_EXC_BG; titleText = EXC_TEXT; }
            TextView titlePill = makePill(ctx, v.title != null ? v.title : "", titleBg, 0, 0, titleText, 12);
            titlePill.setMaxWidth(cardContentWidthPx(ctx));
            titlePill.setSingleLine(false);
            if (v.url != null && !v.url.isEmpty()) {
                titlePill.setOnClickListener(v2 ->
                    ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(v.url))));
            }
            if (v.title != null && !v.title.isEmpty()) {
                attachFilterLongPress(titlePill, "titles", v.title);
            }
            flTitle.addView(titlePill);

            // CV-match score pill (webapp-computed; tap to view matches/differences). A vacancy
            // without a score gets a grey "%" pill — tapping it asks the webapp to score it
            // (the result arrives with a later sync).
            if (v.cvMatchScore != null) {
                int score = v.cvMatchScore;
                SyncPreferences syncPrefs = new SyncPreferences(ctx);
                int green = syncPrefs.getCvMatchThresholdGreen();
                int yellowLow = syncPrefs.getCvMatchThresholdYellowLow();
                int yellowHigh = syncPrefs.getCvMatchThresholdYellowHigh();
                int scoreBg, scoreText;
                if (score > green) { scoreBg = SCORE_GREEN_BG; scoreText = Color.WHITE; }
                else if (score > yellowLow && score < yellowHigh) { scoreBg = SCORE_YELLOW_BG; scoreText = SCORE_YELLOW_TEXT; }
                else { scoreBg = SCORE_RED_BG; scoreText = Color.WHITE; }
                TextView scorePill = makePill(ctx, score + "%", scoreBg, 0, 0, scoreText, 12);
                scorePill.setOnClickListener(v2 -> showCvMatchDialog(ctx, v));
                flTitle.addView(scorePill);
            } else {
                boolean requestSent = pendingScoreRequests.contains(v.jobId);
                TextView scorePill = requestSent
                    ? makePill(ctx, "%", SCORE_YELLOW_BG, 0, 0, SCORE_YELLOW_TEXT, 12)
                    : makePill(ctx, "%", SKILL_BG, BORDER_DEFAULT, 1, MUTED_TEXT, 12);
                scorePill.setOnClickListener(v2 -> {
                    if (actionListener != null) actionListener.onRequestScore(v);
                });
                flTitle.addView(scorePill);
            }

            // "CV" pill — blue when the webapp has a generated tailored CV (preview/download on
            // tap), neutral otherwise (tap requests generation).
            boolean hasCv = Boolean.TRUE.equals(v.hasGeneratedCv);
            TextView cvPill = hasCv
                ? makePill(ctx, "CV", CV_GEN_BG, CV_GEN_BORDER, 1, CV_GEN_TEXT, 12)
                : makePill(ctx, "CV", SKILL_BG, BORDER_DEFAULT, 1, MUTED_TEXT, 12);
            cvPill.setOnClickListener(v2 -> {
                if (actionListener != null) actionListener.onCvPill(v);
            });
            flTitle.addView(cvPill);

            // Company + source pills (same line, wraps together)
            flCompanySource.removeAllViews();
            if (v.company != null && !v.company.isEmpty()) {
                boolean pref = f.prefCompanies.contains(v.company);
                // "You already applied to this company" — same-company pending vacancy, not this one.
                boolean alreadyAppliedCompany = v.appliedAt == null
                        && appliedCompaniesLower.contains(v.company.toLowerCase());
                TextView pill = makePill(ctx, v.company,
                        pref ? PREF_BG : NEUTRAL_BG, pref ? PREF_BORDER : BORDER_DEFAULT, 1,
                        pref ? PREF_TEXT : SKILL_TEXT, 12);
                if (alreadyAppliedCompany) {
                    GradientDrawable dashed = (GradientDrawable) pill.getBackground().mutate();
                    dashed.setStroke(dp(ctx, 2), APPLIED_COMPANY_BORDER, dp(ctx, 4), dp(ctx, 3));
                    pill.setTooltipText(ctx.getString(R.string.applied_company_tooltip));
                }
                pill.setMaxWidth(cardContentWidthPx(ctx));
                pill.setSingleLine(false);
                attachFilterLongPress(pill, "companies", v.company);
                flCompanySource.addView(pill);
            }
            if (v.source != null && !v.source.isEmpty()) {
                flCompanySource.addView(makePill(ctx, v.source, SOURCE_BG, 0, 0, Color.WHITE, 4));
            }

            // Location pills (one per token)
            flLocation.removeAllViews();
            for (String token : splitTokens(v.locations)) {
                int bg = NEUTRAL_BG, stroke = BORDER_DEFAULT, text = SKILL_TEXT;
                if (f.prefLocations.contains(token)) { bg = PREF_BG; stroke = PREF_BORDER; text = PREF_TEXT; }
                else if (f.excLocations.contains(token)) { bg = EXC_BG; stroke = EXC_BORDER; text = EXC_TEXT; }
                TextView pill = makePill(ctx, token, bg, stroke, 1, text, 12);
                attachFilterClick(pill, "locations", token);
                flLocation.addView(pill);
            }

            // Salary pill
            flSalary.removeAllViews();
            if (v.salary != null && !v.salary.isEmpty()) {
                TextView salaryPill = makePill(ctx, v.salary, SALARY_BG, 0, 0, Color.WHITE, 4);
                salaryPill.setMaxWidth(cardContentWidthPx(ctx));
                salaryPill.setSingleLine(false);
                flSalary.addView(salaryPill);
            } else {
                flSalary.addView(makeDash(ctx));
            }

            // Skill pills (one per token, colored by type/filter — mirrors utils.js)
            flSkills.removeAllViews();
            List<String> skillTokens = splitTokens(v.skills);
            if (skillTokens.isEmpty()) {
                flSkills.addView(makeDash(ctx));
            } else {
                for (String s : skillTokens) {
                    TextView pill = makeSkillPill(ctx, s, f);
                    attachFilterClick(pill, "skills", s);
                    flSkills.addView(pill);
                }
            }

            // Discovered + Actions (plain text, row background)
            tvDiscovered.setText(formatDiscovered(v.discoveredAt));

            boolean marked = Boolean.TRUE.equals(v.marked);
            boolean applied = v.appliedAt != null;
            boolean dismissed = Boolean.TRUE.equals(v.dismissed);
            MaterialCardView card = (MaterialCardView) itemView;
            if (marked) {
                card.setCardBackgroundColor(Color.parseColor("#ffe69c"));
            } else if (applied) {
                card.setCardBackgroundColor(Color.parseColor("#cfe2ff"));
            } else if (dismissed) {
                card.setCardBackgroundColor(Color.parseColor("#e9ecef"));
            } else {
                card.setCardBackgroundColor(defaultCardBg);
            }
            if (applied) {
                tvStatus.setText(R.string.status_applied);
                tvStatus.setVisibility(View.VISIBLE);
                llActions.setVisibility(View.GONE);
            } else if (dismissed) {
                tvStatus.setText(R.string.status_dismissed);
                tvStatus.setVisibility(View.VISIBLE);
                llActions.setVisibility(View.GONE);
            } else {
                tvStatus.setVisibility(View.GONE);
                llActions.setVisibility(View.VISIBLE);
                tvApply.setOnClickListener(v2 -> {
                    pulse(v2);
                    if (actionListener != null) actionListener.onApply(v);
                });
            }

            itemView.setOnLongClickListener(v2 -> {
                showContextMenu(v);
                return true;
            });
        }

        private TextView makeSkillPill(Context ctx, String skill, FilterContext f) {
            String sl = skill.toLowerCase();
            boolean isNth = sl.endsWith(":nth");
            boolean isRole = sl.endsWith(":role");
            boolean isLang = LANGUAGE_LEVEL.matcher(skill).find();
            String display = (isNth ? skill.substring(0, skill.length() - 4)
                    : isRole ? skill.substring(0, skill.length() - 5) : skill).toUpperCase();

            int bg = SKILL_BG, stroke = BORDER_DEFAULT, strokeDp = 1, text = SKILL_TEXT;
            if (f.prefSkills.contains(sl)) {
                bg = PREF_BG; stroke = PREF_BORDER; text = PREF_TEXT;
            } else if (f.excSkills.contains(sl)) {
                bg = EXC_BG; stroke = EXC_BORDER; text = EXC_TEXT;
            } else if (isNth) {
                bg = NTH_BG; stroke = NTH_BORDER; text = NTH_TEXT;
            } else if (isRole) {
                stroke = ROLE_BORDER; strokeDp = 2;
            } else if (isLang) {
                stroke = LANG_BORDER;
            }
            return makePill(ctx, display, bg, stroke, strokeDp, text, 4);
        }

        private void showContextMenu(VacancyEntity v) {
            if (actionListener == null) return;
            Context ctx = itemView.getContext();
            boolean marked = Boolean.TRUE.equals(v.marked);
            String[] options = {
                ctx.getString(marked ? R.string.action_unmark : R.string.action_mark),
                ctx.getString(R.string.action_reload)
            };
            new android.app.AlertDialog.Builder(ctx)
                .setTitle(v.title)
                .setItems(options, (dialog, which) -> {
                    if (which == 0) actionListener.onMark(v, !marked);
                    else if (which == 1) actionListener.onReload(v);
                })
                .show();
        }

        /**
         * CV-match details: "Matches" as a plain checklist, "Differences" as tappable pills — tapping
         * one opens {@link #showAddSkillGapDialog} to queue a "skill gap" interview for that skill,
         * mirroring the webapp's CV-match modal (see {@code cv-match.js}'s interview-skill-btn).
         */
        private void showCvMatchDialog(Context ctx, VacancyEntity v) {
            LinearLayout root = new LinearLayout(ctx);
            root.setOrientation(LinearLayout.VERTICAL);
            int pad = dp(ctx, 16);
            root.setPadding(pad, pad, pad, pad);

            root.addView(sectionLabel(ctx, ctx.getString(R.string.cv_match_matches_label)));
            List<String> matches = splitLines(v.cvMatchMatches);
            if (matches.isEmpty()) {
                root.addView(makeDash(ctx));
            } else {
                for (String m : matches) root.addView(plainLine(ctx, "✓ " + m));
            }

            TextView diffLabel = sectionLabel(ctx, ctx.getString(R.string.cv_match_differences_label));
            LinearLayout.LayoutParams diffLabelParams = (LinearLayout.LayoutParams) diffLabel.getLayoutParams();
            diffLabelParams.topMargin = dp(ctx, 12);
            root.addView(diffLabel);
            List<String> diffs = splitLines(v.cvMatchDifferences);
            if (diffs.isEmpty()) {
                root.addView(makeDash(ctx));
            } else {
                FlexboxLayout diffFlex = new FlexboxLayout(ctx);
                diffFlex.setFlexWrap(FlexWrap.WRAP);
                for (String d : diffs) {
                    TextView pill = makePill(ctx, d, SKILL_BG, BORDER_DEFAULT, 1, SKILL_TEXT, 4);
                    pill.setOnClickListener(v2 -> showAddSkillGapDialog(ctx, v.jobId, d));
                    diffFlex.addView(pill);
                }
                root.addView(diffFlex);
            }

            ScrollView scroll = new ScrollView(ctx);
            scroll.addView(root);

            new android.app.AlertDialog.Builder(ctx)
                .setTitle(ctx.getString(R.string.cv_match_dialog_title, v.cvMatchScore))
                .setView(scroll)
                .setPositiveButton(R.string.action_close, null)
                .show();
        }

        private TextView sectionLabel(Context ctx, String text) {
            TextView tv = new TextView(ctx);
            tv.setText(text);
            tv.setTextColor(Color.BLACK);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            tv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return tv;
        }

        private TextView plainLine(Context ctx, String text) {
            TextView tv = new TextView(ctx);
            tv.setText(text);
            tv.setTextColor(SKILL_TEXT);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            return tv;
        }

        /**
         * "Add a skill gap" — a lightweight capture widget mirroring the webapp's
         * {@code openKnowledgeBankInterviewDialog} (project + free-text answer), minus its
         * candidate-project catalog/autosuggest (not mirrored to Android): the project field is plain
         * free text here. Saving queues a {@link PendingKbInterviewEntity} row, pushed to the webapp on
         * the next sync as a fresh knowledge-bank {@code DRAFT} — which then flows back down into the
         * AI Assistant tab's dialogue queue like any other draft.
         */
        private void showAddSkillGapDialog(Context ctx, String jobId, String skill) {
            LinearLayout root = new LinearLayout(ctx);
            root.setOrientation(LinearLayout.VERTICAL);
            int pad = dp(ctx, 20);
            root.setPadding(pad, dp(ctx, 8), pad, 0);

            EditText project = new EditText(ctx);
            project.setHint(R.string.kb_interview_project_hint);
            root.addView(project);

            EditText description = new EditText(ctx);
            description.setHint(R.string.kb_interview_description_hint);
            description.setMinLines(3);
            LinearLayout.LayoutParams descParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            descParams.topMargin = dp(ctx, 8);
            description.setLayoutParams(descParams);
            root.addView(description);

            new android.app.AlertDialog.Builder(ctx)
                .setTitle(skill)
                .setMessage(ctx.getString(R.string.kb_interview_question, skill))
                .setView(root)
                .setPositiveButton(R.string.kb_save, (dialog, which) -> {
                    String projectText = project.getText().toString().trim();
                    String descriptionText = description.getText().toString().trim();
                    if (projectText.isEmpty() || descriptionText.isEmpty()) return;
                    saveSkillGapInterview(ctx, jobId, skill, projectText, descriptionText);
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
        }

        /** Writes a pending skill-gap interview to Room — picked up and pushed to the webapp by the next sync (periodic or manual), same as a pending filter add. */
        private void saveSkillGapInterview(Context ctx, String jobId, String skill, String project, String description) {
            Context appCtx = ctx.getApplicationContext();
            FILTER_EXECUTOR.execute(() -> {
                PendingKbInterviewEntity entry = new PendingKbInterviewEntity();
                entry.jobId = jobId;
                entry.skill = skill;
                entry.project = project;
                entry.description = description;
                AppDatabase.get(appCtx).pendingKbInterviewDao().insert(entry);
            });
        }

        private String formatDiscovered(String discoveredAt) {
            if (discoveredAt == null) return "";
            try {
                return discoveredAt.substring(0, 10);
            } catch (Exception e) {
                return discoveredAt;
            }
        }
    }

    // --- filter dialog (tap/long-press a pill → Include/Exclude, à la webapp) ---

    private static final Executor FILTER_EXECUTOR = Executors.newSingleThreadExecutor();

    /** Long-pressing a pill opens an Include/Exclude dialog that adds a local filter entry. */
    private void attachFilterLongPress(TextView pill, String filterType, String value) {
        pill.setOnLongClickListener(view -> {
            showFilterDialog(view.getContext(), filterType, value);
            return true; // consume so the row-level long-press menu is not also shown
        });
    }

    /** Tapping a pill opens an Include/Exclude dialog that adds a local filter entry. */
    private void attachFilterClick(TextView pill, String filterType, String value) {
        pill.setOnClickListener(view -> showFilterDialog(view.getContext(), filterType, value));
    }

    private void showFilterDialog(Context ctx, String filterType, String value) {
        new android.app.AlertDialog.Builder(ctx)
            .setTitle(ctx.getString(R.string.filter_dialog_message, FilterTypeLabels.forType(ctx, filterType)))
            .setMessage(value)
            .setPositiveButton(R.string.action_exclude, (d, w) -> saveFilter(ctx, filterType, value, false))
            .setNeutralButton(R.string.action_include, (d, w) -> saveFilter(ctx, filterType, value, true))
            .setNegativeButton(R.string.action_cancel, null)
            .show();
    }

    /** Writes a pending filter add to Room, then triggers a sync to push it to the webapp. */
    private void saveFilter(Context ctx, String filterType, String value, boolean preferred) {
        if (value == null || value.trim().isEmpty()) return;
        Context appCtx = ctx.getApplicationContext();
        FILTER_EXECUTOR.execute(() -> {
            FilterEntryEntity entry = new FilterEntryEntity();
            entry.filterType = filterType;
            entry.value = value;
            entry.preferred = preferred;
            entry.addedAt = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            entry.pendingAdd = true;
            entry.pendingRemove = false;
            AppDatabase.get(appCtx).filterEntryDao().upsert(entry);
        });
    }

    // --- pill helpers ---

    /**
     * Builds a rounded, colored pill TextView. Pass strokeColor=0 or strokeWidthDp=0 for no border.
     */
    private static TextView makePill(Context ctx, String text, int bgColor, int strokeColor,
                                     int strokeWidthDp, int textColor, int radiusDp) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setGravity(Gravity.CENTER_VERTICAL);
        int padH = dp(ctx, 8), padV = dp(ctx, 3);
        tv.setPadding(padH, padV, padH, padV);
        tv.setSingleLine(true);

        GradientDrawable d = new GradientDrawable();
        d.setColor(bgColor);
        d.setCornerRadius(dp(ctx, radiusDp));
        if (strokeWidthDp > 0 && strokeColor != 0) d.setStroke(dp(ctx, strokeWidthDp), strokeColor);
        tv.setBackground(d);

        FlexboxLayout.LayoutParams lp = new FlexboxLayout.LayoutParams(
                FlexboxLayout.LayoutParams.WRAP_CONTENT, FlexboxLayout.LayoutParams.WRAP_CONTENT);
        int m = dp(ctx, 1);
        lp.setMargins(m, m, m, m);
        tv.setLayoutParams(lp);
        return tv;
    }

    private static TextView makeDash(Context ctx) {
        TextView tv = new TextView(ctx);
        tv.setText("—");
        tv.setTextColor(MUTED_TEXT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setPadding(dp(ctx, 4), dp(ctx, 3), dp(ctx, 4), dp(ctx, 3));
        return tv;
    }

    private static List<String> splitTokens(String csv) {
        List<String> out = new ArrayList<>();
        if (csv == null || csv.isEmpty()) return out;
        for (String part : csv.split(",")) {
            String t = part.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private static List<String> splitLines(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        for (String line : text.split("\n")) {
            String t = line.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private static boolean matchesAny(String haystackLower, List<String> patternsLower) {
        if (haystackLower.isEmpty()) return false;
        for (String p : patternsLower) {
            if (!p.isEmpty() && haystackLower.contains(p)) return true;
        }
        return false;
    }

    private static int dp(Context ctx, int dp) {
        return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
    }

    /** Quick press feedback for the "Apply"/"Dismiss" text links — shrink then spring back. */
    private static void pulse(View view) {
        view.animate().cancel();
        view.setScaleX(1f);
        view.setScaleY(1f);
        view.animate()
            .scaleX(0.82f).scaleY(0.82f)
            .setDuration(90)
            .setInterpolator(new AccelerateInterpolator())
            .withEndAction(() -> view.animate()
                .scaleX(1f).scaleY(1f)
                .setDuration(160)
                .setInterpolator(new OvershootInterpolator(4f))
                .start())
            .start();
    }

    /** Screen width minus card margins/padding, so pills wrap within the full-width card. */
    private static int cardContentWidthPx(Context ctx) {
        int screenWidthPx = ctx.getResources().getDisplayMetrics().widthPixels;
        return screenWidthPx - dp(ctx, 6 * 2 + 10 * 2); // card margin + inner padding, both sides
    }
}
