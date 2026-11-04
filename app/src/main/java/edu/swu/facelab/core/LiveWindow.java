package edu.swu.facelab.core;

import java.util.ArrayDeque;

/** Voting is reset on gap, missing/multiple faces, or a discontinuous track. */
public final class LiveWindow {
  private final ArrayDeque<Boolean> votes = new ArrayDeque<>();
  private float[] previous;
  private long lastMillis;

  public void reset() {
    votes.clear();
    previous = null;
    lastMillis = 0;
  }

  public boolean update(float[] box, float score, float threshold, long nowMillis) {
    if (previous == null || nowMillis - lastMillis > 1500 || Geometry.iou(previous, box) < .3f)
      votes.clear();
    previous = box.clone();
    lastMillis = nowMillis;
    votes.addLast(score >= threshold);
    if (votes.size() > 5) votes.removeFirst();
    int count = 0;
    for (boolean vote : votes) if (vote) count++;
    // Current PAD result must also pass, so a stale majority cannot admit an attack frame.
    return votes.size() == 5 && count >= 4 && score >= threshold;
  }

  public int samples() {
    return votes.size();
  }
}
