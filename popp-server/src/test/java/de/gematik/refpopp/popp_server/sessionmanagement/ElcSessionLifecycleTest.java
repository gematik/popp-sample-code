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

package de.gematik.refpopp.popp_server.sessionmanagement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.gematik.refpopp.popp_server.scenario.contactbased.trustedchannel.ElcSessionContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ElcSessionLifecycleTest {
  private final SessionContainer container = new SessionContainer();

  @ParameterizedTest
  @ValueSource(strings = {"request", "session", "storage", "connection", "shutdown"})
  void closesContextOnEveryExistingCleanupRoute(final String cleanup) {
    final var context = context("transport::request");
    container.tryBeginRequest("transport", context.sessionId());
    container.storeElcSessionContext(context.sessionId(), context);
    switch (cleanup) {
      case "request" -> container.clearRequestState(context.sessionId());
      case "session" -> container.clearSession(context.sessionId());
      case "storage" -> container.removeDataFromSessionStorage(context.sessionId());
      case "connection" -> container.clearConnection("transport");
      case "shutdown" -> container.destroy();
      default -> throw new AssertionError(cleanup);
    }
    verify(context).close();
    assertThat(container.retrieveElcSessionContext(context.sessionId())).isEmpty();
  }

  @Test
  void isolatesConnectionsAndReusedClientRequestIds() {
    final var first = context("first::request");
    final var other = context("second::request");
    container.tryBeginRequest("first", first.sessionId());
    container.tryBeginRequest("second", other.sessionId());
    container.storeElcSessionContext(first.sessionId(), first);
    container.storeElcSessionContext(other.sessionId(), other);
    container.clearRequestState(first.sessionId());
    verify(first).close();
    verify(other, never()).close();
    final var next = context(first.sessionId());
    assertThat(container.tryBeginRequest("first", next.sessionId())).isTrue();
    container.storeElcSessionContext(next.sessionId(), next);
    assertThat(container.retrieveElcSessionContext(next.sessionId())).contains(next);
    assertThat(container.retrieveElcSessionContext(other.sessionId())).contains(other);
    container.clearConnection("first");
    verify(next).close();
    verify(other, never()).close();
    container.clearConnection("second");
    verify(other).close();
  }

  @Test
  void rejectsDuplicateAgreementInsteadOfOverwritingOrReusingKeys() {
    final var first = context("transport::request");
    final var sessionId = first.sessionId();
    final var duplicate = context(sessionId);
    container.tryBeginRequest("transport", sessionId);
    container.storeElcSessionContext(sessionId, first);
    assertThatThrownBy(() -> container.storeElcSessionContext(sessionId, duplicate))
        .isInstanceOf(IllegalStateException.class);
    verify(duplicate).close();
    verify(first, never()).close();
    assertThat(container.retrieveElcSessionContext(sessionId)).contains(first);
    container.clearConnection("transport");
  }

  @Test
  void rejectsContextFromAnotherRequestAndErasesIt() {
    final var context = context("transport::first");
    container.tryBeginRequest("transport", "transport::second");
    assertThatThrownBy(() -> container.storeElcSessionContext("transport::second", context))
        .isInstanceOf(IllegalStateException.class);
    verify(context).close();
    assertThat(container.retrieveElcSessionContext("transport::second")).isEmpty();
  }

  @Test
  void rejectsLateContextAfterRequestCleanup() {
    final var context = context("transport::request");
    final var sessionId = context.sessionId();
    container.tryBeginRequest("transport", sessionId);
    container.clearRequestState(sessionId);
    assertThatThrownBy(() -> container.storeElcSessionContext(sessionId, context))
        .isInstanceOf(IllegalStateException.class);
    verify(context).close();
    assertThat(container.retrieveElcSessionContext(sessionId)).isEmpty();
  }

  @Test
  void rejectsAndClosesLateContextEvenIfRequestStartsAfterShutdown() {
    container.destroy();
    final var context = context("transport::request");
    final var sessionId = context.sessionId();
    container.tryBeginRequest("transport", sessionId);
    assertThatThrownBy(() -> container.storeElcSessionContext(sessionId, context))
        .isInstanceOf(IllegalStateException.class);
    verify(context).close();
    assertThat(container.retrieveElcSessionContext(sessionId)).isEmpty();
  }

  private static ElcSessionContext context(final String sessionId) {
    final var context = mock(ElcSessionContext.class);
    when(context.sessionId()).thenReturn(sessionId);
    return context;
  }
}
