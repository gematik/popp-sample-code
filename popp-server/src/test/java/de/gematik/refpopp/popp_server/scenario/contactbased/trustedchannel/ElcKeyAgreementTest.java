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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.gematik.openhealth.crypto.BrainpoolP256r1KeyPair;
import de.gematik.openhealth.crypto.CryptoException;
import de.gematik.openhealth.crypto.Openhealth_cryptoKt;
import de.gematik.refpopp.popp_server.certificates.CertificateProviderService;
import de.gematik.refpopp.popp_server.certificates.CvcFactory;
import java.io.IOException;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.stream.Stream;
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.asn1.sec.ECPrivateKey;
import org.bouncycastle.asn1.sec.SECObjectIdentifiers;
import org.bouncycastle.asn1.teletrust.TeleTrusTNamedCurves;
import org.bouncycastle.asn1.teletrust.TeleTrusTObjectIdentifiers;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.util.ReflectionTestUtils;

class ElcKeyAgreementTest {
  private static final String SESSION = "transport::request";
  private static final HexFormat HEX = HexFormat.of();
  private static final String CARD_EPHEMERAL = HEX.formatHex(publicKey(3));
  private ElcKeyAgreement sut;
  private BrainpoolP256r1KeyPair ephemeralKeyPair;
  private byte[] ephemeralPrivateKey;

  @BeforeEach
  void setUp() throws Exception {
    ephemeralPrivateKey = scalar(4);
    ephemeralKeyPair = mock(BrainpoolP256r1KeyPair.class);
    when(ephemeralKeyPair.privateKey()).thenReturn(ephemeralPrivateKey);
    when(ephemeralKeyPair.publicKey()).thenReturn(publicKey(4));
    sut = new ElcKeyAgreement(privateKeyDer(2), publicKey(2), () -> ephemeralKeyPair);
  }

  @AfterEach
  void tearDown() {
    sut.destroy();
  }

  @Test
  void nativeEckaReturnsTheIndependentBrainpoolXCoordinates() throws Exception {
    assertThat(Openhealth_cryptoKt.brainpoolP256r1Ecdh(scalar(4), publicKey(1)))
        .isEqualTo(xCoordinate(4));
    assertThat(Openhealth_cryptoKt.brainpoolP256r1Ecdh(scalar(2), publicKey(3)))
        .isEqualTo(xCoordinate(6));
  }

  @Test
  void derivesKeysInServerRoleOrderAndErasesEphemeralPrivateBytes() throws Exception {
    try (final var context = sut.establish(SESSION, publicKey(1), response())) {
      assertThat(context.sessionId()).isEqualTo(SESSION);
      assertThat(context.serverEphemeralPublicKey()).isEqualTo(publicKey(4));
      final var digest = MessageDigest.getInstance("SHA-1");
      final var kd = HEX.formatHex(xCoordinate(4)) + HEX.formatHex(xCoordinate(6));
      assertThat(context.encryptionKey())
          .isEqualTo(Arrays.copyOf(digest.digest(HEX.parseHex(kd + "00000001")), 16));
      assertThat(context.macKey())
          .isEqualTo(Arrays.copyOf(digest.digest(HEX.parseHex(kd + "00000002")), 16));
      assertThat(context.sendSequenceCounter()).containsOnly((byte) 0).hasSize(16);
    }
    verify(ephemeralKeyPair).close();
    assertThat(ephemeralPrivateKey).containsOnly((byte) 0);
  }

  @Test
  void matchesFixedCosKdfVector() throws Exception {
    final byte[] kd = new byte[64];
    for (int i = 0; i < kd.length; i++) {
      kd[i] = (byte) i;
    }
    try (final var context =
        ElcKeyAgreement.deriveSessionKeys(
            SESSION, publicKey(4), Arrays.copyOf(kd, 32), Arrays.copyOfRange(kd, 32, 64))) {
      assertThat(HEX.formatHex(context.encryptionKey()))
          .isEqualTo("1db18bef562ad26039984324c9fc665f");
      assertThat(HEX.formatHex(context.macKey())).isEqualTo("083e117b98c16721ea8df778b65f9a3b");
    }
  }

  @Test
  void generatesFreshKeysForEveryRequestIncludingReusedLogicalIds() throws Exception {
    final var realGenerator =
        new ElcKeyAgreement(
            privateKeyDer(2), publicKey(2), Openhealth_cryptoKt::generateBrainpoolP256r1KeyPair);
    try (final var first = realGenerator.establish(SESSION, publicKey(1), response());
        final var second = realGenerator.establish(SESSION, publicKey(1), response())) {
      assertThat(first.serverEphemeralPublicKey()).isNotEqualTo(second.serverEphemeralPublicKey());
      assertThat(first.encryptionKey()).isNotEqualTo(second.encryptionKey());
      assertThat(first.macKey()).isNotEqualTo(second.macKey());
    } finally {
      realGenerator.destroy();
    }
  }

  @Test
  void acceptsCompleteBerLongFormLengthsWithoutChangingThePublicKey() throws Exception {
    try (final var context =
        sut.establish(SESSION, publicKey(1), HEX.parseHex("7c8144858141" + CARD_EPHEMERAL))) {
      assertThat(context.serverEphemeralPublicKey()).isEqualTo(publicKey(4));
    }
  }

  @ParameterizedTest
  @MethodSource("invalidResponses")
  void rejectsMissingAmbiguousMalformedAndInvalidCardPoints(final String response) {
    final var cardPublicKey = publicKey(1);
    final var responseBytes = HEX.parseHex(response);
    assertThatThrownBy(() -> sut.establish(SESSION, cardPublicKey, responseBytes))
        .isInstanceOfAny(IllegalArgumentException.class, IOException.class);
    org.mockito.Mockito.verifyNoInteractions(ephemeralKeyPair);
  }

  static Stream<String> invalidResponses() {
    return Stream.of(
        "",
        "9000",
        "7c00",
        "7c438641" + CARD_EPHEMERAL,
        "7c81868541" + CARD_EPHEMERAL + "8541" + CARD_EPHEMERAL,
        "7c458541" + CARD_EPHEMERAL + "8000",
        "7c45a5430441" + CARD_EPHEMERAL,
        "7c438541" + CARD_EPHEMERAL + "9000",
        "7c43854104",
        "7c03850100",
        "7c43854104" + "00".repeat(64),
        "7c238521"
            + HEX.formatHex(
                TeleTrusTNamedCurves.getByName("brainpoolP256r1").getG().getEncoded(true)),
        "7c438541"
            + HEX.formatHex(
                org.bouncycastle.asn1.sec.SECNamedCurves.getByName("secp256r1")
                    .getG()
                    .getEncoded(false)));
  }

  @Test
  void rejectsInvalidStaticCardPoint() {
    final var responseBytes = response();
    assertThatThrownBy(() -> sut.establish(SESSION, new byte[65], responseBytes))
        .isInstanceOf(IllegalArgumentException.class);
    org.mockito.Mockito.verifyNoInteractions(ephemeralKeyPair);
  }

  @Test
  void closesAndErasesEphemeralMaterialIfNativeAgreementFails() {
    when(ephemeralKeyPair.privateKey()).thenReturn(new byte[32]);
    final var cardPublicKey = publicKey(1);
    final var responseBytes = response();
    assertThatThrownBy(() -> sut.establish(SESSION, cardPublicKey, responseBytes))
        .isInstanceOf(CryptoException.class);
    verify(ephemeralKeyPair).close();
    assertThat(ephemeralKeyPair.privateKey()).containsOnly((byte) 0);
  }

  @Test
  void rejectsServiceKeyMismatch() throws IOException {
    final var servicePrivateKey = privateKeyDer(2);
    final var servicePublicKey = publicKey(1);
    assertThatThrownBy(
            () -> new ElcKeyAgreement(servicePrivateKey, servicePublicKey, () -> ephemeralKeyPair))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("does not match");
  }

  @Test
  void rejectsOtherServiceKeyCurve() throws Exception {
    final var der =
        new PrivateKeyInfo(
                new AlgorithmIdentifier(
                    X9ObjectIdentifiers.id_ecPublicKey, SECObjectIdentifiers.secp256r1),
                new ECPrivateKey(256, BigInteger.TWO))
            .getEncoded();
    final var servicePublicKey = publicKey(2);
    assertThatThrownBy(() -> new ElcKeyAgreement(der, servicePublicKey, () -> ephemeralKeyPair))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("brainpoolP256r1");
  }

  @Test
  void loadsAndMatchesTheActualConfiguredServiceIdentity() throws Exception {
    final var provider = mock(CertificateProviderService.class);
    try (final var cvc =
        new CvcFactory()
            .create(
                new ClassPathResource("certificates/cvc/80276001011699902101-cvc-flag0.crt")
                    .getContentAsByteArray())) {
      when(provider.getCvEndEntityCertificate()).thenReturn(cvc);
      final var configured =
          new ElcKeyAgreement(
              provider,
              new ClassPathResource(
                  "identities/PoPP26-Server/80276001011699902101-cvc-flag0/80276001011699902101-cvc-flag0.prv"));
      try (final var context = configured.establish(SESSION, publicKey(1), response())) {
        assertThat(context.encryptionKey()).hasSize(16);
        assertThat(context.macKey()).hasSize(16);
      } finally {
        configured.destroy();
      }
    }
  }

  @Test
  void erasesStaticKeyOnShutdownAndRejectsFurtherUse() {
    final var key = (byte[]) ReflectionTestUtils.getField(sut, "staticPrivateKey");
    final var cardPublicKey = publicKey(1);
    final var responseBytes = response();
    sut.destroy();
    assertThat(key).containsOnly((byte) 0);
    assertThatThrownBy(() -> sut.establish(SESSION, cardPublicKey, responseBytes))
        .isInstanceOf(IllegalStateException.class);
  }

  private static byte[] privateKeyDer(final int scalar) throws IOException {
    return new PrivateKeyInfo(
            new AlgorithmIdentifier(
                X9ObjectIdentifiers.id_ecPublicKey, TeleTrusTObjectIdentifiers.brainpoolP256r1),
            new ECPrivateKey(256, BigInteger.valueOf(scalar)))
        .getEncoded();
  }

  private static byte[] scalar(final int value) {
    final var scalar = new byte[32];
    scalar[31] = (byte) value;
    return scalar;
  }

  private static byte[] publicKey(final int scalar) {
    return TeleTrusTNamedCurves.getByName("brainpoolP256r1")
        .getG()
        .multiply(BigInteger.valueOf(scalar))
        .normalize()
        .getEncoded(false);
  }

  private static byte[] xCoordinate(final int scalar) {
    return Arrays.copyOfRange(publicKey(scalar), 1, 33);
  }

  private static byte[] response() {
    return HEX.parseHex("7c438541" + CARD_EPHEMERAL);
  }
}
