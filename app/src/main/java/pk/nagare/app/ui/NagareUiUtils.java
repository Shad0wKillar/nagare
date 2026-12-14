package pk.nagare.app.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.view.View;

import androidx.activity.EdgeToEdge;
import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.chip.Chip;
import com.google.android.material.snackbar.Snackbar;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import pk.nagare.app.R;
import pk.nagare.app.data.UserPreferences;
import pk.nagare.core.database.dao.TransactionSummaryRow;
import pk.nagare.core.model.KarachiCalendar;
import pk.nagare.core.model.MoneyFormatter;
import pk.nagare.core.model.TransactionType;

public final class NagareUiUtils {

    public static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("hh:mm a", Locale.US).withZone(KarachiCalendar.INSTANCE.getZONE());
    public static final DateTimeFormatter DAY_TIME_FMT =
            DateTimeFormatter.ofPattern("dd MMM · hh:mm a", Locale.US).withZone(KarachiCalendar.INSTANCE.getZONE());
    public static final DateTimeFormatter DAY_HEADER_FMT =
            DateTimeFormatter.ofPattern("EEE, dd MMM", Locale.US);

    private NagareUiUtils() {}

    @NonNull
    public static String formatMoney(
            long paisa,
            @NonNull UserPreferences prefs,
            boolean privacyMasked,
            boolean summaryDecimals,
            boolean showPlusForPositive
    ) {
        if (privacyMasked) {
            return "Rs.\u00A0•••••";
        }
        boolean showZeros = !summaryDecimals || prefs.getShowZeroDecimalsOnSummary();
        return MoneyFormatter.INSTANCE.format(
                paisa,
                showPlusForPositive,
                showZeros,
                prefs.getGroupingStyle(),
                "PKR"
        );
    }

    @NonNull
    public static String formatPlainDecimal(long paisa) {
        String sign = paisa < 0L ? "-" : "";
        long abs = Math.abs(paisa);
        long whole = abs / 100L;
        long minor = abs % 100L;
        if (minor == 0L) return sign + whole;
        return String.format(Locale.US, "%s%d.%02d", sign, whole, minor);
    }

    @NonNull
    public static String formatTime(long epochMs) {
        return TIME_FMT.format(Instant.ofEpochMilli(epochMs));
    }

    @NonNull
    public static String formatDayTime(long epochMs) {
        return DAY_TIME_FMT.format(Instant.ofEpochMilli(epochMs));
    }

    @NonNull
    public static String titleFor(@NonNull TransactionSummaryRow row) {
        if (row.getNote() != null && !row.getNote().trim().isEmpty()) {
            return row.getNote().trim();
        }
        if (row.getMerchant() != null && !row.getMerchant().trim().isEmpty()) {
            return row.getMerchant().trim();
        }
        String type = row.getType();
        if (TransactionType.TRANSFER.name().equals(type)) {
            String counter = row.getCounterAccountName() != null ? row.getCounterAccountName() : "Account";
            return row.getAccountName() + " → " + counter;
        }
        if (TransactionType.IOU_GIVEN.name().equals(type)) {
            return "Lent to " + (row.getPersonName() != null ? row.getPersonName() : "Person");
        }
        if (TransactionType.IOU_RECEIVED.name().equals(type)) {
            return "Borrowed from " + (row.getPersonName() != null ? row.getPersonName() : "Person");
        }
        if (TransactionType.IOU_SETTLEMENT.name().equals(type)) {
            return "Settled with " + (row.getPersonName() != null ? row.getPersonName() : "Person");
        }
        if (row.getCategoryName() != null && !row.getCategoryName().isEmpty()) {
            return row.getCategoryName();
        }
        return row.getAccountName();
    }

    @NonNull
    public static String subtitleFor(@NonNull TransactionSummaryRow row, @NonNull String title) {
        StringBuilder sb = new StringBuilder();
        String type = row.getType();
        if (row.getCategoryName() != null
                && !row.getCategoryName().isEmpty()
                && !row.getCategoryName().equalsIgnoreCase(title)) {
            sb.append(row.getCategoryName());
        }
        if (TransactionType.TRANSFER.name().equals(type)) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("Transfer");
        } else if (!row.getAccountName().equalsIgnoreCase(title)) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(row.getAccountName());
        }
        if (row.getNeedsNote()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("Needs note");
        }
        if (row.getFeePaisa() > 0L) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("Fee ");
            sb.append(MoneyFormatter.INSTANCE.format(row.getFeePaisa(), false, false, pk.nagare.core.model.NumberGroupingStyle.STANDARD, "PKR"));
        }
        return sb.length() == 0 ? row.getAccountName() : sb.toString();
    }

    public static long displayAmountPaisa(@NonNull TransactionSummaryRow row) {
        String type = row.getType();
        if (TransactionType.OUTFLOW.name().equals(type)) {
            return -(row.getAmountPaisa() + row.getFeePaisa());
        }
        if (TransactionType.INFLOW.name().equals(type)) {
            return row.getAmountPaisa();
        }
        if (TransactionType.TRANSFER.name().equals(type)) {
            return row.getAmountPaisa();
        }
        return row.getAccountSignedDeltaPaisa();
    }

    @ColorInt
    public static int amountColor(@NonNull Context ctx, @NonNull TransactionSummaryRow row) {
        String type = row.getType();
        if (TransactionType.INFLOW.name().equals(type)) {
            return ContextCompat.getColor(ctx, R.color.nagare_inflow);
        }
        if (TransactionType.OUTFLOW.name().equals(type)) {
            return ContextCompat.getColor(ctx, R.color.nagare_outflow);
        }
        if (TransactionType.TRANSFER.name().equals(type)) {
            return ContextCompat.getColor(ctx, R.color.nagare_transfer);
        }
        if (row.getAccountSignedDeltaPaisa() >= 0L) {
            return ContextCompat.getColor(ctx, R.color.nagare_inflow);
        }
        return ContextCompat.getColor(ctx, R.color.nagare_outflow);
    }

    @NonNull
    public static String accountKindLabel(@NonNull String kind) {
        switch (kind) {
            case "CASH": return "Cash";
            case "JAZZCASH": return "JazzCash";
            case "EASYPAISA": return "Easypaisa";
            case "BANK": return "Bank";
            case "CARD": return "Card";
            case "SAVINGS": return "Savings";
            default: return kind;
        }
    }

    public static boolean isDarkTheme(@NonNull Context ctx) {
        int mode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    @ColorInt
    public static int tokenColor(@Nullable String token, int fallbackIndex, boolean isDark) {
        int[] palette = isDark
                ? new int[]{0xFFFB7185, 0xFF34D399, 0xFF38BDF8, 0xFFFBBF24, 0xFFA78BFA, 0xFF818CF8, 0xFF2DD4BF, 0xFF94A3B8}
                : new int[]{0xFFE11D48, 0xFF059669, 0xFF0284C7, 0xFFD97706, 0xFF7C3AED, 0xFF4F46E5, 0xFF0D9488, 0xFF64748B};
        if (token != null) {
            switch (token.toLowerCase(Locale.US)) {
                case "coral": return palette[0];
                case "emerald": return palette[1];
                case "cyan": return palette[2];
                case "amber": return palette[3];
                case "violet": return palette[4];
                case "indigo": return palette[5];
                case "teal": return palette[6];
                case "slate": return palette[7];
            }
        }
        return palette[Math.abs(fallbackIndex) % palette.length];
    }

    @NonNull
    public static Chip createFilterChip(@NonNull Context ctx, @NonNull String label, boolean checked) {
        Chip chip = new Chip(ctx, null, com.google.android.material.R.attr.chipStyle);
        chip.setText(label);
        chip.setCheckable(true);
        chip.setChecked(checked);
        chip.setCheckedIconVisible(false);
        chip.setChipBackgroundColorResource(R.color.nagare_chip_bg);
        chip.setChipStrokeColorResource(R.color.nagare_chip_stroke);
        chip.setChipStrokeWidth(ctx.getResources().getDisplayMetrics().density);
        chip.setTextColor(ContextCompat.getColorStateList(ctx, R.color.nagare_chip_text));
        chip.setEnsureMinTouchTargetSize(true);
        return chip;
    }

    public static void configureSystemBars(@NonNull AppCompatActivity activity) {
        EdgeToEdge.enable(activity);
        boolean dark = isDarkTheme(activity);
        WindowInsetsControllerCompat ctrl = WindowCompat.getInsetsController(
                activity.getWindow(), activity.getWindow().getDecorView());
        ctrl.setAppearanceLightStatusBars(!dark);
        ctrl.setAppearanceLightNavigationBars(!dark);
    }

    public static void applyBottomSheetInsets(@NonNull View contentView, int baseBottomDp) {
        int baseBottomPx = dp(contentView.getContext(), baseBottomDp);
        ViewCompat.setOnApplyWindowInsetsListener(contentView, (v, windowInsets) -> {
            Insets bars = windowInsets.getInsets(
                    WindowInsetsCompat.Type.navigationBars() | WindowInsetsCompat.Type.ime());
            v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), baseBottomPx + bars.bottom);
            return windowInsets;
        });
        ViewCompat.requestApplyInsets(contentView);
    }

    public static void showSnackbar(@NonNull View container, @NonNull String message) {
        showSnackbar(container, message, null);
    }

    public static void showSnackbar(@NonNull View container, @NonNull String message, @Nullable View anchorView) {
        Snackbar sb = Snackbar.make(container, message, Snackbar.LENGTH_SHORT);
        if (anchorView != null) sb.setAnchorView(anchorView);
        styleSnackbar(container.getContext(), sb);
        sb.show();
    }

    public static void showUndoSnackbar(
            @NonNull View container,
            @NonNull String message,
            @NonNull Runnable onUndo
    ) {
        showUndoSnackbar(container, message, null, onUndo);
    }

    public static void showUndoSnackbar(
            @NonNull View container,
            @NonNull String message,
            @Nullable View anchorView,
            @NonNull Runnable onUndo
    ) {
        Snackbar sb = Snackbar.make(container, message, Snackbar.LENGTH_LONG)
                .setAction("UNDO", v -> onUndo.run());
        if (anchorView != null) sb.setAnchorView(anchorView);
        styleSnackbar(container.getContext(), sb);
        sb.show();
    }

    private static void styleSnackbar(@NonNull Context ctx, @NonNull Snackbar sb) {
        sb.setBackgroundTint(ContextCompat.getColor(ctx, R.color.nagare_snackbar_bg));
        sb.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_snackbar_text));
        sb.setActionTextColor(ContextCompat.getColor(ctx, R.color.nagare_primary));
    }

    public static int dp(@NonNull Context ctx, float dp) {
        return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
    }

    @ColorInt
    public static int withAlpha(@ColorInt int color, float alpha) {
        int a = Math.max(0, Math.min(255, Math.round(alpha * 255f)));
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color));
    }
}
