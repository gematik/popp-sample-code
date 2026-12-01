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

import static de.gematik.pki.gemlibpki.commons.certificate.CertificateProfile.CERT_PROFILE_C_CH_AUT_ECC;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import de.gematik.openhealth.asn1.CvCertificate;
import de.gematik.pki.gemlibpki.commons.error.ErrorCode;
import de.gematik.pki.gemlibpki.commons.exception.GemPkiException;
import de.gematik.poppcommons.api.enums.BdeErrorCode;
import de.gematik.poppcommons.api.exceptions.ScenarioException;
import de.gematik.refpopp.popp_server.hashdb.EgkHashValidationService;
import de.gematik.refpopp.popp_server.model.CheckResult;
import de.gematik.refpopp.popp_server.scenario.common.cvc.CvcProcessor;
import de.gematik.refpopp.popp_server.scenario.common.provider.CommunicationMode;
import de.gematik.refpopp.popp_server.scenario.common.provider.StepId;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResult;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResult.ScenarioResultStep;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResultFinder;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResultProcessor;
import de.gematik.refpopp.popp_server.scenario.common.token.PoppTokenCreator;
import de.gematik.refpopp.popp_server.scenario.common.x509.X509CertificateProcessor;
import de.gematik.refpopp.popp_server.scenario.common.x509.X509DataExtractor;
import de.gematik.refpopp.popp_server.scenario.contactbased.readx509cert.ReadX509ScenarioResultProcessor;
import de.gematik.refpopp.popp_server.scenario.contactbased.trustedchannel.ElcSessionContext;
import de.gematik.refpopp.popp_server.scenario.contactless.authg2.AuthG2ScenarioResultProcessor;
import de.gematik.refpopp.popp_server.sessionmanagement.SessionAccessor;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Provider;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.DERNull;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.CertificatePolicies;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.asn1.x509.PolicyInformation;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;

class EhcCertificateValidatorTest {

  private static final String SESSION_ID = "ehc-certificate-validation";
  private static final Instant NOW = Instant.parse("2026-11-17T12:00:00Z");
  private static final Provider CRYPTO_PROVIDER = new BouncyCastleProvider();
  private static final X500Name ISSUER = new X500Name("CN=Synthetic eGK test CA");
  private static final X500Name SUBJECT =
      new X500Name("C=DE,O=Test insurer,OU=109500969,OU=X123456788,CN=Synthetic test patient");
  private static final AtomicLong SERIAL = new AtomicLong();
  private static final byte[] CVC = {1, 2, 3};

  private static KeyPair issuerKeyPair;
  private static KeyPair patientKeyPair;
  private static KeyPair untrustedKeyPair;
  private static KeyPair otherCurveKeyPair;
  private static KeyPair rsaKeyPair;
  private static X509Certificate issuerCertificate;

  private java.util.concurrent.atomic.AtomicReference<List<X509Certificate>> issuers;
  private EhcCertificateValidator sut;
  private EhcIssuingCaTslService issuingCaService;
  private EhcOcspVerifier ocspVerifier;

  @BeforeAll
  static void createTestPki() throws Exception {
    issuerKeyPair = ecKeyPair("brainpoolP256r1");
    patientKeyPair = ecKeyPair("brainpoolP256r1");
    untrustedKeyPair = ecKeyPair("brainpoolP256r1");
    otherCurveKeyPair = ecKeyPair("secp256r1");
    rsaKeyPair = KeyPairGenerator.getInstance("RSA").generateKeyPair();
    issuerCertificate = issuerCertificate(NOW.minusSeconds(86400), NOW.plusSeconds(86400), true);
  }

  @BeforeEach
  void setUp() throws Exception {
    issuers = new java.util.concurrent.atomic.AtomicReference<>(List.of(issuerCertificate));
    issuingCaService = mock(EhcIssuingCaTslService.class);
    when(issuingCaService.getEhcIssuingCas()).thenAnswer(invocation -> issuers.get());
    ocspVerifier = mock(EhcOcspVerifier.class);
    sut =
        new EhcCertificateValidator(
            issuingCaService, ocspVerifier, Clock.fixed(NOW, ZoneOffset.UTC));
  }

  @ParameterizedTest
  @MethodSource("acceptedCertificates")
  void acceptsTrustedCertificatesInBothCardPaths(
      final CommunicationMode mode, final CertificateCase certificateCase) throws Exception {
    final var aut = certificate(certificateCase).getEncoded();
    final var fixture = scenario(mode, aut);
    when(fixture.hashValidation().validateAndProcess(CVC, aut, mode, SESSION_ID))
        .thenReturn(CheckResult.MATCH);
    when(fixture.tokenCreator().createPoppToken(any(), eq(SESSION_ID))).thenReturn("popp-token");

    fixture.processor().process(SESSION_ID, fixture.result());

    verify(fixture.extractor()).extractFromCertificate(any(), eq(SESSION_ID));
    verify(fixture.hashValidation()).validateAndProcess(CVC, aut, mode, SESSION_ID);
    verify(fixture.session()).storeJwtToken(SESSION_ID, "popp-token");
  }

  @ParameterizedTest
  @MethodSource("rejectedCertificates")
  void rejectsUntrustedOrInvalidCertificatesBeforeClaimsDatabaseAndToken(
      final CommunicationMode mode, final CertificateCase certificateCase) throws Exception {
    final var fixture = scenario(mode, certificate(certificateCase).getEncoded());

    assertThatThrownBy(() -> fixture.processor().process(SESSION_ID, fixture.result()))
        .isInstanceOfSatisfying(
            ScenarioException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(BdeErrorCode.INVALID_X509));

    verifyNoInteractions(
        fixture.extractor(), fixture.hashValidation(), fixture.tokenCreator(), ocspVerifier);
    verify(fixture.session(), never()).storeAut(any(), any());
    verify(fixture.session(), never()).storeJwtToken(any(), any());
  }

  @ParameterizedTest
  @EnumSource(
      value = CommunicationMode.class,
      names = {"CONTACT", "CONTACTLESS"})
  void rejectsMalformedCertificateBeforeClaimsDatabaseAndToken(final CommunicationMode mode) {
    final var fixture = scenario(mode, new byte[] {1, 2, 3});

    assertThatThrownBy(() -> fixture.processor().process(SESSION_ID, fixture.result()))
        .isInstanceOfSatisfying(
            ScenarioException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(BdeErrorCode.INVALID_X509));

    verifyNoInteractions(fixture.extractor(), fixture.hashValidation(), fixture.tokenCreator());
    verify(fixture.session(), never()).storeJwtToken(any(), any());
  }

  @ParameterizedTest
  @ValueSource(longs = {-3600, 3600})
  void acceptsInclusiveCertificateValidityBoundaries(final long offsetSeconds) throws Exception {
    sut =
        new EhcCertificateValidator(
            issuingCaService,
            ocspVerifier,
            Clock.fixed(NOW.plusSeconds(offsetSeconds), ZoneOffset.UTC));
    final var certificate = certificate(CertificateCase.VALID);

    assertThatCode(() -> sut.validate(certificate, SESSION_ID)).doesNotThrowAnyException();
  }

  @Test
  void checksTheRevocationStatusWithTheIssuingCaThatVerifiedTheCertificate() throws Exception {
    issuers.set(
        List.of(
            issuerCertificate(NOW.plusSeconds(3600), NOW.plusSeconds(7200), true),
            issuerCertificate));
    final var certificate = certificate(CertificateCase.VALID);

    sut.validate(certificate, SESSION_ID);

    verify(ocspVerifier).verify(certificate, issuerCertificate, SESSION_ID);
  }

  @Test
  void rejectsCertificatesThatTheOcspCheckDoesNotConfirm() throws Exception {
    final var certificate = certificate(CertificateCase.VALID);
    doThrow(new GemPkiException("PoPP-Service", ErrorCode.SW_1047_CERT_REVOKED))
        .when(ocspVerifier)
        .verify(any(), any(), any());

    assertThatThrownBy(() -> sut.validate(certificate, SESSION_ID))
        .isInstanceOfSatisfying(
            ScenarioException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(BdeErrorCode.INVALID_X509));
  }

  @ParameterizedTest
  @EnumSource(
      value = BdeErrorCode.class,
      names = {"OCSP_TIMEOUT", "OCSP_NOTREACHABLE"})
  void keepsTheErrorCodeOfAnUnavailableOcspResponder(final BdeErrorCode code) throws Exception {
    final var certificate = certificate(CertificateCase.VALID);
    doThrow(new ScenarioException(SESSION_ID, "OcspUnavailable", code, null))
        .when(ocspVerifier)
        .verify(any(), any(), any());

    assertThatThrownBy(() -> sut.validate(certificate, SESSION_ID))
        .isInstanceOfSatisfying(
            ScenarioException.class, error -> assertThat(error.getErrorCode()).isEqualTo(code));
  }

  @ParameterizedTest
  @ValueSource(longs = {-86401, 86401})
  void rejectsExpiredOrFutureIssuingCa(final long offsetSeconds) throws Exception {
    final var outside =
        issuerCertificate(
            NOW.plusSeconds(offsetSeconds), NOW.plusSeconds(offsetSeconds + 3600), true);
    issuers.set(List.of(outside));
    final var certificate = certificate(CertificateCase.VALID);

    assertThatThrownBy(() -> sut.validate(certificate, SESSION_ID))
        .isInstanceOfSatisfying(
            ScenarioException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(BdeErrorCode.INVALID_X509));
  }

  @Test
  void rejectsNonCaTrustAnchor() throws Exception {
    issuers.set(List.of(issuerCertificate(NOW.minusSeconds(86400), NOW.plusSeconds(86400), false)));
    final var certificate = certificate(CertificateCase.VALID);

    assertThatThrownBy(() -> sut.validate(certificate, SESSION_ID))
        .isInstanceOf(ScenarioException.class)
        .hasMessage("InvalidX509");
  }

  @ParameterizedTest
  @ValueSource(ints = {0, KeyUsage.digitalSignature})
  void rejectsIssuingCaWithoutKeyCertSign(final int usage) throws Exception {
    issuers.set(
        List.of(
            issuerCertificate(
                NOW.minusSeconds(86400),
                NOW.plusSeconds(86400),
                true,
                issuerKeyPair,
                usage,
                true)));
    final var certificate = certificate(CertificateCase.VALID);

    assertThatThrownBy(() -> sut.validate(certificate, SESSION_ID))
        .isInstanceOf(ScenarioException.class)
        .hasMessage("InvalidX509");
  }

  @Test
  void rejectsIssuingCaWithoutSubjectKeyIdentifier() throws Exception {
    issuers.set(
        List.of(
            issuerCertificate(
                NOW.minusSeconds(86400),
                NOW.plusSeconds(86400),
                true,
                issuerKeyPair,
                KeyUsage.keyCertSign,
                false)));
    final var certificate = certificate(CertificateCase.VALID);

    assertThatThrownBy(() -> sut.validate(certificate, SESSION_ID))
        .isInstanceOf(ScenarioException.class)
        .hasMessage("InvalidX509");
  }

  @Test
  void rejectsMissingTrustAnchor() throws Exception {
    issuers.set(List.of());
    final var certificate = certificate(CertificateCase.VALID);

    assertThatThrownBy(() -> sut.validate(certificate, SESSION_ID))
        .isInstanceOf(ScenarioException.class)
        .hasMessage("InvalidX509");
  }

  @Test
  void rejectsWhenNoValidTslIsAvailable() throws Exception {
    when(issuingCaService.getEhcIssuingCas())
        .thenThrow(new CertificateException("No valid eGK TSL is available"));
    final var certificate = certificate(CertificateCase.VALID);

    assertThatThrownBy(() -> sut.validate(certificate, SESSION_ID))
        .isInstanceOfSatisfying(
            ScenarioException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(BdeErrorCode.INVALID_X509));
  }

  @ParameterizedTest
  @EnumSource(
      value = CommunicationMode.class,
      names = {"CONTACT", "CONTACTLESS"})
  void acceptsActualVirtualCardWithItsConfiguredIssuer(final CommunicationMode mode)
      throws Exception {
    issuers.set(developmentIssuingCertificates());
    final var aut = virtualCardCertificate();
    final var fixture = scenario(mode, aut);
    when(fixture.hashValidation().validateAndProcess(CVC, aut, mode, SESSION_ID))
        .thenReturn(CheckResult.MATCH);
    when(fixture.tokenCreator().createPoppToken(any(), eq(SESSION_ID))).thenReturn("popp-token");

    fixture.processor().process(SESSION_ID, fixture.result());

    verify(fixture.extractor()).extractFromCertificate(any(), eq(SESSION_ID));
    verify(fixture.hashValidation()).validateAndProcess(CVC, aut, mode, SESSION_ID);
    verify(fixture.session()).storeJwtToken(SESSION_ID, "popp-token");
  }

  @ParameterizedTest
  @EnumSource(
      value = CommunicationMode.class,
      names = {"CONTACT", "CONTACTLESS"})
  void rejectsActualVirtualCardWhenItsIssuingCaIsNotConfigured(final CommunicationMode mode)
      throws Exception {
    final var parser = new X509CertificateParser();
    issuers.set(
        List.of(
            parser.parse(new ClassPathResource("certificates/root/GEM.EGK-CA51_TEST-ONLY.der"))));
    final var fixture = scenario(mode, virtualCardCertificate());

    assertThatThrownBy(() -> fixture.processor().process(SESSION_ID, fixture.result()))
        .isInstanceOfSatisfying(
            ScenarioException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(BdeErrorCode.INVALID_X509));

    verifyNoInteractions(fixture.extractor(), fixture.hashValidation(), fixture.tokenCreator());
    verify(fixture.session(), never()).storeAut(any(), any());
    verify(fixture.session(), never()).storeJwtToken(any(), any());
  }

  @Test
  void pinsOfficialCa57Certificate() throws Exception {
    final var issuer =
        new X509CertificateParser()
            .parse(new ClassPathResource("certificates/root/GEM.EGK-CA57_TEST-ONLY.pem"));

    assertThat(
            HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(issuer.getEncoded())))
        .isEqualTo("66e413d0a41cbe3983ae2aef1427c1de5fd9267400a28e194501d8fa6655a2f7");
  }

  @Test
  void acceptsTrustedIssuerAmongMultipleConfiguredCAsWithTheSameSubject() throws Exception {
    final var otherIssuer =
        issuerCertificate(NOW.minusSeconds(86400), NOW.plusSeconds(86400), true, untrustedKeyPair);
    issuers.set(List.of(otherIssuer, issuerCertificate));
    final var certificate = certificate(CertificateCase.VALID);

    assertThatCode(() -> sut.validate(certificate, SESSION_ID)).doesNotThrowAnyException();
  }

  @ParameterizedTest
  @ValueSource(longs = {-86401, 86401})
  void ignoresUnusableIssuerWhenAnotherConfiguredIssuerValidatesTheCard(final long offsetSeconds)
      throws Exception {
    final var outside =
        issuerCertificate(
            NOW.plusSeconds(offsetSeconds), NOW.plusSeconds(offsetSeconds + 3600), true);
    issuers.set(List.of(outside, issuerCertificate));
    final var certificate = certificate(CertificateCase.VALID);

    assertThatCode(() -> sut.validate(certificate, SESSION_ID)).doesNotThrowAnyException();
  }

  @Test
  void stillRejectsUntrustedCardWithMultipleConfiguredIssuers() throws Exception {
    issuers.set(developmentIssuingCertificates());
    final var certificate = certificate(CertificateCase.VALID);

    assertThatThrownBy(() -> sut.validate(certificate, SESSION_ID))
        .isInstanceOfSatisfying(
            ScenarioException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(BdeErrorCode.INVALID_X509));
  }

  @Test
  void logsIssuingCaWithoutPatientIdentityOnRejection() throws Exception {
    final var certificate = certificate(CertificateCase.WRONG_POLICY);
    final var logger = (Logger) LoggerFactory.getLogger(EhcCertificateValidator.class);
    final var appender = new ListAppender<ILoggingEvent>();
    appender.start();
    logger.addAppender(appender);
    try {
      assertThatThrownBy(() -> sut.validate(certificate, SESSION_ID))
          .isInstanceOf(ScenarioException.class);

      assertThat(appender.list)
          .anySatisfy(
              event ->
                  assertThat(event.getFormattedMessage())
                      .contains(
                          "CH.AUT certificate validation failed",
                          "issuer=",
                          "Synthetic eGK test CA")
                      .doesNotContain("X123456788", "109500969"));
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
  }

  private static List<X509Certificate> developmentIssuingCertificates() {
    final var paths =
        List.of(
            "certificates/root/GEM.EGK-CA51_TEST-ONLY.der",
            "certificates/root/GEM.EGK-CA57_TEST-ONLY.pem");
    final var parser = new X509CertificateParser();
    return paths.stream().map(ClassPathResource::new).map(parser::parse).toList();
  }

  private static byte[] virtualCardCertificate() throws Exception {
    final var factory = DocumentBuilderFactory.newDefaultInstance();
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
    try (final var input =
        new ClassPathResource("virtual-card/EGK_80276883110000179858_gema5_popp.xml")
            .getInputStream()) {
      final var image = factory.newDocumentBuilder().parse(input);
      final var hex =
          XPathFactory.newDefaultInstance()
              .newXPath()
              .evaluate("//child[@id='EF.C.CH.AUT.E256']/attributes/attribute[@id='body']", image);
      assertThat(hex).isNotBlank();
      return HexFormat.of().parseHex(hex.strip());
    }
  }

  private ScenarioFixture scenario(final CommunicationMode mode, final byte[] aut) {
    final var session = mock(SessionAccessor.class);
    final var tokenCreator = mock(PoppTokenCreator.class);
    final var hashValidation = mock(EgkHashValidationService.class);
    final var extractor = spy(new X509DataExtractor());
    final var x509Processor =
        new X509CertificateProcessor(new X509CertificateParser(), sut, extractor);
    final var finder = new ScenarioResultFinder();
    when(session.getCvc(SESSION_ID)).thenReturn(CVC);
    if (mode == CommunicationMode.CONTACT) {
      final var context = mock(ElcSessionContext.class);
      when(session.getElcSessionContext(SESSION_ID)).thenReturn(context);
      when(context.authenticateReadX509(any(ScenarioResult.class)))
          .thenAnswer(invocation -> invocation.getArgument(0));
      return new ScenarioFixture(
          new ReadX509ScenarioResultProcessor(
              finder, x509Processor, tokenCreator, session, hashValidation),
          new ScenarioResult(
              "read-x509",
              List.of(new ScenarioResultStep(StepId.READ_EF_C_CH_AUT_E256, "9000", aut))),
          session,
          tokenCreator,
          hashValidation,
          extractor);
    }

    final var result =
        new ScenarioResult(
            "auth-g2",
            List.of(
                new ScenarioResultStep(StepId.READ_X509, "9000", aut),
                new ScenarioResultStep(StepId.INTERNAL_AUTHENTICATION, "9000", new byte[] {4})));
    final var cvcProcessor = mock(CvcProcessor.class);
    when(cvcProcessor.createAndValidateCvc(
            SESSION_ID, result, StepId.READ_END_ENTITY_CV_CERTIFICATE))
        .thenReturn(mock(CvCertificate.class));
    when(session.getNonce(SESSION_ID)).thenReturn(new byte[] {5});
    when(session.getAut(SESSION_ID)).thenReturn(aut);
    final var signatureVerifier = mock(CvcSignatureVerifier.class);
    when(signatureVerifier.verifyCvcEcdsaValueSignature(any(), any(), any())).thenReturn(true);
    return new ScenarioFixture(
        new AuthG2ScenarioResultProcessor(
            cvcProcessor,
            finder,
            x509Processor,
            tokenCreator,
            session,
            hashValidation,
            signatureVerifier),
        result,
        session,
        tokenCreator,
        hashValidation,
        extractor);
  }

  static Stream<Arguments> acceptedCertificates() {
    return cases(true);
  }

  static Stream<Arguments> rejectedCertificates() {
    return cases(false);
  }

  private static Stream<Arguments> cases(final boolean accepted) {
    final var cases = new ArrayList<Arguments>();
    for (final var mode : List.of(CommunicationMode.CONTACT, CommunicationMode.CONTACTLESS)) {
      for (final var certificateCase : CertificateCase.values()) {
        if (certificateCase.name().startsWith("VALID") == accepted) {
          cases.add(Arguments.of(mode, certificateCase));
        }
      }
    }
    return cases.stream();
  }

  private static X509Certificate certificate(final CertificateCase certificateCase)
      throws Exception {
    final var publicKey =
        switch (certificateCase) {
          case RSA_KEY -> rsaKeyPair.getPublic();
          case WRONG_CURVE -> otherCurveKeyPair.getPublic();
          default -> patientKeyPair.getPublic();
        };
    final var notBefore =
        certificateCase == CertificateCase.NOT_YET_VALID
            ? NOW.plusSeconds(1)
            : NOW.minusSeconds(3600);
    final var notAfter =
        certificateCase == CertificateCase.EXPIRED ? NOW.minusSeconds(1) : NOW.plusSeconds(3600);
    final var issuer =
        switch (certificateCase) {
          case SELF_SIGNED -> SUBJECT;
          case UNTRUSTED_ISSUER, WRONG_ISSUER_NAME -> new X500Name("CN=Untrusted test CA");
          default -> ISSUER;
        };
    final var builder =
        new JcaX509v3CertificateBuilder(
            issuer,
            BigInteger.valueOf(SERIAL.incrementAndGet()),
            Date.from(notBefore),
            Date.from(notAfter),
            SUBJECT,
            publicKey);
    final var critical = certificateCase != CertificateCase.NON_CRITICAL_CONSTRAINTS;
    if (certificateCase == CertificateCase.MALFORMED_AUTHORITY_KEY_IDENTIFIER) {
      builder.addExtension(Extension.authorityKeyIdentifier, false, DERNull.INSTANCE);
    } else if (certificateCase != CertificateCase.MISSING_AUTHORITY_KEY_IDENTIFIER) {
      builder.addExtension(
          Extension.authorityKeyIdentifier,
          false,
          new JcaX509ExtensionUtils()
              .createAuthorityKeyIdentifier(
                  certificateCase == CertificateCase.WRONG_AUTHORITY_KEY_IDENTIFIER
                      ? untrustedKeyPair.getPublic()
                      : issuerKeyPair.getPublic()));
    }
    if (certificateCase != CertificateCase.VALID_WITHOUT_OCSP_URL) {
      builder.addExtension(
          Extension.authorityInfoAccess,
          false,
          new org.bouncycastle.asn1.x509.AuthorityInformationAccess(
              org.bouncycastle.asn1.x509.AccessDescription.id_ad_ocsp,
              new org.bouncycastle.asn1.x509.GeneralName(
                  org.bouncycastle.asn1.x509.GeneralName.uniformResourceIdentifier,
                  "http://ocsp.example.invalid/")));
    }
    if (certificateCase != CertificateCase.MISSING_BASIC_CONSTRAINTS) {
      builder.addExtension(
          Extension.basicConstraints,
          critical,
          new BasicConstraints(certificateCase == CertificateCase.CA_CERTIFICATE));
    }
    if (certificateCase != CertificateCase.MISSING_KEY_USAGE) {
      builder.addExtension(
          Extension.keyUsage,
          critical,
          new KeyUsage(
              certificateCase == CertificateCase.WRONG_KEY_USAGE
                  ? KeyUsage.keyAgreement
                  : KeyUsage.digitalSignature));
    }
    if (certificateCase == CertificateCase.MALFORMED_POLICY) {
      builder.addExtension(Extension.certificatePolicies, false, DERNull.INSTANCE);
    } else if (certificateCase != CertificateCase.MISSING_POLICY) {
      builder.addExtension(
          Extension.certificatePolicies,
          false,
          new CertificatePolicies(
              new PolicyInformation(
                  new ASN1ObjectIdentifier(
                      certificateCase == CertificateCase.WRONG_POLICY
                          ? "1.2.3.4"
                          : CERT_PROFILE_C_CH_AUT_ECC.getCertificateType().getOid()))));
    }
    if (certificateCase == CertificateCase.MALFORMED_EKU) {
      builder.addExtension(Extension.extendedKeyUsage, false, DERNull.INSTANCE);
    } else if (certificateCase != CertificateCase.VALID_WITHOUT_EKU) {
      final var usages =
          switch (certificateCase) {
            case WRONG_EKU -> new KeyPurposeId[] {KeyPurposeId.id_kp_serverAuth};
            case VALID_ADDITIONAL_EKU ->
                new KeyPurposeId[] {KeyPurposeId.id_kp_clientAuth, KeyPurposeId.id_kp_serverAuth};
            default -> new KeyPurposeId[] {KeyPurposeId.id_kp_clientAuth};
          };
      builder.addExtension(Extension.extendedKeyUsage, false, new ExtendedKeyUsage(usages));
    }
    if (certificateCase == CertificateCase.UNKNOWN_CRITICAL_EXTENSION) {
      builder.addExtension(new ASN1ObjectIdentifier("1.2.3.5"), true, DERNull.INSTANCE);
    }
    final var signingKey =
        switch (certificateCase) {
          case SELF_SIGNED -> patientKeyPair;
          case INVALID_SIGNATURE, UNTRUSTED_ISSUER -> untrustedKeyPair;
          default -> issuerKeyPair;
        };
    return new JcaX509CertificateConverter()
        .setProvider(CRYPTO_PROVIDER)
        .getCertificate(
            builder.build(
                new JcaContentSignerBuilder("SHA256withECDSA")
                    .setProvider(CRYPTO_PROVIDER)
                    .build(signingKey.getPrivate())));
  }

  private static X509Certificate issuerCertificate(
      final Instant notBefore, final Instant notAfter, final boolean ca) throws Exception {
    return issuerCertificate(notBefore, notAfter, ca, issuerKeyPair);
  }

  private static X509Certificate issuerCertificate(
      final Instant notBefore, final Instant notAfter, final boolean ca, final KeyPair keyPair)
      throws Exception {
    return issuerCertificate(notBefore, notAfter, ca, keyPair, KeyUsage.keyCertSign, true);
  }

  private static X509Certificate issuerCertificate(
      final Instant notBefore,
      final Instant notAfter,
      final boolean ca,
      final KeyPair keyPair,
      final int usage,
      final boolean subjectKeyIdentifier)
      throws Exception {
    final var builder =
        new JcaX509v3CertificateBuilder(
            ISSUER,
            BigInteger.valueOf(SERIAL.incrementAndGet()),
            Date.from(notBefore),
            Date.from(notAfter),
            ISSUER,
            keyPair.getPublic());
    builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(ca));
    if (usage != 0) {
      builder.addExtension(Extension.keyUsage, true, new KeyUsage(usage));
    }
    if (subjectKeyIdentifier) {
      builder.addExtension(
          Extension.subjectKeyIdentifier,
          false,
          new JcaX509ExtensionUtils().createSubjectKeyIdentifier(keyPair.getPublic()));
    }
    return new JcaX509CertificateConverter()
        .setProvider(CRYPTO_PROVIDER)
        .getCertificate(
            builder.build(
                new JcaContentSignerBuilder("SHA256withECDSA")
                    .setProvider(CRYPTO_PROVIDER)
                    .build(keyPair.getPrivate())));
  }

  private static KeyPair ecKeyPair(final String curve) throws Exception {
    final var generator = KeyPairGenerator.getInstance("EC", CRYPTO_PROVIDER);
    generator.initialize(new ECGenParameterSpec(curve));
    return generator.generateKeyPair();
  }

  private enum CertificateCase {
    VALID,
    VALID_WITHOUT_EKU,
    VALID_ADDITIONAL_EKU,
    VALID_WITHOUT_OCSP_URL,
    SELF_SIGNED,
    UNTRUSTED_ISSUER,
    WRONG_ISSUER_NAME,
    INVALID_SIGNATURE,
    MISSING_AUTHORITY_KEY_IDENTIFIER,
    WRONG_AUTHORITY_KEY_IDENTIFIER,
    MALFORMED_AUTHORITY_KEY_IDENTIFIER,
    EXPIRED,
    NOT_YET_VALID,
    MISSING_POLICY,
    MALFORMED_POLICY,
    WRONG_POLICY,
    MISSING_KEY_USAGE,
    WRONG_KEY_USAGE,
    WRONG_EKU,
    MALFORMED_EKU,
    CA_CERTIFICATE,
    RSA_KEY,
    WRONG_CURVE,
    MISSING_BASIC_CONSTRAINTS,
    NON_CRITICAL_CONSTRAINTS,
    UNKNOWN_CRITICAL_EXTENSION
  }

  private record ScenarioFixture(
      ScenarioResultProcessor processor,
      ScenarioResult result,
      SessionAccessor session,
      PoppTokenCreator tokenCreator,
      EgkHashValidationService hashValidation,
      X509DataExtractor extractor) {}
}
