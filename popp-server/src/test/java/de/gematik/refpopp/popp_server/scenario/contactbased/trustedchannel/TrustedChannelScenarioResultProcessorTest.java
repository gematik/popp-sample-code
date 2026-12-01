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
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import de.gematik.poppcommons.api.exceptions.ScenarioException;
import de.gematik.poppcommons.api.exceptions.ValidationException;
import de.gematik.refpopp.popp_server.certificates.CertificateProviderService;
import de.gematik.refpopp.popp_server.certificates.CvCertificateSupport;
import de.gematik.refpopp.popp_server.certificates.CvcFactory;
import de.gematik.refpopp.popp_server.scenario.common.card.CardApduFactory;
import de.gematik.refpopp.popp_server.scenario.common.card.ScenarioStepCommandResolver;
import de.gematik.refpopp.popp_server.scenario.common.provider.AbstractCardScenarios.Scenario;
import de.gematik.refpopp.popp_server.scenario.common.provider.AbstractCardScenarios.StepDefinition;
import de.gematik.refpopp.popp_server.scenario.common.provider.ScenarioId;
import de.gematik.refpopp.popp_server.scenario.common.provider.StepId;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResult;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResult.ScenarioResultStep;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResultFactory;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResultFinder;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResultManager;
import de.gematik.refpopp.popp_server.scenario.common.validator.StatusWordValidator;
import de.gematik.refpopp.popp_server.sessionmanagement.SessionAccessor;
import de.gematik.refpopp.popp_server.sessionmanagement.SessionContainer;
import de.gematik.refpopp.popp_server.sessionmanagement.SessionContainer.SessionStorageKey;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import org.bouncycastle.asn1.teletrust.TeleTrusTNamedCurves;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

class TrustedChannelScenarioResultProcessorTest {
  private static final String SESSION = "transport::request";
  private final byte[] cardKey = new byte[] {1};
  private final byte[] response = new byte[] {0x7c, 0x00};
  private final SessionContainer container = new SessionContainer();
  private final ElcKeyAgreement keyAgreement = mock(ElcKeyAgreement.class);
  private final ElcSessionContext context = mock(ElcSessionContext.class);
  private final SessionAccessor accessor = new SessionAccessor(container);
  private final TrustedChannelScenarioResultProcessor sut =
      new TrustedChannelScenarioResultProcessor(accessor, new ScenarioResultFinder(), keyAgreement);

  @BeforeEach
  void setUp() throws Exception {
    container.tryBeginRequest("transport", SESSION);
    accessor.storeSessionData(SESSION, SessionStorageKey.ELC_CARD_PUBLIC_KEY, cardKey);
    when(context.sessionId()).thenReturn(SESSION);
    when(keyAgreement.establish(SESSION, cardKey, response)).thenReturn(context);
  }

  @AfterEach
  void tearDown() {
    container.clearConnection("transport");
  }

  @Test
  void processesTc1ThroughTheExistingResultManagerAndStoresOnlyItsRequestContext() {
    final var manager =
        new ScenarioResultManager(
            List.of(sut), new StatusWordValidator(), new ScenarioResultFactory());
    manager.manage(
        SESSION,
        Scenario.of(
            ScenarioId.TRUSTED_CHANNEL_STEP_1,
            StepId.SELECT_PRIVATE_KEY,
            StepId.MUTUAL_AUTHENTICATION_STEP_1),
        List.of("9000", HexFormat.of().formatHex(response) + "9000"));
    assertThat(accessor.getElcSessionContext(SESSION)).isSameAs(context);
    assertThat(container.retrieveElcSessionContext("other::request")).isEmpty();
  }

  @Test
  void rejectsAbsentGa1InsteadOfAdvancingOnStatusWordsAlone() {
    final var scenarioResult = new ScenarioResult(ScenarioId.TRUSTED_CHANNEL_STEP_1, List.of());
    assertThatThrownBy(() -> sut.process(SESSION, scenarioResult))
        .isInstanceOf(ScenarioException.class);
    verifyNoInteractions(keyAgreement);
    assertThat(container.retrieveElcSessionContext(SESSION)).isEmpty();
  }

  @Test
  void rejectsUnvalidatedCvcBeforeKeyAgreement() {
    final var scenarioResult = result();
    container.removeDataFromSessionStorage(SESSION);
    assertThatThrownBy(() -> sut.process(SESSION, scenarioResult))
        .isInstanceOf(ScenarioException.class)
        .hasMessageContaining("No validated card CVC");
    verifyNoInteractions(keyAgreement);
  }

  @Test
  void rejectsBadStatusWordBeforeKeyAgreement() {
    final var manager =
        new ScenarioResultManager(
            List.of(sut), new StatusWordValidator(), new ScenarioResultFactory());
    final var scenario =
        Scenario.of(ScenarioId.TRUSTED_CHANNEL_STEP_1, StepId.MUTUAL_AUTHENTICATION_STEP_1);
    final var responses = List.of("6a80");
    assertThatThrownBy(() -> manager.manage(SESSION, scenario, responses))
        .isInstanceOf(ValidationException.class);
    verifyNoInteractions(keyAgreement);
  }

  @Test
  void invalidResponseLeavesNoKeys() throws Exception {
    when(keyAgreement.establish(SESSION, cardKey, response))
        .thenThrow(new IllegalArgumentException("Invalid point"));
    final var scenarioResult = result();
    assertThatThrownBy(() -> sut.process(SESSION, scenarioResult))
        .isInstanceOf(ScenarioException.class)
        .hasMessageContaining("Invalid ELC response");
    assertThat(container.retrieveElcSessionContext(SESSION)).isEmpty();
  }

  @Test
  void disconnectDuringAgreementClosesLateContextAndCannotResurrectRequest() throws Exception {
    when(keyAgreement.establish(SESSION, cardKey, response))
        .thenAnswer(
            invocation -> {
              container.clearConnection("transport");
              return context;
            });
    final var scenarioResult = result();
    assertThatThrownBy(() -> sut.process(SESSION, scenarioResult))
        .isInstanceOf(ScenarioException.class);
    verify(context, org.mockito.Mockito.atLeastOnce()).close();
    assertThat(container.retrieveElcSessionContext(SESSION)).isEmpty();
  }

  @Test
  void actualTc1ToGa2FlowProducesTheSameKeysAsIndependentCardSideComputation() throws Exception {
    final var curve = TeleTrusTNamedCurves.getByName("brainpoolP256r1");
    final var cardPublicKey = curve.getG().getEncoded(false);
    final var cardEphemeralPublicKey =
        curve.getG().multiply(BigInteger.valueOf(3)).normalize().getEncoded(false);
    accessor.storeSessionData(SESSION, SessionStorageKey.ELC_CARD_PUBLIC_KEY, cardPublicKey);
    final var provider = mock(CertificateProviderService.class);
    try (final var cvc =
        new CvcFactory()
            .create(
                new ClassPathResource("certificates/cvc/80276001011699902101-cvc-flag0.crt")
                    .getContentAsByteArray())) {
      when(provider.getCvEndEntityCertificate()).thenReturn(cvc);
      final var agreement =
          new ElcKeyAgreement(
              provider,
              new ClassPathResource(
                  "identities/PoPP26-Server/80276001011699902101-cvc-flag0/80276001011699902101-cvc-flag0.prv"));
      try {
        final var processor =
            new TrustedChannelScenarioResultProcessor(
                accessor, new ScenarioResultFinder(), agreement);
        final var manager =
            new ScenarioResultManager(
                List.of(processor), new StatusWordValidator(), new ScenarioResultFactory());
        manager.manage(
            SESSION,
            Scenario.of(
                ScenarioId.TRUSTED_CHANNEL_STEP_1,
                StepId.SELECT_PRIVATE_KEY,
                StepId.MUTUAL_AUTHENTICATION_STEP_1),
            List.of(
                "9000", "7c438541" + HexFormat.of().formatHex(cardEphemeralPublicKey) + "9000"));
        final var derived = accessor.getElcSessionContext(SESSION);
        final var resolver =
            new ScenarioStepCommandResolver(accessor, new CardApduFactory(provider));
        assertThat(
                resolver.serializeCommandApdu(
                    SESSION, new StepDefinition(StepId.MUTUAL_AUTHENTICATION_STEP_2)))
            .isEqualTo(
                "00860000457c438541"
                    + HexFormat.of().formatHex(derived.serverEphemeralPublicKey()));

        final var k1 = Arrays.copyOfRange(derived.serverEphemeralPublicKey(), 1, 33);
        final var k2 =
            Arrays.copyOfRange(
                curve
                    .getCurve()
                    .decodePoint(CvCertificateSupport.publicKeyBytes(cvc))
                    .multiply(BigInteger.valueOf(3))
                    .normalize()
                    .getEncoded(false),
                1,
                33);
        final var kd = HexFormat.of().formatHex(k1) + HexFormat.of().formatHex(k2);
        final var digest = MessageDigest.getInstance("SHA-1");
        assertThat(derived.encryptionKey())
            .isEqualTo(Arrays.copyOf(digest.digest(HexFormat.of().parseHex(kd + "00000001")), 16));
        assertThat(derived.macKey())
            .isEqualTo(Arrays.copyOf(digest.digest(HexFormat.of().parseHex(kd + "00000002")), 16));
        final var cardMacKey =
            Arrays.copyOf(digest.digest(HexFormat.of().parseHex(kd + "00000002")), 16);
        resolver.serializeCommandApdu(SESSION, new StepDefinition(StepId.SELECT_DF_ESIGN));
        resolver.serializeCommandApdu(SESSION, new StepDefinition(StepId.READ_EF_C_CH_AUT_E256));
        final var status = HexFormat.of().parseHex("99029000");
        final var selectResponse = SecureMessagingTestSupport.signedBody(cardMacKey, 2, status);
        final var autBytes = HexFormat.of().parseHex("3003010203");
        final var readResponse =
            SecureMessagingTestSupport.signedBody(
                cardMacKey,
                4,
                SecureMessagingTestSupport.join(
                    SecureMessagingTestSupport.object(0x81, autBytes), status));
        final var authenticated =
            derived.authenticateReadX509(
                new ScenarioResult(
                    ScenarioId.READ_X509,
                    List.of(
                        new ScenarioResultStep(
                            StepId.MUTUAL_AUTHENTICATION_STEP_2, "9000", new byte[0]),
                        new ScenarioResultStep(StepId.SELECT_DF_ESIGN, "9000", selectResponse),
                        new ScenarioResultStep(
                            StepId.READ_EF_C_CH_AUT_E256, "9000", readResponse))));
        assertThat(authenticated.scenarioResultSteps().get(2).data()).isEqualTo(autBytes);
      } finally {
        agreement.destroy();
      }
    }
  }

  private ScenarioResult result() {
    return new ScenarioResult(
        ScenarioId.TRUSTED_CHANNEL_STEP_1,
        List.of(new ScenarioResultStep(StepId.MUTUAL_AUTHENTICATION_STEP_1, "9000", response)));
  }
}
