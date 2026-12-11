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

package de.gematik.refpopp.popp_client.client.transport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import de.gematik.refpopp.popp_client.client.transport.OnlineCheckInTokenClient.Authentication;
import de.gematik.refpopp.popp_client.client.transport.OnlineCheckInTokenClient.Item;
import de.gematik.refpopp.popp_client.client.transport.OnlineCheckInTokenClient.Request;
import de.gematik.refpopp.popp_client.client.transport.OnlineCheckInTokenClient.UnexpectedStatusException;
import de.gematik.zeta.sdk.network.http.client.HttpClientExtension;
import de.gematik.zeta.sdk.network.http.client.ZetaHttpClient;
import de.gematik.zeta.sdk.network.http.client.ZetaHttpResponse;
import io.ktor.http.HttpStatusCode;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.ObjectMapper;

@ExtendWith(MockitoExtension.class)
class OnlineCheckInTokenClientTest {
  private static final String URL = "https://guard.example:8443/custom/token-deliveries";
  private static final String USER_AGENT = "CLIENT-1/2.1";
  private static final Map<String, String> HEADERS =
      Map.of("x-useragent", USER_AGENT, "Accept", "application/json");
  private static final String TELEMATIK_ID = "1-test-institution";
  private static final UUID MESSAGE_ID = UUID.fromString("237cc7b7-f85e-42c3-981c-ad7f9d97ddca");

  @Mock private ObjectProvider<ZetaHttpClient> p12Provider;
  @Mock private ObjectProvider<ZetaHttpClient> connectorProvider;
  @Mock private ZetaHttpClient httpClient;

  private final ObjectMapper mapper = new ObjectMapper();
  private OnlineCheckInTokenClient client;

  @BeforeEach
  void setUp() {
    client =
        new OnlineCheckInTokenClient(
            URI.create("wss://guard.example:8443/token-generation-ehc?ws=true#fragment"),
            "/custom/token-deliveries",
            p12Provider,
            connectorProvider,
            mapper);
  }

  @Test
  void rejectsRelativeDeliveryPaths() {
    final var guardUri = URI.create("wss://guard.example:8443/token-generation-ehc");
    assertThatThrownBy(
            () ->
                new OnlineCheckInTokenClient(
                    guardUri, "token-deliveries", p12Provider, connectorProvider, mapper))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("popp-server.token-delivery-path must be an absolute path");
  }

  @Test
  void retrievesExactlyOneBatchWithConnectorCredentialsAndKeepsMetadata() {
    when(connectorProvider.getObject()).thenReturn(httpClient);
    final var response = response(200);
    final var request = new Request(TELEMATIK_ID, List.of("Reception"), 1);
    final var expectedBody =
        """
        {"telematikId":"1-test-institution","workplaceIds":["Reception"],"limit":1}
        """;
    final var responseBody =
        """
        {"popptokens":[{"token":"signed.jwt.token","workplaceId":"Reception",
        "poppStatusRecordId":"237cc7b7-f85e-42c3-981c-ad7f9d97ddca"}],"hasmore":true}
        """;
    try (var http = mockStatic(HttpClientExtension.class)) {
      http.when(
              () ->
                  HttpClientExtension.postAsync(eq(httpClient), eq(URL), eq(HEADERS), anyString()))
          .thenAnswer(
              invocation -> {
                assertThat(mapper.readTree(invocation.<String>getArgument(3)))
                    .isEqualTo(mapper.readTree(expectedBody));
                return CompletableFuture.completedFuture(response);
              });
      http.when(() -> HttpClientExtension.bodyAsText(response))
          .thenReturn(CompletableFuture.completedFuture(responseBody));

      final var batch = client.retrieveBatch(Authentication.CONNECTOR, USER_AGENT, request).join();

      assertThat(batch.tokens())
          .containsExactly(new Item("signed.jwt.token", "Reception", MESSAGE_ID));
      assertThat(batch.hasMore()).isTrue();
      http.verify(
          () -> HttpClientExtension.postAsync(eq(httpClient), eq(URL), eq(HEADERS), anyString()));
      verifyNoInteractions(p12Provider);
    }
  }

  @Test
  void returnsAnEmptySuccessfulBatchWithP12Credentials() {
    when(p12Provider.getObject()).thenReturn(httpClient);
    final var response = response(200);
    try (var http = mockStatic(HttpClientExtension.class)) {
      http.when(
              () ->
                  HttpClientExtension.postAsync(eq(httpClient), eq(URL), eq(HEADERS), anyString()))
          .thenAnswer(
              invocation -> {
                assertThat(mapper.readTree(invocation.<String>getArgument(3)).has("workplaceIds"))
                    .isFalse();
                return CompletableFuture.completedFuture(response);
              });
      http.when(() -> HttpClientExtension.bodyAsText(response))
          .thenReturn(CompletableFuture.completedFuture("{\"popptokens\":[],\"hasmore\":false}"));

      final var batch =
          client
              .retrieveBatch(Authentication.P12, USER_AGENT, new Request(TELEMATIK_ID, null, 100))
              .join();

      assertThat(batch.tokens()).isEmpty();
      assertThat(batch.hasMore()).isFalse();
      verifyNoInteractions(connectorProvider);
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {400, 401, 403, 404, 500})
  void doesNotTreatHttpErrorsAsEmptyBatches(int status) {
    when(p12Provider.getObject()).thenReturn(httpClient);
    final var response = response(status);
    try (var http = mockStatic(HttpClientExtension.class)) {
      http.when(
              () ->
                  HttpClientExtension.postAsync(eq(httpClient), eq(URL), eq(HEADERS), anyString()))
          .thenReturn(CompletableFuture.completedFuture(response));

      final var batch =
          client.retrieveBatch(Authentication.P12, USER_AGENT, new Request(TELEMATIK_ID, null, 1));
      assertThatThrownBy(batch::join)
          .cause()
          .isInstanceOfSatisfying(
              UnexpectedStatusException.class,
              error -> assertThat(error.statusCode()).isEqualTo(status));
      http.verify(() -> HttpClientExtension.postAsync(any(), anyString(), any(), anyString()));
      http.verifyNoMoreInteractions();
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "null",
        "{}",
        "{\"popptokens\":[],\"hasmore\":null}",
        "{\"popptokens\":[{\"token\":\"signed.jwt.token\"}],\"hasmore\":false}"
      })
  void rejectsMalformedSuccessResponses(String body) {
    when(p12Provider.getObject()).thenReturn(httpClient);
    final var response = response(200);
    try (var http = mockStatic(HttpClientExtension.class)) {
      http.when(
              () ->
                  HttpClientExtension.postAsync(eq(httpClient), eq(URL), eq(HEADERS), anyString()))
          .thenReturn(CompletableFuture.completedFuture(response));
      http.when(() -> HttpClientExtension.bodyAsText(response))
          .thenReturn(CompletableFuture.completedFuture(body));

      final var batch =
          client.retrieveBatch(Authentication.P12, USER_AGENT, new Request(TELEMATIK_ID, null, 1));
      assertThatThrownBy(batch::join).cause().hasMessage("Invalid PoPP token delivery response");
    }
  }

  private static ZetaHttpResponse response(int status) {
    final var response = mock(ZetaHttpResponse.class);
    when(response.getStatus()).thenReturn(HttpStatusCode.Companion.fromValue(status));
    return response;
  }
}
