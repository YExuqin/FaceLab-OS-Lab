package edu.swu.facelab;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.ContextWrapper;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import edu.swu.facelab.storage.TemplateStore;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class TemplateStoreTest {
  @Test
  public void thirtyDenseTemplatesPersistAcrossReload() throws Exception {
    Context original = InstrumentationRegistry.getInstrumentation().getTargetContext();
    File dir = new File(original.getCacheDir(), "capacity-test-" + System.nanoTime());
    assertTrue(dir.mkdir());
    Context isolated =
        new ContextWrapper(original) {
          @Override
          public File getFilesDir() {
            return dir;
          }
        };
    try {
      TemplateStore store = new TemplateStore(isolated);
      java.util.Random random = new java.util.Random(20261105);
      for (int i = 0; i < 30; i++) {
        float[] vector = new float[512];
        for (int j = 0; j < vector.length; j++) vector[j] = random.nextFloat() - .5f;
        store.register("Capacity_" + i, vector, false, .65f);
      }
      android.util.Log.i(
          "FaceLabTests", "template_bytes=" + new File(dir, "templates.enc").length());
      TemplateStore loaded = new TemplateStore(isolated);
      loaded.load();
      assertEquals(30, loaded.names().size());
    } finally {
      for (File f : dir.listFiles()) assertTrue(f.delete());
      assertTrue(dir.delete());
    }
  }

  @Test
  public void encryptedRoundTripDuplicateRejectionDeleteAndTamper() throws Exception {
    Context original = InstrumentationRegistry.getInstrumentation().getTargetContext();
    File dir = new File(original.getCacheDir(), "template-test-" + System.nanoTime());
    assertTrue(dir.mkdir());
    Context isolated =
        new ContextWrapper(original) {
          @Override
          public File getFilesDir() {
            return dir;
          }
        };
    File file = new File(dir, "templates.enc");
    float[] a = new float[512], b = new float[512];
    a[0] = 1;
    b[1] = 1;
    try {
      TemplateStore store = new TemplateStore(isolated);
      store.register("Fixture_A", a, false, .65f);
      byte[] encrypted = Files.readAllBytes(file.toPath());
      assertFalse(new String(encrypted, StandardCharsets.ISO_8859_1).contains("Fixture_A"));
      TemplateStore loaded = new TemplateStore(isolated);
      loaded.load();
      assertEquals("Fixture_A", loaded.match(a, .65f).name);
      assertEquals("未知身份", loaded.match(b, .65f).name);
      assertThrows(
          IllegalArgumentException.class, () -> loaded.register("Fixture_B", a, false, .65f));
      assertThrows(
          IllegalArgumentException.class, () -> loaded.register("Fixture_A", a, false, .65f));
      loaded.register("Fixture_A", b, true, .65f);
      loaded.delete("Fixture_A");
      TemplateStore empty = new TemplateStore(isolated);
      empty.load();
      assertTrue(empty.names().isEmpty());
      encrypted[encrypted.length - 1] ^= 1;
      Files.write(file.toPath(), encrypted);
      assertThrows(Exception.class, () -> new TemplateStore(isolated).load());
    } finally {
      for (File f : dir.listFiles()) assertTrue(f.delete());
      assertTrue(dir.delete());
    }
  }
}
