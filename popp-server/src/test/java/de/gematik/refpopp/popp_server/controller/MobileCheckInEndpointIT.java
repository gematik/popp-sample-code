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

package de.gematik.refpopp.popp_server.controller;

import static de.gematik.refpopp.popp_server.security.ZetaClientDataTestData.clientDataHeader;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import de.gematik.refpopp.popp_server.model.PoppMessageRecord;
import de.gematik.refpopp.popp_server.model.PoppTokenGenerationRecord;
import de.gematik.refpopp.popp_server.model.PoppTokenGenerationStatus;
import de.gematik.refpopp.popp_server.repository.PoppMessageRecordRepository;
import de.gematik.refpopp.popp_server.repository.PoppTokenGenerationRecordRepository;
import de.gematik.refpopp.popp_server.scenario.BaseIntegrationTest;
import de.gematik.refpopp.popp_server.security.ZetaClientDataResolver;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.ObjectMapper;

@AutoConfigureMockMvc
class MobileCheckInEndpointIT extends BaseIntegrationTest {

  private static final String ENDPOINT = "/popp/patient/api/v1/mobile/checkin";

  @Autowired private MockMvc mockMvc;
  @Autowired private PoppMessageRecordRepository messageRepository;
  @Autowired private PoppTokenGenerationRecordRepository recordRepository;

  private final ObjectMapper mapper = new ObjectMapper();
  private UUID messageId;

  @AfterEach
  void removeTestRecords() {
    if (messageId != null) {
      recordRepository.deleteById(messageId);
      messageRepository.deleteById(messageId);
    }
  }

  @Test
  void createsAndReusesPendingRecordThroughHttp() throws Exception {
    final var actor = "actor-" + UUID.randomUUID();
    final var first =
        mockMvc
            .perform(request(actor, "workplace-a", "CLIENT-1/2.1", "guard-client-a"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.state").value("pending"))
            .andReturn();
    messageId =
        UUID.fromString(
            mapper
                .readTree(first.getResponse().getContentAsString())
                .get("poppStatusRecordId")
                .asString());

    final var originalMessage = messageRepository.findById(messageId).orElseThrow();
    assertThat(originalMessage.getClientId()).isEqualTo("guard-client-a");

    mockMvc
        .perform(request(actor, "workplace-b", "CLIENT-2/3.0", "guard-client-b"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.state").value("pending"))
        .andExpect(jsonPath("$.poppStatusRecordId").value(messageId.toString()));

    final var message = messageRepository.findById(messageId).orElseThrow();
    final var poppRecord = recordRepository.findById(messageId).orElseThrow();
    assertThat(message.getStatus()).isEqualTo(PoppTokenGenerationStatus.PENDING);
    assertThat(message).isEqualTo(originalMessage);
    assertThat(poppRecord.getPatientId()).isEqualTo("L123456789");
    assertThat(poppRecord.getInsurerId()).isEqualTo("123456789");
    assertThat(poppRecord.getActorId()).isEqualTo(actor);
    assertThat(poppRecord.getWorkplaceId()).isEqualTo("workplace-a");

    mockMvc
        .perform(
            get(ENDPOINT + "/poppStatusRecordId")
                .header(ZetaClientDataResolver.HEADER_NAME, clientDataHeader("guard-client-b"))
                .header("x-useragent", "CLIENT-1/2.1")
                .param("statusrequest", messageId.toString()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.errorCode").value("noResource"))
        .andExpect(jsonPath("$.errorDetail").value("Status identifier unknown for this client"))
        .andExpect(jsonPath("$.state").doesNotExist())
        .andExpect(jsonPath("$.poppStatusRecordId").doesNotExist());
    mockMvc
        .perform(
            get(ENDPOINT + "/poppStatusRecordId")
                .header(ZetaClientDataResolver.HEADER_NAME, clientDataHeader("guard-client-a"))
                .param("statusrequest", messageId.toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.state").value("pending"))
        .andExpect(jsonPath("$.poppStatusRecordId").value(messageId.toString()));

    assertThat(messageRepository.findById(messageId)).contains(originalMessage);
    assertThat(recordRepository.findById(messageId)).contains(poppRecord);
  }

  @ParameterizedTest
  @MethodSource("clientIds")
  void persistsGuardClientIdUnchanged(String clientId) throws Exception {
    final var actor = "actor-" + UUID.randomUUID();
    final var result =
        mockMvc
            .perform(request(actor, "workplace-a", "SOFTWARE-ONLY/9.9", clientId))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.state").value("pending"))
            .andReturn();
    messageId =
        UUID.fromString(
            mapper
                .readTree(result.getResponse().getContentAsString())
                .get("poppStatusRecordId")
                .asString());

    assertThat(messageRepository.findById(messageId))
        .get()
        .extracting(PoppMessageRecord::getClientId)
        .isEqualTo(clientId);
    assertThat(recordRepository.findById(messageId))
        .get()
        .extracting(PoppTokenGenerationRecord::getMessageId)
        .isEqualTo(messageId);

    mockMvc
        .perform(
            get(ENDPOINT + "/poppStatusRecordId")
                .header(ZetaClientDataResolver.HEADER_NAME, clientDataHeader(clientId))
                .param("statusrequest", messageId.toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.state").value("pending"))
        .andExpect(jsonPath("$.poppStatusRecordId").value(messageId.toString()));
  }

  private static Stream<String> clientIds() {
    return Stream.of(
        "GuArD/client:instance_1",
        " \tGuard-Client \n",
        "Client-\u00e9",
        "Client-e\u0301",
        "Client-\ud83d\ude80",
        "c".repeat(256),
        "c".repeat(4096));
  }

  private MockHttpServletRequestBuilder request(
      final String actor, final String workplace, final String userAgent, final String clientId) {
    return post(ENDPOINT)
        .contentType(MediaType.APPLICATION_JSON)
        .header("x-useragent", userAgent)
        .header(ZetaClientDataResolver.HEADER_NAME, clientDataHeader(clientId))
        .header("x-kvnr", "L123456789")
        .header("x-iknr", "123456789")
        .content(
            """
            {"telematikId":"%s","workplaceId":"%s"}
            """
                .formatted(actor, workplace));
  }
}
