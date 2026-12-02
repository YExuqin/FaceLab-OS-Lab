package edu.swu.facelab.auth;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Local administrator gate. The password never leaves the device and is stored only as a salted
 * PBKDF2 digest; the session flag survives restarts so the demo does not ask again on every launch.
 */
public final class Session {
  public static final String DEFAULT_USER = "admin";
  public static final String DEFAULT_PASSWORD = "facelab2026";

  private static final String PREFS = "facelab.session";
  private static final String KEY_ADMIN = "admin";
  private static final String KEY_USER = "user";
  private static final String KEY_SALT = "salt";
  private static final String KEY_HASH = "hash";
  private static final int ITERATIONS = 120_000;

  /** Set only for the current process (automation); never written to disk. */
  private static volatile boolean transientAdmin;

  private Session() {}

  public static void grantTransientAdmin() {
    transientAdmin = true;
  }

  private static SharedPreferences prefs(Context context) {
    return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
  }

  /** Login lasts for this process only: every fresh launch starts at the login page again. */
  public static boolean isAdmin(Context context) {
    return transientAdmin;
  }

  /** Drops the flag older builds wrote to disk, so an upgrade also lands on the login page. */
  public static void clearLegacySession(Context context) {
    prefs(context).edit().remove(KEY_ADMIN).apply();
  }

  public static String user(Context context) {
    return prefs(context).getString(KEY_USER, DEFAULT_USER);
  }

  public static synchronized boolean login(Context context, String user, String password) {
    ensureSeeded(context);
    if (user == null || password == null || !DEFAULT_USER.equals(user.trim())) return false;
    SharedPreferences store = prefs(context);
    String salt = store.getString(KEY_SALT, null);
    String hash = store.getString(KEY_HASH, null);
    if (salt == null || hash == null) return false;
    boolean granted = hash.equals(derive(password, salt));
    if (granted) {
      transientAdmin = true;
      store.edit().putString(KEY_USER, user.trim()).apply();
    }
    return granted;
  }

  public static void logout(Context context) {
    transientAdmin = false;
    prefs(context).edit().remove(KEY_ADMIN).apply();
  }

  private static synchronized void ensureSeeded(Context context) {
    SharedPreferences store = prefs(context);
    if (store.getString(KEY_SALT, null) != null) return;
    byte[] salt = new byte[16];
    new SecureRandom().nextBytes(salt);
    String encodedSalt = Base64.encodeToString(salt, Base64.NO_WRAP);
    store
        .edit()
        .putString(KEY_SALT, encodedSalt)
        .putString(KEY_HASH, derive(DEFAULT_PASSWORD, encodedSalt))
        .apply();
  }

  private static String derive(String password, String salt) {
    try {
      KeySpec spec =
          new PBEKeySpec(
              password.toCharArray(), Base64.decode(salt, Base64.NO_WRAP), ITERATIONS, 256);
      byte[] digest =
          SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
      return Base64.encodeToString(digest, Base64.NO_WRAP);
    } catch (Exception error) {
      throw new IllegalStateException("credential store unavailable", error);
    }
  }
}
