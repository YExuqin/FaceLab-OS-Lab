package edu.swu.facelab.ui.widget;

import android.content.Context;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;

/**
 * A list row that slides left to reveal a delete action sitting behind it.
 *
 * <p>The row registers itself with {@link SwipePager} as a {@link SwipePager.HorizontalOwner}, so
 * the pager leaves alone every gesture that starts on the row. Before that hand-off existed the
 * pager intercepted the drag first and the swipe flipped to the next page instead of deleting.
 */
public final class SwipeRow extends FrameLayout implements SwipePager.HorizontalOwner {
  public interface OnOpen {
    void onOpen(SwipeRow row);
  }

  private static final float COMMIT_FRACTION = .45f;
  private static final float FLING_DP = 900f;

  private final int slop;
  private final int minFling;
  private final int actionWidth;

  private View action;
  private View content;
  private Runnable onDelete;
  private OnOpen onOpen;
  private float downX, downY, startX;
  private boolean startOpen, dragging, open;
  private VelocityTracker tracker;

  public SwipeRow(Context context, int actionWidthPx) {
    super(context);
    ViewConfiguration configuration = ViewConfiguration.get(context);
    slop = configuration.getScaledTouchSlop();
    minFling = (int) (FLING_DP * context.getResources().getDisplayMetrics().density);
    actionWidth = actionWidthPx;
    setClipChildren(true);
  }

  /** Adds the delete action first, then the row content on top of it. */
  public void attach(View actionView, View contentView) {
    action = actionView;
    content = contentView;
    addView(action, new FrameLayout.LayoutParams(-1, -1));
    addView(content, new FrameLayout.LayoutParams(-1, -1));
    action.setClickable(true);
    action.setOnClickListener(
        v -> {
          close(true);
          if (onDelete != null) onDelete.run();
        });
    content.setClickable(true);
    content.setOnClickListener(
        v -> {
          if (isOpen()) close(true);
        });
  }

  public void setOnDelete(Runnable value) {
    onDelete = value;
  }

  public void setOnOpen(OnOpen value) {
    onOpen = value;
  }

  public boolean isOpen() {
    return open;
  }

  public void close(boolean animate) {
    settle(false, animate);
  }

  private void settle(boolean toOpen, boolean animate) {
    open = toOpen;
    float target = toOpen ? -actionWidth : 0f;
    if (animate) {
      content.animate().translationX(target).setDuration(180).start();
    } else {
      content.setTranslationX(target);
    }
    if (toOpen && onOpen != null) onOpen.onOpen(this);
  }

  @Override
  public boolean onInterceptTouchEvent(MotionEvent event) {
    switch (event.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        downX = event.getX();
        downY = event.getY();
        startX = content.getTranslationX();
        startOpen = open;
        dragging = false;
        if (tracker != null) tracker.recycle();
        tracker = VelocityTracker.obtain();
        tracker.addMovement(event);
        return false;
      case MotionEvent.ACTION_MOVE:
        if (dragging) return true;
        float dx = event.getX() - downX, dy = event.getY() - downY;
        if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.2f) {
          dragging = true;
          if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
          return true;
        }
        return false;
      default:
        return false;
    }
  }

  @Override
  public boolean onTouchEvent(MotionEvent event) {
    if (tracker != null) tracker.addMovement(event);
    switch (event.getActionMasked()) {
      case MotionEvent.ACTION_MOVE:
        if (!dragging) return true;
        content.setTranslationX(clamp(startX + event.getX() - downX));
        return true;
      case MotionEvent.ACTION_UP:
      case MotionEvent.ACTION_CANCEL:
        if (!dragging) return true;
        dragging = false;
        boolean toOpen;
        if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
          toOpen = startOpen;
        } else {
          float velocity = 0f;
          if (tracker != null) {
            tracker.computeCurrentVelocity(1000);
            velocity = tracker.getXVelocity();
          }
          toOpen =
              Math.abs(velocity) > minFling
                  ? velocity < 0
                  : content.getTranslationX() < -actionWidth * COMMIT_FRACTION;
        }
        settle(toOpen, true);
        return true;
      default:
        return true;
    }
  }

  private float clamp(float value) {
    return Math.max(-actionWidth, Math.min(0f, value));
  }
}
