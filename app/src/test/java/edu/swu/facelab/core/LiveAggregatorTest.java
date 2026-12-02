package edu.swu.facelab.core;

import static org.junit.Assert.*;

import org.junit.Test;

public class LiveAggregatorTest {
  private static final float[] FACE = {100, 100, 199, 199};
  private static final float THRESHOLD = .8f;

  private static final float FRAME_WIDTH = 480f;

  private static LiveAggregator.Verdict feed(
      LiveAggregator aggregator, float[] box, float near, float far, long now) {
    float score = (near + far) / 2f;
    return aggregator.update(
        box, near, far, 1f, score >= .5f ? 1 : 0, 180f, 90f, 120f, FRAME_WIDTH, THRESHOLD, now);
  }

  private static LiveAggregator.Verdict feed(LiveAggregator aggregator, float[] box, float score, long now) {
    return feed(aggregator, box, score, score, now);
  }

  @Test
  public void oneFrameCanNoLongerDeclareALiveFace() {
    LiveAggregator aggregator = new LiveAggregator();
    assertEquals(LiveAggregator.WAITING, feed(aggregator, FACE, .99f, 100).state);
  }

  @Test
  public void fiveConsistentFramesConfirmLive() {
    LiveAggregator aggregator = new LiveAggregator();
    for (int i = 0; i < 4; i++)
      assertEquals(LiveAggregator.WAITING, feed(aggregator, FACE, .95f, 100 + i * 50).state);
    LiveAggregator.Verdict verdict = feed(aggregator, FACE, .95f, 300);
    assertEquals(LiveAggregator.LIVE, verdict.state);
    assertEquals(5, verdict.samples);
    assertTrue(verdict.live());
  }

  @Test
  public void aConfirmedLiveVerdictHoldsThroughOneWeakFrame() {
    LiveAggregator aggregator = new LiveAggregator();
    for (int i = 0; i < 5; i++) feed(aggregator, FACE, .95f, 100 + i * 50);
    assertEquals(LiveAggregator.LIVE, feed(aggregator, FACE, .55f, 400).state);
    for (int i = 0; i < 3; i++) feed(aggregator, FACE, .55f, 450 + i * 50);
    assertNotEquals(LiveAggregator.LIVE, feed(aggregator, FACE, .55f, 650).state);
  }

  @Test
  public void aFlickeringAttackVerdictDoesNotFlapBackToWaiting() {
    // Measured on a printed sheet: 0.06, 0.50, 0.29, 0.83, 0.37 ... The old code wiped its history
    // on every attack frame, so the label alternated between attack and sampling.
    LiveAggregator aggregator = new LiveAggregator();
    float[] series = {.06f, .50f, .29f, .83f, .37f, .26f, .36f};
    long now = 100;
    boolean sawAttack = false;
    int flips = 0, last = -1;
    for (float score : series) {
      LiveAggregator.Verdict verdict = feed(aggregator, FACE, score, now);
      now += 50;
      if (verdict.state == LiveAggregator.ATTACK) sawAttack = true;
      if (last != -1 && verdict.state != last) flips++;
      last = verdict.state;
    }
    assertTrue(sawAttack);
    assertTrue("verdict flipped " + flips + " times", flips <= 2);
  }

  @Test
  public void aDecisiveAttackFrameIsReportedImmediately() {
    LiveAggregator aggregator = new LiveAggregator();
    assertEquals(LiveAggregator.ATTACK, feed(aggregator, FACE, .02f, 100).state);
  }

  @Test
  public void oneContradictingViewIsEnoughToRejectAScreenReplay() {
    // Measured on a laptop-replayed portrait: 0.98 near, 0.12 far. The mean (0.55) is neither live
    // nor attack, which used to park the display in "sampling" forever.
    LiveAggregator aggregator = new LiveAggregator();
    LiveAggregator.Verdict last = null;
    for (int i = 0; i < 6; i++) last = feed(aggregator, FACE, .98f, .12f, 100 + i * 50);
    assertEquals(LiveAggregator.ATTACK, last.state);
  }

  @Test
  public void aRealFaceWithBothViewsHighStaysLive() {
    LiveAggregator aggregator = new LiveAggregator();
    LiveAggregator.Verdict last = null;
    for (int i = 0; i < 8; i++) last = feed(aggregator, FACE, .99f, .98f, 100 + i * 50);
    assertEquals(LiveAggregator.LIVE, last.state);
  }

  @Test
  public void aFrameTooTightForTheFarViewStillConfirmsALiveFace() {
    // Front camera at arm's length: the 4.0x window collapses onto the 2.7x one. That weakens the
    // evidence, so it is reported, but it must never reject a real face or demand a distance.
    LiveAggregator aggregator = new LiveAggregator();
    LiveAggregator.Verdict last = null;
    for (int i = 0; i < 5; i++)
      last =
          aggregator.update(
              FACE, .99f, .99f, .31f, 1, 340f, 160f, 120f, FRAME_WIDTH, THRESHOLD, 100 + i * 50);
    assertEquals(LiveAggregator.LIVE, last.state);
    assertTrue(last.viewsOverlap());
  }

  @Test
  public void anUnreadableFaceIsPoorRatherThanLive() {
    LiveAggregator aggregator = new LiveAggregator();
    LiveAggregator.Verdict small =
        aggregator.update(FACE, .99f, .99f, .3f, 1, 40f, 90f, 120f, FRAME_WIDTH, THRESHOLD, 100);
    assertTrue(small.nearFarLimit());
    assertEquals(LiveAggregator.POOR, small.state);
    assertEquals(LiveAggregator.REASON_SMALL, small.reason);
    LiveAggregator.Verdict blurred =
        aggregator.update(FACE, .99f, .99f, 1f, 1, 180f, .5f, 120f, FRAME_WIDTH, THRESHOLD, 150);
    assertEquals(LiveAggregator.REASON_BLUR, blurred.reason);
    LiveAggregator.Verdict dark =
        aggregator.update(FACE, .99f, .99f, 1f, 1, 180f, 90f, 5f, FRAME_WIDTH, THRESHOLD, 200);
    assertEquals(LiveAggregator.REASON_DARK, dark.reason);
  }

  @Test
  public void aDifferentFaceInTheSamePlaceStartsOver() {
    LiveAggregator aggregator = new LiveAggregator();
    for (int i = 0; i < 5; i++) feed(aggregator, FACE, .95f, 100 + i * 50);
    float[] elsewhere = {400, 300, 499, 399};
    assertEquals(LiveAggregator.WAITING, feed(aggregator, elsewhere, .95f, 400).state);
  }

  @Test
  public void aGapInTheTrackClearsTheWindow() {
    LiveAggregator aggregator = new LiveAggregator();
    for (int i = 0; i < 5; i++) feed(aggregator, FACE, .95f, 100 + i * 50);
    assertEquals(LiveAggregator.WAITING, feed(aggregator, FACE, .95f, 5000).state);
  }

  @Test
  public void twoFacesKeepSeparateWindows() {
    LiveAggregator aggregator = new LiveAggregator();
    float[] second = {400, 300, 499, 399};
    for (int i = 0; i < 5; i++) {
      feed(aggregator, FACE, .95f, 100 + i * 50);
      feed(aggregator, second, .95f, 100 + i * 50);
    }
    assertEquals(LiveAggregator.LIVE, feed(aggregator, FACE, .95f, 400).state);
    assertEquals(LiveAggregator.LIVE, feed(aggregator, second, .95f, 400).state);
  }

  @Test
  public void resetForgetsEveryTrack() {
    LiveAggregator aggregator = new LiveAggregator();
    for (int i = 0; i < 5; i++) feed(aggregator, FACE, .95f, 100 + i * 50);
    aggregator.reset();
    assertEquals(LiveAggregator.WAITING, feed(aggregator, FACE, .95f, 400).state);
  }

  @Test(expected = IllegalArgumentException.class)
  public void invalidQualityGateRejected() {
    new LiveAggregator(0f, 4f, 35f, 235f);
  }
}
