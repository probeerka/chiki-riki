package eu.siacs.conversations.ui.interfaces;

import androidx.annotation.Nullable;

/**
 * Generic callback for asynchronous service operations.
 *
 * <p>The callback methods are invoked on the thread that processed the response (usually the
 * stanza reader thread of the account connection). Wrap them in a Handler if they need to run on
 * the UI thread.
 *
 * @param <T> type of the result passed to {@link #onSuccess(T)}
 */
public interface UiCallback<T> {

    void onSuccess(@Nullable T result);

    void onError(@Nullable String errorMessage);
}