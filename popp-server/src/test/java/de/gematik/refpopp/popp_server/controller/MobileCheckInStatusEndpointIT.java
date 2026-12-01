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
import static de.gematik.refpopp.popp_server.security.ZetaClientDataTestData.encode;
import static de.gematik.refpopp.popp_server.security.ZetaUserInfoTestData.userInfoHeader;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import de.gematik.refpopp.popp_server.model.PoppMessageRecord;
import de.gematik.refpopp.popp_server.model.PoppTokenGenerationRecord;
import de.gematik.refpopp.popp_server.model.PoppTokenGenerationStatus;
import de.gematik.refpopp.popp_server.repository.PoppMessageRecordRepository;
import de.gematik.refpopp.popp_server.repository.PoppTokenGenerationRecordRepository;
import de.gematik.refpopp.popp_server.scenario.BaseIntegrationTest;
import de.gematik.refpopp.popp_server.security.ZetaClientDataResolver;
import de.gematik.refpopp.popp_server.tokengeneration.PoppTokenGenerationRecordService;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@AutoConfigureMockMvc
@TestPropertySource(properties = "popp.token-generation.expiration.cron=-")
class MobileCheckInStatusEndpointIT extends BaseIntegrationTest {

  private static final String ENDPOINT = "/popp/patient/api/v1/mobile/checkin/poppStatusRecordId";

  @Autowired private MockMvc mockMvc;
  @Autowired private PoppMessageRecordRepository messageRepository;
  @Autowired private PoppTokenGenerationRecordRepository recordRepository;
  @Autowired private PoppTokenGenerationRecordService recordService;

  private final List<UUID> createdIds = new ArrayList<>();

  @AfterEach
  void removeTestRecords() {
    recordRepository.deleteAllById(createdIds);
    messageRepository.deleteAllById(createdIds);
  }

  @ParameterizedTest
  @CsvSource({
    "PENDING,pending,false",
    "SUCCESS,success,false",
    "CANCELED,canceled,false",
    "PENDING,pending,true",
    "SUCCESS,success,true",
    "CANCELED,canceled,true"
  })
  void readsStoredStateOnlyForOwnerWithoutChangingRecords(
      PoppTokenGenerationStatus state, String expectedState, boolean hasPoppData) throws Exception {
    final var createdAt = Instant.now().minusSeconds(60);
    final var id = persistMessage(state, createdAt);
    if (hasPoppData) {
      persistPoppRecord(id, createdAt);
    }
    final var before = messageRepository.findById(id).orElseThrow();
    final var poppBefore = recordRepository.findById(id);

    assertStatus(id, expectedState);
    assertStatus(id, expectedState);

    assertThat(messageRepository.findById(id)).contains(before);
    assertThat(recordRepository.findById(id)).isEqualTo(poppBefore);
  }

  @ParameterizedTest
  @CsvSource({
    "PENDING,false", "SUCCESS,false", "CANCELED,false",
    "PENDING,true", "SUCCESS,true", "CANCELED,true"
  })
  void foreignAndUnknownIdentifiersHaveIdenticalResponsesWithoutChangingRecords(
      PoppTokenGenerationStatus state, boolean hasPoppData) throws Exception {
    final var createdAt = Instant.now().minusSeconds(60);
    final var id = persistMessage(state, createdAt);
    if (hasPoppData) {
      persistPoppRecord(id, createdAt);
    }
    final var before = messageRepository.findById(id).orElseThrow();
    final var poppBefore = recordRepository.findById(id);
    final var unknownId = UUID.randomUUID();

    final var foreignResponse = assertUnknownStatus(id, "other-client");
    final var unknownResponse = assertUnknownStatus(unknownId, "other-client");
    final var unknownResponseForOwner = assertUnknownStatus(unknownId, before.getClientId());

    assertThat(foreignResponse).isEqualTo(unknownResponse).isEqualTo(unknownResponseForOwner);
    assertThat(messageRepository.findById(id)).contains(before);
    assertThat(recordRepository.findById(id)).isEqualTo(poppBefore);
    assertThat(messageRepository.findById(unknownId)).isEmpty();
    assertThat(recordRepository.findById(unknownId)).isEmpty();
  }

  @ParameterizedTest
  @MethodSource("differentClientIds")
  void comparesDecodedClientIdsExactly(String ownerId, String otherId) throws Exception {
    final var id = persistMessage(PoppTokenGenerationStatus.PENDING, Instant.now(), ownerId);
    final var before = messageRepository.findById(id).orElseThrow();

    assertStatus(id, "pending", ownerId);
    assertUnknownStatus(id, otherId);
    assertStatus(id, "pending", ownerId);

    assertThat(messageRepository.findById(id)).contains(before);
  }

  private static Stream<Arguments> differentClientIds() {
    return Stream.of(
        Arguments.of("Client-A", "client-a"),
        Arguments.of("Client-A", " Client-A"),
        Arguments.of("Client-A", "Client-A "),
        Arguments.of(" \tClient-A \n", "Client-A"),
        Arguments.of("Client-\u00e9", "Client-e\u0301"),
        Arguments.of("Client-e\u0301", "Client-\u00e9"),
        Arguments.of("Client-\ud83d\ude80", "Client-\ud83d\ude81"),
        Arguments.of("c".repeat(4096), "c".repeat(4095) + "d"));
  }

  @ParameterizedTest
  @MethodSource("equivalentClientDataHeaders")
  void acceptsEquivalentClientContextsWithoutUsingProductMetadata(
      String headerName, String headerValue) throws Exception {
    final var id = persistMessage(PoppTokenGenerationStatus.PENDING, Instant.now(), "??????");
    final var before = messageRepository.findById(id).orElseThrow();

    assertStatus(
        get(ENDPOINT)
            .header(headerName, headerValue)
            .header("x-useragent", "OTHER-SOFTWARE/9.9")
            .param("statusrequest", id.toString()),
        id,
        "pending");

    assertThat(messageRepository.findById(id)).contains(before);
  }

  private static Stream<Arguments> equivalentClientDataHeaders() {
    final var header = clientDataHeader("??????");
    final var padded = header + "=".repeat((4 - header.length() % 4) % 4);
    final var changedMetadata =
        encode(
            """
            {"client_id":"??????","product_id":"different-product","product_version":"9.9",
             "platform":"linux","future":{"client_id":"other-client"}}
            """);
    return Stream.of(
        Arguments.of(ZetaClientDataResolver.HEADER_NAME, header),
        Arguments.of("zeta-client-data", header),
        Arguments.of(ZetaClientDataResolver.HEADER_NAME, padded),
        Arguments.of("zeta-client-data", padded),
        Arguments.of(ZetaClientDataResolver.HEADER_NAME, changedMetadata));
  }

  @Test
  void doesNotAuthorizeUsingProductMetadataOrSoftwareIdentity() throws Exception {
    final var id = persistMessage(PoppTokenGenerationStatus.PENDING, Instant.now());
    final var before = messageRepository.findById(id).orElseThrow();
    final var header =
        encode(
            """
            {"client_id":"other-client","product_id":"client-id","product_version":"2.1",
             "platform":"linux","future":{"client_id":"client-id"}}
            """);

    assertStatus(id, "pending");
    assertUnknownStatus(
        get(ENDPOINT)
            .header(ZetaClientDataResolver.HEADER_NAME, header)
            .header("x-useragent", "client-id/2.1")
            .param("statusrequest", id.toString()));
    assertStatus(id, "pending");

    assertThat(messageRepository.findById(id)).contains(before);
  }

  @Test
  void reportsDeliveryAndRetainsSuccessAfterPoppDataIsDeleted() throws Exception {
    final var id = persistLinkedRecord(Instant.now().minusSeconds(60));
    final var pendingMessage = messageRepository.findById(id).orElseThrow();
    final var pendingRecord = recordRepository.findById(id).orElseThrow();

    assertStatus(id, "pending");

    assertThat(messageRepository.findById(id)).contains(pendingMessage);
    assertThat(recordRepository.findById(id)).contains(pendingRecord);

    mockMvc
        .perform(
            post("/popp/practitioner/api/v1/token-deliveries")
                .contentType(MediaType.APPLICATION_JSON)
                .header("x-useragent", "CLIENT-1/2.1")
                .header("ZETA-User-Info", userInfoHeader("actor-" + id))
                .content(
                    """
                    {"telematikId":"actor-%s","limit":1}
                    """
                        .formatted(id)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.popptokens[0].poppStatusRecordId").value(id.toString()))
        .andExpect(jsonPath("$.popptokens[0].token").isNotEmpty());

    final var deliveredMessage = messageRepository.findById(id).orElseThrow();
    assertThat(deliveredMessage.getStatus()).isEqualTo(PoppTokenGenerationStatus.SUCCESS);
    assertThat(deliveredMessage.getTokenDeliveredAt()).isNotNull();
    assertThat(deliveredMessage.getPushSentAt()).isNull();

    assertStatus(id, "success");

    assertThat(messageRepository.findById(id)).contains(deliveredMessage);
    assertThat(recordRepository.findById(id)).contains(pendingRecord);

    recordService.markPushSent(id);
    final var completedMessage = messageRepository.findById(id).orElseThrow();
    assertThat(completedMessage.getPushSentAt()).isNotNull();
    assertThat(recordRepository.findById(id)).isEmpty();

    assertStatus(id, "success");
    assertStatus(id, "success");
    assertUnknownStatus(id, "other-client");

    assertThat(messageRepository.findById(id)).contains(completedMessage);
    assertThat(recordRepository.findById(id)).isEmpty();
  }

  @Test
  void reportsCancellationAfterExpirationWithoutChangingStatusDuringReads() throws Exception {
    final var id = persistLinkedRecord(Instant.now().minus(Duration.ofHours(73)));
    final var pendingMessage = messageRepository.findById(id).orElseThrow();
    final var pendingRecord = recordRepository.findById(id).orElseThrow();

    assertStatus(id, "pending");

    assertThat(messageRepository.findById(id)).contains(pendingMessage);
    assertThat(recordRepository.findById(id)).contains(pendingRecord);

    recordService.expireRecords();
    final var canceledMessage = messageRepository.findById(id).orElseThrow();
    assertThat(canceledMessage.getStatus()).isEqualTo(PoppTokenGenerationStatus.CANCELED);
    assertThat(recordRepository.findById(id)).isEmpty();

    assertStatus(id, "canceled");
    assertStatus(id, "canceled");
    assertUnknownStatus(id, "other-client");

    assertThat(messageRepository.findById(id)).contains(canceledMessage);
    assertThat(recordRepository.findById(id)).isEmpty();
  }

  @Test
  void returnsNotFoundForUnknownUuidWithoutCreatingRecords() throws Exception {
    final var id = UUID.randomUUID();
    assertThat(messageRepository.findById(id)).isEmpty();

    assertUnknownStatus(id, "client-id");

    assertThat(messageRepository.findById(id)).isEmpty();
    assertThat(recordRepository.findById(id)).isEmpty();
  }

  private void assertStatus(UUID id, String expectedState) throws Exception {
    assertStatus(id, expectedState, "client-id");
  }

  private void assertStatus(UUID id, String expectedState, String clientId) throws Exception {
    assertStatus(statusRequest(id, clientId), id, expectedState);
  }

  private void assertStatus(MockHttpServletRequestBuilder request, UUID id, String expectedState)
      throws Exception {
    mockMvc
        .perform(request)
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(
            content()
                .json(
                    """
                    {"state":"%s","poppStatusRecordId":"%s"}
                    """
                        .formatted(expectedState, id),
                    JsonCompareMode.STRICT));
  }

  private String assertUnknownStatus(UUID id, String clientId) throws Exception {
    return assertUnknownStatus(statusRequest(id, clientId).header("x-useragent", "client-id/2.1"));
  }

  private String assertUnknownStatus(MockHttpServletRequestBuilder request) throws Exception {
    return mockMvc
        .perform(request)
        .andExpect(status().isNotFound())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(
            content()
                .json(
                    """
                    {"errorCode":"noResource","errorDetail":"Status identifier unknown for this client"}
                    """,
                    JsonCompareMode.STRICT))
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private MockHttpServletRequestBuilder statusRequest(UUID id, String clientId) {
    return get(ENDPOINT)
        .header(ZetaClientDataResolver.HEADER_NAME, clientDataHeader(clientId))
        .param("statusrequest", id.toString());
  }

  private UUID persistMessage(PoppTokenGenerationStatus state, Instant createdAt) {
    return persistMessage(state, createdAt, "client-id");
  }

  private UUID persistMessage(PoppTokenGenerationStatus state, Instant createdAt, String clientId) {
    final var id = UUID.randomUUID();
    createdIds.add(id);
    final var message = new PoppMessageRecord(id, clientId, createdAt);
    message.setStatus(state);
    if (state == PoppTokenGenerationStatus.SUCCESS) {
      message.setTokenDeliveredAt(createdAt.plusSeconds(30));
    }
    messageRepository.saveAndFlush(message);
    return id;
  }

  private UUID persistLinkedRecord(Instant createdAt) {
    final var id = persistMessage(PoppTokenGenerationStatus.PENDING, createdAt);
    persistPoppRecord(id, createdAt);
    return id;
  }

  private void persistPoppRecord(UUID id, Instant createdAt) {
    recordRepository.saveAndFlush(
        new PoppTokenGenerationRecord(
            id, "A123456789", "123456789", "actor-" + id, "workplace-id", createdAt));
  }
}
