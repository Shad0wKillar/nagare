package pk.nagare.app.feature.insights;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import java.util.Collections;
import java.util.List;

import pk.nagare.app.R;
import pk.nagare.app.ui.NagareUiUtils;

/**
 * Hardware-accelerated native Android Canvas Donut chart with angle hit-testing,
 * inner-hole tap-to-reset, FontMetrics vertical centering, and strictly bounded readout.
 */
public final class CategoryDonutView extends View {

    public static final class Slice {
        public final String bucketKey;
        public final String label;
        @ColorInt public final int color;
        public final float startDeg;
        public final float sweepDeg;
        public final String amountLabel;
        public final String shareLabel;

        public Slice(
                @NonNull String bucketKey,
                @NonNull String label,
                @ColorInt int color,
                float startDeg,
                float sweepDeg,
                @NonNull String amountLabel,
                @NonNull String shareLabel
        ) {
            this.bucketKey = bucketKey;
            this.label = label;
            this.color = color;
            this.startDeg = startDeg;
            this.sweepDeg = sweepDeg;
            this.amountLabel = amountLabel;
            this.shareLabel = shareLabel;
        }
    }

    public interface OnSliceSelectedListener {
        void onSliceSelected(@Nullable String bucketKey);
    }

    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint titlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint amountPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint subPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcRect = new RectF();
    private final float density;
    private final int touchSlop;

    private List<Slice> slices = Collections.emptyList();
    @Nullable private String selectedKey = null;
    private String defaultCenterTitle = "Total Outflow";
    private String defaultCenterAmount = "Rs. 0";
    private float downX = 0f;
    private float downY = 0f;
    @Nullable private OnSliceSelectedListener listener;

    public CategoryDonutView(Context context) {
        this(context, null);
    }

    public CategoryDonutView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        density = context.getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();

        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeCap(Paint.Cap.BUTT);

        float sp11 = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, context.getResources().getDisplayMetrics());
        float sp15 = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 15f, context.getResources().getDisplayMetrics());

        titlePaint.setColor(ContextCompat.getColor(context, R.color.nagare_text_secondary));
        titlePaint.setTextSize(sp11);
        titlePaint.setTextAlign(Paint.Align.CENTER);

        amountPaint.setColor(ContextCompat.getColor(context, R.color.nagare_text_primary));
        amountPaint.setTextSize(sp15);
        amountPaint.setFakeBoldText(true);
        amountPaint.setFontFeatureSettings("tnum");
        amountPaint.setTextAlign(Paint.Align.CENTER);

        subPaint.setColor(ContextCompat.getColor(context, R.color.nagare_primary));
        subPaint.setTextSize(sp11);
        subPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void setOnSliceSelectedListener(@Nullable OnSliceSelectedListener listener) {
        this.listener = listener;
    }

    public void setData(
            @NonNull List<Slice> slices,
            @Nullable String selectedKey,
            @NonNull String defaultTitle,
            @NonNull String defaultAmount
    ) {
        this.slices = slices;
        this.selectedKey = selectedKey;
        this.defaultCenterTitle = defaultTitle;
        this.defaultCenterAmount = defaultAmount;
        invalidate();
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (slices.isEmpty()) return false;
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            downX = event.getX();
            downY = event.getY();
            return true;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            if (Math.hypot(event.getX() - downX, event.getY() - downY) > touchSlop) {
                return false;
            }
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float dx = event.getX() - cx;
            float dy = event.getY() - cy;
            float dist = (float) Math.hypot(dx, dy);
            float outerR = Math.min(cx, cy);
            float innerR = Math.max(outerR * 0.52f, outerR - 36f * density);
            if (dist < innerR) {
                if (selectedKey != null) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    performClick();
                    if (listener != null) listener.onSliceSelected(null);
                }
            } else if (dist <= outerR) {
                float rawDeg = (float) (Math.atan2(dy, dx) * 180.0 / Math.PI + 90.0);
                float deg = ((rawDeg % 360f) + 360f) % 360f;
                Slice hit = null;
                for (Slice s : slices) {
                    if (deg >= s.startDeg && deg < s.startDeg + s.sweepDeg) {
                        hit = s;
                        break;
                    }
                }
                if (hit == null) hit = slices.get(slices.size() - 1);
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                performClick();
                String next = hit.bucketKey.equals(selectedKey) ? null : hit.bucketKey;
                if (listener != null) listener.onSliceSelected(next);
            }
            return true;
        }
        return super.onTouchEvent(event);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        if (slices.isEmpty()) return;

        float baseStroke = 24f * density;
        float selStroke = 30f * density;
        float side = Math.min(getWidth(), getHeight());
        float cx = getWidth() * 0.5f;
        float cy = getHeight() * 0.5f;
        float halfSquare = side * 0.5f - (selStroke * 0.5f + 2f * density);
        arcRect.set(cx - halfSquare, cy - halfSquare, cx + halfSquare, cy + halfSquare);

        float minSweep = 360f;
        for (Slice s : slices) minSweep = Math.min(minSweep, s.sweepDeg);
        float gapDeg = slices.size() > 1 ? Math.min(2.5f, minSweep * 0.35f) : 0f;

        Slice selectedSlice = null;
        for (Slice s : slices) {
            boolean isSel = s.bucketKey.equals(selectedKey);
            if (isSel) selectedSlice = s;
            float alpha = (selectedKey != null && !isSel) ? 0.30f : 1f;
            arcPaint.setStrokeWidth(isSel ? selStroke : baseStroke);
            arcPaint.setColor(NagareUiUtils.withAlpha(s.color, alpha));
            float sweep = Math.max(1f, s.sweepDeg - gapDeg);
            canvas.drawArc(arcRect, s.startDeg - 90f + gapDeg * 0.5f, sweep, false, arcPaint);
        }

        // Vertically centered bounded readout via FontMetrics
        float maxTextW = Math.max(40f * density, side - selStroke * 2f - 28f * density);
        String centerTitle = selectedSlice != null ? selectedSlice.label : defaultCenterTitle;
        String centerAmt = selectedSlice != null ? selectedSlice.amountLabel : defaultCenterAmount;
        CharSequence ellipTitle = TextUtils.ellipsize(centerTitle, titlePaint, maxTextW, TextUtils.TruncateAt.END);
        CharSequence ellipAmt = TextUtils.ellipsize(centerAmt, amountPaint, maxTextW, TextUtils.TruncateAt.END);

        Paint.FontMetrics tm = titlePaint.getFontMetrics();
        Paint.FontMetrics am = amountPaint.getFontMetrics();
        Paint.FontMetrics sm = subPaint.getFontMetrics();
        float titleH = tm.descent - tm.ascent;
        float amtH = am.descent - am.ascent;
        float subH = sm.descent - sm.ascent;
        float gap = 3f * density;

        float totalH = selectedSlice != null ? (titleH + gap + amtH + gap + subH) : (titleH + gap + amtH);
        float topY = cy - totalH * 0.5f;

        float titleBase = topY - tm.ascent;
        float amtBase = topY + titleH + gap - am.ascent;
        canvas.drawText(ellipTitle, 0, ellipTitle.length(), cx, titleBase, titlePaint);
        canvas.drawText(ellipAmt, 0, ellipAmt.length(), cx, amtBase, amountPaint);
        if (selectedSlice != null) {
            float subBase = topY + titleH + gap + amtH + gap - sm.ascent;
            CharSequence ellipSub = TextUtils.ellipsize(selectedSlice.shareLabel, subPaint, maxTextW, TextUtils.TruncateAt.END);
            canvas.drawText(ellipSub, 0, ellipSub.length(), cx, subBase, subPaint);
        }
    }
}
