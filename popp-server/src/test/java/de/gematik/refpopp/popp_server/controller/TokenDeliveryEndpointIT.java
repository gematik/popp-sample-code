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
import static de.gematik.refpopp.popp_server.security.ZetaUserInfoTestData.userInfoHeader;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import de.gematik.refpopp.popp_server.certificates.CertificateProviderService;
import de.gematik.refpopp.popp_server.model.PoppMessageRecord;
import de.gematik.refpopp.popp_server.model.PoppTokenGenerationRecord;
import de.gematik.refpopp.popp_server.model.PoppTokenGenerationStatus;
import de.gematik.refpopp.popp_server.repository.PoppMessageRecordRepository;
import de.gematik.refpopp.popp_server.repository.PoppTokenGenerationRecordRepository;
import de.gematik.refpopp.popp_server.scenario.BaseIntegrationTest;
import de.gematik.refpopp.popp_server.security.ZetaClientDataResolver;
import de.gematik.refpopp.popp_server.security.ZetaUserInfoResolver;
import de.gematik.refpopp.popp_server.security.jwk.JwkKidGenerator;
import java.security.interfaces.ECPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jose4j.jws.JsonWebSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@AutoConfigureMockMvc
class TokenDeliveryEndpointIT extends BaseIntegrationTest {

  private static final String ENDPOINT = "/popp/practitioner/api/v1/token-deliveries";

  @SuppressWarnings("SpringJavaInjectionPointsAutowiringInspection")
  @Autowired
  private MockMvc mockMvc;

  @Autowired private PoppMessageRecordRepository messageRepository;
  @Autowired private PoppTokenGenerationRecordRepository recordRepository;
  @Autowired private CertificateProviderService certificateProvider;
  @Autowired private JwkKidGenerator kidGenerator;

  private final ObjectMapper mapper = new ObjectMapper();
  private final List<UUID> createdIds = new java.util.ArrayList<>();

  @AfterEach
  void removeTestRecords() {
    recordRepository.deleteAllById(createdIds);
    messageRepository.deleteAllById(createdIds);
  }

  @Test
  void deliversRealSignedTokensAndPersistsTheirStatusThroughHttp() throws Exception {
    final var actor = "actor-" + UUID.randomUUID();
    final var firstProofTime = Instant.now().minus(Duration.ofMinutes(20));
    final var firstId = persist(actor, "workplace-a", firstProofTime);
    final var secondId = persist(actor, "workplace-b", firstProofTime.plusSeconds(60));

    final var firstResponse = request(actor, "[\"workplace-a\",\"workplace-b\"]", 1);
    final var firstTokens = firstResponse.get("popptokens");
    assertThat(firstTokens.size()).isEqualTo(1);
    assertThat(firstResponse.get("hasmore").asBoolean()).isTrue();
    assertThat(firstTokens.get(0).get("poppStatusRecordId").asString())
        .isEqualTo(firstId.toString());
    assertThat(firstTokens.get(0).get("workplaceId").asString()).isEqualTo("workplace-a");
    assertSignedToken(firstTokens.get(0).get("token").asString(), actor, firstProofTime);
    assertDelivered(firstId);
    assertThat(messageRepository.findById(secondId).orElseThrow().getStatus())
        .isEqualTo(PoppTokenGenerationStatus.PENDING);

    final var secondResponse = request(actor, "[]", 1);
    assertThat(secondResponse.get("popptokens").size()).isEqualTo(1);
    assertThat(secondResponse.get("popptokens").get(0).get("poppStatusRecordId").asString())
        .isEqualTo(secondId.toString());
    assertThat(secondResponse.get("hasmore").asBoolean()).isFalse();
    assertDelivered(secondId);

    final var emptyResponse = request(actor, "[]", 1);
    assertThat(emptyResponse.get("popptokens").size()).isZero();
    assertThat(emptyResponse.get("hasmore").asBoolean()).isFalse();
  }

  @Test
  void bindsMobileCheckInRecipientsToTheirAuthenticatedTokenRecipients() throws Exception {
    final var actor = "actor-" + UUID.randomUUID();
    final var otherActor = "actor-" + UUID.randomUUID();
    final var ownId = checkIn(actor);
    final var foreignId = checkIn(otherActor);
    final var ownRecord = recordRepository.findById(ownId).orElseThrow();
    final var foreignRecord = recordRepository.findById(foreignId).orElseThrow();
    final var ownMessage = messageRepository.findById(ownId).orElseThrow();
    final var foreignMessage = messageRepository.findById(foreignId).orElseThrow();

    for (final var requestedActor :
        List.of(otherActor, "unknown-" + UUID.randomUUID(), " " + actor, actor + " ")) {
      mockMvc
          .perform(
              post(ENDPOINT)
                  .contentType(MediaType.APPLICATION_JSON)
                  .header("x-useragent", "CLIENT-1/2.1")
                  .header(ZetaUserInfoResolver.HEADER_NAME, userInfoHeader(actor))
                  .content("{\"telematikId\":\"" + requestedActor + "\",\"limit\":100}"))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.errorCode").value("telematikIdMismatch"))
          .andExpect(jsonPath("$.popptokens").doesNotExist());
      assertThat(messageRepository.findById(ownId).orElseThrow()).isEqualTo(ownMessage);
      assertThat(messageRepository.findById(foreignId).orElseThrow()).isEqualTo(foreignMessage);
      assertThat(recordRepository.findById(ownId).orElseThrow()).isEqualTo(ownRecord);
      assertThat(recordRepository.findById(foreignId).orElseThrow()).isEqualTo(foreignRecord);
    }

    final var ownResponse = request(actor, "[]", 100);
    assertThat(ownResponse.path("popptokens").size()).isEqualTo(1);
    assertThat(ownResponse.path("popptokens").get(0).path("poppStatusRecordId").asString())
        .isEqualTo(ownId.toString());
    assertSignedToken(
        ownResponse.path("popptokens").get(0).path("token").asString(),
        actor,
        ownRecord.getTimestamp());
    assertThat(ownResponse.path("hasmore").asBoolean()).isFalse();
    assertDelivered(ownId);
    assertThat(messageRepository.findById(foreignId).orElseThrow()).isEqualTo(foreignMessage);
    assertThat(recordRepository.findById(foreignId).orElseThrow()).isEqualTo(foreignRecord);

    final var foreignResponse = request(otherActor, "[\"shared-workplace\"]", 100);
    assertThat(foreignResponse.path("popptokens").size()).isEqualTo(1);
    assertThat(foreignResponse.path("popptokens").get(0).path("poppStatusRecordId").asString())
        .isEqualTo(foreignId.toString());
    assertSignedToken(
        foreignResponse.path("popptokens").get(0).path("token").asString(),
        otherActor,
        foreignRecord.getTimestamp());
    assertDelivered(foreignId);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource(
      "de.gematik.refpopp.popp_server.security.ZetaUserInfoTestData#invalidIdentityHeaders")
  void rejectsInvalidIdentityWithoutChangingPendingRecords(
      final String description, final List<String> identityHeaders) throws Exception {
    final var actor = "actor-" + UUID.randomUUID();
    final var id = persist(actor, null, Instant.now().minusSeconds(60));
    final var originalMessage = messageRepository.findById(id).orElseThrow();
    final var originalRecord = recordRepository.findById(id).orElseThrow();
    final var body = "{\"telematikId\":\"" + actor + "\",\"limit\":1}";
    final var request =
        post(ENDPOINT)
            .contentType(MediaType.APPLICATION_JSON)
            .header("x-useragent", "CLIENT-1/2.1")
            .content(body);
    identityHeaders.forEach(value -> request.header(ZetaUserInfoResolver.HEADER_NAME, value));
    mockMvc
        .perform(request)
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(jsonPath("$.errorCode").value("invalidUserInfo"))
        .andExpect(jsonPath("$.popptokens").doesNotExist());
    assertThat(messageRepository.findById(id).orElseThrow()).isEqualTo(originalMessage);
    assertThat(recordRepository.findById(id).orElseThrow()).isEqualTo(originalRecord);
  }

  private UUID checkIn(final String actor) throws Exception {
    final var result =
        mockMvc
            .perform(
                post("/popp/patient/api/v1/mobile/checkin")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(ZetaClientDataResolver.HEADER_NAME, clientDataHeader("guard-client"))
                    .header("x-useragent", "CLIENT-1/2.1")
                    .header("x-kvnr", "A123456789")
                    .header("x-iknr", "123456789")
                    .content(
                        """
                        {"telematikId":"%s","workplaceId":"shared-workplace"}
                        """
                            .formatted(actor)))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.state").value("pending"))
            .andReturn();
    final var id =
        UUID.fromString(
            mapper
                .readTree(result.getResponse().getContentAsString())
                .path("poppStatusRecordId")
                .asString());
    createdIds.add(id);
    assertThat(recordRepository.findById(id).orElseThrow().getActorId()).isEqualTo(actor);
    return id;
  }

  private JsonNode request(String actor, String workplaces, int limit) throws Exception {
    final var body =
        """
        {"telematikId":"%s","workplaceIds":%s,"limit":%d}
        """
            .formatted(actor, workplaces, limit);
    final var result =
        mockMvc
            .perform(
                post(ENDPOINT)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("x-useragent", "CLIENT-1/2.1")
                    .header(ZetaUserInfoResolver.HEADER_NAME, userInfoHeader(actor))
                    .content(body))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andReturn();
    return mapper.readTree(result.getResponse().getContentAsString());
  }

  private void assertSignedToken(String jwt, String actor, Instant proofTime) throws Exception {
    final var publicKey =
        (ECPublicKey) certificateProvider.getKeyStoreDataPoppToken().certificate().getPublicKey();
    final var jws = new JsonWebSignature();
    jws.setCompactSerialization(jwt);
    jws.setKey(publicKey);
    assertThat(jws.verifySignature()).isTrue();
    assertThat(jws.getAlgorithmHeaderValue()).isEqualTo("ES256");
    assertThat(jws.getHeader("typ")).isEqualTo("vnd.telematik.popp+jwt");
    assertThat(jws.getKeyIdHeaderValue()).isEqualTo(kidGenerator.generate(publicKey));

    final var claims = mapper.readTree(jws.getPayload());
    assertThat(claims.get("actorId").asString()).isEqualTo(actor);
    assertThat(claims.get("patientId").asString()).isEqualTo("A123456789");
    assertThat(claims.get("insurerId").asString()).isEqualTo("123456789");
    assertThat(claims.get("proofMethod").asString()).isEqualTo("healthid");
    assertThat(claims.get("patientProofTime").asLong()).isEqualTo(proofTime.getEpochSecond());
    assertThat(claims.get("iss").asString()).isEqualTo("http://popp-server:8443");
    assertThat(claims.get("iat").asLong())
        .isBetween(proofTime.getEpochSecond(), Instant.now().getEpochSecond());
  }

  private void assertDelivered(UUID id) {
    final var message = messageRepository.findById(id).orElseThrow();
    assertThat(message.getStatus()).isEqualTo(PoppTokenGenerationStatus.SUCCESS);
    assertThat(message.getTokenDeliveredAt()).isNotNull();
  }

  private UUID persist(String actor, String workplace, Instant timestamp) {
    final var id = UUID.randomUUID();
    messageRepository.saveAndFlush(new PoppMessageRecord(id, "client-id", timestamp));
    recordRepository.saveAndFlush(
        new PoppTokenGenerationRecord(id, "A123456789", "123456789", actor, workplace, timestamp));
    createdIds.add(id);
    return id;
  }
}
