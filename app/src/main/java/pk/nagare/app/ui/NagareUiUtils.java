package pk.nagare.app.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.text.InputType;
import android.text.method.DigitsKeyListener;
import android.view.View;
import android.view.inputmethod.InputMethodManager;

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
import java.time.LocalDate;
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
    public static final DateTimeFormatter SHORT_DATE_FMT =
            DateTimeFormatter.ofPattern("dd MMM", Locale.US);
    public static final DateTimeFormatter FULL_DATE_FMT =
            DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.US);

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
    public static String formatRelativeDayTime(long epochMs) {
        LocalDate d = KarachiCalendar.INSTANCE.localDate(epochMs);
        LocalDate today = LocalDate.now(KarachiCalendar.INSTANCE.getZONE());
        String time = formatTime(epochMs);
        if (d.equals(today)) {
            return "Today · " + time;
        }
        if (d.equals(today.minusDays(1))) {
            return "Yesterday · " + time;
        }
        return SHORT_DATE_FMT.format(d) + " · " + time;
    }

    @NonNull
    public static String formatEpochDay(long epochDay) {
        LocalDate d = LocalDate.ofEpochDay(epochDay);
        LocalDate today = LocalDate.now(KarachiCalendar.INSTANCE.getZONE());
        if (d.getYear() == today.getYear()) {
            return SHORT_DATE_FMT.format(d);
        }
        return FULL_DATE_FMT.format(d);
    }

    /**
     * Allows typing and pasting formatted decimals like "14,850.50", ".47", or "-500.25"
     * while still presenting the system numeric decimal keypad.
     */
    @NonNull
    public static DigitsKeyListener createDecimalKeyListener(boolean allowNegative) {
        final String accepted = allowNegative ? "0123456789.,-" : "0123456789.,";
        final int inputType = InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_FLAG_DECIMAL
                | (allowNegative ? InputType.TYPE_NUMBER_FLAG_SIGNED : 0);
        return new DigitsKeyListener() {
            @Override
            protected char[] getAcceptedChars() {
                return accepted.toCharArray();
            }

            @Override
            public int getInputType() {
                return inputType;
            }
        };
    }

    public static void showKeyboard(@NonNull View view) {
        view.requestFocus();
        view.post(() -> {
            InputMethodManager imm = (InputMethodManager) view.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT);
            }
        });
    }

    @NonNull
    private static String nonBlank(@Nullable String value, @NonNull String fallback) {
        return (value != null && !value.trim().isEmpty()) ? value.trim() : fallback;
    }

    @NonNull
    public static String accountDisplayName(@Nullable String accountId, @Nullable String accountName) {
        if (accountName != null && !accountName.trim().isEmpty()) {
            return accountName.trim();
        }
        return accountId == null ? "Paid directly" : "Account";
    }

    @NonNull
    public static String accountDisplayName(@Nullable String accountName) {
        return (accountName != null && !accountName.trim().isEmpty()) ? accountName.trim() : "Paid directly";
    }

    @NonNull
    public static String titleFor(@NonNull TransactionSummaryRow row) {
        String note = nonBlank(row.getNote(), "");
        if (!note.isEmpty()) {
            return note;
        }
        String merchant = nonBlank(row.getMerchant(), "");
        if (!merchant.isEmpty()) {
            return merchant;
        }
        String entryKind = row.getEntryKind();
        String acct = accountDisplayName(row.getAccountId(), row.getAccountName());
        if ("OPENING".equals(entryKind)) {
            return "Starting balance · " + acct;
        }
        if ("ADJUSTMENT".equals(entryKind)) {
            return "Balance fix · " + acct;
        }
        String type = row.getType();
        String person = nonBlank(row.getPersonName(), "Someone");
        String bill = nonBlank(row.getBillName(), "Bill");
        if (TransactionType.TRANSFER.name().equals(type)) {
            String counter = nonBlank(row.getCounterAccountName(), "Another account");
            return acct + " → " + counter;
        }
        if (TransactionType.IOU_GIVEN.name().equals(type)) {
            return "Lent to " + person;
        }
        if (TransactionType.IOU_RECEIVED.name().equals(type)) {
            return row.getAccountId() == null ? (person + " paid for you") : ("Borrowed from " + person);
        }
        if (TransactionType.IOU_SETTLEMENT.name().equals(type)) {
            return "Payment with " + person;
        }
        if (TransactionType.BILL_PAYMENT.name().equals(type) || TransactionType.BILL_EXPENSE.name().equals(type)) {
            return bill;
        }
        if (TransactionType.BILL_ADVANCE.name().equals(type)) {
            return person + " · " + bill;
        }
        String cat = nonBlank(row.getCategoryName(), "");
        if (!cat.isEmpty()) {
            return cat;
        }
        return acct;
    }

    @NonNull
    public static String subtitleFor(@NonNull TransactionSummaryRow row, @NonNull String title) {
        return subtitleFor(row, title, new UserPreferences(), false);
    }

    @NonNull
    public static String subtitleFor(
            @NonNull TransactionSummaryRow row,
            @NonNull String title,
            @NonNull UserPreferences prefs,
            boolean privacyMasked
    ) {
        StringBuilder sb = new StringBuilder();
        String type = row.getType();
        String entryKind = row.getEntryKind();
        boolean hasAccount = row.getAccountId() != null;
        String acct = accountDisplayName(row.getAccountId(), row.getAccountName());
        String person = nonBlank(row.getPersonName(), "Someone");
        String bill = nonBlank(row.getBillName(), "");

        if ("OPENING".equals(entryKind)) {
            sb.append("Starting balance");
        } else if ("ADJUSTMENT".equals(entryKind)) {
            sb.append("Balance fix");
        } else if (TransactionType.TRANSFER.name().equals(type)) {
            String counter = nonBlank(row.getCounterAccountName(), "Another account");
            String route = acct + " → " + counter;
            if (!route.equalsIgnoreCase(title)) sb.append(route);
            else sb.append("Transfer");
        } else if (TransactionType.IOU_GIVEN.name().equals(type)) {
            String tag = "Lent to " + person;
            if (!tag.equalsIgnoreCase(title)) sb.append(tag);
            if (hasAccount) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(acct);
            }
        } else if (TransactionType.IOU_RECEIVED.name().equals(type)) {
            String tag = !hasAccount ? (person + " paid for you") : ("Borrowed from " + person);
            if (!tag.equalsIgnoreCase(title)) sb.append(tag);
            String cat = nonBlank(row.getCategoryName(), "");
            if (!cat.isEmpty()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(cat);
            } else if (hasAccount) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(acct);
            }
        } else if (TransactionType.IOU_SETTLEMENT.name().equals(type)) {
            String tag = "Payment · " + person;
            if (!tag.equalsIgnoreCase(title)) sb.append(tag);
            if (hasAccount) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(acct);
            } else {
                String cat = nonBlank(row.getCategoryName(), "");
                if (sb.length() > 0) sb.append(" · ");
                sb.append(cat.isEmpty() ? "Balanced out" : cat);
            }
        } else if (TransactionType.BILL_PAYMENT.name().equals(type)) {
            sb.append("Bill");
            if (!bill.isEmpty() && !bill.equalsIgnoreCase(title)) {
                sb.append(" · ").append(bill);
            }
            if (hasAccount) sb.append(" · ").append(acct);
        } else if (TransactionType.BILL_EXPENSE.name().equals(type)) {
            sb.append("Your bill share");
            if (!bill.isEmpty() && !bill.equalsIgnoreCase(title)) {
                sb.append(" · ").append(bill);
            }
        } else if (TransactionType.BILL_ADVANCE.name().equals(type)) {
            sb.append("Bill money");
            if (!title.toLowerCase(Locale.US).contains(person.toLowerCase(Locale.US))) {
                sb.append(" · ").append(person);
            }
            if (hasAccount) sb.append(" · ").append(acct);
        } else {
            String cat = nonBlank(row.getCategoryName(), "");
            if (!cat.isEmpty() && !cat.equalsIgnoreCase(title)) {
                sb.append(cat);
            }
            String merch = nonBlank(row.getMerchant(), "");
            if (!merch.isEmpty() && !merch.equalsIgnoreCase(title)) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(merch);
            }
            if (hasAccount && !acct.equalsIgnoreCase(title)) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(acct);
            }
        }

        if (row.getNeedsNote()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("Add a note");
        }
        if (row.getFeePaisa() > 0L) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("Fee ");
            sb.append(formatMoney(row.getFeePaisa(), prefs, privacyMasked, false, false));
        }
        return sb.length() == 0 ? acct : sb.toString();
    }

    public static long displayAmountPaisa(@NonNull TransactionSummaryRow row) {
        String type = row.getType();
        if (TransactionType.OUTFLOW.name().equals(type) || TransactionType.BILL_PAYMENT.name().equals(type)) {
            return -(row.getAmountPaisa() + row.getFeePaisa());
        }
        if (TransactionType.BILL_EXPENSE.name().equals(type)) {
            return -(row.getAmountPaisa() + row.getFeePaisa());
        }
        if (TransactionType.INFLOW.name().equals(type)) {
            return row.getAmountPaisa();
        }
        if (TransactionType.TRANSFER.name().equals(type)) {
            return row.getAmountPaisa();
        }
        if (TransactionType.BILL_ADVANCE.name().equals(type)) {
            if (row.getAccountId() != null && row.getAccountSignedDeltaPaisa() != 0L) {
                return row.getAccountSignedDeltaPaisa();
            }
            return row.getAmountPaisa();
        }
        if (row.getAccountId() == null) {
            if (TransactionType.IOU_RECEIVED.name().equals(type) || TransactionType.IOU_GIVEN.name().equals(type)) {
                return -row.getAmountPaisa();
            }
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
        if (TransactionType.OUTFLOW.name().equals(type)
                || TransactionType.BILL_PAYMENT.name().equals(type)
                || TransactionType.BILL_EXPENSE.name().equals(type)) {
            return ContextCompat.getColor(ctx, R.color.nagare_outflow);
        }
        if (TransactionType.TRANSFER.name().equals(type)) {
            return ContextCompat.getColor(ctx, R.color.nagare_transfer);
        }
        if (TransactionType.BILL_ADVANCE.name().equals(type)) {
            return displayAmountPaisa(row) >= 0L
                    ? ContextCompat.getColor(ctx, R.color.nagare_inflow)
                    : ContextCompat.getColor(ctx, R.color.nagare_outflow);
        }
        if (row.getAccountId() == null) {
            if (TransactionType.IOU_SETTLEMENT.name().equals(type) || type == null) {
                return ContextCompat.getColor(ctx, R.color.nagare_transfer);
            }
            return ContextCompat.getColor(ctx, R.color.nagare_outflow);
        }
        if (row.getAccountSignedDeltaPaisa() >= 0L) {
            return ContextCompat.getColor(ctx, R.color.nagare_inflow);
        }
        return ContextCompat.getColor(ctx, R.color.nagare_outflow);
    }

    @NonNull
    public static String accountKindLabel(@NonNull String kind) {
        return accountKindLabel(kind, null);
    }

    @NonNull
    public static String accountKindLabel(@NonNull String kind, @Nullable String providerLabel) {
        if (providerLabel != null && !providerLabel.trim().isEmpty()) {
            return providerLabel.trim();
        }
        switch (kind) {
            case "CASH": return "Cash";
            case "JAZZCASH": return "JazzCash";
            case "EASYPAISA": return "Easypaisa";
            case "MOBILE_WALLET": return "Mobile Wallet";
            case "BANK": return "Bank";
            case "CARD": return "Card";
            case "SAVINGS": return "Savings";
            case "OTHER": return "Other";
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

    @NonNull
    public static Snackbar buildSnackbar(
            @NonNull View container,
            @NonNull String message,
            @Nullable View anchorView,
            @Nullable String actionLabel,
            @Nullable Runnable onAction
    ) {
        int duration = (actionLabel != null && onAction != null)
                ? Snackbar.LENGTH_LONG
                : Snackbar.LENGTH_SHORT;
        Snackbar sb = Snackbar.make(container, message, duration);
        if (actionLabel != null && onAction != null) {
            sb.setAction(actionLabel, v -> onAction.run());
        }
        if (anchorView != null) {
            sb.setAnchorView(anchorView);
            sb.setGestureInsetBottomIgnored(true);
        }
        styleSnackbar(container.getContext(), sb);
        return sb;
    }

    public static void showSnackbar(@NonNull View container, @NonNull String message) {
        showSnackbar(container, message, null);
    }

    public static void showSnackbar(@NonNull View container, @NonNull String message, @Nullable View anchorView) {
        buildSnackbar(container, message, anchorView, null, null).show();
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
        buildSnackbar(container, message, anchorView, "UNDO", onUndo).show();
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
