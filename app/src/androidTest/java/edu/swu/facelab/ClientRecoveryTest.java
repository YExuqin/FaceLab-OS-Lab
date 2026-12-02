package edu.swu.facelab;

import static org.junit.Assert.*;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import edu.swu.facelab.core.RunConfig;
import edu.swu.facelab.ipc.InferenceClient;
import edu.swu.facelab.telemetry.EventLog;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class ClientRecoveryTest {
  @Test
  public void malformedFrameReleasesPermitAndNextRequestSucceeds() throws Exception {
    Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    ArrayBlockingQueue<Object> replies = new ArrayBlockingQueue<>(8);
    InferenceClient[] holder = new InferenceClient[1];
    try (EventLog log = new EventLog(context, "client-test")) {
      InstrumentationRegistry.getInstrumentation()
          .runOnMainSync(
              () ->
                  holder[0] =
                      new InferenceClient(
                          context,
                          RunConfig.defaults(),
                          log,
                          new InferenceClient.Listener() {
                            @Override
                            public void onState(String state, int pid) {
                              if (pid > 0) replies.offer("ready");
                            }

                            @Override
                            public void onResult(Bundle result) {
                              replies.offer(result);
                            }

                            @Override
                            public void onError(String error) {
                              replies.offer("error:" + error);
                            }
                          }));
      InferenceClient client = holder[0];
      try {
        assertEquals("ready", replies.poll(30, TimeUnit.SECONDS));
        InferenceClient.Ticket bad = client.reserve();
        assertNotNull(bad);
        client.submit(bad, new byte[] {1, 2, 3}, SystemClock.elapsedRealtimeNanos(), 0, 0);
        Object error = replies.poll(10, TimeUnit.SECONDS);
        assertTrue(String.valueOf(error).startsWith("error:"));
        assertEquals(1, client.gate.available());
        assertEquals(0, client.gate.inFlight());
        bad.close();
        assertEquals(1, client.gate.available());
        Bitmap bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, bytes);
        bitmap.recycle();
        InferenceClient.Ticket valid = client.reserve();
        assertNotNull(valid);
        client.submit(valid, bytes.toByteArray(), SystemClock.elapsedRealtimeNanos(), 0, 0);
        Object result = replies.poll(10, TimeUnit.SECONDS);
        assertTrue(result instanceof Bundle);
        assertEquals(0, ((Bundle) result).getInt("face_count"));
        assertEquals(1, client.gate.available());
        assertEquals(1, client.errors.get());
      } finally {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(client::close);
      }
    }
  }
}
