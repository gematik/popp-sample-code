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

import de.gematik.openhealth.crypto.BrainpoolP256r1KeyPair;
import de.gematik.openhealth.crypto.CryptoException;
import de.gematik.openhealth.crypto.Openhealth_cryptoKt;
import de.gematik.refpopp.popp_server.certificates.CertificateProviderService;
import de.gematik.refpopp.popp_server.certificates.CvCertificateSupport;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import org.bouncycastle.asn1.ASN1OctetString;
import org.bouncycastle.asn1.ASN1Primitive;
import org.bouncycastle.asn1.ASN1Sequence;
import org.bouncycastle.asn1.ASN1TaggedObject;
import org.bouncycastle.asn1.BERTags;
import org.bouncycastle.asn1.teletrust.TeleTrusTNamedCurves;
import org.bouncycastle.crypto.params.ECDomainParameters;
import org.bouncycastle.crypto.params.ECPrivateKeyParameters;
import org.bouncycastle.crypto.util.PrivateKeyFactory;
import org.bouncycastle.util.BigIntegers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * Derives request-bound ELC session keys for the contact-based brainpoolP256r1 card flow.
 *
 * <p>Validates the configured static service private key against its CVC public key and generates a
 * fresh ephemeral service key pair for each request. The validated card CVC public key and the
 * card's GENERAL AUTHENTICATE step 1 response are used to derive the AES encryption and MAC keys
 * according to the COS ELC key-derivation rules.
 *
 * <p>Temporary private-key exports and shared-secret buffers owned by this class are overwritten
 * after use, and native ephemeral key-pair handles are closed. The returned {@link
 * ElcSessionContext} owns the derived request keys. This class neither transmits APDUs nor
 * authenticates Secure Messaging responses; key derivation alone does not prove card possession.
 */
@Component
public class ElcKeyAgreement {
  private static final ECDomainParameters DOMAIN =
      new ECDomainParameters(TeleTrusTNamedCurves.getByName("brainpoolP256r1"));

  private final byte[] staticPrivateKey;
  private final EphemeralKeyGenerator ephemeralKeyGenerator;
  private boolean closed;

  /**
   * Loads and validates the configured static service identity used for ELC key agreement.
   *
   * @param certificateProvider provides the service CVC whose public key must match the private key
   * @param privateKeyResource the classpath resource containing the PKCS#8-encoded service private
   *     key
   * @throws IOException if the private-key resource cannot be read or its encoding cannot be parsed
   * @throws IllegalArgumentException if the key uses an unsupported curve or does not match the CVC
   */
  @Autowired
  public ElcKeyAgreement(
      final CertificateProviderService certificateProvider,
      @Value("${certificates.cvc-popp-service-private-key}")
          final ClassPathResource privateKeyResource)
      throws IOException {
    final var privateKeyDer = privateKeyResource.getContentAsByteArray();
    try {
      staticPrivateKey =
          parsePrivateKey(
              privateKeyDer,
              CvCertificateSupport.publicKeyBytes(certificateProvider.getCvEndEntityCertificate()));
    } finally {
      Arrays.fill(privateKeyDer, (byte) 0);
    }
    ephemeralKeyGenerator = Openhealth_cryptoKt::generateBrainpoolP256r1KeyPair;
  }

  /**
   * Creates key agreement with explicit identity material and an injectable ephemeral-key
   * generator.
   *
   * @param privateKeyDer the PKCS#8-encoded static service private key
   * @param staticPublicKey the matching uncompressed brainpoolP256r1 service public key
   * @param ephemeralKeyGenerator generates fresh ephemeral key pairs, allowing controlled test
   *     inputs
   * @throws IOException if the private-key encoding cannot be parsed
   * @throws IllegalArgumentException if the identity uses unsupported or mismatching keys
   */
  ElcKeyAgreement(
      final byte[] privateKeyDer,
      final byte[] staticPublicKey,
      final EphemeralKeyGenerator ephemeralKeyGenerator)
      throws IOException {
    staticPrivateKey = parsePrivateKey(privateKeyDer, staticPublicKey);
    this.ephemeralKeyGenerator = ephemeralKeyGenerator;
  }

  /**
   * Derives a new ELC context from the validated card identity and its ephemeral public key.
   *
   * <p>Requires the GENERAL AUTHENTICATE response template {@code 7C} to contain exactly one
   * primitive {@code 85} public-key object. Both card public keys must be valid, uncompressed
   * 65-byte brainpoolP256r1 points. CVC trust validation must have been performed by the caller.
   *
   * <p>The caller owns the returned context and is responsible for storing and closing it.
   * Temporary key material is released on both success and failure.
   *
   * @param sessionId the identifier of the logical request that owns the derived keys
   * @param cardPublicKey the public key from the previously validated card CVC
   * @param response the GENERAL AUTHENTICATE step 1 response data, excluding the status bytes
   * @return a context containing the service ephemeral public key, Kenc, Kmac and a zero SSC
   * @throws IOException if the response's ASN.1 encoding cannot be parsed
   * @throws CryptoException if ephemeral-key generation or ECDH fails
   * @throws NoSuchAlgorithmException if SHA-1 is unavailable for the COS key derivation
   * @throws IllegalArgumentException if a card public key or the response structure is invalid
   * @throws IllegalStateException if this service's static key has already been destroyed
   */
  public ElcSessionContext establish(
      final String sessionId, final byte[] cardPublicKey, final byte[] response)
      throws IOException, CryptoException, NoSuchAlgorithmException {
    validatePublicKey(cardPublicKey);
    final var cardEphemeralPublicKey = readCardEphemeralPublicKey(response);
    final var servicePrivateKey = copyStaticPrivateKey();
    try (final var ephemeralKeyPair = ephemeralKeyGenerator.generate()) {
      final var ephemeralPrivateKey = ephemeralKeyPair.privateKey();
      byte[] k1 = null;
      byte[] k2 = null;
      try {
        k1 = Openhealth_cryptoKt.brainpoolP256r1Ecdh(ephemeralPrivateKey, cardPublicKey);
        k2 = Openhealth_cryptoKt.brainpoolP256r1Ecdh(servicePrivateKey, cardEphemeralPublicKey);
        return deriveSessionKeys(sessionId, ephemeralKeyPair.publicKey(), k1, k2);
      } finally {
        Arrays.fill(ephemeralPrivateKey, (byte) 0);
        erase(k1);
        erase(k2);
      }
    } finally {
      Arrays.fill(servicePrivateKey, (byte) 0);
    }
  }

  private static byte[] readCardEphemeralPublicKey(final byte[] response) throws IOException {
    if (response == null || response.length == 0 || response[0] != 0x7c) {
      throw new IllegalArgumentException("Expected GENERAL AUTHENTICATE response template 7C");
    }
    final var template = ASN1TaggedObject.getInstance(ASN1Primitive.fromByteArray(response));
    final var fields = ASN1Sequence.getInstance(template.getBaseUniversal(false, BERTags.SEQUENCE));
    if (fields.size() != 1) {
      throw new IllegalArgumentException("Expected exactly one ephemeral public key in 7C");
    }
    final var field = fields.getObjectAt(0).toASN1Primitive();
    if (field.getEncoded()[0] != (byte) 0x85) {
      throw new IllegalArgumentException("Expected primitive ephemeral public key 85");
    }
    final var publicKey =
        ASN1OctetString.getInstance(ASN1TaggedObject.getInstance(field), false).getOctets();
    validatePublicKey(publicKey);
    return publicKey;
  }

  private static void validatePublicKey(final byte[] publicKey) {
    if (publicKey == null || publicKey.length != 65 || publicKey[0] != 0x04) {
      throw new IllegalArgumentException("Expected a 65-byte uncompressed brainpoolP256r1 point");
    }
    final var point = DOMAIN.getCurve().decodePoint(publicKey);
    if (point.isInfinity() || !point.isValid()) {
      throw new IllegalArgumentException("Invalid brainpoolP256r1 point");
    }
  }

  private static byte[] parsePrivateKey(final byte[] privateKeyDer, final byte[] publicKey)
      throws IOException {
    final var key = PrivateKeyFactory.createKey(privateKeyDer);
    if (!(key instanceof ECPrivateKeyParameters ecKey) || !DOMAIN.equals(ecKey.getParameters())) {
      throw new IllegalArgumentException("Service CVC private key must use brainpoolP256r1");
    }
    validatePublicKey(publicKey);
    if (!Arrays.equals(
        DOMAIN.getG().multiply(ecKey.getD()).normalize().getEncoded(false), publicKey)) {
      throw new IllegalArgumentException("Service CVC private key does not match its public key");
    }
    return BigIntegers.asUnsignedByteArray(32, ecKey.getD());
  }

  /**
   * Applies the COS AES-128 key derivation to the two ordered ELC shared secrets.
   *
   * <p>Kenc and Kmac are the first 16 bytes of {@code SHA-1(K1 || K2 || 00000001)} and {@code
   * SHA-1(K1 || K2 || 00000002)}, respectively. Temporary derived-key buffers are overwritten after
   * the context has copied them; the supplied shared-secret buffers remain caller-owned.
   *
   * @param sessionId the identifier of the logical request
   * @param serverEphemeralPublicKey the public key corresponding to this request's service key pair
   * @param k1 the 32-byte ECDH x-coordinate from the ephemeral service key and static card public
   *     key
   * @param k2 the 32-byte ECDH x-coordinate from the static service key and ephemeral card public
   *     key
   * @return the request context with AES-128 keys and an initially zero send sequence counter
   * @throws NoSuchAlgorithmException if SHA-1 is unavailable
   * @throws IllegalArgumentException if either shared secret is not 32 bytes long
   */
  @SuppressWarnings({"java:S2093", "java:S4790"}) // SHA-1 is mandated by gemSpec_COS N001.500
  static ElcSessionContext deriveSessionKeys(
      final String sessionId,
      final byte[] serverEphemeralPublicKey,
      final byte[] k1,
      final byte[] k2)
      throws NoSuchAlgorithmException {
    if (k1.length != 32 || k2.length != 32) {
      throw new IllegalArgumentException("ELC shared secrets must be 32-byte x-coordinates");
    }
    final var digest = MessageDigest.getInstance("SHA-1");
    final var encryptionKey = deriveKey(digest, k1, k2, (byte) 1);
    final var macKey = deriveKey(digest, k1, k2, (byte) 2);
    try {
      return new ElcSessionContext(sessionId, serverEphemeralPublicKey, encryptionKey, macKey);
    } finally {
      Arrays.fill(encryptionKey, (byte) 0);
      Arrays.fill(macKey, (byte) 0);
    }
  }

  private static byte[] deriveKey(
      final MessageDigest digest, final byte[] k1, final byte[] k2, final byte counter) {
    digest.update(k1);
    digest.update(k2);
    final var hash = digest.digest(new byte[] {0, 0, 0, counter});
    try {
      return Arrays.copyOf(hash, 16);
    } finally {
      Arrays.fill(hash, (byte) 0);
    }
  }

  private synchronized byte[] copyStaticPrivateKey() {
    if (closed) {
      throw new IllegalStateException("ELC key agreement has been closed");
    }
    return staticPrivateKey.clone();
  }

  /**
   * Overwrites the retained static private-key buffer and prevents further key derivation.
   *
   * <p>Request contexts and private-key copies already acquired by running requests have separate
   * owners and cleanup lifecycles.
   */
  @PreDestroy
  synchronized void destroy() {
    Arrays.fill(staticPrivateKey, (byte) 0);
    closed = true;
  }

  private static void erase(final byte[] value) {
    if (value != null) {
      Arrays.fill(value, (byte) 0);
    }
  }

  /** Supplies fresh native brainpoolP256r1 key pairs for individual ELC requests. */
  @FunctionalInterface
  interface EphemeralKeyGenerator {
    /**
     * Generates a key pair whose native handle must be closed by the caller.
     *
     * @return a fresh ephemeral brainpoolP256r1 key pair
     * @throws CryptoException if key generation fails
     */
    BrainpoolP256r1KeyPair generate() throws CryptoException;
  }
}
