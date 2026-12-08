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

import de.gematik.refpopp.popp_client.PoppClientApplication;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.env.MapPropertySource;
import org.springframework.stereotype.Component;

/**
 * Wechselt die Konnektor-Konfiguration ({@code connector.*}) zur Laufzeit, ohne den Prozess oder
 * Container neu zu starten.
 *
 * <p>Die Konnektor-Einstellungen stecken in vielen Beans (TLS-Client, Dienstverzeichnis-Cache,
 * SOAP-Actions, Aufrufkontext, ZETA-Client mit den Tokens der SMC-B, offene WebSocket-Verbindung).
 * Statt diese einzeln zurückzusetzen, schließt der Restarter den Spring-Kontext und baut ihn mit
 * den neuen Werten als vorrangiger Property-Quelle neu auf. Damit bleibt kein Zustand des
 * vorherigen Konnektors zurück. Die Werte ersetzen die vorherigen vollständig; eine leere Map
 * stellt die Startkonfiguration wieder her.
 *
 * <p>Schlägt der Start mit den neuen Werten fehl, startet der Kontext mit der Startkonfiguration
 * und der Status steht auf {@link Status#FAILED}, bis die nächste Konfiguration gesetzt wird.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "popp-client.connector-configuration.enabled", havingValue = "true")
public class ConnectorConfigurationRestarter {

  public enum Status {
    ACTIVE,
    RESTARTING,
    FAILED
  }

  public record ConfigurationStatus(Status status, List<String> keys, String error) {}

  private record RestartState(Map<String, Object> overrides, Status status, String error) {}

  private static final String PROPERTY_SOURCE_NAME = "connectorConfigurationOverrides";

  // Der Zustand und die Neustartsperre müssen den Kontextwechsel überdauern.
  private static final AtomicReference<RestartState> STATE =
      new AtomicReference<>(new RestartState(Map.of(), Status.ACTIVE, null));

  private final ConfigurableApplicationContext context;
  private final ApplicationArguments arguments;

  public ConnectorConfigurationRestarter(
      final ConfigurableApplicationContext context, final ApplicationArguments arguments) {
    this.context = context;
    this.arguments = arguments;
  }

  /** Liefert {@code false}, wenn bereits ein Neustart läuft. */
  public boolean restartWith(final Map<String, String> connectorProperties) {
    final var requested =
        new RestartState(Map.copyOf(connectorProperties), Status.RESTARTING, null);
    final var previous =
        STATE.getAndUpdate(current -> current.status() == Status.RESTARTING ? current : requested);
    if (previous.status() == Status.RESTARTING) {
      return false;
    }
    try {
      final var thread =
          new Thread(
              () -> restart(previous.overrides(), requested.overrides()),
              "connector-configuration-restart");
      thread.setDaemon(false);
      AvailabilityChangeEvent.publish(context, ReadinessState.REFUSING_TRAFFIC);
      log.info("Restarting with connector configuration keys {}", getConfigurationStatus().keys());
      thread.start();
    } catch (final RuntimeException e) {
      STATE.set(previous);
      throw e;
    }
    return true;
  }

  public ConfigurationStatus getConfigurationStatus() {
    final var current = STATE.get();
    return new ConfigurationStatus(
        current.status(), current.overrides().keySet().stream().sorted().toList(), current.error());
  }

  private void restart(
      final Map<String, Object> previousOverrides, final Map<String, Object> requestedOverrides) {
    try {
      context.close();
    } catch (final RuntimeException e) {
      log.error("Could not close the previous application context", e);
      STATE.set(new RestartState(previousOverrides, Status.FAILED, failureMessage(e)));
      return;
    }

    try {
      start(requestedOverrides);
      STATE.set(new RestartState(requestedOverrides, Status.ACTIVE, null));
    } catch (final RuntimeException e) {
      log.error("Start with new connector configuration failed, using startup configuration", e);
      String error = failureMessage(e);
      try {
        start(Map.of());
      } catch (final RuntimeException fallbackError) {
        log.error("Could not restart with the startup configuration", fallbackError);
        error += "; fallback failed: " + failureMessage(fallbackError);
      }
      STATE.set(new RestartState(Map.of(), Status.FAILED, error));
    }
  }

  private static String failureMessage(final RuntimeException failure) {
    return NestedExceptionUtils.getMostSpecificCause(failure).toString();
  }

  private void start(final Map<String, Object> overrides) {
    final SpringApplication application = new SpringApplication(PoppClientApplication.class);
    if (!overrides.isEmpty()) {
      application.addInitializers(
          applicationContext ->
              applicationContext
                  .getEnvironment()
                  .getPropertySources()
                  .addFirst(new MapPropertySource(PROPERTY_SOURCE_NAME, overrides)));
    }
    application.run(arguments.getSourceArgs());
  }
}
