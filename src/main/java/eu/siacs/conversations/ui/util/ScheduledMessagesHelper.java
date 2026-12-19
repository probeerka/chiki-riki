package eu.siacs.conversations.ui.util;

import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.text.format.DateFormat;
import android.view.View;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.FragmentActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import eu.siacs.conversations.R;
import eu.siacs.conversations.databinding.DialogScheduledMessagesBinding;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.entities.ScheduledMessage;
import eu.siacs.conversations.services.XmppConnectionService;
import eu.siacs.conversations.ui.adapter.ScheduledMessageAdapter;
import eu.siacs.conversations.ui.interfaces.UiCallback;
import eu.siacs.conversations.xmpp.Jid;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Encapsulates the UI side of scheduled messages (urn:custom:scheduled): picking a delivery time
 * for a message and listing (and cancelling) the messages the server has queued.
 */
public final class ScheduledMessagesHelper {

    private static final String TIME_FORMAT = "dd.MM.yyyy HH:mm";

    private ScheduledMessagesHelper() {
        // utility class
    }

    /**
     * Opens a date picker followed by a time picker and hands the composed message over to the
     * server for delivery at the chosen point in time.
     *
     * @param onSuccess invoked on the UI thread after the server has accepted the message
     */
    public static void showSchedulePicker(
            final FragmentActivity activity,
            final XmppConnectionService service,
            final Conversation conversation,
            final String body,
            final String replyToId,
            final Jid replyToJid,
            final Runnable onSuccess) {
        if (activity == null || service == null || conversation == null) {
            return;
        }
        if (body == null || body.isEmpty()) {
            return;
        }
        final Calendar calendar = Calendar.getInstance();
        final DatePickerDialog datePicker =
                new DatePickerDialog(
                        activity,
                        (view, year, month, dayOfMonth) -> {
                            calendar.set(Calendar.YEAR, year);
                            calendar.set(Calendar.MONTH, month);
                            calendar.set(Calendar.DAY_OF_MONTH, dayOfMonth);
                            showTimePicker(
                                    activity,
                                    service,
                                    conversation,
                                    body,
                                    replyToId,
                                    replyToJid,
                                    calendar,
                                    onSuccess);
                        },
                        calendar.get(Calendar.YEAR),
                        calendar.get(Calendar.MONTH),
                        calendar.get(Calendar.DAY_OF_MONTH));
        datePicker.getDatePicker().setMinDate(System.currentTimeMillis());
        datePicker.show();
    }

    private static void showTimePicker(
            final FragmentActivity activity,
            final XmppConnectionService service,
            final Conversation conversation,
            final String body,
            final String replyToId,
            final Jid replyToJid,
            final Calendar calendar,
            final Runnable onSuccess) {
        final TimePickerDialog timePicker =
                new TimePickerDialog(
                        activity,
                        (view, hourOfDay, minute) -> {
                            calendar.set(Calendar.HOUR_OF_DAY, hourOfDay);
                            calendar.set(Calendar.MINUTE, minute);
                            calendar.set(Calendar.SECOND, 0);
                            calendar.set(Calendar.MILLISECOND, 0);
                            final long selectedTimestamp = calendar.getTimeInMillis();
                            if (selectedTimestamp <= System.currentTimeMillis()) {
                                // the chosen time is already in the past; abort without
                                // relaunching the pickers
                                Toast.makeText(
                                                activity,
                                                R.string.choose_future_time,
                                                Toast.LENGTH_LONG)
                                        .show();
                                return;
                            }
                            scheduleMessage(
                                    activity,
                                    service,
                                    conversation,
                                    body,
                                    replyToId,
                                    replyToJid,
                                    selectedTimestamp,
                                    onSuccess);
                        },
                        calendar.get(Calendar.HOUR_OF_DAY),
                        calendar.get(Calendar.MINUTE),
                        DateFormat.is24HourFormat(activity));
        timePicker.show();
    }

    private static void scheduleMessage(
            final FragmentActivity activity,
            final XmppConnectionService service,
            final Conversation conversation,
            final String body,
            final String replyToId,
            final Jid replyToJid,
            final long deliverAt,
            final Runnable onSuccess) {
        final Message message = new Message(conversation, body, conversation.getNextEncryption());
        Message.configurePrivateMessage(message);
        if (replyToId != null) {
            message.setReplyToId(replyToId);
            message.setReplyToJid(replyToJid);
        }
        if (conversation.isVibrateOnly()) {
            message.setNotifyMode("vibrate");
        }
        service.scheduleMessage(
                message,
                deliverAt / 1000,
                new UiCallback<String>() {
                    @Override
                    public void onSuccess(final String result) {
                        postToUi(
                                activity,
                                () -> {
                                    Toast.makeText(
                                                    activity,
                                                    activity.getString(
                                                            R.string.message_scheduled_for,
                                                            new SimpleDateFormat(
                                                                            TIME_FORMAT,
                                                                            Locale.getDefault())
                                                                    .format(new Date(deliverAt))),
                                                    Toast.LENGTH_LONG)
                                            .show();
                                    if (onSuccess != null) {
                                        onSuccess.run();
                                    }
                                });
                    }

                    @Override
                    public void onError(final String errorMessage) {
                        postToUi(activity, () -> showError(activity, errorMessage));
                    }
                });
    }

    /**
     * Opens a dialog listing the messages the server has scheduled for this conversation. Each
     * entry can be deleted which cancels the delivery on the server.
     */
    public static void showScheduledListDialog(
            final FragmentActivity activity,
            final XmppConnectionService service,
            final Conversation conversation) {
        if (activity == null || service == null || conversation == null) {
            return;
        }
        final DialogScheduledMessagesBinding binding =
                DialogScheduledMessagesBinding.inflate(activity.getLayoutInflater());
        final AlertDialog dialog =
                new AlertDialog.Builder(activity)
                        .setTitle(R.string.scheduled_messages)
                        .setView(binding.getRoot())
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
        final ScheduledMessageAdapter adapter =
                new ScheduledMessageAdapter(
                        message ->
                                cancelScheduledMessage(
                                        activity, service, conversation, binding, message));
        binding.scheduledMessages.setLayoutManager(new LinearLayoutManager(activity));
        binding.scheduledMessages.setAdapter(adapter);
        service.fetchScheduledMessages(
                conversation.getAccount(),
                conversation.getAddress(),
                new UiCallback<List<ScheduledMessage>>() {
                    @Override
                    public void onSuccess(final List<ScheduledMessage> result) {
                        postToUi(
                                activity,
                                () -> {
                                    binding.progressBar.setVisibility(View.GONE);
                                    if (result == null || result.isEmpty()) {
                                        binding.noScheduledMessages.setVisibility(View.VISIBLE);
                                    } else {
                                        adapter.setMessages(result);
                                    }
                                });
                    }

                    @Override
                    public void onError(final String errorMessage) {
                        postToUi(
                                activity,
                                () -> {
                                    dialog.dismiss();
                                    showError(activity, errorMessage);
                                });
                    }
                });
    }

    private static void cancelScheduledMessage(
            final FragmentActivity activity,
            final XmppConnectionService service,
            final Conversation conversation,
            final DialogScheduledMessagesBinding binding,
            final ScheduledMessage message) {
        service.cancelScheduledMessage(
                conversation.getAccount(),
                message.getId(),
                new UiCallback<Void>() {
                    @Override
                    public void onSuccess(final Void result) {
                        postToUi(
                                activity,
                                () -> {
                                    final var adapter = binding.scheduledMessages.getAdapter();
                                    if (adapter
                                            instanceof ScheduledMessageAdapter
                                                    scheduledMessageAdapter) {
                                        scheduledMessageAdapter.remove(message);
                                        if (scheduledMessageAdapter.getItemCount() == 0) {
                                            binding.noScheduledMessages
                                                    .setVisibility(View.VISIBLE);
                                        }
                                    }
                                });
                    }

                    @Override
                    public void onError(final String errorMessage) {
                        postToUi(activity, () -> showError(activity, errorMessage));
                    }
                });
    }

    private static void showError(final FragmentActivity activity, final String errorMessage) {
        Toast.makeText(
                        activity,
                        errorMessage == null
                                ? activity.getString(R.string.error)
                                : errorMessage,
                        Toast.LENGTH_LONG)
                .show();
    }

    private static void postToUi(final FragmentActivity activity, final Runnable runnable) {
        activity.runOnUiThread(
                () -> {
                    // the stanza reader thread may answer after the screen has been closed
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        runnable.run();
                    }
                });
    }
}
