package pk.nagare.app.feature.insights;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import java.util.Collections;
import java.util.List;

import pk.nagare.app.R;
import pk.nagare.app.ui.NagareUiUtils;

/**
 * Hardware-accelerated native Android Canvas view for paired Inflow/Outflow bars
 * and sign-aware Net Trend cubic curve with zero-allocation onDraw and drag-scrub haptics.
 */
public final class CashflowChartView extends View {

    public static final class Bucket {
        public final String shortLabel;
        public final String detailLabel;
        public final long inflowPaisa;
        public final long outflowPaisa;

        public Bucket(@NonNull String shortLabel, @NonNull String detailLabel, long inflowPaisa, long outflowPaisa) {
            this.shortLabel = shortLabel;
            this.detailLabel = detailLabel;
            this.inflowPaisa = inflowPaisa;
            this.outflowPaisa = outflowPaisa;
        }

        public long netPaisa() { return inflowPaisa - outflowPaisa; }
        public boolean hasActivity() { return inflowPaisa != 0L || outflowPaisa != 0L; }
    }

    public interface OnScrubListener {
        void onScrubChanged(int index); // -1 = none
    }

    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint solidAxisPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cursorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path linePath = new Path();
    private final Path fillPath = new Path();
    private final RectF barRect = new RectF();

    private final int inflowColor;
    private final int outflowColor;
    private final int primaryColor;
    private final int labelColor;
    private final int mutedDotColor;
    private final float density;

    private List<Bucket> buckets = Collections.emptyList();
    private boolean netLineMode = false;
    private int scrubbedIndex = -1;
    private float downX = 0f;
    private float downY = 0f;
    private boolean dragging = false;
    @Nullable private OnScrubListener scrubListener;

    public CashflowChartView(Context context) {
        this(context, null);
    }

    public CashflowChartView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        density = context.getResources().getDisplayMetrics().density;
        inflowColor = ContextCompat.getColor(context, R.color.nagare_inflow);
        outflowColor = ContextCompat.getColor(context, R.color.nagare_outflow);
        primaryColor = ContextCompat.getColor(context, R.color.nagare_primary);
        labelColor = ContextCompat.getColor(context, R.color.nagare_text_secondary);
        mutedDotColor = ContextCompat.getColor(context, R.color.nagare_border);
        int borderColor = ContextCompat.getColor(context, R.color.nagare_border);

        gridPaint.setColor(borderColor);
        gridPaint.setStrokeWidth(1f * density);
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setPathEffect(new DashPathEffect(new float[]{6f * density, 6f * density}, 0f));

        solidAxisPaint.setColor(borderColor);
        solidAxisPaint.setStrokeWidth(1.2f * density);
        solidAxisPaint.setStyle(Paint.Style.STROKE);

        barPaint.setStyle(Paint.Style.FILL);

        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(2.6f * density);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);

        fillPaint.setStyle(Paint.Style.FILL);
        dotPaint.setStyle(Paint.Style.FILL);

        cursorPaint.setColor(NagareUiUtils.withAlpha(labelColor, 0.65f));
        cursorPaint.setStrokeWidth(1.5f * density);

        labelPaint.setTextSize(11f * density);
        labelPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void setOnScrubListener(@Nullable OnScrubListener listener) {
        this.scrubListener = listener;
    }

    public void setData(@NonNull List<Bucket> buckets, boolean netLineMode) {
        this.buckets = buckets;
        this.netLineMode = netLineMode;
        if (scrubbedIndex >= buckets.size()) {
            scrubbedIndex = -1;
        }
        invalidate();
    }

    public void clearSelection() {
        if (scrubbedIndex != -1) {
            scrubbedIndex = -1;
            if (scrubListener != null) scrubListener.onScrubChanged(-1);
            invalidate();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (buckets.isEmpty()) return false;
        int w = Math.max(1, getWidth());
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                downY = event.getY();
                dragging = false;
                return true;
            case MotionEvent.ACTION_MOVE:
                float dx = Math.abs(event.getX() - downX);
                float dy = Math.abs(event.getY() - downY);
                if (!dragging && dx > 8f * density && dx > dy) {
                    dragging = true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                if (dragging) {
                    int idx = Math.max(0, Math.min(buckets.size() - 1, (int) ((event.getX() / w) * buckets.size())));
                    if (idx != scrubbedIndex) {
                        scrubbedIndex = idx;
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        if (scrubListener != null) scrubListener.onScrubChanged(idx);
                        invalidate();
                    }
                    return true;
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (!dragging) {
                    int idx = Math.max(0, Math.min(buckets.size() - 1, (int) ((event.getX() / w) * buckets.size())));
                    scrubbedIndex = (scrubbedIndex == idx) ? -1 : idx;
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    if (scrubListener != null) scrubListener.onScrubChanged(scrubbedIndex);
                    invalidate();
                }
                getParent().requestDisallowInterceptTouchEvent(false);
                dragging = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                getParent().requestDisallowInterceptTouchEvent(false);
                dragging = false;
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        if (buckets.isEmpty()) return;

        float width = getWidth();
        float height = getHeight();
        float topPad = 10f * density;
        float labelH = 22f * density;
        float bottomPad = 10f * density + labelH;
        float plotH = Math.max(1f, height - topPad - bottomPad);
        float baselineY = topPad + plotH;
        float slotW = width / buckets.size();

        // Reference dashed hairlines
        canvas.drawLine(0f, topPad, width, topPad, gridPaint);
        canvas.drawLine(0f, topPad + plotH * 0.5f, width, topPad + plotH * 0.5f, gridPaint);
        canvas.drawLine(0f, baselineY, width, baselineY, solidAxisPaint);

        if (!netLineMode) {
            drawBars(canvas, topPad, plotH, baselineY, slotW);
        } else {
            drawNetLine(canvas, width, topPad, plotH, slotW);
        }

        // X-axis labels
        float labelY = height - 4f * density;
        for (int i = 0; i < buckets.size(); i++) {
            float cx = slotW * i + slotW * 0.5f;
            labelPaint.setColor(i == scrubbedIndex ? primaryColor : labelColor);
            canvas.drawText(buckets.get(i).shortLabel, cx, labelY, labelPaint);
        }
    }

    private void drawBars(Canvas canvas, float topPad, float plotH, float baselineY, float slotW) {
        long maxPaisa = 1L;
        for (Bucket b : buckets) {
            maxPaisa = Math.max(maxPaisa, Math.max(b.inflowPaisa, b.outflowPaisa));
        }

        float groupW = Math.min(slotW * 0.68f, 36f * density);
        float barGap = Math.max(2f * density, groupW * 0.14f);
        float barW = Math.max(3f * density, (groupW - barGap) * 0.5f);
        float cornerR = barW * 0.45f;

        for (int i = 0; i < buckets.size(); i++) {
            Bucket b = buckets.get(i);
            float cx = slotW * i + slotW * 0.5f;
            float alpha = (scrubbedIndex != -1 && scrubbedIndex != i) ? 0.30f : 1f;

            if (scrubbedIndex == i) {
                canvas.drawLine(cx, 0f, cx, baselineY, cursorPaint);
            }

            float inLeft = cx - groupW * 0.5f;
            float outLeft = inLeft + barW + barGap;

            if (b.inflowPaisa > 0L) {
                float h = Math.max(4f * density, ((float) b.inflowPaisa / maxPaisa) * plotH);
                barPaint.setColor(NagareUiUtils.withAlpha(inflowColor, alpha));
                barRect.set(inLeft, baselineY - h, inLeft + barW, baselineY);
                canvas.drawRoundRect(barRect, cornerR, cornerR, barPaint);
            }
            if (b.outflowPaisa > 0L) {
                float h = Math.max(4f * density, ((float) b.outflowPaisa / maxPaisa) * plotH);
                barPaint.setColor(NagareUiUtils.withAlpha(outflowColor, alpha));
                barRect.set(outLeft, baselineY - h, outLeft + barW, baselineY);
                canvas.drawRoundRect(barRect, cornerR, cornerR, barPaint);
            }
        }
    }

    private void drawNetLine(Canvas canvas, float width, float topPad, float plotH, float slotW) {
        long minVal = 0L;
        long maxVal = 0L;
        for (Bucket b : buckets) {
            long n = b.netPaisa();
            if (n < minVal) minVal = n;
            if (n > maxVal) maxVal = n;
        }
        float span = Math.max(1L, maxVal - minVal);
        float zeroY = topPad + plotH * (1f - ((0L - minVal) / span));

        canvas.drawLine(0f, zeroY, width, zeroY, cursorPaint);

        boolean allNegative = (maxVal == 0L && minVal < 0L);
        int curveColor = allNegative ? outflowColor : primaryColor;
        linePaint.setColor(curveColor);

        int n = buckets.size();
        float[] xs = new float[n];
        float[] ys = new float[n];
        for (int i = 0; i < n; i++) {
            xs[i] = slotW * i + slotW * 0.5f;
            ys[i] = topPad + plotH * (1f - ((buckets.get(i).netPaisa() - minVal) / span));
        }

        if (n >= 2) {
            linePath.reset();
            linePath.moveTo(xs[0], ys[0]);
            for (int i = 1; i < n; i++) {
                float midX = (xs[i - 1] + xs[i]) * 0.5f;
                linePath.cubicTo(midX, ys[i - 1], midX, ys[i], xs[i], ys[i]);
            }
            fillPath.reset();
            fillPath.addPath(linePath);
            fillPath.lineTo(xs[n - 1], zeroY);
            fillPath.lineTo(xs[0], zeroY);
            fillPath.close();

            if (allNegative) {
                fillPaint.setShader(new LinearGradient(
                        0f, zeroY, 0f, topPad + plotH,
                        NagareUiUtils.withAlpha(outflowColor, 0.03f),
                        NagareUiUtils.withAlpha(outflowColor, 0.28f),
                        Shader.TileMode.CLAMP
                ));
            } else {
                fillPaint.setShader(new LinearGradient(
                        0f, topPad, 0f, Math.max(topPad + 1f, zeroY),
                        NagareUiUtils.withAlpha(primaryColor, 0.28f),
                        NagareUiUtils.withAlpha(primaryColor, 0.02f),
                        Shader.TileMode.CLAMP
                ));
            }
            canvas.drawPath(fillPath, fillPaint);
            canvas.drawPath(linePath, linePaint);
        }

        for (int i = 0; i < n; i++) {
            Bucket b = buckets.get(i);
            boolean sel = (i == scrubbedIndex);
            if (sel) {
                canvas.drawLine(xs[i], 0f, xs[i], topPad + plotH, cursorPaint);
            }
            int dc = !b.hasActivity() ? mutedDotColor : (b.netPaisa() >= 0L ? inflowColor : outflowColor);
            dotPaint.setColor(dc);
            float r = sel ? 5.5f * density : (b.hasActivity() ? 3.5f * density : 2.2f * density);
            canvas.drawCircle(xs[i], ys[i], r, dotPaint);
        }
    }
}
