package com.jobsearcher.android.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;

import java.util.Random;

/**
 * One-shot overlay that renders a captured view's bitmap breaking into a grid of shards and
 * falling away — used by list screens (e.g. VacanciesFragment's swiped vacancy cards,
 * FacebookPostsFragment's deleted/hidden post pills) to sell a row leaving the list. Shared here
 * (rather than duplicated per screen) same as {@link BackgroundPriorityExecutors}'s factory.
 */
public class CardShatterView extends View {

    private static final int COLS = 6;
    private static final int ROWS = 5;
    public static final long DURATION_MS = 700;

    private final Bitmap bitmap;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Shard[] shards;
    private float progress = 0f;

    private static final class Shard {
        Rect src;
        RectF dst;
        float left, top, width, height;
        float vx, vy, rotSpeed;
    }

    public CardShatterView(Context context, Bitmap bitmap) {
        super(context);
        this.bitmap = bitmap;
        this.shards = buildShards(bitmap.getWidth(), bitmap.getHeight());
    }

    private static Shard[] buildShards(int w, int h) {
        Random rnd = new Random();
        Shard[] out = new Shard[COLS * ROWS];
        float shardW = w / (float) COLS;
        float shardH = h / (float) ROWS;
        int i = 0;
        for (int row = 0; row < ROWS; row++) {
            for (int col = 0; col < COLS; col++) {
                Shard s = new Shard();
                s.left = col * shardW;
                s.top = row * shardH;
                s.width = shardW;
                s.height = shardH;
                s.src = new Rect((int) s.left, (int) s.top, (int) (s.left + shardW), (int) (s.top + shardH));
                s.dst = new RectF(0, 0, shardW, shardH);
                // Outward burst scaled by horizontal distance from the card's center, plus jitter.
                float centerBias = (s.left + shardW / 2f) / w - 0.5f;
                s.vx = centerBias * (120 + rnd.nextFloat() * 100) + (rnd.nextFloat() - 0.5f) * 40;
                s.vy = 90 + rnd.nextFloat() * 140;
                s.rotSpeed = (rnd.nextFloat() - 0.5f) * 540;
                out[i++] = s;
            }
        }
        return out;
    }

    public void start(Runnable onEnd) {
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(DURATION_MS);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a -> {
            progress = (float) a.getAnimatedValue();
            invalidate();
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (onEnd != null) onEnd.run();
            }
        });
        animator.start();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float t = progress;
        float fall = t * t; // gravity-style acceleration on the vertical axis only
        float alpha = t < 0.35f ? 1f : Math.max(0f, 1f - (t - 0.35f) / 0.65f);
        paint.setAlpha((int) (alpha * 255));
        for (Shard s : shards) {
            canvas.save();
            canvas.translate(s.left + s.vx * t, s.top + s.vy * fall);
            canvas.rotate(s.rotSpeed * t, s.width / 2f, s.height / 2f);
            canvas.drawBitmap(bitmap, s.src, s.dst, paint);
            canvas.restore();
        }
    }

    /**
     * Captures itemView's current on-screen appearance, spawns a one-shot shatter overlay over its
     * position inside {@code overlay}, and removes it once the animation ends. A postDelayed
     * fallback (duration + 300ms) guarantees cleanup even if the end callback is ever dropped —
     * e.g. on rapid successive removals spawning dozens of concurrent animators.
     */
    public static void spawnOver(Context ctx, FrameLayout overlay, View itemView) {
        int w = itemView.getWidth();
        int h = itemView.getHeight();
        if (w <= 0 || h <= 0) return;
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        itemView.draw(new Canvas(bitmap));
        CardShatterView shatter = new CardShatterView(ctx, bitmap);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.leftMargin = itemView.getLeft();
        lp.topMargin = itemView.getTop();
        shatter.setLayoutParams(lp);
        overlay.addView(shatter);
        Runnable remove = () -> {
            if (shatter.getParent() == overlay) overlay.removeView(shatter);
        };
        shatter.start(remove);
        overlay.postDelayed(remove, DURATION_MS + 300);
    }
}
