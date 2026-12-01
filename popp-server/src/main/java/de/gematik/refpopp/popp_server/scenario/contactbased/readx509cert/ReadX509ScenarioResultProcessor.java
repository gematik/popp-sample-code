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

package de.gematik.refpopp.popp_server.scenario.contactbased.readx509cert;

import de.gematik.poppcommons.api.enums.BdeErrorCode;
import de.gematik.poppcommons.api.exceptions.ScenarioException;
import de.gematik.refpopp.popp_server.hashdb.EgkHashValidationService;
import de.gematik.refpopp.popp_server.model.CheckResult;
import de.gematik.refpopp.popp_server.scenario.common.provider.CommunicationMode;
import de.gematik.refpopp.popp_server.scenario.common.provider.ScenarioId;
import de.gematik.refpopp.popp_server.scenario.common.provider.StepId;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResult;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResultFinder;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResultProcessor;
import de.gematik.refpopp.popp_server.scenario.common.token.PoppTokenCreator;
import de.gematik.refpopp.popp_server.scenario.common.x509.X509CertificateProcessor;
import de.gematik.refpopp.popp_server.sessionmanagement.SessionAccessor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** Processes READ X.509 results, validates the certificate pair, and creates the PoPP token. */
@Component
@Slf4j
public class ReadX509ScenarioResultProcessor implements ScenarioResultProcessor {

  private final ScenarioResultFinder scenarioResultFinder;
  private final X509CertificateProcessor x509CertificateProcessor;
  private final PoppTokenCreator poppTokenCreator;
  private final SessionAccessor sessionAccessor;
  private final EgkHashValidationService egkHashValidationService;

  /**
   * Creates a processor using the services required to validate certificates and create a token.
   *
   * @param scenarioResultFinder finds relevant scenario result steps
   * @param x509CertificateProcessor parses, validates, and extracts CH.AUT certificate data
   * @param poppTokenCreator creates the PoPP token
   * @param sessionAccessor provides and stores session data
   * @param egkHashValidationService validates the CVC and AUT certificate pair
   */
  public ReadX509ScenarioResultProcessor(
      final ScenarioResultFinder scenarioResultFinder,
      final X509CertificateProcessor x509CertificateProcessor,
      final PoppTokenCreator poppTokenCreator,
      final SessionAccessor sessionAccessor,
      final EgkHashValidationService egkHashValidationService) {
    this.scenarioResultFinder = scenarioResultFinder;
    this.x509CertificateProcessor = x509CertificateProcessor;
    this.poppTokenCreator = poppTokenCreator;
    this.sessionAccessor = sessionAccessor;
    this.egkHashValidationService = egkHashValidationService;
  }

  /**
   * Validates the returned certificate pair and stores the generated PoPP token in the session.
   *
   * @param sessionId the identifier of the current session
   * @param scenarioResult the result of the READ X.509 scenario
   * @throws ScenarioException if CH.AUT validation or the certificate-pair check fails
   */
  @Override
  public void process(final String sessionId, final ScenarioResult scenarioResult) {
    final var authenticatedResult =
        sessionAccessor.getElcSessionContext(sessionId).authenticateReadX509(scenarioResult);
    final var aut =
        scenarioResultFinder
            .find(
                sessionId, authenticatedResult.scenarioResultSteps(), StepId.READ_EF_C_CH_AUT_E256)
            .data();
    final var x509Data = x509CertificateProcessor.extractCertificateData(sessionId, aut);
    final byte[] cvc = sessionAccessor.getCvc(sessionId);
    checkCertificatePair(sessionId, cvc, aut);
    final var poppToken = poppTokenCreator.createPoppToken(x509Data, sessionId);
    sessionAccessor.storeJwtToken(sessionId, poppToken);
    log.info("| {} Generated PoPP-Token for the client: {}", sessionId, poppToken);
  }

  /**
   * Returns the scenario identifier handled by this processor.
   *
   * @return {@link ScenarioId#READ_X509}
   */
  @Override
  public ScenarioId getScenarioId() {
    return ScenarioId.READ_X509;
  }

  private void checkCertificatePair(final String sessionId, final byte[] cvc, final byte[] aut) {
    final var checkResult =
        egkHashValidationService.validateAndProcess(cvc, aut, CommunicationMode.CONTACT, sessionId);
    if (checkResult == CheckResult.BLOCKED || checkResult == CheckResult.MISMATCH) {
      throw new ScenarioException(
          sessionId, "InvalidCertificatePairT1", BdeErrorCode.INVALID_CERTIFICATE_PAIR_T1);
    }
  }
}
