package eu.siacs.conversations.ui.widget;

import android.text.Layout;
import android.text.Spannable;
import android.text.method.ArrowKeyMovementMethod;
import android.text.style.ClickableSpan;
import android.text.style.URLSpan;
import android.view.MotionEvent;
import android.widget.TextView;

import eu.siacs.conversations.R;

public class ClickableMovementMethod extends ArrowKeyMovementMethod {

	@Override
	public boolean onTouchEvent(TextView widget, Spannable buffer, MotionEvent event) {
		final int action = event.getAction();
		if (action == MotionEvent.ACTION_DOWN) {
			// remember which link (if any) is being touched so a long press can act on it
			final URLSpan[] urls = getSpansAt(widget, buffer, event, URLSpan.class);
			widget.setTag(R.id.TAG_TOUCHED_LINK, urls.length != 0 ? urls[0].getURL() : null);
		} else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
			widget.setTag(R.id.TAG_TOUCHED_LINK, null);
		}
		// Just copied from android.text.method.LinkMovementMethod
		if (action == MotionEvent.ACTION_UP) {
			final ClickableSpan[] link = getSpansAt(widget, buffer, event, ClickableSpan.class);
			if (link.length != 0) {
				link[0].onClick(widget);
				return true;
			}
		}
		return super.onTouchEvent(widget, buffer, event);
	}

	private static <T> T[] getSpansAt(
			final TextView widget,
			final Spannable buffer,
			final MotionEvent event,
			final Class<T> type) {
		int x = (int) event.getX();
		int y = (int) event.getY();
		x -= widget.getTotalPaddingLeft();
		y -= widget.getTotalPaddingTop();
		x += widget.getScrollX();
		y += widget.getScrollY();
		final Layout layout = widget.getLayout();
		final int line = layout.getLineForVertical(y);
		final int off = layout.getOffsetForHorizontal(line, x);
		return buffer.getSpans(off, off, type);
	}

	public static String getTouchedLink(final TextView widget) {
		return widget.getTag(R.id.TAG_TOUCHED_LINK) instanceof String url ? url : null;
	}

	public static ClickableMovementMethod getInstance() {
		if (sInstance == null) {
			sInstance = new ClickableMovementMethod();
		}
		return sInstance;
	}

	private static ClickableMovementMethod sInstance;
}
