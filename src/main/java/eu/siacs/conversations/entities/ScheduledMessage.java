package eu.siacs.conversations.entities;

import androidx.annotation.Nullable;
import eu.siacs.conversations.xmpp.Jid;

/**
 * A message that is queued on the server (urn:custom:scheduled) for delivery at a future point in
 * time.
 */
public class ScheduledMessage {

    /**
     * Placeholder preview reported by the server for messages it is unable to decrypt (OMEMO).
     * When this placeholder is received the locally stored preview (if any) is substituted so
     * the user can see what was written on this device.
     */
    public static final String ENCRYPTED_PREVIEW = "[Encrypted OMEMO]";

    private final String id;
    private final Jid to;
    private final long deliverAt; // unix timestamp in seconds
    @Nullable private final String preview;

    public ScheduledMessage(
            final String id,
            final Jid to,
            final long deliverAt,
            @Nullable final String preview) {
        this.id = id;
        this.to = to;
        this.deliverAt = deliverAt;
        this.preview = preview;
    }

    public String getId() {
        return id;
    }

    public Jid getTo() {
        return to;
    }

    /** Delivery time as unix timestamp in seconds. */
    public long getDeliverAt() {
        return deliverAt;
    }

    @Nullable
    public String getPreview() {
        return preview;
    }

    public boolean isEncrypted() {
        return ENCRYPTED_PREVIEW.equals(preview);
    }

    @Override
    public String toString() {
        return "ScheduledMessage{id="
                + id
                + ", to="
                + to
                + ", deliverAt="
                + deliverAt
                + ", preview="
                + preview
                + "}";
    }
}