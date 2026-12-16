package edu.swu.facelab.ui.widget;

import android.content.Context;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/**
 * Three stacked, always-attached pages with a horizontal drag between neighbours. Pages keep their
 * state (the camera surface must stay bound), so an inactive page is parked one width to the side
 * instead of being removed from the hierarchy.
 *
 * <p>A touch that lands on a {@link HorizontalOwner} (the swipe-to-delete rows) belongs to that
 * child: the pager must not turn it into a page change, which is exactly what used to happen when a
 * user tried to swipe a template name away.
 */
public final class SwipePager extends FrameLayout {
  /** A child that runs its own horizontal gesture and outranks the pager. */
  public interface HorizontalOwner {}

  public interface Listener {
    void onPageSelected(int index);
  }

  private final int slop;
  private int current;
  private float downX, downY, lastX;
  private boolean dragging, blocked;
  private VelocityTracker tracker;
  private Listener listener;

  public SwipePager(Context context) {
    super(context);
    slop = ViewConfiguration.get(context).getScaledTouchSlop();
    setClipChildren(true);
  }

  public void setListener(Listener value) {
    listener = value;
  }

  public int getCurrent() {
    return current;
  }

  public void showPage(int index, boolean animate) {
    int count = getChildCount();
    if (index < 0 || index >= count) return;
    if (animate && index != current && getWidth() > 0) {
      View from = getChildAt(current), to = getChildAt(index);
      float w = getWidth();
      to.setTranslationX(index > current ? w : -w);
      to.animate().translationX(0).setDuration(240).start();
      from.animate()
          .translationX(index > current ? -w : w)
          .setDuration(240)
          .withEndAction(() -> normalize(index))
          .start();
    } else {
      normalize(index);
      if (getWidth() == 0) post(() -> normalize(index));
    }
    current = index;
    if (listener != null) listener.onPageSelected(index);
  }

  private void normalize(int index) {
    int w = getWidth();
    for (int i = 0; i < getChildCount(); i++) {
      View child = getChildAt(i);
      child.setTranslationX(i == index ? 0 : (i < index ? -w : w));
      // Elevation keeps the active page above its neighbours without reordering the children,
      // which the drag maths depends on.
      child.setElevation(i == index ? 1f : 0f);
    }
  }

  @Override
  protected void onSizeChanged(int w, int h, int oldw, int oldh) {
    super.onSizeChanged(w, h, oldw, oldh);
    // The first showPage runs before layout, when the width is still zero.
    normalize(current);
  }

  @Override
  public boolean onInterceptTouchEvent(MotionEvent event) {
    int count = getChildCount();
    if (count < 2) return false;
    switch (event.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        downX = event.getX();
        downY = event.getY();
        lastX = downX;
        dragging = false;
        // Decide once, on the down event, whether the row under the finger owns the gesture.
        blocked = ownsHorizontal(this, downX, downY);
        if (tracker != null) tracker.recycle();
        tracker = VelocityTracker.obtain();
        tracker.addMovement(event);
        break;
      case MotionEvent.ACTION_MOVE:
        if (blocked) return false;
        float dx = event.getX() - downX, dy = event.getY() - downY;
        if (Math.abs(dx) > slop * 1.4f && Math.abs(dx) > Math.abs(dy) * 1.2f) {
          dragging = true;
          return true;
        }
        break;
      default:
        break;
    }
    return false;
  }

  @Override
  public boolean onTouchEvent(MotionEvent event) {
    if (tracker != null) tracker.addMovement(event);
    switch (event.getActionMasked()) {
      case MotionEvent.ACTION_MOVE: {
        if (!dragging) return false;
        float dx = event.getX() - downX;
        lastX = event.getX();
        View from = getChildAt(current);
        int dir = dx < 0 ? 1 : -1;
        int target = current + dir;
        float width = getWidth();
        boolean hasTarget = target >= 0 && target < getChildCount();
        if (!hasTarget) dx *= 0.3f;
        from.setTranslationX(dx);
        if (hasTarget) {
          View to = getChildAt(target);
          to.setTranslationX(dx + (-dir) * width);
        }
        return true;
      }
      case MotionEvent.ACTION_UP:
      case MotionEvent.ACTION_CANCEL: {
        if (!dragging) return false;
        dragging = false;
        float dx = event.getX() - downX;
        float velocity = 0;
        if (tracker != null) {
          tracker.computeCurrentVelocity(1000);
          velocity = tracker.getXVelocity();
        }
        float width = Math.max(1, getWidth());
        int dir = dx < 0 ? 1 : -1;
        int target = current + dir;
        boolean hasTarget = target >= 0 && target < getChildCount();
        float limit = width * 0.22f;
        boolean commit = hasTarget && (Math.abs(dx) > limit || Math.abs(velocity) > 700);
        View from = getChildAt(current);
        if (commit) {
          View to = getChildAt(target);
          to.animate().translationX(0).setDuration(200).start();
          from.animate()
              .translationX(dir > 0 ? -width : width)
              .setDuration(200)
              .withEndAction(() -> normalize(target))
              .start();
          current = target;
          if (listener != null) listener.onPageSelected(current);
        } else {
          from.animate().translationX(0).setDuration(180).start();
          if (hasTarget) getChildAt(target).animate().translationX(-dir * width).setDuration(180).start();
        }
        return true;
      }
      default:
        return true;
    }
  }

  /** True when the point lands on a child that handles its own horizontal drag. */
  private static boolean ownsHorizontal(ViewGroup group, float x, float y) {
    for (int i = group.getChildCount() - 1; i >= 0; i--) {
      View child = group.getChildAt(i);
      if (child.getVisibility() != View.VISIBLE) continue;
      float px = x - child.getLeft() - child.getTranslationX() + child.getScrollX();
      float py = y - child.getTop() - child.getTranslationY() + child.getScrollY();
      if (px < 0f || py < 0f || px >= child.getWidth() || py >= child.getHeight()) continue;
      if (child instanceof HorizontalOwner) return true;
      if (child instanceof ViewGroup && ownsHorizontal((ViewGroup) child, px, py)) return true;
    }
    return false;
  }
}
