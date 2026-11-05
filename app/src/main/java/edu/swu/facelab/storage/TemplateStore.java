package edu.swu.facelab.storage;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import edu.swu.facelab.core.Geometry;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONArray;
import org.json.JSONObject;

/** One encrypted private file; the UI calls mutations on its storage executor. */
public final class TemplateStore {
  // Thirty dense 512-float vectors need over 300 KB when JSON retains numeric precision.
  private static final int MAX_FILE_BYTES = 512 * 1024;

  public static final class Template {
    public final String name;
    private final float[] feature;

    Template(String name, float[] feature) {
      this.name = name;
      this.feature = feature.clone();
    }
  }

  public static final class Match {
    public final String name;
    public final float score;

    Match(String name, float score) {
      this.name = name;
      this.score = score;
    }
  }

  private final AtomicFile file;
  private volatile List<Template> entries = Collections.emptyList();
  private final String alias = "facelab.templates.v1";

  public TemplateStore(Context context) {
    file = new AtomicFile(new File(context.getFilesDir(), "templates.enc"));
  }

  public List<String> names() {
    List<String> names = new ArrayList<>();
    for (Template item : entries) names.add(item.name);
    return names;
  }

  public Match match(float[] feature, float threshold) {
    String name = "未知身份";
    float best = -1;
    for (Template item : entries) {
      float score = Geometry.cosine(feature, item.feature);
      if (score > best) {
        best = score;
        name = item.name;
      }
    }
    return new Match(best >= threshold ? name : "未知身份", best);
  }

  private SecretKey key() throws Exception {
    KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
    keys.load(null);
    if (!keys.containsAlias(alias)) {
      KeyGenerator generator =
          KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
      generator.init(
          new KeyGenParameterSpec.Builder(
                  alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
              .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
              .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
              .build());
      generator.generateKey();
    }
    return (SecretKey) keys.getKey(alias, null);
  }

  public void load() throws Exception {
    if (!file.getBaseFile().exists()) return;
    byte[] bytes;
    try (FileInputStream in = file.openRead();
        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] block = new byte[4096];
      int n;
      while ((n = in.read(block)) != -1) {
        out.write(block, 0, n);
        if (out.size() > MAX_FILE_BYTES) throw new IllegalStateException("Template file too large");
      }
      bytes = out.toByteArray();
    }
    if (bytes.length < 29) throw new IllegalStateException("Corrupted template file");
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, bytes, 0, 12));
    JSONObject content =
        new JSONObject(
            new String(cipher.doFinal(bytes, 12, bytes.length - 12), StandardCharsets.UTF_8));
    if (content.getInt("schema") != 1 || !content.getString("model").equals("edgeface_xxs_512"))
      throw new IllegalStateException("Template model mismatch");
    JSONArray rows = content.getJSONArray("templates");
    if (rows.length() > 30) throw new IllegalStateException("Too many templates");
    List<Template> loaded = new ArrayList<>();
    for (int i = 0; i < rows.length(); i++) {
      JSONObject row = rows.getJSONObject(i);
      JSONArray vector = row.getJSONArray("feature");
      if (vector.length() != 512) throw new IllegalStateException("Feature dimension mismatch");
      float[] feature = new float[512];
      for (int j = 0; j < 512; j++) feature[j] = (float) vector.getDouble(j);
      loaded.add(new Template(row.getString("name"), Geometry.normalize(feature)));
    }
    entries = Collections.unmodifiableList(loaded);
  }

  public void register(String name, float[] feature, boolean replace, float duplicateThreshold)
      throws Exception {
    name = name.trim();
    if (name.isEmpty() || name.length() > 24) throw new IllegalArgumentException("名称需为1至24个字符");
    feature = Geometry.normalize(feature);
    if (feature.length != 512) throw new IllegalArgumentException("特征维数错误");
    List<Template> next = new ArrayList<>();
    boolean found = false;
    for (Template item : entries) {
      if (item.name.equals(name)) {
        found = true;
        if (!replace) throw new IllegalArgumentException("同名模板已存在，请先确认覆盖");
      } else {
        if (Geometry.cosine(feature, item.feature) >= duplicateThreshold)
          throw new IllegalArgumentException("相似人脸已有模板：" + item.name);
        next.add(item);
      }
    }
    if (!found && next.size() >= 30) throw new IllegalArgumentException("教学模板上限为30人");
    next.add(new Template(name, feature));
    save(next);
    entries = Collections.unmodifiableList(next);
  }

  public void delete(String name) throws Exception {
    List<Template> next = new ArrayList<>();
    for (Template item : entries) if (!item.name.equals(name)) next.add(item);
    save(next);
    entries = Collections.unmodifiableList(next);
  }

  private void save(List<Template> entries) throws Exception {
    JSONArray rows = new JSONArray();
    for (Template item : entries) {
      JSONObject row = new JSONObject();
      row.put("name", item.name);
      JSONArray vector = new JSONArray();
      for (float x : item.feature) vector.put(x);
      row.put("feature", vector);
      rows.put(row);
    }
    JSONObject content = new JSONObject();
    content.put("schema", 1);
    content.put("model", "edgeface_xxs_512");
    content.put("templates", rows);
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(Cipher.ENCRYPT_MODE, key());
    byte[] encrypted = cipher.doFinal(content.toString().getBytes(StandardCharsets.UTF_8));
    FileOutputStream out = null;
    try {
      out = file.startWrite();
      out.write(cipher.getIV());
      out.write(encrypted);
      file.finishWrite(out);
    } catch (Exception e) {
      if (out != null) file.failWrite(out);
      throw e;
    }
  }
}
