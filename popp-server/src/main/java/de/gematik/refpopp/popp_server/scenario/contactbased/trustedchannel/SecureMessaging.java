/*
 * Copyright (Date see Readme), gematik GmbH
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * *******
 *
 * For additional notes and disclaimer from gematik and in case of changes by gematik find details in the "Readme" file.
 */

package de.gematik.refpopp.popp_server.scenario.contactbased.trustedchannel;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.Provider;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.smartcardio.CommandAPDU;
import org.bouncycastle.asn1.DEROctetString;
import org.bouncycastle.asn1.DERTaggedObject;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

/**
 * Stateless AES Secure Messaging codec for the contact-based SELECT/READ flow.
 *
 * <p>Protects command APDUs using the COS rules for ISO padding, AES-CBC encryption and an
 * eight-byte truncated AES-CMAC. Response MACs are verified over the received encoded objects
 * before encrypted data is decrypted or released. Authenticated plaintext data is also supported.
 *
 * <p>This class does not establish a trusted channel, own session keys or advance sequence
 * counters. The caller supplies the ELC keys and the counter assigned to each command or response.
 * {@link ElcSessionContext} manages that state, response ordering and accepted status words.
 */
final class SecureMessaging {
  private static final Provider PROVIDER = new BouncyCastleProvider();

  private SecureMessaging() {}

  /**
   * Encodes a plain command APDU as an authenticated Secure Messaging command.
   *
   * <p>Sets the Secure Messaging CLA bits, encrypts nonempty command data into object {@code 87},
   * preserves the original Le field in object {@code 97} and appends the MAC in object {@code 8E}.
   * The supplied counter is used without modification.
   *
   * @param encryptionKey the ELC AES encryption key, Kenc
   * @param macKey the ELC AES-CMAC key, Kmac
   * @param counter the 16-byte send sequence counter reserved for this command
   * @param plain the complete unprotected command APDU, with a CLA from {@code 00} to {@code 03}
   * @return the complete protected command APDU
   * @throws GeneralSecurityException if encryption or MAC calculation fails
   * @throws IOException if a Secure Messaging data object cannot be encoded
   * @throws IllegalArgumentException if the plain APDU is malformed or its CLA is unsupported
   */
  static byte[] protectCommand(
      final byte[] encryptionKey, final byte[] macKey, final byte[] counter, final byte[] plain)
      throws GeneralSecurityException, IOException {
    final var command = new CommandAPDU(plain);
    if (command.getCLA() > 3) {
      throw new IllegalArgumentException("Only plain basic-channel APDUs are supported");
    }
    final var header = Arrays.copyOf(plain, 4);
    header[0] |= 0x0c;
    final var data =
        command.getNc() == 0
            ? new byte[0]
            : tlv(
                0x87,
                concatenate(
                    new byte[] {1},
                    crypt(Cipher.ENCRYPT_MODE, encryptionKey, counter, pad(command.getData()))));
    final var leLength = plain.length > 5 && plain[4] == 0 ? 2 : 1;
    final var le =
        command.getNe() == 0
            ? new byte[0]
            : tlv(0x97, Arrays.copyOfRange(plain, plain.length - leLength, plain.length));
    final var objects = concatenate(data, le);
    final var mac =
        calculateMac(
            macKey, concatenate(counter, objects.length == 0 ? header : pad(header), objects));
    return new CommandAPDU(
            header[0] & 0xff,
            command.getINS(),
            command.getP1(),
            command.getP2(),
            concatenate(objects, tlv(0x8e, mac)),
            command.getNe() == 0 ? 256 : 65536)
        .getBytes();
  }

  /**
   * Authenticates a protected response and returns its unwrapped data.
   *
   * <p>Requires an optional data object ({@code 81} or {@code 87}), a status object ({@code 99/02})
   * and exactly one final MAC object ({@code 8E/08}). The MAC must be valid and the authenticated
   * inner status must match the outer status. Encrypted data is decrypted and ISO-unpadded only
   * after successful authentication. Allowed status words are checked separately by the caller.
   *
   * @param encryptionKey the ELC AES encryption key, Kenc
   * @param macKey the ELC AES-CMAC key, Kmac
   * @param counter the 16-byte send sequence counter reserved for this response
   * @param response the encoded Secure Messaging response body, excluding the outer status bytes
   * @param outerStatus the two outer status bytes, SW1 and SW2
   * @return authenticated plaintext data, or an empty array if no data object is present
   * @throws GeneralSecurityException if the MAC, status comparison, decryption or padding fails
   * @throws IllegalArgumentException if the response objects, lengths or encrypted data are
   *     malformed
   */
  static byte[] unprotectResponse(
      final byte[] encryptionKey,
      final byte[] macKey,
      final byte[] counter,
      final byte[] response,
      final byte[] outerStatus)
      throws GeneralSecurityException {
    final var body = response.clone();
    int offset = 0;
    DataObject data = null;
    if (body.length > 0 && (body[0] == (byte) 0x81 || body[0] == (byte) 0x87)) {
      data = readObject(body, offset);
      if (data.value().length == 0) {
        throw new IllegalArgumentException("Empty secure-messaging data object");
      }
      offset = data.end();
    }
    final var status = readObject(body, offset);
    if (status.tag() != 0x99 || status.value().length != 2) {
      throw new IllegalArgumentException("Expected secure-messaging status object 99/02");
    }
    final var mac = readObject(body, status.end());
    if (mac.tag() != 0x8e || mac.value().length != 8 || mac.end() != body.length) {
      throw new IllegalArgumentException("Expected exactly one final secure-messaging MAC 8E/08");
    }
    final var expected =
        calculateMac(macKey, concatenate(counter, Arrays.copyOf(body, status.end())));
    if (!MessageDigest.isEqual(expected, mac.value())) {
      throw new GeneralSecurityException("Invalid secure-messaging response MAC");
    }
    if (!Arrays.equals(status.value(), outerStatus)) {
      throw new GeneralSecurityException("Inner and outer response status words differ");
    }
    if (data == null) {
      return new byte[0];
    }
    if (data.tag() == 0x81) {
      return data.value();
    }
    final var value = data.value();
    if (value.length < 17 || value[0] != 1 || (value.length - 1) % 16 != 0) {
      throw new IllegalArgumentException("Invalid encrypted response object 87");
    }
    return unpad(
        crypt(
            Cipher.DECRYPT_MODE,
            encryptionKey,
            counter,
            Arrays.copyOfRange(value, 1, value.length)));
  }

  // COS N032.300 mandates IV = AES(Kenc, SSC); ECB encrypts only this single block.
  // CBC payloads use explicit ISO padding before encryption and unpadding after decryption.
  @SuppressWarnings({"java:S3329", "java:S5542"})
  private static byte[] crypt(
      final int mode, final byte[] key, final byte[] counter, final byte[] value)
      throws GeneralSecurityException {
    final var secretKey = new SecretKeySpec(key, "AES");
    final var ecb = Cipher.getInstance("AES/ECB/NoPadding", PROVIDER);
    ecb.init(Cipher.ENCRYPT_MODE, secretKey);
    final var cipher = Cipher.getInstance("AES/CBC/NoPadding", PROVIDER);
    cipher.init(mode, secretKey, new IvParameterSpec(ecb.doFinal(counter)));
    return cipher.doFinal(value);
  }

  private static byte[] calculateMac(final byte[] key, final byte[] value)
      throws GeneralSecurityException {
    final var mac = Mac.getInstance("AESCMAC", PROVIDER);
    mac.init(new SecretKeySpec(key, "AES"));
    final var fullMac = mac.doFinal(pad(value));
    try {
      return Arrays.copyOf(fullMac, 8);
    } finally {
      Arrays.fill(fullMac, (byte) 0);
    }
  }

  private static byte[] pad(final byte[] value) {
    final var padded = Arrays.copyOf(value, ((value.length / 16) + 1) * 16);
    padded[value.length] = (byte) 0x80;
    return padded;
  }

  private static byte[] unpad(final byte[] value) throws GeneralSecurityException {
    int end = value.length - 1;
    while (end >= 0 && value[end] == 0) {
      end--;
    }
    if (end < 0 || value[end] != (byte) 0x80 || value.length - end > 16) {
      throw new GeneralSecurityException("Invalid secure-messaging ISO padding");
    }
    return Arrays.copyOf(value, end);
  }

  private static byte[] tlv(final int tag, final byte[] value) throws IOException {
    return new DERTaggedObject(false, tag & 0x1f, new DEROctetString(value)).getEncoded();
  }

  private static DataObject readObject(final byte[] value, final int start) {
    if (start + 2 > value.length) {
      throw new IllegalArgumentException("Missing or truncated secure-messaging object");
    }
    final int tag = value[start] & 0xff;
    int offset = start + 1;
    int length = value[offset++] & 0xff;
    if (length >= 0x80) {
      final int octets = length & 0x7f;
      if (octets < 1 || octets > 2 || offset + octets > value.length) {
        throw new IllegalArgumentException("Invalid secure-messaging length");
      }
      length = value[offset++] & 0xff;
      if (octets == 2) {
        length = (length << 8) | (value[offset++] & 0xff);
      }
      if (length < 128 || (octets == 2 && length < 256)) {
        throw new IllegalArgumentException("Non-minimal COS secure-messaging length");
      }
    }
    if (length > value.length - offset) {
      throw new IllegalArgumentException("Truncated secure-messaging value");
    }
    return new DataObject(tag, Arrays.copyOfRange(value, offset, offset + length), offset + length);
  }

  private static byte[] concatenate(final byte[]... values) {
    final var result = new ByteArrayOutputStream();
    for (final var value : values) {
      result.writeBytes(value);
    }
    return result.toByteArray();
  }

  private record DataObject(int tag, byte[] value, int end) {
    @Override
    public boolean equals(final Object obj) {
      return obj
              instanceof DataObject(final int otherTag, final byte[] otherValue, final int otherEnd)
          && tag == otherTag
          && end == otherEnd
          && Arrays.equals(value, otherValue);
    }

    @Override
    public int hashCode() {
      return 31 * (31 * tag + Arrays.hashCode(value)) + end;
    }

    @Override
    public String toString() {
      return "DataObject[tag=" + tag + ", value=" + Arrays.toString(value) + ", end=" + end + "]";
    }
  }
}
