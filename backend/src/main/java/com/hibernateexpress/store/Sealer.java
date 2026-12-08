package com.hibernateexpress.store;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Seals trip state before it is stored (AES-256-GCM), so the database only ever holds ciphertext:
 * someone who gets a copy of it learns no stops, positions or push addresses, and can't change a
 * row unnoticed. The key comes from the environment (HX_DATA_KEY) and never reaches the database.
 *
 * <p>Each sealed value is bound to its row key, so a value moved to another row won't open.
 */
public final class Sealer {

  private static final byte FORMAT = 1;
  private static final int IV_BYTES = 12;
  private static final int TAG_BITS = 128;

  private final SecretKeySpec key;
  private final SecureRandom random = new SecureRandom();

  public Sealer(byte[] key) {
    if (key.length != 32) throw new IllegalArgumentException("The data key must be 32 bytes (base64 of 32 random bytes)");
    this.key = new SecretKeySpec(key.clone(), "AES");
  }

  /** A key from its base64 text (standard or URL-safe alphabet). */
  public static Sealer fromBase64(String text) {
    String t = text.trim();
    byte[] raw = t.indexOf('-') >= 0 || t.indexOf('_') >= 0 ? Base64.getUrlDecoder().decode(t) : Base64.getDecoder().decode(t);
    return new Sealer(raw);
  }

  /** A fresh random key, as base64 text for HX_DATA_KEY. */
  public static String newKey() {
    byte[] raw = new byte[32];
    new SecureRandom().nextBytes(raw);
    return Base64.getEncoder().encodeToString(raw);
  }

  public byte[] seal(String text, String rowKey) {
    byte[] iv = new byte[IV_BYTES];
    random.nextBytes(iv);
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
      cipher.updateAAD(rowKey.getBytes(StandardCharsets.UTF_8));
      byte[] sealed = cipher.doFinal(text.getBytes(StandardCharsets.UTF_8));
      return ByteBuffer.allocate(1 + IV_BYTES + sealed.length).put(FORMAT).put(iv).put(sealed).array();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("AES-GCM is not available", e);
    }
  }

  /** The text {@link #seal} sealed for this row; throws IllegalArgumentException if it won't open. */
  public String open(byte[] sealed, String rowKey) {
    if (sealed == null || sealed.length < 1 + IV_BYTES + TAG_BITS / 8 || sealed[0] != FORMAT) {
      throw new IllegalArgumentException("Not a sealed value");
    }
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, sealed, 1, IV_BYTES));
      cipher.updateAAD(rowKey.getBytes(StandardCharsets.UTF_8));
      byte[] plain = cipher.doFinal(sealed, 1 + IV_BYTES, sealed.length - 1 - IV_BYTES);
      return new String(plain, StandardCharsets.UTF_8);
    } catch (GeneralSecurityException e) {
      throw new IllegalArgumentException("Sealed value won't open (wrong key, wrong row or changed)", e);
    }
  }
}
