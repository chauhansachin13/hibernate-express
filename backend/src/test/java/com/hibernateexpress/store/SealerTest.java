package com.hibernateexpress.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class SealerTest {

  static final Sealer SEALER = Sealer.fromBase64(Sealer.newKey());

  @Test
  void opensWhatItSealedAndHidesIt() {
    String text = "{\"destination\":{\"name\":\"Kazipet Junction\"},\"fix\":{\"lat\":17.98}}";
    byte[] a = SEALER.seal(text, "row-1");
    byte[] b = SEALER.seal(text, "row-1");
    assertEquals(text, SEALER.open(a, "row-1"));
    assertFalse(Arrays.equals(a, b), "a fresh nonce each time: equal trips don't look equal");
    String raw = new String(a, StandardCharsets.ISO_8859_1);
    assertFalse(raw.contains("Kazipet") || raw.contains("17.98"), "nothing readable is stored");
  }

  @Test
  void refusesAnotherRowAnotherKeyOrAChangedValue() {
    byte[] sealed = SEALER.seal("{\"stop\":\"Hanamkonda\"}", "row-1");
    assertThrows(IllegalArgumentException.class, () -> SEALER.open(sealed, "row-2"));
    assertThrows(IllegalArgumentException.class, () -> Sealer.fromBase64(Sealer.newKey()).open(sealed, "row-1"));
    byte[] changed = sealed.clone();
    changed[changed.length - 1] ^= 1;
    assertThrows(IllegalArgumentException.class, () -> SEALER.open(changed, "row-1"));
    assertThrows(IllegalArgumentException.class, () -> SEALER.open(new byte[] {1, 2, 3}, "row-1"));
  }

  @Test
  void keysMustBe32BytesInEitherBase64() {
    assertThrows(IllegalArgumentException.class, () -> Sealer.fromBase64("c2hvcnQ="));
    String key = Sealer.newKey();
    String urlSafe = key.replace('+', '-').replace('/', '_');
    byte[] sealed = Sealer.fromBase64(key).seal("x", "k");
    assertEquals("x", Sealer.fromBase64(urlSafe).open(sealed, "k"));
    assertNotEquals(Sealer.newKey(), Sealer.newKey());
  }
}
