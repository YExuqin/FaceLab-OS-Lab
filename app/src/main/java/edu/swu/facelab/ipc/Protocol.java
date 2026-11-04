package edu.swu.facelab.ipc;

import android.os.Bundle;
import edu.swu.facelab.core.RunConfig;

public final class Protocol {
  private Protocol() {}

  public static final int HELLO = 1,
      READY = 2,
      INFER = 3,
      RESULT = 4,
      ERROR = 5,
      CRASH = 6,
      CANCEL_ALL = 7;

  public static Bundle config(RunConfig config) {
    Bundle b = new Bundle();
    b.putInt("threads", config.threads);
    b.putInt("capacity", config.capacity);
    b.putInt("detector_size", config.detectorSize);
    b.putBoolean("int8", config.int8);
    b.putFloat("similarity", config.similarityThreshold);
    b.putFloat("live_threshold", config.liveThreshold);
    return b;
  }

  public static RunConfig readConfig(Bundle b) {
    return new RunConfig(
        true,
        b.getInt("threads", 2),
        b.getInt("capacity", 1),
        b.getInt("detector_size", 320),
        b.getBoolean("int8"),
        b.getFloat("similarity", .65f),
        b.getFloat("live_threshold", .8f));
  }
}
