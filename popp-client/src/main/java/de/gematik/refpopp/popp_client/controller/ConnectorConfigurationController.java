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

package de.gematik.refpopp.popp_client.controller;

import de.gematik.refpopp.popp_client.configuration.ConnectorConfigurationRestarter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/connector/configuration")
@ConditionalOnProperty(name = "popp-client.connector-configuration.enabled", havingValue = "true")
@Tag(
    name = "Connector Configuration",
    description = "Switches the connector configuration at runtime, e.g. between test connectors.")
public class ConnectorConfigurationController {

  private static final String PREFIX = "connector.";

  private final ConnectorConfigurationRestarter restarter;

  public ConnectorConfigurationController(final ConnectorConfigurationRestarter restarter) {
    this.restarter = restarter;
  }

  @PutMapping
  @Operation(
      summary =
          "Replaces the connector.* properties and restarts the application context;"
              + " {} restores the startup configuration. Poll GET until ACTIVE or FAILED.")
  public ResponseEntity<Map<String, Object>> replace(
      @RequestBody final Map<String, String> connectorProperties) {
    final var invalidKeys =
        connectorProperties.keySet().stream().filter(key -> !key.startsWith(PREFIX)).toList();
    if (!invalidKeys.isEmpty()) {
      return ResponseEntity.badRequest()
          .body(Map.of("error", "Only " + PREFIX + "* properties allowed: " + invalidKeys));
    }
    if (!restarter.restartWith(connectorProperties)) {
      return ResponseEntity.status(HttpStatus.CONFLICT)
          .body(Map.of("error", "Restart already in progress"));
    }
    return ResponseEntity.accepted().body(state());
  }

  @GetMapping
  @Operation(summary = "Status of the last configuration change and the configured keys")
  public Map<String, Object> get() {
    return state();
  }

  private Map<String, Object> state() {
    final var configuration = restarter.getConfigurationStatus();
    final Map<String, Object> state = new LinkedHashMap<>();
    state.put("status", configuration.status());
    state.put("keys", configuration.keys());
    if (configuration.error() != null) {
      state.put("error", configuration.error());
    }
    return state;
  }
}
