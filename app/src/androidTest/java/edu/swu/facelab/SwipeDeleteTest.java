package edu.swu.facelab;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import edu.swu.facelab.storage.TemplateStore;
import edu.swu.facelab.ui.LoginActivity;
import edu.swu.facelab.ui.MainActivity;
import edu.swu.facelab.ui.widget.SwipePager;
import edu.swu.facelab.ui.widget.SwipeRow;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Regression test for the identity-page swipe: dragging a template row left must reveal the delete
 * action on that row and must not be stolen by the page pager.
 */
@RunWith(AndroidJUnit4.class)
public class SwipeDeleteTest {
  private final List<String> seeded = new ArrayList<>();
  private Activity activity;

  @Before
  public void seedTemplates() throws Exception {
    Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
    TemplateStore store = new TemplateStore(target);
    store.load();
    Random random = new Random(SystemClock.elapsedRealtime());
    long tag = SystemClock.elapsedRealtime() % 100000;
    for (int i = 0; i < 3; i++) {
      String name = "Swipe" + tag + "_" + i;
      float[] vector = new float[512];
      for (int j = 0; j < vector.length; j++) vector[j] = random.nextFloat() - .5f;
      try {
        store.register(name, vector, false, .65f);
        seeded.add(name);
      } catch (IllegalArgumentException ignored) {
        // A leftover from a previous interrupted run; the other rows are enough.
      }
    }
    assertFalse("could not seed any template", seeded.isEmpty());
  }

  @After
  public void cleanUp() throws Exception {
    if (activity != null) {
      activity.finish();
      activity = null;
    }
    Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
    TemplateStore store = new TemplateStore(target);
    store.load();
    for (String name : seeded) {
      try {
        store.delete(name);
      } catch (Exception ignored) {
        // Best effort cleanup; the store is re-read on the next launch anyway.
      }
    }
  }

  @Test
  public void swipingARowRevealsDeleteWithoutChangingPage() throws Exception {
    Instrumentation instr = InstrumentationRegistry.getInstrumentation();
    Instrumentation.ActivityMonitor monitor =
        instr.addMonitor(MainActivity.class.getName(), null, false);
    Intent intent = new Intent(instr.getTargetContext(), LoginActivity.class);
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    intent.putExtra("admin_auto", true);
    instr.getTargetContext().startActivity(intent);
    activity = instr.waitForMonitorWithTimeout(monitor, 15000);
    instr.removeMonitor(monitor);
    assertNotNull("MainActivity did not start", activity);
    instr.waitForIdleSync();

    // Every view read and touch injection runs on the main looper, like a real gesture would.
    View decor = activity.getWindow().getDecorView();
    final SwipePager[] pagerRef = new SwipePager[1];
    instr.runOnMainSync(
        () -> {
          pagerRef[0] = find(decor, SwipePager.class);
          if (pagerRef[0] != null) pagerRef[0].showPage(1, false);
        });
    final SwipePager pager = pagerRef[0];
    assertNotNull("pager missing", pager);
    instr.waitForIdleSync();
    Thread.sleep(500);
    instr.waitForIdleSync();

    final SwipeRow[] rowRef = new SwipeRow[1];
    instr.runOnMainSync(() -> rowRef[0] = find(decor, SwipeRow.class));
    final SwipeRow row = rowRef[0];
    assertNotNull("no identity row rendered", row);

    final float[] start = new float[2];
    instr.runOnMainSync(
        () -> {
          int[] rowAt = new int[2], decorAt = new int[2];
          row.getLocationOnScreen(rowAt);
          decor.getLocationOnScreen(decorAt);
          start[0] = rowAt[0] - decorAt[0] + row.getWidth() - 60;
          start[1] = rowAt[1] - decorAt[1] + row.getHeight() / 2f;
        });
    instr.runOnMainSync(() -> swipe(decor, start[0], start[1], start[0] - 300, start[1]));
    Thread.sleep(600);
    instr.waitForIdleSync();

    final int[] page = new int[1];
    final float[] shift = new float[1];
    instr.runOnMainSync(
        () -> {
          page[0] = pager.getCurrent();
          shift[0] = row.getChildAt(1).getTranslationX();
        });
    assertEquals("swiping a row must not change page", 1, page[0]);
    assertTrue("row content should stay shifted left", shift[0] < -40);
  }

  private static <T extends View> T find(View root, Class<T> type) {
    if (type.isInstance(root)) return type.cast(root);
    if (root instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) root;
      for (int i = 0; i < group.getChildCount(); i++) {
        T hit = find(group.getChildAt(i), type);
        if (hit != null) return hit;
      }
    }
    return null;
  }

  private static void swipe(View decor, float fromX, float fromY, float toX, float toY) {
    long down = SystemClock.uptimeMillis();
    dispatch(decor, MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, fromX, fromY, 0));
    int steps = 12;
    for (int i = 1; i <= steps; i++) {
      float x = fromX + (toX - fromX) * i / steps;
      float y = fromY + (toY - fromY) * i / steps;
      dispatch(decor, MotionEvent.obtain(down, down + i * 16L, MotionEvent.ACTION_MOVE, x, y, 0));
    }
    dispatch(
        decor,
        MotionEvent.obtain(down, down + (steps + 1) * 16L, MotionEvent.ACTION_UP, toX, toY, 0));
  }

  private static void dispatch(View decor, MotionEvent event) {
    decor.dispatchTouchEvent(event);
    event.recycle();
  }
}
