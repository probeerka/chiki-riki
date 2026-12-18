package eu.siacs.conversations.ui.adapter;

import android.view.LayoutInflater;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;
import eu.siacs.conversations.databinding.ItemScheduledMessageBinding;
import eu.siacs.conversations.entities.ScheduledMessage;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

public class ScheduledMessageAdapter extends RecyclerView.Adapter<ScheduledMessageAdapter.ViewHolder> {

    private static final String TIME_FORMAT = "dd.MM HH:mm";

    private final List<ScheduledMessage> messages = new ArrayList<>();
    @Nullable private final Consumer<ScheduledMessage> onDeleteClickListener;

    public ScheduledMessageAdapter(@Nullable final Consumer<ScheduledMessage> onDeleteClickListener) {
        this.onDeleteClickListener = onDeleteClickListener;
    }

    public void setMessages(final List<ScheduledMessage> messages) {
        this.messages.clear();
        this.messages.addAll(messages);
        notifyDataSetChanged();
    }

    public void remove(final ScheduledMessage message) {
        final int position = this.messages.indexOf(message);
        if (position >= 0) {
            this.messages.remove(position);
            notifyItemRemoved(position);
        }
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull final ViewGroup parent, final int viewType) {
        final ItemScheduledMessageBinding binding =
                ItemScheduledMessageBinding.inflate(
                        LayoutInflater.from(parent.getContext()), parent, false);
        return new ViewHolder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull final ViewHolder holder, final int position) {
        final ScheduledMessage message = messages.get(position);
        holder.bind(message, onDeleteClickListener);
    }

    @Override
    public int getItemCount() {
        return messages.size();
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {

        private final ItemScheduledMessageBinding binding;

        public ViewHolder(final ItemScheduledMessageBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }

        public void bind(
                final ScheduledMessage message,
                @Nullable final Consumer<ScheduledMessage> onDeleteClickListener) {
            binding.preview.setText(message.getPreview());
            binding.deliverAt.setText(
                    new SimpleDateFormat(TIME_FORMAT, Locale.getDefault())
                            .format(new Date(message.getDeliverAt() * 1000)));
            binding.deleteButton.setOnClickListener(
                    v -> {
                        if (onDeleteClickListener != null) {
                            onDeleteClickListener.accept(message);
                        }
                    });
        }
    }
}