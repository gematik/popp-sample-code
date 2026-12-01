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

package de.gematik.refpopp.popp_server.handler;

import static de.gematik.refpopp.popp_server.security.ZetaUserInfoTestData.userInfoHeader;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import de.gematik.refpopp.popp_server.certificates.CertificateProviderService;
import de.gematik.refpopp.popp_server.scenario.BaseIntegrationTest;
import de.gematik.refpopp.popp_server.scenario.common.provider.AbstractScenarioProcessingService;
import de.gematik.refpopp.popp_server.scenario.common.provider.ScenarioProcessingProviderStrategyService;
import de.gematik.refpopp.popp_server.scenario.common.token.PoppTokenCreator;
import de.gematik.refpopp.popp_server.scenario.common.x509.X509Data;
import de.gematik.refpopp.popp_server.scenario.contactbased.ContactBasedScenarioProcessingService;
import de.gematik.refpopp.popp_server.scenario.contactbased.ContactBasedScenariosProvider;
import de.gematik.refpopp.popp_server.security.ZetaUserInfoResolver;
import de.gematik.refpopp.popp_server.sessionmanagement.SessionAccessor;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import org.jose4j.jws.JsonWebSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class WebSocketTelematikIdBindingIT extends BaseIntegrationTest {

  @LocalServerPort private int port;
  @Autowired private SessionAccessor accessor;
  @Autowired private ContactBasedScenarioProcessingService finalProcessing;
  @Autowired private ContactBasedScenariosProvider provider;
  @Autowired private CertificateProviderService certificateProvider;
  @MockitoBean private ScenarioProcessingProviderStrategyService processingStrategy;
  @MockitoSpyBean private PoppTokenCreator tokenCreator;

  private final ObjectMapper mapper = new ObjectMapper();
  private final List<WebSocket> connections = new ArrayList<>();
  private HttpClient client;
  private AbstractScenarioProcessingService cardProcessing;

  @BeforeEach
  void setUp() {
    client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    final var x509Data = mock(X509Data.class);
    when(x509Data.getSubject())
        .thenReturn(
            new X509Data.Subject(null, null, null, null, "A123456789", "123456789", null, null));
    cardProcessing = mock(AbstractScenarioProcessingService.class);
    // Replace only the card exchange; keep the registered handshake, session flow and signing.
    doAnswer(
            invocation -> {
              final SessionCommunication session = invocation.getArgument(0);
              final var id = session.getSessionId();
              accessor.storeJwtToken(id, tokenCreator.createPoppToken(x509Data, id));
              finalProcessing.processScenario(session, provider.getScenarios().getLast(), provider);
              return null;
            })
        .when(cardProcessing)
        .processScenario(any(), any(), any());
    when(processingStrategy.getProvider(any())).thenReturn(cardProcessing);
  }

  @AfterEach
  void closeConnections() {
    connections.forEach(WebSocket::abort);
    client.close();
  }

  @Test
  void bindsSignedTokensToHandshakeIdentityAcrossConnectionsAndSequentialRequests()
      throws Exception {
    final var first = connect("actor-a");
    final var second = connect("actor-b");

    start(first, "actor-b");
    start(second, "actor-a");
    assertToken(first, "actor-a");
    assertToken(second, "actor-b");

    start(first, "actor-b");
    assertToken(first, "actor-a");
    start(second, "actor-a");
    assertToken(second, "actor-b");
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource(
      "de.gematik.refpopp.popp_server.security.ZetaUserInfoTestData#invalidIdentityHeaders")
  void rejectsInvalidIdentityBeforeWebSocketUpgrade(
      final String description, final List<String> identityHeaders) {
    final var builder = client.newWebSocketBuilder();
    identityHeaders.forEach(value -> builder.header(ZetaUserInfoResolver.HEADER_NAME, value));
    final var failure =
        assertThrows(
            ExecutionException.class,
            () -> builder.buildAsync(endpoint(), new TokenListener()).get(10, SECONDS));
    final var handshake = assertInstanceOf(WebSocketHandshakeException.class, failure.getCause());
    assertThat(handshake.getResponse().statusCode()).isEqualTo(401);
    assertThat(handshake.getResponse().headers().firstValue("Content-Type"))
        .hasValue("application/json");
    verifyNoInteractions(cardProcessing);
    verify(tokenCreator, never()).createPoppToken(any(X509Data.class), anyString());
  }

  private Connection connect(final String actor) throws Exception {
    final var listener = new TokenListener();
    final var socket =
        client
            .newWebSocketBuilder()
            .header(ZetaUserInfoResolver.HEADER_NAME, userInfoHeader(actor))
            .buildAsync(endpoint(), listener)
            .get(10, SECONDS);
    connections.add(socket);
    return new Connection(socket, listener);
  }

  private URI endpoint() {
    return URI.create("ws://localhost:" + port + "/popp/practitioner/api/v1/token-generation-ehc");
  }

  private void start(final Connection connection, final String claimedActor) throws Exception {
    connection
        .socket()
        .sendText(
            mapper.writeValueAsString(
                Map.of(
                    "type", "Start",
                    "version", "1.0.0",
                    "clientSessionId", "same-client-session",
                    "cardConnectionType", "contact-standard",
                    "identifier", claimedActor,
                    "telematikId", claimedActor)),
            true)
        .get(10, SECONDS);
  }

  private void assertToken(final Connection connection, final String actor) throws Exception {
    final var payload = connection.listener().messages.poll(10, SECONDS);
    assertThat(payload).as("Token response for %s", actor).isNotNull();
    final var response = mapper.readTree(payload);
    assertThat(response.path("type").asString()).isEqualTo("Token");
    final var jws = new JsonWebSignature();
    jws.setCompactSerialization(response.path("token").asString());
    jws.setKey(certificateProvider.getKeyStoreDataPoppToken().certificate().getPublicKey());
    assertThat(jws.verifySignature()).isTrue();
    assertThat(jws.getAlgorithmHeaderValue()).isEqualTo("ES256");
    assertThat(jws.getHeader("typ")).isEqualTo("vnd.telematik.popp+jwt");
    final var claims = mapper.readTree(jws.getPayload());
    assertThat(claims.path("actorId").asString()).isEqualTo(actor);
    assertThat(claims.path("actorProfessionOid").asString()).isEqualTo("1.2.276.0.76.4.50");
    assertThat(claims.path("patientId").asString()).isEqualTo("A123456789");
  }

  private record Connection(WebSocket socket, TokenListener listener) {}

  private static final class TokenListener implements WebSocket.Listener {

    private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
    private final StringBuilder fragments = new StringBuilder();

    @Override
    public CompletionStage<?> onText(
        final WebSocket webSocket, final CharSequence data, final boolean last) {
      fragments.append(data);
      if (last) {
        messages.add(fragments.toString());
        fragments.setLength(0);
      }
      webSocket.request(1);
      return CompletableFuture.completedFuture(null);
    }
  }
}
