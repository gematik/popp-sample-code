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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import de.gematik.refpopp.popp_client.client.OnlineCheckInTokenDeliveryService;
import de.gematik.refpopp.popp_client.client.transport.OnlineCheckInTokenClient;
import de.gematik.refpopp.popp_client.client.transport.OnlineCheckInTokenClient.Authentication;
import de.gematik.refpopp.popp_client.client.transport.OnlineCheckInTokenClient.Batch;
import de.gematik.refpopp.popp_client.client.transport.OnlineCheckInTokenClient.Item;
import de.gematik.refpopp.popp_client.client.transport.OnlineCheckInTokenClient.Request;
import de.gematik.refpopp.popp_client.client.transport.OnlineCheckInTokenClient.UnexpectedStatusException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class OnlineCheckInTokenDeliveryControllerTest {

  private static final String USER_AGENT = "primary-system/1.0";
  private static final Request REQUEST = new Request("1-test", List.of("Reception"), 1);
  private static final Item FIRST =
      new Item(
          "first.jwt.token", "Reception", UUID.fromString("37cc7b7f-85e4-42c3-981c-ad7f9d97ddca"));
  private static final Item SECOND =
      new Item("second.jwt.token", null, UUID.fromString("37cc7b7f-85e4-42c3-981c-ad7f9d97ddcb"));

  private final OnlineCheckInTokenClient client = mock(OnlineCheckInTokenClient.class);
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    mvc =
        MockMvcBuilders.standaloneSetup(
                new OnlineCheckInTokenDeliveryController(
                    new OnlineCheckInTokenDeliveryService(client, 2)))
            .build();
  }

  @Test
  void registersControllerWithoutAdditionalConfiguration() {
    new WebApplicationContextRunner()
        .withBean(
            OnlineCheckInTokenDeliveryService.class,
            () -> new OnlineCheckInTokenDeliveryService(client, 2))
        .withUserConfiguration(OnlineCheckInTokenDeliveryController.class)
        .run(
            context ->
                assertThat(context).hasSingleBean(OnlineCheckInTokenDeliveryController.class));
  }

  @Test
  void rejectsMalformedUserAgentBeforeRequestingTokens() throws Exception {
    mvc.perform(request("primary-system"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.code").value("malformedUserAgent"));
    verifyNoInteractions(client);
  }

  @Test
  void returnsAllBatchesInOrderWithoutAnAuthorizationHeader() throws Exception {
    when(client.retrieveBatch(Authentication.CONNECTOR, USER_AGENT, REQUEST))
        .thenReturn(page(true, FIRST))
        .thenReturn(page(false, SECOND));

    mvc.perform(request(USER_AGENT))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.popptokens.length()").value(2))
        .andExpect(jsonPath("$.popptokens[0].token").value(FIRST.token()))
        .andExpect(jsonPath("$.popptokens[0].workplaceId").value(FIRST.workplaceId()))
        .andExpect(
            jsonPath("$.popptokens[0].poppStatusRecordId")
                .value(FIRST.poppStatusRecordId().toString()))
        .andExpect(jsonPath("$.popptokens[1].token").value(SECOND.token()))
        .andExpect(jsonPath("$.popptokens[1].workplaceId").doesNotExist())
        .andExpect(jsonPath("$.error").doesNotExist());
    verify(client, times(2)).retrieveBatch(Authentication.CONNECTOR, USER_AGENT, REQUEST);
  }

  @Test
  void returnsEmptyListOnSuccessfulEmptyBatch() throws Exception {
    when(client.retrieveBatch(Authentication.CONNECTOR, USER_AGENT, REQUEST))
        .thenReturn(page(false));

    mvc.perform(request(USER_AGENT))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.popptokens").isEmpty())
        .andExpect(jsonPath("$.error").doesNotExist());
    verify(client).retrieveBatch(Authentication.CONNECTOR, USER_AGENT, REQUEST);
  }

  @Test
  void returnsAlreadyRetrievedTokensWhenLaterBatchFails() throws Exception {
    final var upstreamError = mock(UnexpectedStatusException.class);
    when(upstreamError.statusCode()).thenReturn(404);
    when(client.retrieveBatch(Authentication.CONNECTOR, USER_AGENT, REQUEST))
        .thenReturn(page(true, FIRST))
        .thenReturn(CompletableFuture.failedFuture(upstreamError));

    mvc.perform(request(USER_AGENT))
        .andExpect(status().isBadGateway())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.popptokens.length()").value(1))
        .andExpect(jsonPath("$.popptokens[0].token").value(FIRST.token()))
        .andExpect(jsonPath("$.error.code").value("upstreamHttpError"))
        .andExpect(jsonPath("$.error.upstreamStatus").value(404));
    verify(client, times(2)).retrieveBatch(Authentication.CONNECTOR, USER_AGENT, REQUEST);
  }

  @Test
  void returnsGatewayErrorForFailedFirstBatchWithoutExposingExceptionDetails() throws Exception {
    when(client.retrieveBatch(Authentication.CONNECTOR, USER_AGENT, REQUEST))
        .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("backend details")));

    mvc.perform(request(USER_AGENT))
        .andExpect(status().isBadGateway())
        .andExpect(jsonPath("$.popptokens").isEmpty())
        .andExpect(jsonPath("$.error.code").value("upstreamFailure"))
        .andExpect(jsonPath("$.error.upstreamStatus").doesNotExist());
    verify(client).retrieveBatch(Authentication.CONNECTOR, USER_AGENT, REQUEST);
  }

  @Test
  void stopsWhenARepeatedBatchMakesNoProgress() throws Exception {
    when(client.retrieveBatch(Authentication.CONNECTOR, USER_AGENT, REQUEST))
        .thenReturn(page(true, FIRST));

    mvc.perform(request(USER_AGENT))
        .andExpect(status().isBadGateway())
        .andExpect(jsonPath("$.popptokens.length()").value(1))
        .andExpect(jsonPath("$.error.code").value("batchWithoutProgress"));
    verify(client, times(2)).retrieveBatch(Authentication.CONNECTOR, USER_AGENT, REQUEST);
  }

  @Test
  void returnsCollectedTokensWhenBatchLimitIsReached() throws Exception {
    when(client.retrieveBatch(Authentication.CONNECTOR, USER_AGENT, REQUEST))
        .thenReturn(page(true, FIRST))
        .thenReturn(page(true, SECOND));

    mvc.perform(request(USER_AGENT))
        .andExpect(status().isBadGateway())
        .andExpect(jsonPath("$.popptokens.length()").value(2))
        .andExpect(jsonPath("$.error.code").value("batchLimitReached"));
    verify(client, times(2)).retrieveBatch(Authentication.CONNECTOR, USER_AGENT, REQUEST);
  }

  private static MockHttpServletRequestBuilder request(String userAgent) {
    return post("/token/deliveries")
        .param("authentication", "CONNECTOR")
        .header("x-useragent", userAgent)
        .contentType(MediaType.APPLICATION_JSON)
        .content(
            """
            {"telematikId":"1-test","workplaceIds":["Reception"],"limit":1}
            """);
  }

  private static CompletableFuture<Batch> page(boolean hasMore, Item... tokens) {
    return CompletableFuture.completedFuture(new Batch(List.of(tokens), hasMore));
  }
}
