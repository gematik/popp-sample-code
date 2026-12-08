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

package de.gematik.refpopp.popp_client.configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import de.gematik.refpopp.popp_client.configuration.ConnectorConfigurationRestarter.ConfigurationStatus;
import de.gematik.refpopp.popp_client.configuration.ConnectorConfigurationRestarter.Status;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.context.ConfigurableApplicationContext;

class ConnectorConfigurationRestarterTest {

  @Test
  void sharesRestartStateAcrossContextsAndRestoresItIfSchedulingFails() {
    final var currentContext = mock(ConfigurableApplicationContext.class);
    final var nextContext = mock(ConfigurableApplicationContext.class);
    final var args = new DefaultApplicationArguments();
    final var current = new ConnectorConfigurationRestarter(currentContext, args);
    final var next = new ConnectorConfigurationRestarter(nextContext, args);
    final var initial = current.getConfigurationStatus();
    final var failure = new IllegalStateException("Readiness notification failed");
    final var properties =
        Map.of("connector.terminal-configuration.ct-id", "CT-1", "connector.end-point-url", "url");
    final var pending = new AtomicReference<ConfigurationStatus>();
    final var concurrentRestartAccepted = new AtomicBoolean(true);
    doAnswer(
            invocation -> {
              pending.set(next.getConfigurationStatus());
              concurrentRestartAccepted.set(next.restartWith(Map.of()));
              throw failure;
            })
        .when(currentContext)
        .publishEvent(any(AvailabilityChangeEvent.class));

    assertThatThrownBy(() -> current.restartWith(properties)).isSameAs(failure);
    assertThat(pending.get().status()).isEqualTo(Status.RESTARTING);
    assertThat(pending.get().keys())
        .containsExactly("connector.end-point-url", "connector.terminal-configuration.ct-id");
    assertThat(pending.get().error()).isNull();
    assertThat(concurrentRestartAccepted).isFalse();
    assertThat(next.getConfigurationStatus()).isEqualTo(initial);
    verifyNoInteractions(nextContext);
  }
}
