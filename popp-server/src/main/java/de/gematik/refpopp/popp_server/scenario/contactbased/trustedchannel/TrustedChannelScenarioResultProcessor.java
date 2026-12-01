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

import de.gematik.openhealth.crypto.CryptoException;
import de.gematik.poppcommons.api.enums.BdeErrorCode;
import de.gematik.poppcommons.api.exceptions.ScenarioException;
import de.gematik.refpopp.popp_server.scenario.common.provider.ScenarioId;
import de.gematik.refpopp.popp_server.scenario.common.provider.StepId;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResult;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResultFinder;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResultProcessor;
import de.gematik.refpopp.popp_server.sessionmanagement.SessionAccessor;
import de.gematik.refpopp.popp_server.sessionmanagement.SessionContainer.SessionStorageKey;
import java.io.IOException;
import java.security.NoSuchAlgorithmException;
import org.springframework.stereotype.Component;

/**
 * Processes the first ELC trusted-channel scenario for a contact-based card request.
 *
 * <p>Uses the previously validated card CVC public key and the GENERAL AUTHENTICATE step 1 response
 * to derive and store a request-bound {@link ElcSessionContext}. The context supplies the matching
 * service ephemeral public key for step 2 and the keys for subsequent Secure Messaging.
 *
 * <p>Key derivation alone does not prove card possession. That proof requires authenticating the
 * protected responses in the subsequent READ X.509 scenario.
 */
@Component
public class TrustedChannelScenarioResultProcessor implements ScenarioResultProcessor {
  private final SessionAccessor sessionAccessor;
  private final ScenarioResultFinder resultFinder;
  private final ElcKeyAgreement keyAgreement;

  /**
   * Creates a processor using the services required for request-bound ELC key agreement.
   *
   * @param sessionAccessor retrieves the validated card public key and stores the ELC context
   * @param resultFinder locates the GENERAL AUTHENTICATE step 1 response
   * @param keyAgreement validates the response and derives the ELC session context
   */
  public TrustedChannelScenarioResultProcessor(
      final SessionAccessor sessionAccessor,
      final ScenarioResultFinder resultFinder,
      final ElcKeyAgreement keyAgreement) {
    this.sessionAccessor = sessionAccessor;
    this.resultFinder = resultFinder;
    this.keyAgreement = keyAgreement;
  }

  /**
   * Derives and stores the ELC context for the current logical request.
   *
   * <p>Requires a card CVC public key retained after successful CVC validation. Malformed responses
   * and key-agreement failures are mapped to scenario errors. A derived context that cannot be
   * stored because of an invalid request state is closed.
   *
   * @param sessionId the identifier of the active logical request
   * @param scenarioResult the result containing the GENERAL AUTHENTICATE step 1 response
   * @throws ScenarioException if the validated card key or response is missing, the response is
   *     invalid, key agreement fails or the context cannot be stored
   */
  @Override
  public void process(final String sessionId, final ScenarioResult scenarioResult) {
    final var cardPublicKey =
        sessionAccessor
            .retrieveSessionData(sessionId, SessionStorageKey.ELC_CARD_PUBLIC_KEY, byte[].class)
            .orElseThrow(
                () ->
                    new ScenarioException(
                        sessionId,
                        "No validated card CVC public key found for ELC",
                        BdeErrorCode.UNSUPPORTED_WORKFLOW));
    final var response =
        resultFinder.find(
            sessionId, scenarioResult.scenarioResultSteps(), StepId.MUTUAL_AUTHENTICATION_STEP_1);
    ElcSessionContext context = null;
    try {
      context = keyAgreement.establish(sessionId, cardPublicKey, response.data());
      sessionAccessor.storeElcSessionContext(sessionId, context);
    } catch (final IOException | IllegalArgumentException e) {
      throw new ScenarioException(
          sessionId, "Invalid ELC response", BdeErrorCode.INVALID_MESSAGE, e);
    } catch (final CryptoException | NoSuchAlgorithmException e) {
      throw new ScenarioException(
          sessionId, "ELC key agreement failed", BdeErrorCode.SERVICE_INTERNAL_SERVER_ERROR, e);
    } catch (final IllegalStateException e) {
      if (context != null) {
        context.close();
      }
      throw new ScenarioException(
          sessionId, "ELC context cannot be stored", BdeErrorCode.UNSUPPORTED_WORKFLOW, e);
    }
  }

  /**
   * Returns the trusted-channel scenario handled by this processor.
   *
   * @return {@link ScenarioId#TRUSTED_CHANNEL_STEP_1}
   */
  @Override
  public ScenarioId getScenarioId() {
    return ScenarioId.TRUSTED_CHANNEL_STEP_1;
  }
}
