package edu.swu.facelab.core;

import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Process-local semaphore. Binder requests carry the granted work to :ai. */
public final class AdmissionGate {
  private final Semaphore permits;
  public final int capacity;
  public final AtomicLong accepted = new AtomicLong();
  public final AtomicLong dropped = new AtomicLong();

  public AdmissionGate(int capacity) {
    if (capacity < 1 || capacity > 8) throw new IllegalArgumentException("capacity 1..8");
    this.capacity = capacity;
    permits = new Semaphore(capacity, true);
  }

  public Lease tryAcquire() {
    if (!permits.tryAcquire()) {
      dropped.incrementAndGet();
      return null;
    }
    accepted.incrementAndGet();
    return new Lease();
  }

  public int available() {
    return permits.availablePermits();
  }

  public int inFlight() {
    return capacity - available();
  }

  public final class Lease implements AutoCloseable {
    private final AtomicBoolean released = new AtomicBoolean();

    @Override
    public void close() {
      if (released.compareAndSet(false, true)) permits.release();
    }
  }
}
