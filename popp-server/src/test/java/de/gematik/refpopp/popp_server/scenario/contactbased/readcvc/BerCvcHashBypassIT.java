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

package de.gematik.refpopp.popp_server.scenario.contactbased.readcvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assertions.assertAll;

import de.gematik.openhealth.asn1.Openhealth_asn1Kt;
import de.gematik.poppcommons.api.enums.BdeErrorCode;
import de.gematik.poppcommons.api.enums.CardConnectionType;
import de.gematik.poppcommons.api.exceptions.ScenarioException;
import de.gematik.refpopp.popp_server.certificates.CvcFactory;
import de.gematik.refpopp.popp_server.certificates.X509CertificateParser;
import de.gematik.refpopp.popp_server.model.EgkEntry;
import de.gematik.refpopp.popp_server.model.EgkEntryState;
import de.gematik.refpopp.popp_server.repository.CertHashRepository;
import de.gematik.refpopp.popp_server.scenario.BaseIntegrationTest;
import de.gematik.refpopp.popp_server.scenario.common.provider.AbstractCardScenarios.Scenario;
import de.gematik.refpopp.popp_server.scenario.common.provider.CommunicationMode;
import de.gematik.refpopp.popp_server.scenario.common.provider.ScenarioId;
import de.gematik.refpopp.popp_server.scenario.common.provider.StepId;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResultManager;
import de.gematik.refpopp.popp_server.scenario.common.token.UserInfo;
import de.gematik.refpopp.popp_server.scenario.contactbased.trustedchannel.SecureMessagingTestSupport;
import de.gematik.refpopp.popp_server.sessionmanagement.SessionContainer;
import de.gematik.refpopp.popp_server.sessionmanagement.SessionContainer.SessionStorageKey;
import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;
import org.bouncycastle.asn1.ASN1Encoding;
import org.bouncycastle.asn1.ASN1Primitive;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.w3c.dom.Document;

class BerCvcHashBypassIT extends BaseIntegrationTest {
  private static final String TRANSPORT_ID = "ber-cvc-regression";
  private static final String SESSION_ID = TRANSPORT_ID + "::request";
  private static final String ORIGINAL_HEADER = "7f2181da";
  private static final HexFormat HEX = HexFormat.of();
  private static final Scenario READ_CVC =
      Scenario.of(
          ScenarioId.READ_CVC,
          StepId.READ_SUB_CA_CV_CERTIFICATE,
          StepId.READ_END_ENTITY_CV_CERTIFICATE,
          StepId.RETRIEVE_PUBLIC_KEY_IDENTIFIERS);
  private static final Scenario READ_X509 =
      Scenario.of(
          ScenarioId.READ_X509,
          StepId.MUTUAL_AUTHENTICATION_STEP_2,
          StepId.SELECT_DF_ESIGN,
          StepId.READ_EF_C_CH_AUT_E256);

  @Autowired private ScenarioResultManager resultManager;
  @Autowired private SessionContainer sessionContainer;
  @Autowired private CertHashRepository repository;
  @Autowired private CvcFactory cvcFactory;
  @Autowired private X509CertificateParser x509CertificateParser;

  private byte[] originalCvc;
  private byte[] subCa;
  private byte[] aut;

  @BeforeEach
  void setUp() throws Exception {
    repository.deleteAll();
    final var factory = DocumentBuilderFactory.newDefaultInstance();
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
    try (final var input =
        new ClassPathResource("virtual-card/EGK_80276883110000179858_gema5_popp.xml")
            .getInputStream()) {
      final var image = factory.newDocumentBuilder().parse(input);
      originalCvc = certificate(image, "EF.C.eGK.AUT_CVC.E256");
      subCa = certificate(image, "EF.C.CA.CS.E256");
      aut = certificate(image, "EF.C.CH.AUT.E256");
    }
    assertThat(HEX.formatHex(originalCvc, 0, 4)).isEqualTo(ORIGINAL_HEADER);
    assertThat(sessionContainer.tryBeginRequest(TRANSPORT_ID, SESSION_ID)).isTrue();
    sessionContainer.storeSessionData(
        SESSION_ID, SessionStorageKey.COMMUNICATION_MODE, CommunicationMode.CONTACT);
    sessionContainer.storeSessionData(
        SESSION_ID, SessionStorageKey.CARD_CONNECTION_TYPE, CardConnectionType.CONTACT_STANDARD);
    sessionContainer.storeSessionData(
        SESSION_ID,
        SessionStorageKey.ZETA_USER_INFO,
        new UserInfo("ber-regression-actor", "1.2.276.0.76.4.50", null, null));
  }

  @AfterEach
  void tearDown() {
    sessionContainer.clearConnection(TRANSPORT_ID);
    repository.deleteAll();
  }

  @ParameterizedTest
  @ValueSource(strings = {"7f218200da", "7f21830000da", "7f2180"})
  void equivalentOuterBerLengthsAreAcceptedAndPreserveTheSignedBody(final String header)
      throws Exception {
    final var alias = withOuterHeader(header);
    assertThat(hash(alias)).isNotEqualTo(hash(originalCvc));
    assertThat(ASN1Primitive.fromByteArray(alias).getEncoded(ASN1Encoding.DER))
        .isEqualTo(ASN1Primitive.fromByteArray(originalCvc).getEncoded(ASN1Encoding.DER));
    try (final var original = cvcFactory.create(originalCvc);
        final var parsedAlias = Openhealth_asn1Kt.parseCvCertificate(alias)) {
      assertThat(original.encodedCertificateTlv()).isEqualTo(originalCvc);
      assertThat(parsedAlias.encodedBodyTlv()).isEqualTo(original.encodedBodyTlv());
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {ORIGINAL_HEADER, "7f218200da", "7f21830000da", "7f2180"})
  void blockedOriginalAndOuterBerAliasesCannotIssueATokenOrCreateAnotherEntry(final String header) {
    final var blocked = storeBlockedOriginal();

    final var rejection =
        catchThrowable(
            () -> {
              processReadCvc(withOuterHeader(header));
              processAuthenticatedReadX509(aut);
            });
    assertThat(rejection)
        .isInstanceOfSatisfying(
            ScenarioException.class,
            error ->
                assertThat(error.getErrorCode())
                    .isEqualTo(BdeErrorCode.INVALID_CERTIFICATE_PAIR_T1));
    assertThat(sessionContainer.retrieveElcSessionContext(SESSION_ID))
        .satisfies(
            context ->
                context.ifPresent(
                    value ->
                        assertThatThrownBy(value::macKey)
                            .isInstanceOf(IllegalStateException.class)));
    assertThat(
            sessionContainer
                .retrieveSessionData(SESSION_ID, SessionStorageKey.JWT_TOKEN, String.class)
                .map(ignored -> Boolean.TRUE))
        .isEmpty();
    assertThat(repository.findAll())
        .singleElement()
        .satisfies(
            entry -> {
              assertThat(entry.getId()).isEqualTo(blocked.getId());
              assertThat(entry.getState()).isEqualTo(EgkEntryState.BLOCKED);
              assertThat(entry.getCvcHash()).isEqualTo(blocked.getCvcHash());
              assertThat(entry.getAutHash()).isEqualTo(blocked.getAutHash());
              assertThat(entry.getNotAfter()).isEqualTo(blocked.getNotAfter());
            });
  }

  /**
   * Accepted limitation: A_27622-01 hashes the unmodified files, so re-encoding both certificates
   * yields a pair that is unknown to the hash database. Closing this needs a specification change.
   */
  @Test
  void outerBerAliasesOfBothBlockedCertificatesAreTreatedAsNewPairByRawByteHashing()
      throws Exception {
    storeBlockedOriginal();
    final var encodedAliasAut = withAutOuterHeader("308300");
    assertThat(hash(encodedAliasAut)).isNotEqualTo(hash(aut));
    assertThat(ASN1Primitive.fromByteArray(encodedAliasAut).getEncoded(ASN1Encoding.DER))
        .isEqualTo(ASN1Primitive.fromByteArray(aut).getEncoded(ASN1Encoding.DER));

    processReadCvc(withOuterHeader("7f218200da"));
    processAuthenticatedReadX509(encodedAliasAut);

    assertAll(
        "Documented limit of the raw-byte hash model of A_27622-01",
        () ->
            assertThat(
                    sessionContainer.retrieveSessionData(
                        SESSION_ID, SessionStorageKey.JWT_TOKEN, String.class))
                .isPresent(),
        () ->
            assertThat(repository.findAll())
                .extracting(EgkEntry::getState)
                .containsExactlyInAnyOrder(EgkEntryState.BLOCKED, EgkEntryState.AD_HOC),
        () ->
            assertThat(
                    repository.findByCvcHashAndAutHash(
                        hash(withOuterHeader("7f218200da")), hash(encodedAliasAut)))
                .isPresent());
  }

  @ParameterizedTest
  @ValueSource(strings = {"308300", "30840000", "3080"})
  void blockedCvcPreventsAutAliasesFromIssuingATokenOrCreatingAnotherEntry(final String header)
      throws Exception {
    final var blocked = storeBlockedOriginal();
    final var aliasAut = withAutOuterHeader(header);
    assertThat(ASN1Primitive.fromByteArray(aliasAut).getEncoded(ASN1Encoding.DER)).isEqualTo(aut);
    processReadCvc(originalCvc);

    assertThatThrownBy(() -> processAuthenticatedReadX509(aliasAut))
        .isInstanceOfSatisfying(
            ScenarioException.class,
            error ->
                assertThat(error.getErrorCode())
                    .isEqualTo(BdeErrorCode.INVALID_CERTIFICATE_PAIR_T1));
    assertThat(
            sessionContainer
                .retrieveSessionData(SESSION_ID, SessionStorageKey.JWT_TOKEN, String.class)
                .map(ignored -> Boolean.TRUE))
        .isEmpty();
    assertThat(repository.findAll())
        .singleElement()
        .satisfies(
            entry -> {
              assertThat(entry.getId()).isEqualTo(blocked.getId());
              assertThat(entry.getState()).isEqualTo(EgkEntryState.BLOCKED);
              assertThat(entry.getCvcHash()).isEqualTo(blocked.getCvcHash());
              assertThat(entry.getAutHash()).isEqualTo(blocked.getAutHash());
            });
  }

  @ParameterizedTest
  @ValueSource(strings = {ORIGINAL_HEADER, "7f218200da", "7f21830000da", "7f2180"})
  void originalUnblockedCardStillPassesTheSameCertificateAndSecureMessagingGates(
      final String header) throws Exception {
    final var cvc = withOuterHeader(header);
    processReadCvc(cvc);
    assertThat(
            sessionContainer.retrieveSessionData(SESSION_ID, SessionStorageKey.CVC, byte[].class))
        .hasValueSatisfying(value -> assertThat(value).isEqualTo(cvc));
    processAuthenticatedReadX509(aut);

    assertThat(
            sessionContainer.retrieveSessionData(
                SESSION_ID, SessionStorageKey.JWT_TOKEN, String.class))
        .isPresent();
    assertThat(repository.findAll())
        .singleElement()
        .satisfies(
            entry -> {
              assertThat(entry.getState()).isEqualTo(EgkEntryState.AD_HOC);
              assertThat(entry.getCvcHash()).isEqualTo(hash(cvc));
              assertThat(entry.getAutHash()).isEqualTo(hash(aut));
            });
  }

  private void processReadCvc(final byte[] cvc) {
    resultManager.manage(
        SESSION_ID,
        READ_CVC,
        List.of(
            HEX.formatHex(subCa) + "9000",
            HEX.formatHex(cvc) + "9000",
            "e0154f07d2760001448000b60a830844454758588902259000"));
  }

  private void processAuthenticatedReadX509(final byte[] certificate) throws Exception {
    // Prepared SM keys isolate the BER/hash gate; ELC agreement is covered separately.
    final var context = SecureMessagingTestSupport.context(SESSION_ID);
    sessionContainer.storeElcSessionContext(SESSION_ID, context);
    SecureMessagingTestSupport.prepare(context);
    final var result = SecureMessagingTestSupport.exchange(certificate, "9000", false);
    resultManager.manage(
        SESSION_ID,
        READ_X509,
        result.scenarioResultSteps().stream()
            .map(step -> HEX.formatHex(step.data()) + step.statusWord())
            .toList());
  }

  private EgkEntry storeBlockedOriginal() {
    final var notAfter =
        LocalDateTime.ofInstant(
            x509CertificateParser.parse(aut, SESSION_ID).getNotAfter().toInstant(),
            ZoneId.of("Europe/Berlin"));
    return repository.save(
        new EgkEntry(hash(originalCvc), hash(aut), EgkEntryState.BLOCKED, notAfter));
  }

  private byte[] withOuterHeader(final String header) {
    final var result = new ByteArrayOutputStream();
    result.writeBytes(HEX.parseHex(header));
    result.writeBytes(Arrays.copyOfRange(originalCvc, 4, originalCvc.length));
    if ("7f2180".equals(header)) {
      result.writeBytes(new byte[2]);
    }
    return result.toByteArray();
  }

  private byte[] withAutOuterHeader(final String header) {
    assertThat(aut[0]).isEqualTo((byte) 0x30);
    assertThat(aut[1]).isEqualTo((byte) 0x82);
    final var result = new ByteArrayOutputStream();
    result.writeBytes(HEX.parseHex(header));
    if (!"3080".equals(header)) {
      result.writeBytes(Arrays.copyOfRange(aut, 2, 4));
    }
    result.writeBytes(Arrays.copyOfRange(aut, 4, aut.length));
    if ("3080".equals(header)) {
      result.writeBytes(new byte[2]);
    }
    return result.toByteArray();
  }

  private static byte[] certificate(final Document image, final String fileId) throws Exception {
    final var hex =
        XPathFactory.newDefaultInstance()
            .newXPath()
            .evaluate("//child[@id='" + fileId + "']/attributes/attribute[@id='body']", image);
    assertThat(hex).isNotBlank();
    return HEX.parseHex(hex.strip());
  }

  private static byte[] hash(final byte[] value) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(value);
    } catch (final NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }
}
