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

package de.gematik.refpopp.popp_server.certificates;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import de.gematik.pki.gemlibpki.commons.error.ErrorCode;
import de.gematik.pki.gemlibpki.commons.exception.GemPkiException;
import de.gematik.pki.gemlibpki.commons.exception.GemPkiRuntimeException;
import de.gematik.pki.gemlibpki.commons.ocsp.OcspRequestGenerator;
import de.gematik.pki.gemlibpki.commons.ocsp.OcspResponseGenerator;
import de.gematik.pki.gemlibpki.commons.ocsp.OcspResponseGenerator.CertificateIdGeneration;
import de.gematik.pki.gemlibpki.commons.ocsp.OcspResponseGenerator.OcspResponseGeneratorBuilder;
import de.gematik.pki.gemlibpki.commons.utils.P12Container;
import de.gematik.poppcommons.api.enums.BdeErrorCode;
import de.gematik.poppcommons.api.exceptions.ScenarioException;
import de.gematik.refpopp.popp_server.certificates.EhcTslTestFixture.Service;
import eu.europa.esig.dss.spi.x509.revocation.ocsp.OCSPRespStatus;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.function.Consumer;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.AccessDescription;
import org.bouncycastle.asn1.x509.AuthorityInformationAccess;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.CRLReason;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.cert.ocsp.BasicOCSPRespBuilder;
import org.bouncycastle.cert.ocsp.CertificateID;
import org.bouncycastle.cert.ocsp.CertificateStatus;
import org.bouncycastle.cert.ocsp.OCSPResp;
import org.bouncycastle.cert.ocsp.OCSPRespBuilder;
import org.bouncycastle.cert.ocsp.RespID;
import org.bouncycastle.cert.ocsp.RevokedStatus;
import org.bouncycastle.cert.ocsp.UnknownStatus;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.bc.BcDigestCalculatorProvider;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class EhcOcspVerifierTest {

  private static final String SESSION_ID = "session-1";
  private static final String URL = "http://ocsp.example.invalid/status";
  private static final BouncyCastleProvider BC = new BouncyCastleProvider();

  private MutableClock clock;
  private P12Container ca;
  private P12Container ee;
  private P12Container ocspSigner;
  private EhcIssuingCaTslService tslService;
  private final Deque<Answer> answers = new ArrayDeque<>();
  private final List<String> queriedUrls = new ArrayList<>();
  private EhcOcspVerifier sut;

  @FunctionalInterface
  private interface Answer {
    OCSPResp get() throws Exception;
  }

  @BeforeEach
  void setUp() throws Exception {
    clock = new MutableClock(Instant.now());
    ca = certificate("CN=Test eGK CA", null, true, null, days(-1), days(3650));
    ee = certificate("CN=Test CH.AUT", ca, false, URL, days(-1), days(365));
    tslService = mock(EhcIssuingCaTslService.class);
    trust(certificate("CN=Test OCSP signer", ca, false, null, days(-1), days(365)));
    sut = new EhcOcspVerifier(tslService, this::respond, clock);
  }

  @Test
  void acceptsAGoodResponseOfATslOcspSigner() {
    assertThatCode(this::verify).doesNotThrowAnyException();

    assertThat(queriedUrls).containsExactly(URL);
  }

  @Test
  void skipsTheCheckWithoutQueryingWhenSwitchedOff() {
    answer(() -> response(new RevokedStatus(date(days(-1)), CRLReason.keyCompromise)));
    sut = new EhcOcspVerifier(tslService, this::respond, clock, false);

    assertThatCode(this::verify).doesNotThrowAnyException();

    assertThat(queriedUrls).isEmpty();
  }

  @Test
  void acceptsAGoodResponseWithoutCertHash() {
    answer(() -> response(CertificateStatus.GOOD, builder -> builder.withCertHash(false)));

    assertThatCode(this::verify).doesNotThrowAnyException();
  }

  @Test
  void acceptsAGoodResponseWithAnUnrelatedCertHash() {
    answer(() -> response(CertificateStatus.GOOD, builder -> builder.validCertHash(false)));

    assertThatCode(this::verify).doesNotThrowAnyException();
  }

  @Test
  void rejectsARevokedCertificate() {
    answer(() -> response(new RevokedStatus(date(days(-1)), CRLReason.keyCompromise)));

    assertRejectedWith(ErrorCode.SW_1047_CERT_REVOKED);
  }

  @Test
  void rejectsAnUnknownCertificate() {
    answer(() -> response(new UnknownStatus()));

    assertRejectedWith(ErrorCode.TW_1044_CERT_UNKNOWN);
  }

  @Test
  void rejectsAResponseOfASignerThatIsNotInTheTsl() throws Exception {
    when(tslService.getOcspServices()).thenReturn(List.of());

    assertRejectedWith(ErrorCode.SE_1030_OCSP_CERT_MISSING);
  }

  @Test
  void rejectsAResponseOfAnExpiredTslOcspSigner() throws Exception {
    trust(certificate("CN=Expired OCSP signer", ca, false, null, days(-30), days(-1)));

    assertRejectedWith(ErrorCode.SE_1030_OCSP_CERT_MISSING);
  }

  @Test
  void rejectsAResponseWithAnInvalidSignature() {
    answer(() -> response(CertificateStatus.GOOD, builder -> builder.validSignature(false)));

    assertRejectedWith(ErrorCode.SE_1031_OCSP_SIGNATURE_ERROR);
  }

  @Test
  void rejectsAResponseWithoutSignerCertificate() {
    answer(this::responseWithoutCertificates);

    assertRejectedWith(ErrorCode.SE_1031_OCSP_SIGNATURE_ERROR);
  }

  @Test
  void rejectsAResponseForAnotherCertificate() {
    answer(
        () ->
            response(
                CertificateStatus.GOOD,
                builder ->
                    builder.certificateIdGeneration(
                        CertificateIdGeneration.INVALID_CERTID_SERIAL_NUMBER)));

    assertRejectedWith(ErrorCode.TE_1029_OCSP_CHECK_REVOCATION_ERROR);
  }

  @ParameterizedTest
  @ValueSource(longs = {-719, 4})
  void acceptsAResponseProducedWithinTheToleranceOf12HoursAndFiveMinutes(final long minutes) {
    answer(() -> response(CertificateStatus.GOOD, builder -> producedAt(builder, minutes)));

    assertThatCode(this::verify).doesNotThrowAnyException();
  }

  @ParameterizedTest
  @ValueSource(longs = {-721, 6})
  void rejectsAResponseProducedOutsideTheToleranceOf12HoursAndFiveMinutes(final long minutes) {
    answer(() -> response(CertificateStatus.GOOD, builder -> producedAt(builder, minutes)));

    assertRejectedWith(ErrorCode.TE_1029_OCSP_CHECK_REVOCATION_ERROR);
  }

  @ParameterizedTest
  @CsvSource({
    "TE_1029_OCSP_CHECK_REVOCATION_ERROR, OCSP_NOTREACHABLE",
    "TE_1032_OCSP_NOT_AVAILABLE, OCSP_TIMEOUT"
  })
  void reportsAnUnavailableResponderWithoutRetrying(
      final ErrorCode transportError, final BdeErrorCode expected) {
    answer(() -> failure(transportError));

    assertUnavailable(expected);
    assertThat(queriedUrls).hasSize(1);
  }

  @Test
  void reportsAnUnreadableResponseAsUnavailable() {
    answer(
        () -> {
          throw new GemPkiRuntimeException("unreadable");
        });

    assertUnavailable(BdeErrorCode.OCSP_NOTREACHABLE);
  }

  @Test
  void retriesAResponderStatusErrorUpToThreeTimes() {
    answer(this::statusError, this::statusError, this::statusError, this::good);

    assertThatCode(this::verify).doesNotThrowAnyException();
    assertThat(queriedUrls).hasSize(4);
  }

  @Test
  void pausesTheResponderForFiveMinutesAfterRepeatedStatusErrors() {
    answer(this::statusError);

    assertUnavailable(BdeErrorCode.OCSP_NOTREACHABLE);
    assertThat(queriedUrls).hasSize(4);

    clock.advance(Duration.ofMinutes(4));
    assertUnavailable(BdeErrorCode.OCSP_NOTREACHABLE);
    assertThat(queriedUrls).hasSize(4);

    clock.advance(Duration.ofMinutes(1));
    answer(this::good);
    assertThatCode(this::verify).doesNotThrowAnyException();
    assertThat(queriedUrls).hasSize(5);
  }

  @Test
  void usesAValidResponseInsteadOfQueryingAgain() {
    assertThatCode(this::verify).doesNotThrowAnyException();
    assertThatCode(this::verify).doesNotThrowAnyException();

    assertThat(queriedUrls).hasSize(1);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void queriesAgainOnceTheCachedResponseIsOlderThan12Hours(final boolean purge) {
    assertThatCode(this::verify).doesNotThrowAnyException();

    clock.advance(Duration.ofHours(11).plusMinutes(58));
    sut.purgeExpired();
    assertThatCode(this::verify).doesNotThrowAnyException();
    assertThat(queriedUrls).hasSize(1);

    clock.advance(Duration.ofMinutes(3));
    if (purge) {
      sut.purgeExpired();
    }
    assertThatCode(this::verify).doesNotThrowAnyException();
    assertThat(queriedUrls).hasSize(2);
  }

  @Test
  void doesNotCacheARevokedCertificate() {
    answer(() -> response(new RevokedStatus(date(days(-1)), CRLReason.keyCompromise)));
    assertRejectedWith(ErrorCode.SW_1047_CERT_REVOKED);

    answer(this::good);

    assertThatCode(this::verify).doesNotThrowAnyException();
    assertThat(queriedUrls).hasSize(2);
  }

  @Test
  void rejectsACertificateWithoutOcspUrlWithoutQuerying() throws Exception {
    final var withoutUrl = certificate("CN=No AIA", ca, false, null, days(-1), days(365));
    final var certificate = withoutUrl.getCertificate();
    final var issuer = ca.getCertificate();

    assertThatThrownBy(() -> sut.verify(certificate, issuer, SESSION_ID))
        .isInstanceOfSatisfying(
            GemPkiException.class,
            error ->
                assertThat(error.getError())
                    .isEqualTo(ErrorCode.TE_1026_SERVICESUPPLYPOINT_MISSING));
    assertThat(queriedUrls).isEmpty();
  }

  @Test
  void failsClosedWithoutAValidTsl() throws Exception {
    when(tslService.getOcspServices()).thenThrow(new CertificateException("No valid TSL"));

    assertThatThrownBy(this::verify).isInstanceOf(CertificateException.class);
  }

  private void verify() throws GeneralSecurityException, GemPkiException {
    sut.verify(ee.getCertificate(), ca.getCertificate(), SESSION_ID);
  }

  private void assertRejectedWith(final ErrorCode expected) {
    assertThatThrownBy(this::verify)
        .isInstanceOfSatisfying(
            GemPkiException.class, error -> assertThat(error.getError()).isEqualTo(expected));
  }

  private void assertUnavailable(final BdeErrorCode expected) {
    assertThatThrownBy(this::verify)
        .isInstanceOfSatisfying(
            ScenarioException.class, error -> assertThat(error.getErrorCode()).isEqualTo(expected));
  }

  private void trust(final P12Container signer) throws Exception {
    ocspSigner = signer;
    when(tslService.getOcspServices())
        .thenReturn(
            List.of(EhcTslTestFixture.toTspService(Service.ocspSigner(signer.getCertificate()))));
  }

  private void answer(final Answer... newAnswers) {
    answers.clear();
    answers.addAll(List.of(newAnswers));
  }

  /** Plays the answers in order and repeats the last one. */
  private OCSPResp respond(
      final X509Certificate certificate, final X509Certificate issuer, final String url)
      throws GemPkiException {
    queriedUrls.add(url);
    final var answer = answers.size() > 1 ? answers.poll() : answers.peekFirst();
    try {
      return answer == null ? good() : answer.get();
    } catch (final Exception e) {
      if (e instanceof GemPkiException gemPkiException) {
        throw gemPkiException;
      }
      if (e instanceof RuntimeException runtimeException) {
        throw runtimeException;
      }
      throw new IllegalStateException(e);
    }
  }

  private static OCSPResp failure(final ErrorCode error) throws GemPkiException {
    throw new GemPkiException("PoPP-Service", error);
  }

  private OCSPResp good() {
    return response(CertificateStatus.GOOD);
  }

  private OCSPResp statusError() {
    return response(
        CertificateStatus.GOOD,
        builder -> builder.respStatus(OCSPRespStatus.TRY_LATER).withResponseBytes(false));
  }

  private OCSPResp response(final CertificateStatus status) {
    return response(status, builder -> {});
  }

  private OCSPResp response(
      final CertificateStatus status, final Consumer<OcspResponseGeneratorBuilder> customizer) {
    final var now = ZonedDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    final var builder =
        OcspResponseGenerator.builder().signer(ocspSigner).producedAt(now).thisUpdate(now);
    customizer.accept(builder);
    return builder
        .build()
        .generate(
            OcspRequestGenerator.generateSingleOcspRequest(
                ee.getCertificate(), ca.getCertificate()),
            ee.getCertificate(),
            ca.getCertificate(),
            status);
  }

  private void producedAt(final OcspResponseGeneratorBuilder builder, final long minutes) {
    builder.producedAt(
        ZonedDateTime.ofInstant(clock.instant().plus(Duration.ofMinutes(minutes)), ZoneOffset.UTC));
  }

  private OCSPResp responseWithoutCertificates() throws Exception {
    final var issuer = new JcaX509CertificateHolder(ca.getCertificate());
    final var certificateId =
        new CertificateID(
            new BcDigestCalculatorProvider().get(CertificateID.HASH_SHA1),
            issuer,
            ee.getCertificate().getSerialNumber());
    final var responder =
        new BasicOCSPRespBuilder(
            new RespID(
                new X500Name(ocspSigner.getCertificate().getSubjectX500Principal().getName())));
    responder.addResponse(certificateId, CertificateStatus.GOOD);
    final var basic =
        responder.build(
            new JcaContentSignerBuilder("SHA256withECDSA")
                .setProvider(BC)
                .build(ocspSigner.getPrivateKey()),
            new X509CertificateHolder[0],
            date(clock.instant()));
    return new OCSPRespBuilder().build(OCSPRespBuilder.SUCCESSFUL, basic);
  }

  private Instant days(final long days) {
    return clock.instant().plus(Duration.ofDays(days));
  }

  private static Date date(final Instant instant) {
    return Date.from(instant);
  }

  private static P12Container certificate(
      final String subject,
      final P12Container issuer,
      final boolean authority,
      final String ocspUrl,
      final Instant notBefore,
      final Instant notAfter)
      throws Exception {
    final var generator = KeyPairGenerator.getInstance("EC", BC);
    generator.initialize(new ECGenParameterSpec("brainpoolP256r1"));
    final var keys = generator.generateKeyPair();
    final var builder =
        new JcaX509v3CertificateBuilder(
            issuer == null
                ? new X500Name(subject)
                : X500Name.getInstance(
                    issuer.getCertificate().getSubjectX500Principal().getEncoded()),
            BigInteger.valueOf(System.nanoTime()),
            date(notBefore),
            date(notAfter),
            new X500Name(subject),
            keys.getPublic());
    builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(authority));
    if (ocspUrl != null) {
      builder.addExtension(
          Extension.authorityInfoAccess,
          false,
          new AuthorityInformationAccess(
              AccessDescription.id_ad_ocsp,
              new GeneralName(GeneralName.uniformResourceIdentifier, ocspUrl)));
    }
    final var certificate =
        new JcaX509CertificateConverter()
            .setProvider(BC)
            .getCertificate(
                builder.build(
                    new JcaContentSignerBuilder("SHA256withECDSA")
                        .setProvider(BC)
                        .build(issuer == null ? keys.getPrivate() : issuer.getPrivateKey())));
    return new P12Container(certificate, keys.getPrivate());
  }

  private static final class MutableClock extends Clock {
    private Instant now;

    private MutableClock(final Instant now) {
      this.now = now;
    }

    private void advance(final Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(final ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
