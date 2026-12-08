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

import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import de.gematik.refpopp.popp_client.configuration.ConnectorConfigurationRestarter;
import de.gematik.refpopp.popp_client.configuration.ConnectorConfigurationRestarter.ConfigurationStatus;
import de.gematik.refpopp.popp_client.configuration.ConnectorConfigurationRestarter.Status;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ConnectorConfigurationControllerTest {

  private MockMvc mockMvc;
  private ConnectorConfigurationRestarter restarter;

  @BeforeEach
  void setUp() {
    restarter = Mockito.mock(ConnectorConfigurationRestarter.class);
    when(restarter.getConfigurationStatus())
        .thenReturn(new ConfigurationStatus(Status.RESTARTING, List.of(), null));
    mockMvc =
        MockMvcBuilders.standaloneSetup(new ConnectorConfigurationController(restarter)).build();
  }

  @Test
  void replaceRestartsWithConnectorProperties() throws Exception {
    when(restarter.restartWith(anyMap())).thenReturn(true);

    mockMvc
        .perform(
            put("/connector/configuration")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"connector.end-point-url": "https://konnektor:443",
                     "connector.terminal-configuration.ct-id": "CT-1"}
                    """))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.status").value("RESTARTING"));

    verify(restarter)
        .restartWith(
            Map.of(
                "connector.end-point-url", "https://konnektor:443",
                "connector.terminal-configuration.ct-id", "CT-1"));
  }

  @Test
  void replaceRejectsOtherProperties() throws Exception {
    mockMvc
        .perform(
            put("/connector/configuration")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"popp-server.url\": \"wss://elsewhere\"}"))
        .andExpect(status().isBadRequest());

    verify(restarter, never()).restartWith(anyMap());
  }

  @Test
  void replaceRejectsConcurrentRestart() throws Exception {
    when(restarter.restartWith(anyMap())).thenReturn(false);

    mockMvc
        .perform(
            put("/connector/configuration").contentType(MediaType.APPLICATION_JSON).content("{}"))
        .andExpect(status().isConflict());
  }

  @Test
  void getReturnsStatusKeysAndErrorFromSameSnapshot() throws Exception {
    when(restarter.getConfigurationStatus())
        .thenReturn(new ConfigurationStatus(Status.FAILED, List.of(), "Could not restart"));

    mockMvc
        .perform(get("/connector/configuration"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("FAILED"))
        .andExpect(jsonPath("$.keys").isEmpty())
        .andExpect(jsonPath("$.error").value("Could not restart"));
  }
}
