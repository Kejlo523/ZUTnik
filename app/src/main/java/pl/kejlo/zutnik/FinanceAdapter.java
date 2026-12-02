package pl.kejlo.zutnik;

import android.graphics.Typeface;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class FinanceAdapter extends RecyclerView.Adapter<FinanceAdapter.ViewHolder> {

    public interface Listener {
        void onCopyAccount(FinanceRecord record);
        void onCopyDetails(FinanceRecord record);
        void onOpenPaymentQr();
    }

    private final Listener listener;
    private final List<FinanceRecord> items = new ArrayList<>();

    public FinanceAdapter(Listener listener) {
        this.listener = listener;
    }

    public void submitList(List<FinanceRecord> records) {
        List<FinanceRecord> updatedItems = records != null
                ? new ArrayList<>(records)
                : new ArrayList<>();
        DiffUtil.DiffResult diffResult = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override
            public int getOldListSize() {
                return items.size();
            }

            @Override
            public int getNewListSize() {
                return updatedItems.size();
            }

            @Override
            public boolean areItemsTheSame(int oldItemPosition, int newItemPosition) {
                return sameItem(items.get(oldItemPosition), updatedItems.get(newItemPosition));
            }

            @Override
            public boolean areContentsTheSame(int oldItemPosition, int newItemPosition) {
                return sameContent(items.get(oldItemPosition), updatedItems.get(newItemPosition));
            }
        });

        items.clear();
        items.addAll(updatedItems);
        diffResult.dispatchUpdatesTo(this);
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_finance_record, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        FinanceRecord item = items.get(position);
        FinanceRecord.Status status = item.getStatus();
        holder.titleView.setText(item.getSafeTitle());
        bindStatusChip(holder, item);
        holder.amountLabelView.setText(!item.isPayment ? R.string.finance_label_paid
                : status == FinanceRecord.Status.OVERPAID ? R.string.finance_summary_overpaid
                : R.string.finance_label_outstanding);
        bindTextRow(holder.amountCard, holder.amountValueView, item.getDisplayAmount());
        bindTextRow(holder.balanceCard, holder.balanceValueView,
                !item.isPayment && item.balanceValue > 0 ? item.formatMoney(item.balanceText) : null);
        bindTextRow(holder.dueDateRow, holder.dueDateValueView, item.dueDateText);
        bindTextRow(holder.paidDateRow, holder.paidDateValueView, item.paidDateText);
        updateMetaVisibility(holder);

        bindTextRow(holder.accountContainer, holder.accountValueView, item.getFormattedAccount());
        holder.accountContainer.setOnClickListener(v -> listener.onCopyAccount(item));
        holder.copyDetailsButton.setOnClickListener(v -> listener.onCopyDetails(item));
        boolean showQr = item.isPayment && status == FinanceRecord.Status.DUE
                && ZutnikSession.getInstance(holder.itemView.getContext()).isUsosLogin();
        holder.paymentQrButton.setVisibility(showQr ? View.VISIBLE : View.GONE);
        holder.paymentQrButton.setOnClickListener(v -> listener.onOpenPaymentQr());
    }

    private void bindStatusChip(@NonNull ViewHolder holder, FinanceRecord item) {
        int backgroundRes;
        int textRes;
        int textColorAttr;

        switch (item.getStatus()) {
            case DUE:
                backgroundRes = R.drawable.bg_finance_due;
                textRes = R.string.finance_status_due;
                textColorAttr = R.attr.mzDanger;
                break;
            case PAID:
                backgroundRes = R.drawable.bg_finance_paid;
                textRes = R.string.finance_status_paid;
                textColorAttr = R.attr.mzSuccess;
                break;
            case OVERPAID:
                backgroundRes = R.drawable.bg_finance_overpaid;
                textRes = R.string.finance_status_overpaid;
                textColorAttr = R.attr.mzAccent;
                break;
            default:
                backgroundRes = R.drawable.bg_grade_type_chip;
                textRes = R.string.finance_status_unknown;
                textColorAttr = R.attr.mzPrimary;
                break;
        }

        holder.statusChipView.setText(textRes);
        holder.statusChipView.setBackgroundResource(backgroundRes);
        holder.statusChipView.setTextColor(
                ThemeManager.resolveColor(holder.itemView.getContext(), textColorAttr));
        holder.statusChipView.setTypeface(holder.statusChipView.getTypeface(), Typeface.BOLD);
    }

    private void bindTextRow(@NonNull View row, @NonNull android.widget.TextView valueView, String value) {
        if (value == null || value.trim().isEmpty()) {
            row.setVisibility(View.GONE);
            valueView.setText("");
            return;
        }
        row.setVisibility(View.VISIBLE);
        valueView.setText(value.trim());
    }

    private void updateMetaVisibility(@NonNull ViewHolder holder) {
        boolean hasMeta = holder.dueDateRow.getVisibility() == View.VISIBLE
                || holder.paidDateRow.getVisibility() == View.VISIBLE;
        holder.metaContainer.setVisibility(hasMeta ? View.VISIBLE : View.GONE);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    private boolean sameItem(FinanceRecord oldItem, FinanceRecord newItem) {
        if (oldItem == null || newItem == null) {
            return oldItem == newItem;
        }
        return Objects.equals(oldItem.getStableKey(), newItem.getStableKey());
    }

    private boolean sameContent(FinanceRecord oldItem, FinanceRecord newItem) {
        if (oldItem == null || newItem == null) {
            return oldItem == newItem;
        }
        return Objects.equals(oldItem.recordId, newItem.recordId)
                && Objects.equals(oldItem.title, newItem.title)
                && Objects.equals(oldItem.amountText, newItem.amountText)
                && Objects.equals(oldItem.chargeText, newItem.chargeText)
                && Objects.equals(oldItem.paidText, newItem.paidText)
                && Objects.equals(oldItem.dueDateText, newItem.dueDateText)
                && Objects.equals(oldItem.paidDateText, newItem.paidDateText)
                && Objects.equals(oldItem.balanceText, newItem.balanceText)
                && Objects.equals(oldItem.accountText, newItem.accountText)
                && Objects.equals(oldItem.currency, newItem.currency)
                && oldItem.isPayment == newItem.isPayment
                && oldItem.getStatus() == newItem.getStatus()
                && Double.compare(oldItem.amountValue, newItem.amountValue) == 0
                && Double.compare(oldItem.paidValue, newItem.paidValue) == 0
                && Double.compare(oldItem.balanceValue, newItem.balanceValue) == 0;
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        final android.widget.TextView titleView;
        final android.widget.TextView statusChipView;
        final View amountCard;
        final android.widget.TextView amountValueView;
        final android.widget.TextView amountLabelView;
        final View balanceCard;
        final android.widget.TextView balanceValueView;
        final View metaContainer;
        final View dueDateRow;
        final android.widget.TextView dueDateValueView;
        final View paidDateRow;
        final android.widget.TextView paidDateValueView;
        final View accountContainer;
        final android.widget.TextView accountValueView;
        final MaterialButton paymentQrButton;
        final MaterialButton copyDetailsButton;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            titleView = itemView.findViewById(R.id.financeTitle);
            statusChipView = itemView.findViewById(R.id.financeStatusChip);
            amountCard = itemView.findViewById(R.id.financeAmountCard);
            amountValueView = itemView.findViewById(R.id.financeAmountValue);
            amountLabelView = itemView.findViewById(R.id.financeAmountLabel);
            balanceCard = itemView.findViewById(R.id.financeBalanceCard);
            balanceValueView = itemView.findViewById(R.id.financeBalanceValue);
            metaContainer = itemView.findViewById(R.id.financeMetaContainer);
            dueDateRow = itemView.findViewById(R.id.financeDueDateRow);
            dueDateValueView = itemView.findViewById(R.id.financeDueDateValue);
            paidDateRow = itemView.findViewById(R.id.financePaidDateRow);
            paidDateValueView = itemView.findViewById(R.id.financePaidDateValue);
            accountContainer = itemView.findViewById(R.id.financeAccountContainer);
            accountValueView = itemView.findViewById(R.id.financeAccountValue);
            paymentQrButton = itemView.findViewById(R.id.btnFinancePaymentQr);
            copyDetailsButton = itemView.findViewById(R.id.btnFinanceCopyDetails);
        }
    }
}
