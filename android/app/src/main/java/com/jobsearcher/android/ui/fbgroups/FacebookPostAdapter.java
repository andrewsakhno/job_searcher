package com.jobsearcher.android.ui.fbgroups;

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
 * Read-only pill list of Facebook group posts, one row shape only — pill-styled header (group +
 * author + a translate icon) plus body text, same visual language as {@code VacancyAdapter}/{@code
 * LinkedinNotificationAdapter}'s read-only pill rows. The card itself isn't clickable; a dedicated
 * "Go to Facebook" link at the bottom opens {@link FacebookPostEntity#postUrl} in the browser, and
 * the translate pill runs an on-device ML Kit translation and swaps the body text in place — no app
 * switch.
 */
public class FacebookPostAdapter extends RecyclerView.Adapter<FacebookPostAdapter.ViewHolder> {

    private static final int GROUP_BG = Color.parseColor("#6C757D");
    private static final int AUTHOR_BG = Color.parseColor("#F0F0F0");
    private static final int AUTHOR_TEXT = Color.parseColor("#212529");
    private static final int TRANSLATE_BG = Color.parseColor("#4285F4");
    private static final int TRANSLATE_ACTIVE_BG = Color.parseColor("#34A853");

    private final FacebookPostTranslationDao translationDao;
    private final Executor executor;
    private List<FacebookPostEntity> items = new ArrayList<>();

    public FacebookPostAdapter(FacebookPostTranslationDao translationDao, Executor executor) {
        this.translationDao = translationDao;
        this.executor = executor;
    }

    public void setItems(List<FacebookPostEntity> items) {
        this.items = items != null ? items : new ArrayList<>();
        notifyDataSetChanged();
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
        final TextView tvText, tvTime, tvLink;
        boolean translated;

        ViewHolder(View itemView) {
            super(itemView);
            flHeader = itemView.findViewById(R.id.fl_post_header);
            tvText   = itemView.findViewById(R.id.tv_post_text);
            tvTime   = itemView.findViewById(R.id.tv_post_time);
            tvLink   = itemView.findViewById(R.id.tv_post_link);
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

            translated = false;
            if (post.text != null && !post.text.isEmpty()) {
                flHeader.addView(makeTranslatePill(ctx, post.id, post.text));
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
            executor.execute(() -> {
                FacebookPostTranslationEntity cached = translationDao.find(postId);
                boolean hit = cached != null && target.equals(cached.targetLang);
                iv.post(() -> {
                    if (hit) {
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
                        iv.setEnabled(true);
                        Toast.makeText(ctx, R.string.fbgroups_translate_failed, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (targetTag.equals(sourceTag)) {
                        iv.setEnabled(true);
                        Toast.makeText(ctx, R.string.fbgroups_translate_same_language, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    runTranslation(ctx, iv, postId, originalText, sourceTag, targetTag);
                })
                .addOnFailureListener(e -> {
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
                        iv.setEnabled(true);
                        tvText.setText(translatedText);
                        translated = true;
                        setPillActive(iv, true);
                        translator.close();
                        saveTranslation(postId, translatedText, targetTag);
                    })
                    .addOnFailureListener(e -> {
                        iv.setEnabled(true);
                        Toast.makeText(ctx, R.string.fbgroups_translate_failed, Toast.LENGTH_SHORT).show();
                        translator.close();
                    }))
                .addOnFailureListener(e -> {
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
                translationDao.upsert(e);
            });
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
