package edu.swu.facelab.core;

public final class RunConfig {
  public final boolean dualProcess;
  public final int threads, capacity, detectorSize;
  public final boolean int8;
  public final float similarityThreshold, liveThreshold;

  public RunConfig(
      boolean dualProcess,
      int threads,
      int capacity,
      int detectorSize,
      boolean int8,
      float similarityThreshold,
      float liveThreshold) {
    if (threads != 1 && threads != 2 && threads != 4) throw new IllegalArgumentException("threads");
    if (capacity < 1 || capacity > 8) throw new IllegalArgumentException("capacity");
    if (detectorSize != 320 && detectorSize != 640)
      throw new IllegalArgumentException("detector size");
    if (!(similarityThreshold > 0 && similarityThreshold <= 1)
        || !(liveThreshold > 0 && liveThreshold < 1))
      throw new IllegalArgumentException("threshold");
    this.dualProcess = dualProcess;
    this.threads = threads;
    this.capacity = capacity;
    this.detectorSize = detectorSize;
    this.int8 = int8;
    this.similarityThreshold = similarityThreshold;
    this.liveThreshold = liveThreshold;
  }

  public static RunConfig defaults() {
    return new RunConfig(true, 2, 1, 320, false, .65f, .8f);
  }

  public String label() {
    return (dualProcess ? "dual" : "single")
        + "_t"
        + threads
        + "_q"
        + capacity
        + "_d"
        + detectorSize
        + (int8 ? "_int8" : "_fp32");
  }
}
