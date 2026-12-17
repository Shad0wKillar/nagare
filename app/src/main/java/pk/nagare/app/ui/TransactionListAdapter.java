package pk.nagare.app.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import java.util.Locale;
import java.util.Objects;

import pk.nagare.app.R;
import pk.nagare.app.data.UserPreferences;
import pk.nagare.core.database.dao.TransactionSummaryRow;
import pk.nagare.core.model.TransactionType;

/**
 * High-speed native RecyclerView adapter supporting both grouped Day Headers and Transaction Rows
 * with exact tabular numerals and optional per-account running balances.
 */
public final class TransactionListAdapter extends ListAdapter<TransactionListAdapter.Item, RecyclerView.ViewHolder> {

    public static final int VIEW_TYPE_HEADER = 0;
    public static final int VIEW_TYPE_TXN = 1;

    public interface OnTransactionClickListener {
        void onTransactionClick(@NonNull TransactionSummaryRow row);
    }

    public abstract static class Item {
        public abstract int getViewType();
        @NonNull public abstract String getStableId();
    }

    public static final class DayHeaderItem extends Item {
        public final String key;
        public final String label;
        public final long netPaisa;

        public DayHeaderItem(@NonNull String key, @NonNull String label, long netPaisa) {
            this.key = key;
            this.label = label;
            this.netPaisa = netPaisa;
        }

        @Override public int getViewType() { return VIEW_TYPE_HEADER; }
        @NonNull @Override public String getStableId() { return "hdr_" + key; }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof DayHeaderItem)) return false;
            DayHeaderItem other = (DayHeaderItem) o;
            return netPaisa == other.netPaisa && key.equals(other.key) && label.equals(other.label);
        }

        @Override
        public int hashCode() { return Objects.hash(key, label, netPaisa); }
    }

    public static final class TransactionItem extends Item {
        @NonNull public final TransactionSummaryRow row;
        @Nullable public final Long runningBalancePaisa;

        public TransactionItem(@NonNull TransactionSummaryRow row, @Nullable Long runningBalancePaisa) {
            this.row = row;
            this.runningBalancePaisa = runningBalancePaisa;
        }

        @Override public int getViewType() { return VIEW_TYPE_TXN; }
        @NonNull @Override public String getStableId() { return "txn_" + row.getId(); }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof TransactionItem)) return false;
            TransactionItem other = (TransactionItem) o;
            return row.equals(other.row) && Objects.equals(runningBalancePaisa, other.runningBalancePaisa);
        }

        @Override
        public int hashCode() { return Objects.hash(row, runningBalancePaisa); }
    }

    private static final DiffUtil.ItemCallback<Item> DIFF = new DiffUtil.ItemCallback<Item>() {
        @Override
        public boolean areItemsTheSame(@NonNull Item oldItem, @NonNull Item newItem) {
            return oldItem.getStableId().equals(newItem.getStableId());
        }

        @Override
        public boolean areContentsTheSame(@NonNull Item oldItem, @NonNull Item newItem) {
            return oldItem.equals(newItem);
        }
    };

    private final OnTransactionClickListener clickListener;
    @NonNull private UserPreferences prefs = new UserPreferences();
    private boolean privacyMasked = false;
    private boolean showDateInTime = false;

    public TransactionListAdapter(@NonNull OnTransactionClickListener clickListener) {
        super(DIFF);
        this.clickListener = clickListener;
    }

    public void setShowDateInTime(boolean showDateInTime) {
        if (this.showDateInTime != showDateInTime) {
            this.showDateInTime = showDateInTime;
            notifyDataSetChanged();
        }
    }

    public void updateDisplayConfig(@NonNull UserPreferences prefs, boolean privacyMasked) {
        boolean changed = !this.prefs.equals(prefs) || this.privacyMasked != privacyMasked;
        this.prefs = prefs;
        this.privacyMasked = privacyMasked;
        if (changed) {
            notifyDataSetChanged();
        }
    }

    @Override
    public int getItemViewType(int position) {
        return getItem(position).getViewType();
    }

    @Nullable
    public TransactionSummaryRow getTransactionAt(int position) {
        if (position < 0 || position >= getItemCount()) return null;
        Item item = getItem(position);
        return item instanceof TransactionItem ? ((TransactionItem) item).row : null;
    }

    public int indexOfTransactionId(@NonNull String txnId) {
        for (int i = 0; i < getItemCount(); i++) {
            Item item = getItem(i);
            if (item instanceof TransactionItem && txnId.equals(((TransactionItem) item).row.getId())) {
                return i;
            }
        }
        return -1;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LayoutInflater inf = LayoutInflater.from(parent.getContext());
        if (viewType == VIEW_TYPE_HEADER) {
            return new HeaderVH(inf.inflate(R.layout.item_day_header, parent, false));
        }
        return new TxnVH(inf.inflate(R.layout.item_transaction_row, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        Item item = getItem(position);
        if (holder instanceof HeaderVH && item instanceof DayHeaderItem) {
            ((HeaderVH) holder).bind((DayHeaderItem) item, prefs, privacyMasked);
        } else if (holder instanceof TxnVH && item instanceof TransactionItem) {
            ((TxnVH) holder).bind((TransactionItem) item, prefs, privacyMasked, showDateInTime, clickListener);
        }
    }

    static final class HeaderVH extends RecyclerView.ViewHolder {
        private final TextView tvLabel;
        private final TextView tvNet;

        HeaderVH(@NonNull View itemView) {
            super(itemView);
            tvLabel = itemView.findViewById(R.id.tvDayLabel);
            tvNet = itemView.findViewById(R.id.tvDayNet);
        }

        void bind(@NonNull DayHeaderItem item, @NonNull UserPreferences prefs, boolean masked) {
            Context ctx = itemView.getContext();
            tvLabel.setText(item.label.toUpperCase(Locale.ROOT));
            tvNet.setText(NagareUiUtils.formatMoney(item.netPaisa, prefs, masked, true, true));
            int colorRes = item.netPaisa > 0L
                    ? R.color.nagare_inflow
                    : (item.netPaisa < 0L ? R.color.nagare_outflow : R.color.nagare_text_secondary);
            tvNet.setTextColor(ContextCompat.getColor(ctx, colorRes));
        }
    }

    static final class TxnVH extends RecyclerView.ViewHolder {
        private final View viewIndicator;
        private final TextView tvTitle;
        private final TextView tvMeta;
        private final TextView tvTime;
        private final TextView tvAmount;
        private final TextView tvRunning;

        TxnVH(@NonNull View itemView) {
            super(itemView);
            viewIndicator = itemView.findViewById(R.id.viewTxnIndicator);
            tvTitle = itemView.findViewById(R.id.tvTxnTitle);
            tvMeta = itemView.findViewById(R.id.tvTxnMeta);
            tvTime = itemView.findViewById(R.id.tvTxnTime);
            tvAmount = itemView.findViewById(R.id.tvTxnAmount);
            tvRunning = itemView.findViewById(R.id.tvTxnRunningBalance);
        }

        void bind(
                @NonNull TransactionItem item,
                @NonNull UserPreferences prefs,
                boolean masked,
                boolean showDateInTime,
                @NonNull OnTransactionClickListener listener
        ) {
            Context ctx = itemView.getContext();
            TransactionSummaryRow row = item.row;
            String title = NagareUiUtils.titleFor(row);
            tvTitle.setText(title);
            tvMeta.setText(NagareUiUtils.subtitleFor(row, title, prefs, masked));
            tvTime.setText(showDateInTime
                    ? NagareUiUtils.formatRelativeDayTime(row.getOccurredAtEpochMs())
                    : NagareUiUtils.formatTime(row.getOccurredAtEpochMs()));

            long displayPaisa = NagareUiUtils.displayAmountPaisa(row);
            boolean showPlus = TransactionType.INFLOW.name().equals(row.getType())
                    || (displayPaisa > 0L && !TransactionType.TRANSFER.name().equals(row.getType()));
            int color = NagareUiUtils.amountColor(ctx, row);
            viewIndicator.setBackgroundColor(color);
            tvAmount.setTextColor(color);
            tvAmount.setText(NagareUiUtils.formatMoney(displayPaisa, prefs, masked, false, showPlus));

            if (item.runningBalancePaisa != null) {
                tvRunning.setVisibility(View.VISIBLE);
                tvRunning.setText("Bal " + NagareUiUtils.formatMoney(item.runningBalancePaisa, prefs, masked, false, false));
            } else {
                tvRunning.setVisibility(View.GONE);
            }

            itemView.setOnClickListener(v -> listener.onTransactionClick(row));
        }
    }
}
