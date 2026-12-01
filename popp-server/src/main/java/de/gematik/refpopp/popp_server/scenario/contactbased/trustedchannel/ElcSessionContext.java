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

import de.gematik.poppcommons.api.enums.BdeErrorCode;
import de.gematik.poppcommons.api.exceptions.ScenarioException;
import de.gematik.refpopp.popp_server.scenario.common.provider.StepId;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResult;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResult.ScenarioResultStep;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Owns the ELC keys and Secure Messaging state for one logical contact-based card request.
 *
 * <p>Supports exactly the protected SELECT DF.ESIGN and READ CH.AUT commands, reserving their
 * command/response counter pairs as 1/2 and 3/4. Mutable-state operations are synchronized. The
 * complete READ X.509 response sequence is authenticated before its data is released.
 *
 * <p>Input arrays are copied, and key/counter accessors return defensive copies. {@link #close()}
 * overwrites the buffers owned by this context; callers remain responsible for copies they obtain.
 * Response authentication closes the context on both success and failure, preventing reuse.
 */
public final class ElcSessionContext implements AutoCloseable {
  private final String sessionId;
  private final byte[] serverEphemeralPublicKey;
  private final byte[] encryptionKey;
  private final byte[] macKey;
  private final byte[] sendSequenceCounter = new byte[16];
  private final ArrayDeque<PendingResponse> pendingResponses = new ArrayDeque<>();
  private int preparedCommands;
  private boolean closed;

  /**
   * Creates an open request context with copies of the ELC key material and an initially zero SSC.
   *
   * @param sessionId the identifier of the logical request owning this context
   * @param serverEphemeralPublicKey the public key to send in GENERAL AUTHENTICATE step 2
   * @param encryptionKey the derived AES encryption key, Kenc
   * @param macKey the derived AES-CMAC key, Kmac
   * @throws NullPointerException if the session identifier or any supplied array is null
   */
  ElcSessionContext(
      final String sessionId,
      final byte[] serverEphemeralPublicKey,
      final byte[] encryptionKey,
      final byte[] macKey) {
    this.sessionId = Objects.requireNonNull(sessionId);
    this.serverEphemeralPublicKey = serverEphemeralPublicKey.clone();
    this.encryptionKey = encryptionKey.clone();
    this.macKey = macKey.clone();
  }

  /**
   * Returns the owning request identifier, including after the context has been closed.
   *
   * @return the logical session identifier
   */
  public String sessionId() {
    return sessionId;
  }

  /**
   * Returns a defensive copy of the service ephemeral public key for ELC step 2.
   *
   * @return the uncompressed service ephemeral public key
   * @throws IllegalStateException if the context has been closed
   */
  public synchronized byte[] serverEphemeralPublicKey() {
    requireOpen();
    return serverEphemeralPublicKey.clone();
  }

  /**
   * Returns a defensive copy of Kenc whose cleanup is the caller's responsibility.
   *
   * @return the AES encryption key
   * @throws IllegalStateException if the context has been closed
   */
  public synchronized byte[] encryptionKey() {
    requireOpen();
    return encryptionKey.clone();
  }

  /**
   * Returns a defensive copy of Kmac whose cleanup is the caller's responsibility.
   *
   * @return the AES-CMAC key
   * @throws IllegalStateException if the context has been closed
   */
  public synchronized byte[] macKey() {
    requireOpen();
    return macKey.clone();
  }

  /**
   * Returns a defensive copy of the current 16-byte send sequence counter.
   *
   * <p>Command preparation advances this counter past the reserved response counter as well.
   *
   * @return the current SSC, initially all zero
   * @throws IllegalStateException if the context has been closed
   */
  public synchronized byte[] sendSequenceCounter() {
    requireOpen();
    return sendSequenceCounter.clone();
  }

  /**
   * Protects the next SELECT/READ command and reserves the counter for its matching response.
   *
   * <p>Requires SELECT DF.ESIGN first and READ CH.AUT second, with no repetitions or additional
   * commands. Counter pairs are reserved while preparing the complete scenario batch. Sequence,
   * counter, APDU-encoding and cryptographic failures close the context.
   *
   * @param stepId {@link StepId#SELECT_DF_ESIGN} or {@link StepId#READ_EF_C_CH_AUT_E256}, in that
   *     order
   * @param plainCommand the complete unprotected command APDU encoded as hexadecimal text
   * @return the complete protected command APDU encoded as hexadecimal text
   * @throws ScenarioException with {@link BdeErrorCode#SERVICE_INTERNAL_SERVER_ERROR} if protection
   *     fails, the sequence is invalid, the counter is exhausted or the context is closed
   */
  public synchronized String protectCommand(final StepId stepId, final String plainCommand) {
    try {
      requireOpen();
      if ((preparedCommands == 0 && stepId != StepId.SELECT_DF_ESIGN)
          || (preparedCommands == 1 && stepId != StepId.READ_EF_C_CH_AUT_E256)
          || preparedCommands >= 2) {
        throw new IllegalStateException("Unexpected or repeated secure-messaging command");
      }
      incrementCounter();
      final var command =
          SecureMessaging.protectCommand(
              encryptionKey, macKey, sendSequenceCounter, HexFormat.of().parseHex(plainCommand));
      // The scenario sends both commands at once; reserve each intervening response counter.
      incrementCounter();
      pendingResponses.addLast(new PendingResponse(stepId, sendSequenceCounter.clone()));
      preparedCommands++;
      return HexFormat.of().formatHex(command);
    } catch (final GeneralSecurityException
        | IOException
        | IllegalArgumentException
        | IllegalStateException e) {
      close();
      throw new ScenarioException(
          sessionId, "Cannot protect contact APDU", BdeErrorCode.SERVICE_INTERNAL_SERVER_ERROR, e);
    }
  }

  /**
   * Authenticates the complete GA2/SELECT/READ result using the reserved response counters.
   *
   * <p>Requires an empty successful GA2 response followed by both protected responses in order.
   * SELECT must return an authenticated {@code 9000} with no data; READ allows authenticated {@code
   * 9000} or {@code 6281}. Response MACs and inner/outer status consistency are checked before data
   * is released, and encrypted data is decrypted only after successful authentication.
   *
   * <p>The context is always closed before this method returns or propagates an error. A successful
   * result contains the original certificate bytes without the Secure Messaging envelope.
   *
   * @param result the ordered READ X.509 scenario result after both commands have been prepared
   * @return a new scenario result containing authenticated, unwrapped SELECT and READ data
   * @throws ScenarioException with {@link BdeErrorCode#INVALID_AUTHENTICATION} if the sequence,
   *     statuses, response protection or context state is invalid
   */
  public synchronized ScenarioResult authenticateReadX509(final ScenarioResult result) {
    try {
      requireOpen();
      final var steps = result.scenarioResultSteps();
      if (preparedCommands != 2
          || pendingResponses.size() != 2
          || steps.size() != 3
          || !steps.get(0).is(StepId.MUTUAL_AUTHENTICATION_STEP_2)
          || !steps.get(1).is(StepId.SELECT_DF_ESIGN)
          || !steps.get(2).is(StepId.READ_EF_C_CH_AUT_E256)) {
        throw new IllegalStateException("Unexpected protected READ X.509 response sequence");
      }
      final var ga2 = steps.get(0);
      if (!"9000".equalsIgnoreCase(ga2.statusWord()) || ga2.data().length != 0) {
        throw new IllegalArgumentException("Expected empty successful ELC step 2 response");
      }
      final var select = authenticateResponse(steps.get(1));
      if (select.data().length != 0) {
        throw new IllegalArgumentException("Unexpected data in SELECT DF.ESIGN response");
      }
      final var aut = authenticateResponse(steps.get(2));
      return new ScenarioResult(result.name(), List.of(ga2, select, aut));
    } catch (final GeneralSecurityException | IllegalArgumentException | IllegalStateException e) {
      throw new ScenarioException(
          sessionId,
          "Invalid contact secure-messaging response",
          BdeErrorCode.INVALID_AUTHENTICATION,
          e);
    } finally {
      close();
    }
  }

  private ScenarioResultStep authenticateResponse(final ScenarioResultStep response)
      throws GeneralSecurityException {
    final var pending = pendingResponses.getFirst();
    if (!response.is(pending.stepId())) {
      throw new IllegalArgumentException("Secure-messaging response order mismatch");
    }
    final var data =
        SecureMessaging.unprotectResponse(
            encryptionKey,
            macKey,
            pending.counter(),
            response.data(),
            HexFormat.of().parseHex(response.statusWord()));
    if (!pending
        .stepId()
        .expectedStatusWords()
        .contains(response.statusWord().toLowerCase(Locale.ROOT))) {
      throw new GeneralSecurityException("Unexpected authenticated response status word");
    }
    pendingResponses.removeFirst();
    return new ScenarioResultStep(response.name(), response.statusWord(), data);
  }

  private void incrementCounter() {
    for (int i = sendSequenceCounter.length - 1; i >= 0; i--) {
      if (++sendSequenceCounter[i] != 0) {
        return;
      }
    }
    throw new IllegalStateException("Secure-messaging counter exhausted");
  }

  /**
   * Closes the context and overwrites its public-key, session-key and stored counter buffers.
   *
   * <p>Clears pending responses and prevents further key access, command protection or response
   * authentication. Repeated calls are safe. Previously returned array copies are not modified.
   */
  @Override
  public synchronized void close() {
    Arrays.fill(serverEphemeralPublicKey, (byte) 0);
    Arrays.fill(encryptionKey, (byte) 0);
    Arrays.fill(macKey, (byte) 0);
    Arrays.fill(sendSequenceCounter, (byte) 0);
    pendingResponses.forEach(pending -> Arrays.fill(pending.counter(), (byte) 0));
    pendingResponses.clear();
    closed = true;
  }

  private void requireOpen() {
    if (closed) {
      throw new IllegalStateException("ELC context has been closed");
    }
  }

  private record PendingResponse(StepId stepId, byte[] counter) {
    @Override
    public boolean equals(final Object obj) {
      return obj instanceof PendingResponse(final StepId otherStepId, final byte[] otherCounter)
          && stepId == otherStepId
          && Arrays.equals(counter, otherCounter);
    }

    @Override
    public int hashCode() {
      return 31 * Objects.hashCode(stepId) + Arrays.hashCode(counter);
    }

    @Override
    public String toString() {
      return "PendingResponse[stepId=" + stepId + ", counter=" + Arrays.toString(counter) + "]";
    }
  }
}
