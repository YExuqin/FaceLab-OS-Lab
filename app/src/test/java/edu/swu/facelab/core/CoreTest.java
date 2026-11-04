package edu.swu.facelab.core;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public class CoreTest {
  @Test
  public void semaphorePreservesCapacityUnderConcurrentExceptions() throws Exception {
    AdmissionGate gate = new AdmissionGate(2);
    ExecutorService workers = Executors.newFixedThreadPool(8);
    CountDownLatch start = new CountDownLatch(1), done = new CountDownLatch(100);
    AtomicInteger active = new AtomicInteger(), peak = new AtomicInteger();
    List<Throwable> failures = java.util.Collections.synchronizedList(new ArrayList<>());
    for (int i = 0; i < 100; i++)
      workers.submit(
          () -> {
            try {
              start.await();
              AdmissionGate.Lease lease = gate.tryAcquire();
              if (lease != null) {
                try {
                  int n = active.incrementAndGet();
                  peak.accumulateAndGet(n, Math::max);
                  if (n > 2) failures.add(new AssertionError("Over-admission"));
                  throw new IllegalStateException("Injected inference failure");
                } catch (IllegalStateException expected) {
                } finally {
                  active.decrementAndGet();
                  lease.close();
                  lease.close();
                }
              }
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              failures.add(e);
            } finally {
              done.countDown();
            }
          });
    start.countDown();
    assertTrue(done.await(5, TimeUnit.SECONDS));
    workers.shutdownNow();
    assertTrue(failures.toString(), failures.isEmpty());
    assertTrue(peak.get() <= 2);
    assertEquals(2, gate.available());
    assertEquals(0, gate.inFlight());
    assertEquals(100, gate.accepted.get() + gate.dropped.get());
  }

  @Test
  public void timeoutAndLateReplyCannotDoubleRelease() {
    AdmissionGate gate = new AdmissionGate(1);
    AdmissionGate.Lease lease = gate.tryAcquire();
    assertNull(gate.tryAcquire());
    lease.close();
    lease.close();
    assertEquals(1, gate.available());
    assertEquals(1, gate.dropped.get());
  }

  @Test
  public void nmsKeepsStrongestAndDisjointFaces() {
    float[] high = {0, 0, 10, 10, .9f}, low = {1, 1, 9, 9, .6f}, other = {20, 20, 30, 30, .7f};
    List<float[]> rows = Geometry.nms(Arrays.asList(low, other, high), .4f);
    assertEquals(2, rows.size());
    assertSame(high, rows.get(0));
    assertSame(other, rows.get(1));
  }

  @Test
  public void touchingBoxesHaveZeroIntersection() {
    assertEquals(0, Geometry.iou(new float[] {0, 0, 10, 10}, new float[] {10, 0, 20, 10}), 0);
  }

  @Test
  public void alignmentRecoversRotationScaleAndTranslation() {
    float[] target = Geometry.ALIGN_POINTS.clone(), source = new float[10];
    double angle = .31, c = Math.cos(angle) * 1.7, s = Math.sin(angle) * 1.7;
    for (int i = 0; i < 5; i++) {
      source[2 * i] = (float) (c * target[2 * i] - s * target[2 * i + 1] + 22);
      source[2 * i + 1] = (float) (s * target[2 * i] + c * target[2 * i + 1] - 15);
    }
    float[] matrix = Geometry.similarity(source, target);
    for (int i = 0; i < 5; i++) {
      assertEquals(
          target[2 * i],
          matrix[0] * source[2 * i] + matrix[1] * source[2 * i + 1] + matrix[2],
          .0001);
      assertEquals(
          target[2 * i + 1],
          matrix[3] * source[2 * i] + matrix[4] * source[2 * i + 1] + matrix[5],
          .0001);
    }
  }

  @Test(expected = IllegalArgumentException.class)
  public void degenerateAlignmentRejected() {
    Geometry.similarity(new float[10], Geometry.ALIGN_POINTS);
  }

  @Test
  public void normalizedFeaturesUseCosine() {
    float[] normalized = Geometry.normalize(new float[] {3, 4});
    assertArrayEquals(new float[] {.6f, .8f}, normalized, .00001f);
    assertEquals(1, Geometry.cosine(normalized, new float[] {6, 8}), .00001);
    assertEquals(0, Geometry.cosine(normalized, new float[] {4, -3}), .00001);
  }

  @Test(expected = IllegalArgumentException.class)
  public void nonFiniteFeatureRejected() {
    Geometry.normalize(new float[] {Float.NaN, 1});
  }

  @Test(expected = IllegalArgumentException.class)
  public void emptyFeatureRejected() {
    Geometry.normalize(new float[512]);
  }

  @Test
  public void softmaxUsesLiveClassOneWithoutOverflow() {
    assertEquals(1, Geometry.softmaxLive(new float[] {-1000, 1000, 0}), .00001);
    assertEquals(1f / 3, Geometry.softmaxLive(new float[] {1000, 1000, 1000}), .00001);
  }

  @Test
  public void stabilityNeedsFiveFramesAndCurrentPositive() {
    LiveWindow window = new LiveWindow();
    float[] box = {0, 0, 100, 100};
    for (int i = 0; i < 4; i++) assertFalse(window.update(box, .9f, .8f, 100 + i * 50));
    assertTrue(window.update(box, .9f, .8f, 300));
    assertFalse(window.update(box, .1f, .8f, 350));
  }

  @Test
  public void trackChangeGapAndNoFaceResetVotes() {
    LiveWindow window = new LiveWindow();
    float[] box = {0, 0, 100, 100};
    for (int i = 0; i < 5; i++) window.update(box, .9f, .8f, 100 + i * 50);
    assertFalse(window.update(new float[] {200, 200, 300, 300}, .9f, .8f, 400));
    assertEquals(1, window.samples());
    for (int i = 0; i < 5; i++) window.update(box, .9f, .8f, 500 + i * 50);
    assertFalse(window.update(box, .9f, .8f, 4000));
    window.reset();
    assertEquals(0, window.samples());
  }

  @Test(expected = IllegalArgumentException.class)
  public void invalidThreadCountRejected() {
    new RunConfig(true, 3, 1, 320, false, .65f, .8f);
  }

  @Test(expected = IllegalArgumentException.class)
  public void invalidNanThresholdRejected() {
    new RunConfig(true, 2, 1, 320, false, Float.NaN, .8f);
  }
}
