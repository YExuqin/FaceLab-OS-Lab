package edu.swu.facelab.core;

/**
 * Passive live-face decision: per-face tracks accumulated over frames, plus a quality gate. The
 * user is never asked to perform an action, and never asked to stand at a particular distance.
 *
 * <p>Verdicts are latched: entering attack or live is immediate, leaving needs several consistent
 * frames. Measured on a printed sheet, the same face scored 0.02 on one frame and 0.85 on the next,
 * so a per-frame verdict would flicker between attack and sampling instead of reporting a state.
 *
 * <p>Size gates are expressed as a share of the frame width, not in pixels, so the same constants
 * transfer to a phone whose analysis stream has a different resolution.
 */
public final class LiveAggregator {
  /** Not enough trustworthy frames yet. */
  public static final int WAITING = 0;
  /** The models agree across the window and the frame is usable. */
  public static final int LIVE = 1;
  /** The window says attack, or the frame is unambiguous. */
  public static final int ATTACK = 2;
  /** The frame cannot support any PAD verdict. */
  public static final int POOR = 3;

  /** Why a frame is unusable; 0 when it is fine. */
  public static final int REASON_NONE = 0, REASON_SMALL = 1, REASON_BLUR = 2, REASON_DARK = 3,
      REASON_BRIGHT = 4;

  /**
   * Both views must be confidently live. Measured on the test device: a real face scored 1.00 near
   * and 0.98 far, while a replayed screen stayed at 0.31-0.86 on the far view over a whole distance
   * sweep. Requiring 0.90 turns that gap into a decision instead of averaging it away.
   */
  private static final float MIN_AGREEMENT = .9f;
  /**
   * One view this far below the live threshold is contradicted evidence. Averaging it with a
   * confident live view used to park the display in "sampling" forever: a replayed screen scored
   * 0.98 near and 0.12 far, a mean of 0.55 that is neither live nor attack.
   */
  private static final float CONTRADICTION = .7f;
  /** Below this share of the intended 4.0x ratio the two views describe the same picture. */
  public static final float OVERLAP_RATIO = .55f;
  /** A face narrower than this share of the frame carries too little texture to judge. */
  public static final float MIN_FACE_FRACTION = 64f / 480f;
  /** Below this share the reading is marginal: worth a hint, never a rejection. */
  public static final float FAR_HINT_FRACTION = 130f / 480f;

  private static final int WINDOW = 12, MIN_SAMPLES = 5, MAX_TRACKS = 6, HOLD_FRAMES = 3;
  private static final float TRACK_IOU = .3f;
  private static final long GAP_MS = 1500;

  private final float minFaceFraction, minFocus, minLuma, maxLuma;
  private final Track[] tracks = new Track[MAX_TRACKS];

  public LiveAggregator() {
    this(MIN_FACE_FRACTION, 4f, 35f, 235f);
  }

  public LiveAggregator(float minFaceFraction, float minFocus, float minLuma, float maxLuma) {
    if (!(minFaceFraction > 0 && minFaceFraction < 1) || !(minFocus >= 0) || !(minLuma < maxLuma))
      throw new IllegalArgumentException("quality gate");
    this.minFaceFraction = minFaceFraction;
    this.minFocus = minFocus;
    this.minLuma = minLuma;
    this.maxLuma = maxLuma;
  }

  /** One decision for one face in one frame. */
  public static final class Verdict {
    public final int state, samples, reason;
    public final float median, current, near, far, farRatio, facePx, focus, luma, hintPx;

    Verdict(
        int state,
        int samples,
        int reason,
        float median,
        float current,
        float near,
        float far,
        float farRatio,
        float facePx,
        float focus,
        float luma,
        float hintPx) {
      this.state = state;
      this.samples = samples;
      this.reason = reason;
      this.median = median;
      this.current = current;
      this.near = near;
      this.far = far;
      this.farRatio = farRatio;
      this.facePx = facePx;
      this.focus = focus;
      this.luma = luma;
      this.hintPx = hintPx;
    }

    public boolean live() {
      return state == LIVE;
    }

    /**
     * True when the frame is too tight for a genuine 4.0x window, so both models saw nearly the same
     * picture. It weakens the evidence but must never cost the user a correct live verdict.
     */
    public boolean viewsOverlap() {
      return farRatio < OVERLAP_RATIO;
    }

    /** The face is far enough that the reading is only marginally reliable. */
    public boolean nearFarLimit() {
      return facePx < hintPx;
    }

    public String stateName() {
      return state == LIVE ? "LIVE" : state == ATTACK ? "ATTACK" : state == POOR ? "POOR" : "WAITING";
    }
  }

  private static final class Track {
    final float[] box = new float[4];
    final float[] scores = new float[WINDOW];
    final float[] mins = new float[WINDOW];
    int size, next;
    long last;
    int lastState = WAITING, pending;

    void clear() {
      size = 0;
      next = 0;
      lastState = WAITING;
      pending = 0;
    }

    void push(float score, float minView) {
      scores[next] = score;
      mins[next] = minView;
      next = (next + 1) % WINDOW;
      if (size < WINDOW) size++;
    }

    float median() {
      float[] ordered = new float[size];
      System.arraycopy(scores, 0, ordered, 0, size);
      java.util.Arrays.sort(ordered);
      return size % 2 == 1 ? ordered[size / 2] : (ordered[size / 2 - 1] + ordered[size / 2]) / 2f;
    }

    /** Frames that are decisive attack either by their mean or by one contradicting view. */
    int attackVotes(float threshold) {
      int votes = 0;
      for (int i = 0; i < size; i++)
        if (scores[i] < threshold / 2f || mins[i] < CONTRADICTION) votes++;
      return votes;
    }

    /** Entering a state is immediate; leaving attack or live needs sustained contrary frames. */
    int latch(int computed) {
      if (computed == lastState) {
        pending = 0;
        return computed;
      }
      int needed = lastState == ATTACK || lastState == LIVE ? HOLD_FRAMES : 1;
      if (++pending >= needed) {
        lastState = computed;
        pending = 0;
        return computed;
      }
      return lastState;
    }
  }

  public void reset() {
    for (int i = 0; i < tracks.length; i++) tracks[i] = null;
  }

  /**
   * Feeds one face of one frame.
   *
   * @param box inclusive {left, top, right, bottom} in source-image pixels
   * @param near live probability of the 2.7x view
   * @param far live probability of the 4.0x view
   * @param farRatio how much of the intended 4.0x window survived clamping into the frame, 0..1
   * @param facePx detected face width in source pixels
   * @param focus Laplacian variance of the native-resolution patch
   * @param luma mean luma of the native-resolution patch
   * @param frameWidth source frame width, which the relative size gates are measured against
   */
  public Verdict update(
      float[] box,
      float near,
      float far,
      float farRatio,
      int liveClass,
      float facePx,
      float focus,
      float luma,
      float frameWidth,
      float threshold,
      long nowMillis) {
    if (!(threshold > 0 && threshold < 1)) throw new IllegalArgumentException("threshold");
    float width = Math.max(1f, frameWidth);
    float minPx = minFaceFraction * width, hintPx = FAR_HINT_FRACTION * width;
    Track track = match(box, nowMillis);
    track.last = nowMillis;
    System.arraycopy(box, 0, track.box, 0, 4);
    float score = (near + far) / 2f;
    int reason = REASON_NONE;
    if (facePx < minPx) reason = REASON_SMALL;
    else if (focus < minFocus) reason = REASON_BLUR;
    else if (luma < minLuma) reason = REASON_DARK;
    else if (luma > maxLuma) reason = REASON_BRIGHT;
    if (reason != REASON_NONE) {
      // An unreadable frame neither confirms nor clears anything: report it and wait for a frame
      // that can actually be judged.
      track.pending = 0;
      return new Verdict(
          POOR, track.size, reason, track.size == 0 ? -1 : track.median(), score, near, far,
          farRatio, facePx, focus, luma, hintPx);
    }
    track.push(score, Math.min(near, far));
    float median = track.median();
    int votes = track.attackVotes(threshold);
    int computed;
    if (votes >= 2 && votes * 2 >= track.size) computed = ATTACK;
    else if (track.size >= MIN_SAMPLES && liveClass == 1 && Math.min(near, far) >= MIN_AGREEMENT
        && median >= threshold && score >= threshold) computed = LIVE;
    else if (score < threshold / 4f) computed = ATTACK;
    else computed = WAITING;
    int state = track.latch(computed);
    return new Verdict(
        state, track.size, reason, median, score, near, far, farRatio, facePx, focus, luma, hintPx);
  }

  private Track match(float[] box, long nowMillis) {
    Track best = null;
    float bestOverlap = TRACK_IOU;
    for (Track track : tracks) {
      if (track == null || nowMillis - track.last > GAP_MS) continue;
      float overlap = Geometry.iou(track.box, box);
      if (overlap >= bestOverlap) {
        bestOverlap = overlap;
        best = track;
      }
    }
    if (best != null) return best;
    int slot = -1;
    long oldest = Long.MAX_VALUE;
    for (int i = 0; i < tracks.length; i++) {
      if (tracks[i] == null) {
        slot = i;
        break;
      }
      if (tracks[i].last < oldest) {
        oldest = tracks[i].last;
        slot = i;
      }
    }
    Track created = new Track();
    tracks[slot] = created;
    return created;
  }
}
