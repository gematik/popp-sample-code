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

package de.gematik.refpopp.popp_server.scenario.common.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import de.gematik.refpopp.popp_server.certificates.CertificateProviderService;
import de.gematik.refpopp.popp_server.certificates.KeyStoreData;
import de.gematik.refpopp.popp_server.communication.ClientCommunicationService;
import de.gematik.refpopp.popp_server.handler.SessionCommunication;
import de.gematik.refpopp.popp_server.handler.WebSocketHandler;
import de.gematik.refpopp.popp_server.scenario.common.ScenarioMessageFactory;
import de.gematik.refpopp.popp_server.scenario.common.ScenarioTransitionService;
import de.gematik.refpopp.popp_server.scenario.common.orchestrator.MessageHandlerOrchestrator;
import de.gematik.refpopp.popp_server.scenario.common.orchestrator.MessageHandlerProvider;
import de.gematik.refpopp.popp_server.scenario.common.orchestrator.StartMessageHandler;
import de.gematik.refpopp.popp_server.scenario.common.provider.AbstractScenarioProcessingService;
import de.gematik.refpopp.popp_server.scenario.common.provider.ScenarioProcessingProviderStrategyService;
import de.gematik.refpopp.popp_server.scenario.common.provider.ScenarioProviderStrategyService;
import de.gematik.refpopp.popp_server.scenario.common.x509.X509Data;
import de.gematik.refpopp.popp_server.scenario.contactbased.ContactBasedScenarioProcessingService;
import de.gematik.refpopp.popp_server.scenario.contactbased.ContactBasedScenariosProvider;
import de.gematik.refpopp.popp_server.security.ZetaUserInfoInterceptor;
import de.gematik.refpopp.popp_server.security.ZetaUserInfoResolver;
import de.gematik.refpopp.popp_server.security.jwk.JwkKidGenerator;
import de.gematik.refpopp.popp_server.sessionmanagement.LogicalSessionId;
import de.gematik.refpopp.popp_server.sessionmanagement.SessionAccessor;
import de.gematik.refpopp.popp_server.sessionmanagement.SessionContainer;
import de.gematik.refpopp.popp_server.sessionmanagement.SessionContainer.SessionStorageKey;
import jakarta.validation.Validation;
import java.security.KeyPairGenerator;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import org.jose4j.jws.JsonWebSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class WebSocketPoppTokenCreationTest {

  private final ObjectMapper mapper = new ObjectMapper();
  private final SessionContainer container = new SessionContainer();
  private final SessionAccessor accessor = new SessionAccessor(container);
  private CertificateProviderService certificateProvider;
  private ECPublicKey publicKey;
  private WebSocketHandler handler;

  @BeforeEach
  void setUp() throws Exception {
    final var generator = KeyPairGenerator.getInstance("EC");
    generator.initialize(256);
    final var keys = generator.generateKeyPair();
    publicKey = (ECPublicKey) keys.getPublic();
    final var certificate = mock(X509Certificate.class);
    when(certificate.getPublicKey()).thenReturn(publicKey);
    certificateProvider = mock(CertificateProviderService.class);
    when(certificateProvider.getKeyStoreDataPoppToken())
        .thenReturn(
            KeyStoreData.withoutIssuer((ECPrivateKey) keys.getPrivate(), List.of(certificate)));
    final var claims = new PoppTokenClaims(container);
    ReflectionTestUtils.setField(claims, "issuer", "https://popp.example.com");
    ReflectionTestUtils.setField(claims, "version", "1.0.0");
    ReflectionTestUtils.setField(claims, "actorProfessionOid", "configured-profession");
    final var header = new PoppTokenHeader(new JwkKidGenerator());
    ReflectionTestUtils.setField(header, "poppTokenType", "vnd.telematik.popp+jwt");
    final var creator =
        new PoppTokenCreator(certificateProvider, claims, header, new JwtTokenBuilder());
    final var x509Data = mock(X509Data.class);
    when(x509Data.getSubject())
        .thenReturn(
            new X509Data.Subject(null, null, null, null, "A123456789", "123456789", null, null));

    final var provider = new ContactBasedScenariosProvider();
    final var transition = new ScenarioTransitionService(container);
    final var finalProcessing =
        new ContactBasedScenarioProcessingService(
            mock(ScenarioMessageFactory.class),
            new ClientCommunicationService(),
            accessor,
            transition);
    final var cardProcessing = mock(AbstractScenarioProcessingService.class);
    // Replace the card exchange, retaining real identity propagation, signing and token delivery.
    doAnswer(
            invocation -> {
              final SessionCommunication session = invocation.getArgument(0);
              final var id = session.getSessionId();
              switch (accessor.getClientSessionId(id)) {
                case "missing" ->
                    container.storeSessionData(id, SessionStorageKey.ZETA_USER_INFO, "wrong-type");
                case "invalid" ->
                    container.storeSessionData(
                        id,
                        SessionStorageKey.ZETA_USER_INFO,
                        new UserInfo(" ", "1.2.3", null, null));
                default -> {}
              }
              accessor.storeJwtToken(id, creator.createPoppToken(x509Data, id));
              finalProcessing.processScenario(session, provider.getScenarios().getLast(), provider);
              return null;
            })
        .when(cardProcessing)
        .processScenario(any(), any(), any());
    final var processingStrategy = mock(ScenarioProcessingProviderStrategyService.class);
    when(processingStrategy.getProvider(any())).thenReturn(cardProcessing);
    final var providerStrategy = mock(ScenarioProviderStrategyService.class);
    when(providerStrategy.getProvider(any())).thenReturn(provider);
    final var startHandler =
        new StartMessageHandler(
            transition, accessor, processingStrategy, providerStrategy, provider);
    handler =
        new WebSocketHandler(
            container,
            new MessageHandlerOrchestrator(new MessageHandlerProvider(List.of(startHandler))),
            mapper,
            provider,
            2,
            1000,
            1024);
  }

  @AfterEach
  void shutDown() {
    handler.shutdown();
  }

  @Test
  void signsAndDeliversTokensWithIndependentConnectionIdentitiesAcrossSequentialRequests()
      throws Exception {
    final var firstInfo = new UserInfo(" actor-a ", "1.2.3.4", null, null);
    final var secondInfo = new UserInfo("actor-b", "1.2.3.5", null, null);
    final var first = connect("connection-a", firstInfo);
    final var second = connect("connection-b", secondInfo);

    start(first, "same-client-id");
    start(second, "same-client-id");
    start(first, "same-client-id");

    final var messages = ArgumentCaptor.forClass(TextMessage.class);
    verify(first, times(2)).sendMessage(messages.capture());
    for (final var message : messages.getAllValues()) {
      assertToken(message, firstInfo);
    }
    verify(second).sendMessage(messages.capture());
    assertToken(messages.getValue(), secondInfo);
    assertThat(container.getActiveRequest("connection-a")).isEmpty();
    assertThat(container.getActiveRequest("connection-b")).isEmpty();
    assertThat(
            container.retrieveSessionData(
                "connection-a", SessionStorageKey.ZETA_USER_INFO, UserInfo.class))
        .contains(firstInfo);
    assertThat(
            container.retrieveSessionData(
                "connection-b", SessionStorageKey.ZETA_USER_INFO, UserInfo.class))
        .contains(secondInfo);
    assertThat(
            container.containsDataInSessionStorage(
                LogicalSessionId.of("connection-a", "same-client-id"),
                SessionStorageKey.ZETA_USER_INFO))
        .isFalse();

    handler.afterConnectionClosed(first, CloseStatus.NORMAL);
    assertThat(
            container.retrieveSessionData(
                "connection-a", SessionStorageKey.ZETA_USER_INFO, UserInfo.class))
        .isEmpty();
    assertThat(
            container.retrieveSessionData(
                "connection-b", SessionStorageKey.ZETA_USER_INFO, UserInfo.class))
        .contains(secondInfo);
  }

  @Test
  void rejectsMissingOrInvalidRequestIdentityWithoutSigningAndAllowsNextValidRequest()
      throws Exception {
    final var userInfo = new UserInfo("actor-a", "1.2.3.4", null, null);
    final var connection = connect("connection-a", userInfo);

    start(connection, "missing");
    start(connection, "invalid");

    verifyNoInteractions(certificateProvider);
    final var messages = ArgumentCaptor.forClass(TextMessage.class);
    verify(connection, times(2)).sendMessage(messages.capture());
    assertError(messages.getAllValues().get(0), "79206");
    assertError(messages.getAllValues().get(1), "79401");
    assertThat(container.getActiveRequest("connection-a")).isEmpty();
    for (final var clientId : List.of("missing", "invalid")) {
      assertThat(
              container.containsDataInSessionStorage(
                  LogicalSessionId.of("connection-a", clientId), SessionStorageKey.ZETA_USER_INFO))
          .isFalse();
    }

    start(connection, "valid");
    verify(connection, times(3)).sendMessage(messages.capture());
    assertToken(messages.getValue(), userInfo);
  }

  private WebSocketSession connect(final String id, final UserInfo userInfo) throws Exception {
    final var attributes = new HashMap<String, Object>();
    final var request = new MockHttpServletRequest();
    request.addHeader(
        ZetaUserInfoResolver.HEADER_NAME,
        Base64.getEncoder().encodeToString(mapper.writeValueAsBytes(userInfo)));
    try (final var validatorFactory = Validation.buildDefaultValidatorFactory()) {
      final var interceptor =
          new ZetaUserInfoInterceptor(
              new ZetaUserInfoResolver(mapper, validatorFactory.getValidator()), mapper);
      assertThat(
              interceptor.beforeHandshake(
                  new ServletServerHttpRequest(request),
                  new ServletServerHttpResponse(new MockHttpServletResponse()),
                  handler,
                  attributes))
          .isTrue();
    }
    final var connection = mock(WebSocketSession.class);
    when(connection.getId()).thenReturn(id);
    when(connection.getAttributes()).thenReturn(attributes);
    handler.afterConnectionEstablished(connection);
    return connection;
  }

  private void start(final WebSocketSession connection, final String clientId) {
    ReflectionTestUtils.invokeMethod(
        handler,
        "processMessage",
        connection,
        """
        {"type":"Start","version":"1.0.0","clientSessionId":"%s","cardConnectionType":"contact-standard"}
        """
            .formatted(clientId));
  }

  private void assertToken(final TextMessage message, final UserInfo userInfo) throws Exception {
    final var response = mapper.readTree(message.getPayload());
    assertThat(response.get("type").asString()).isEqualTo("Token");
    final var jws = new JsonWebSignature();
    jws.setCompactSerialization(response.get("token").asString());
    jws.setKey(publicKey);
    assertThat(jws.verifySignature()).isTrue();
    final var claims = mapper.readTree(jws.getPayload());
    assertThat(claims.get("actorId").asString()).isEqualTo(userInfo.identifier());
    assertThat(claims.get("actorProfessionOid").asString()).isEqualTo(userInfo.professionOID());
    assertThat(claims.get("patientId").asString()).isEqualTo("A123456789");
  }

  private void assertError(final TextMessage message, final String code) {
    final JsonNode response = mapper.readTree(message.getPayload());
    assertThat(response.get("type").asString()).isEqualTo("Error");
    assertThat(response.get("errorCode").asString()).isEqualTo(code);
    assertThat(response.has("token")).isFalse();
  }
}
