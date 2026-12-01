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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jose4j.jws.JsonWebSignature;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@AutoConfigureMockMvc
@Transactional
class TokenDeliverySeedIT extends BaseIntegrationTest {

  private static final List<UUID> SEED_IDS =
      List.of(
          UUID.fromString("ad969c8e-c84f-4e3f-bcc9-41766bc1b174"),
          UUID.fromString("bd969c8e-c84f-4e3f-bcc9-41766bc1b174"),
          UUID.fromString("cd969c8e-c84f-4e3f-bcc9-41766bc1b174"));

  @SuppressWarnings("SpringJavaInjectionPointsAutowiringInspection")
  @Autowired
  private MockMvc mockMvc;

  @Autowired private PoppMessageRecordRepository messageRepository;
  @Autowired private PoppTokenGenerationRecordRepository tokenRepository;
  @Autowired private CertificateProviderService certificateProvider;

  private final ObjectMapper mapper = new ObjectMapper();

  @Test
  void executesPrefilledSwaggerExamplesFromCheckInToSignedTokenAndStatus() throws Exception {
    final var documentResult =
        mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
    final var paths =
        mapper.readTree(documentResult.getResponse().getContentAsString()).path("paths");
    final var checkInPath = "/popp/patient/api/v1/mobile/checkin";
    final var statusPath = checkInPath + "/poppStatusRecordId";
    final var deliveryPath = "/popp/practitioner/api/v1/token-deliveries";

    final var checkInResult =
        mockMvc
            .perform(examplePost(checkInPath, paths.path(checkInPath).path("post")))
            .andExpect(status().is2xxSuccessful())
            .andExpect(jsonPath("$.state").value("pending"))
            .andReturn();
    final var recordId =
        mapper
            .readTree(checkInResult.getResponse().getContentAsString())
            .path("poppStatusRecordId")
            .asString();
    final var statusExample =
        paths.path(statusPath).path("get").path("parameters").get(0).path("example").asString();
    assertThat(recordId).isEqualTo(statusExample);
    mockMvc
        .perform(
            get(statusPath)
                .header(ZetaClientDataResolver.HEADER_NAME, clientDataHeader("client-instance-1"))
                .param("statusrequest", statusExample))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.state").value("pending"));

    final var deliveryOperation = paths.path(deliveryPath).path("post");
    final var deliveryResult =
        mockMvc
            .perform(examplePost(deliveryPath, deliveryOperation))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.popptokens[0].poppStatusRecordId").value(recordId))
            .andReturn();
    final var token =
        mapper
            .readTree(deliveryResult.getResponse().getContentAsString())
            .path("popptokens")
            .get(0)
            .path("token")
            .asString();
    final var jws = new JsonWebSignature();
    jws.setCompactSerialization(token);
    jws.setKey(certificateProvider.getKeyStoreDataPoppToken().certificate().getPublicKey());
    assertThat(jws.verifySignature()).isTrue();
    assertThat(mapper.readTree(jws.getPayload()).path("actorId").asString())
        .isEqualTo(
            deliveryOperation
                .path("requestBody")
                .path("content")
                .path("application/json")
                .path("example")
                .path("telematikId")
                .asString());
    mockMvc
        .perform(
            get(statusPath)
                .header(ZetaClientDataResolver.HEADER_NAME, clientDataHeader("client-instance-1"))
                .param("statusrequest", statusExample))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.state").value("success"));
  }

  private MockHttpServletRequestBuilder examplePost(final String path, final JsonNode operation) {
    final var example =
        operation.path("requestBody").path("content").path("application/json").path("example");
    assertThat(example.isObject()).isTrue();
    final var request =
        post(path).contentType(MediaType.APPLICATION_JSON).content(example.toString());
    for (final var parameter : operation.path("parameters")) {
      if ("header".equals(parameter.path("in").asString())) {
        final var headerExample = parameter.path("example");
        assertThat(headerExample.isString() || headerExample.isNumber())
            .as("Prefilled header %s", parameter.path("name").asString())
            .isTrue();
        request.header(parameter.path("name").asString(), headerExample.asString());
      }
    }
    return request;
  }

  /**
   * Checks the three Liquibase seed records independently of unrelated records, and delivers the
   * first pending token with a 72-hour validity. Test changes are rolled back after each
   * invocation.
   */
  @ParameterizedTest
  @ValueSource(ints = {0, 18})
  void seededPendingRecordsCanBeDelivered(int unrelatedRecordCount) throws Exception {
    for (var index = 0; index < unrelatedRecordCount; index++) {
      final var id = UUID.randomUUID();
      final var now = Instant.now();
      messageRepository.saveAndFlush(new PoppMessageRecord(id, "unrelated-client", now));
      tokenRepository.saveAndFlush(
          new PoppTokenGenerationRecord(
              id, "A123456789", "123456789", "unrelated-actor", "unrelated-workplace", now));
    }

    assertThat(tokenRepository.findAllById(SEED_IDS))
        .extracting(PoppTokenGenerationRecord::getMessageId)
        .containsExactlyInAnyOrderElementsOf(SEED_IDS);
    final var firstId = SEED_IDS.getFirst();
    final var firstMessage = messageRepository.findById(firstId).orElseThrow();
    assertThat(firstMessage.getStatus()).isEqualTo(PoppTokenGenerationStatus.PENDING);
    assertThat(firstMessage.getClientId()).isEqualTo("client-instance-1");
    assertThat(firstMessage.getExpiresAt())
        .isEqualTo(firstMessage.getCreatedAt().plus(Duration.ofHours(72)))
        .isAfter(Instant.now());

    mockMvc
        .perform(
            post("/popp/practitioner/api/v1/token-deliveries")
                .header("x-useragent", "CLIENT-1/2.1")
                .header("ZETA-User-Info", userInfoHeader("1-SMC-B-Testkarte--88311000016875"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"telematikId":"1-SMC-B-Testkarte--88311000016875","limit":1}
                    """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.popptokens[0].poppStatusRecordId").value(firstId.toString()))
        .andExpect(jsonPath("$.popptokens[0].workplaceId").value("Arbeitsplatz 1"))
        .andExpect(jsonPath("$.hasmore").value(true));
  }
}
