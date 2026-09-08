package com.jobsearcher.android.ui.fbgroups;

import android.animation.ObjectAnimator;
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
import android.view.animation.LinearInterpolator;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.widget.TooltipCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.flexbox.FlexboxLayout;
import com.google.mlkit.nl.languageid.LanguageIdentification;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;
import com.jobsearcher.android.R;
import com.jobsearcher.android.db.dao.FacebookPostTranslationDao;
import com.jobsearcher.android.db.entity.FacebookPostEntity;
import com.jobsearcher.android.db.entity.FacebookPostTranslationEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;

/**
 * Pill list of Facebook group posts, one row shape only — pill-styled header (group + author + a
 * translate icon) plus body text, same visual language as {@code VacancyAdapter}/{@code
 * LinkedinNotificationAdapter}'s pill rows. The card itself isn't clickable; a dedicated
 * "Go to Facebook" link at the bottom opens {@link FacebookPostEntity#postUrl} in the browser, the
 * translate pill runs an on-device ML Kit translation and swaps the body text in place — no app
 * switch — and the "Полезно"/"Скрыть" buttons next to it delegate to {@link PostActionListener}.
 */
public class FacebookPostAdapter extends RecyclerView.Adapter<FacebookPostAdapter.ViewHolder> {

    private static final int GROUP_BG = Color.parseColor("#6C757D");
    private static final int AUTHOR_BG = Color.parseColor("#F0F0F0");
    private static final int AUTHOR_TEXT = Color.parseColor("#212529");
    private static final int TRANSLATE_BG = Color.parseColor("#4285F4");
    private static final int TRANSLATE_ACTIVE_BG = Color.parseColor("#34A853");
    private static final int RELEVANCE_HIGH_BG = Color.parseColor("#34A853");
    private static final int RELEVANCE_MID_BG = Color.parseColor("#F9AB00");
    private static final int RELEVANCE_LOW_BG = Color.parseColor("#EA4335");
    private static final int USEFUL_ACTIVE_COLOR = Color.parseColor("#34A853");
    private static final int USEFUL_INACTIVE_COLOR = Color.parseColor("#6C757D");

    /** Backs the pill's "Полезно"/"Скрыть" buttons — implemented by {@code FacebookPostsFragment}, which runs the DAO write on its own executor (same split as the swipe-to-delete gesture it already handles). */
    public interface PostActionListener {
        void onMarkUseful(long postId);
        /** {@code itemView} lets the fragment play the same shatter effect the swipe gesture does over the pill's position, since this removes the row the same way. */
        void onHide(long postId, View itemView);
    }

    private final FacebookPostTranslationDao translationDao;
    private final Executor executor;
    private final PostActionListener actionListener;
    private List<FacebookPostEntity> items = new ArrayList<>();

    public FacebookPostAdapter(FacebookPostTranslationDao translationDao, Executor executor, PostActionListener actionListener) {
        this.translationDao = translationDao;
        this.executor = executor;
        this.actionListener = actionListener;
    }

    public void setItems(List<FacebookPostEntity> items) {
        this.items = items != null ? items : new ArrayList<>();
        notifyDataSetChanged();
    }

    public FacebookPostEntity getItem(int position) {
        return position >= 0 && position < items.size() ? items.get(position) : null;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
            .inflate(R.layout.item_facebook_post, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        holder.bind(items.get(position));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    class ViewHolder extends RecyclerView.ViewHolder {
        final FlexboxLayout flHeader;
        final TextView tvText, tvTime, tvLink, tvUseful, tvHide;
        boolean translated;

        ViewHolder(View itemView) {
            super(itemView);
            flHeader = itemView.findViewById(R.id.fl_post_header);
            tvText   = itemView.findViewById(R.id.tv_post_text);
            tvTime   = itemView.findViewById(R.id.tv_post_time);
            tvLink   = itemView.findViewById(R.id.tv_post_link);
            tvUseful = itemView.findViewById(R.id.tv_post_useful);
            tvHide   = itemView.findViewById(R.id.tv_post_hide);
        }

        void bind(FacebookPostEntity post) {
            Context ctx = itemView.getContext();

            flHeader.removeAllViews();
            String group = post.groupName != null && !post.groupName.isEmpty()
                ? post.groupName : ctx.getString(R.string.fbgroups_unknown_group);
            flHeader.addView(makePill(ctx, group, GROUP_BG, Color.WHITE));

            String author = post.author != null && !post.author.isEmpty()
                ? post.author : ctx.getString(R.string.fbgroups_unknown_author);
            flHeader.addView(makePill(ctx, author, AUTHOR_BG, AUTHOR_TEXT));

            if (post.relevanceScore != null) {
                flHeader.addView(makeRelevancePill(ctx, post.relevanceScore));
            }

            translated = false;
            if (post.text != null && !post.text.isEmpty()) {
                ImageView translateIcon = makeTranslatePill(ctx, post.id, post.text);
                flHeader.addView(translateIcon);
                restoreCachedTranslation(ctx, translateIcon, post.id);
            }

            tvText.setText(post.text);
            String time = post.postedAtText != null && !post.postedAtText.isEmpty()
                ? post.postedAtText : formatTimestamp(post.scrapedAt);
            tvTime.setText(time);

            boolean hasUrl = post.postUrl != null && !post.postUrl.isEmpty();
            tvLink.setVisibility(hasUrl ? View.VISIBLE : View.GONE);
            tvLink.setText(R.string.fbgroups_open_facebook);
            tvLink.setOnClickListener(hasUrl ? v -> {
                try {
                    ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(post.postUrl)));
                } catch (Exception ignored) {
                    // No browser / malformed URL — silently ignore, same as VacancyAdapter's link taps.
                }
            } : null);

            bindUseful(post);
            tvHide.setText(R.string.fbgroups_hide);
            tvHide.setOnClickListener(v -> actionListener.onHide(post.id, itemView));
        }

        /** Reflects {@link FacebookPostEntity#useful} in the button's label/color and disables it once
         *  applied — marking useful is one-way from this UI, same as the swipe-to-delete gesture has
         *  no undo either. */
        private void bindUseful(FacebookPostEntity post) {
            if (post.useful) {
                tvUseful.setText(R.string.fbgroups_useful_marked);
                tvUseful.setTextColor(USEFUL_ACTIVE_COLOR);
                tvUseful.setEnabled(false);
                tvUseful.setOnClickListener(null);
            } else {
                tvUseful.setText(R.string.fbgroups_useful);
                tvUseful.setTextColor(USEFUL_INACTIVE_COLOR);
                tvUseful.setEnabled(true);
                tvUseful.setOnClickListener(v -> actionListener.onMarkUseful(post.id));
            }
        }

        private String formatTimestamp(String raw) {
            if (raw == null) return "";
            try {
                return raw.substring(0, 16).replace('T', ' ');
            } catch (Exception e) {
                return raw;
            }
        }

        private TextView makePill(Context ctx, String text, int bgColor, int textColor) {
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
            d.setCornerRadius(dp(ctx, 4));
            tv.setBackground(d);

            FlexboxLayout.LayoutParams lp = new FlexboxLayout.LayoutParams(
                    FlexboxLayout.LayoutParams.WRAP_CONTENT, FlexboxLayout.LayoutParams.WRAP_CONTENT);
            int m = dp(ctx, 1);
            lp.setMargins(m, m, m, m);
            tv.setLayoutParams(lp);
            return tv;
        }

        /** Nested pill showing just the 0-100 relevance score, color-banded like the webapp's {@code fbpost-relevance-badge} (high/mid/low). */
        private TextView makeRelevancePill(Context ctx, int relevanceScore) {
            int bg = relevanceScore >= 70 ? RELEVANCE_HIGH_BG : (relevanceScore >= 40 ? RELEVANCE_MID_BG : RELEVANCE_LOW_BG);
            return makePill(ctx, String.valueOf(relevanceScore), bg, Color.WHITE);
        }

        private ImageView makeTranslatePill(Context ctx, long postId, String text) {
            ImageView iv = new ImageView(ctx);
            iv.setImageResource(R.drawable.ic_translate);
            iv.setColorFilter(Color.WHITE);
            iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            int pad = dp(ctx, 4);
            iv.setPadding(pad, pad, pad, pad);
            iv.setContentDescription(ctx.getString(R.string.fbgroups_translate));
            TooltipCompat.setTooltipText(iv, ctx.getString(R.string.fbgroups_translate));

            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(TRANSLATE_BG);
            iv.setBackground(d);

            FlexboxLayout.LayoutParams lp = new FlexboxLayout.LayoutParams(dp(ctx, 22), dp(ctx, 22));
            int m = dp(ctx, 1);
            lp.setMargins(m, m, m, m);
            iv.setLayoutParams(lp);

            iv.setOnClickListener(v -> toggleTranslate(ctx, iv, postId, text));
            return iv;
        }

        /** Re-applies a previously saved translation on rebind (list refresh/scroll recycling), so a
         *  pill the user already translated doesn't silently revert to the original text. */
        private void restoreCachedTranslation(Context ctx, ImageView iv, long postId) {
            String targetTag = TranslateLanguage.fromLanguageTag(Locale.getDefault().getLanguage());
            if (targetTag == null) {
                targetTag = TranslateLanguage.ENGLISH;
            }
            final String target = targetTag;
            executor.execute(() -> {
                FacebookPostTranslationEntity cached = translationDao.find(postId);
                boolean hit = cached != null && target.equals(cached.targetLang);
                if (!hit) return;
                iv.post(() -> {
                    int position = getBindingAdapterPosition();
                    if (position == RecyclerView.NO_POSITION) return;
                    FacebookPostEntity current = getItem(position);
                    if (current == null || current.id != postId) return;
                    tvText.setText(cached.translatedText);
                    translated = true;
                    setPillActive(iv, true);
                });
            });
        }

        /** Toggles the pill body between the original text and a translation, swapped in place. */
        private void toggleTranslate(Context ctx, ImageView iv, long postId, String originalText) {
            if (translated) {
                tvText.setText(originalText);
                translated = false;
                setPillActive(iv, false);
                return;
            }

            String targetTag = TranslateLanguage.fromLanguageTag(Locale.getDefault().getLanguage());
            if (targetTag == null) {
                targetTag = TranslateLanguage.ENGLISH;
            }
            final String target = targetTag;

            iv.setEnabled(false);
            startSpin(iv);
            executor.execute(() -> {
                FacebookPostTranslationEntity cached = translationDao.find(postId);
                boolean hit = cached != null && target.equals(cached.targetLang);
                iv.post(() -> {
                    if (hit) {
                        stopSpin(iv);
                        iv.setEnabled(true);
                        tvText.setText(cached.translatedText);
                        translated = true;
                        setPillActive(iv, true);
                    } else {
                        identifyAndTranslate(ctx, iv, postId, originalText, target);
                    }
                });
            });
        }

        private void identifyAndTranslate(Context ctx, ImageView iv, long postId, String originalText, String targetTag) {
            LanguageIdentification.getClient().identifyLanguage(originalText)
                .addOnSuccessListener(sourceTag -> {
                    if ("und".equals(sourceTag)) {
                        stopSpin(iv);
                        iv.setEnabled(true);
                        Toast.makeText(ctx, R.string.fbgroups_translate_failed, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (targetTag.equals(sourceTag)) {
                        stopSpin(iv);
                        iv.setEnabled(true);
                        Toast.makeText(ctx, R.string.fbgroups_translate_same_language, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    runTranslation(ctx, iv, postId, originalText, sourceTag, targetTag);
                })
                .addOnFailureListener(e -> {
                    stopSpin(iv);
                    iv.setEnabled(true);
                    Toast.makeText(ctx, R.string.fbgroups_translate_failed, Toast.LENGTH_SHORT).show();
                });
        }

        private void runTranslation(Context ctx, ImageView iv, long postId, String originalText, String sourceTag, String targetTag) {
            TranslatorOptions options = new TranslatorOptions.Builder()
                .setSourceLanguage(sourceTag)
                .setTargetLanguage(targetTag)
                .build();
            Translator translator = Translation.getClient(options);

            translator.downloadModelIfNeeded()
                .addOnSuccessListener(unused -> translator.translate(originalText)
                    .addOnSuccessListener(translatedText -> {
                        stopSpin(iv);
                        iv.setEnabled(true);
                        tvText.setText(translatedText);
                        translated = true;
                        setPillActive(iv, true);
                        translator.close();
                        saveTranslation(postId, translatedText, targetTag);
                    })
                    .addOnFailureListener(e -> {
                        stopSpin(iv);
                        iv.setEnabled(true);
                        Toast.makeText(ctx, R.string.fbgroups_translate_failed, Toast.LENGTH_SHORT).show();
                        translator.close();
                    }))
                .addOnFailureListener(e -> {
                    stopSpin(iv);
                    iv.setEnabled(true);
                    Toast.makeText(ctx, R.string.fbgroups_translate_failed, Toast.LENGTH_SHORT).show();
                    translator.close();
                });
        }

        private void saveTranslation(long postId, String translatedText, String targetTag) {
            executor.execute(() -> {
                FacebookPostTranslationEntity e = new FacebookPostTranslationEntity();
                e.postId = postId;
                e.translatedText = translatedText;
                e.targetLang = targetTag;
                e.translatedAt = System.currentTimeMillis();
                translationDao.upsert(e);
            });
        }

        private void startSpin(ImageView iv) {
            ObjectAnimator spin = ObjectAnimator.ofFloat(iv, View.ROTATION, 0f, 360f);
            spin.setDuration(800);
            spin.setRepeatCount(ObjectAnimator.INFINITE);
            spin.setInterpolator(new LinearInterpolator());
            iv.setTag(spin);
            spin.start();
        }

        private void stopSpin(ImageView iv) {
            if (iv.getTag() instanceof ObjectAnimator) {
                ((ObjectAnimator) iv.getTag()).cancel();
                iv.setTag(null);
            }
            iv.setRotation(0f);
        }

        private void setPillActive(ImageView iv, boolean active) {
            ((GradientDrawable) iv.getBackground()).setColor(active ? TRANSLATE_ACTIVE_BG : TRANSLATE_BG);
            String label = iv.getContext().getString(
                active ? R.string.fbgroups_show_original : R.string.fbgroups_translate);
            iv.setContentDescription(label);
            TooltipCompat.setTooltipText(iv, label);
        }

        private int dp(Context ctx, int dp) {
            return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
        }
    }
}
