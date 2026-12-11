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
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import de.gematik.refpopp.popp_client.PoppClientApplication;
import de.gematik.refpopp.popp_client.client.OnlineCheckInTokenDeliveryService;
import de.gematik.refpopp.popp_client.client.OnlineCheckInTokenDeliveryService.Delivery;
import de.gematik.refpopp.popp_client.client.transport.OnlineCheckInTokenClient.Authentication;
import de.gematik.refpopp.popp_client.client.transport.OnlineCheckInTokenClient.Item;
import de.gematik.refpopp.popp_client.client.transport.OnlineCheckInTokenClient.Request;
import java.util.List;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.configuration.SpringDocSpecPropertiesConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.core.properties.SwaggerUiConfigProperties;
import org.springdoc.core.properties.SwaggerUiOAuthProperties;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springdoc.webmvc.ui.SwaggerConfig;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@WebMvcTest(OnlineCheckInTokenDeliveryController.class)
@ContextConfiguration(classes = PoppClientApplication.class)
@EnableConfigurationProperties({
  SpringDocConfigProperties.class,
  SwaggerUiConfigProperties.class,
  SwaggerUiOAuthProperties.class
})
@ImportAutoConfiguration({
  SpringDocConfiguration.class,
  SpringDocSpecPropertiesConfiguration.class,
  SpringDocWebMvcConfiguration.class,
  SwaggerConfig.class
})
class OnlineCheckInTokenDeliveryOpenApiTest {

  @Autowired private MockMvc mvc;
  @MockitoBean private OnlineCheckInTokenDeliveryService deliveryService;

  @Test
  void servesSwaggerUiAndExecutesItsDocumentedExample() throws Exception {
    mvc.perform(get("/swagger-ui.html"))
        .andExpect(status().isFound())
        .andExpect(redirectedUrl("/swagger-ui/index.html"));
    mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
    mvc.perform(get("/v3/api-docs/swagger-config"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.url").value("/v3/api-docs"));

    final var apiDocs = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
    final var document = new ObjectMapper().readTree(apiDocs.getResponse().getContentAsString());
    final var operation = document.path("paths").path("/token/deliveries").path("post");
    assertThat(operation.path("tags").get(0).asString()).isEqualTo("Online check-in");
    assertThat(operation.path("responses").has("200")).isTrue();
    assertThat(operation.path("responses").has("400")).isTrue();
    assertThat(operation.path("responses").has("502")).isTrue();

    final var schemas = document.path("components").path("schemas");
    final var requestSchema = schemas.path("OnlineCheckInTokenDeliveryRequest");
    assertThat(requestSchema.path("required").toString())
        .contains("\"telematikId\"", "\"limit\"")
        .doesNotContain("\"workplaceIds\"");
    final var limit = requestSchema.path("properties").path("limit");
    assertThat(limit.path("minimum").asInt()).isEqualTo(1);
    assertThat(limit.path("maximum").asInt()).isEqualTo(100);
    assertThat(
            schemas.path("OnlineCheckInTokenDeliveryResponse").path("properties").has("popptokens"))
        .isTrue();

    final var authentication = parameter(operation, "authentication");
    assertThat(authentication.path("in").asString()).isEqualTo("query");
    assertThat(authentication.path("required").asBoolean()).isTrue();
    assertThat(authentication.path("schema").path("enum").toString())
        .contains("\"P12\"", "\"CONNECTOR\"");
    final var userAgent = parameter(operation, "x-useragent");
    assertThat(userAgent.path("in").asString()).isEqualTo("header");
    assertThat(userAgent.path("required").asBoolean()).isTrue();

    final var body = operation.path("requestBody");
    assertThat(body.path("required").asBoolean()).isTrue();
    final var example =
        body.path("content")
            .path(MediaType.APPLICATION_JSON_VALUE)
            .path("examples")
            .path("Bundled SM-B (P12)")
            .path("value");
    assertThat(example.path("telematikId").asString()).isEqualTo("2-2.33.2.1.26153");
    assertThat(example.has("workplaceIds")).isFalse();
    assertThat(example.path("limit").asInt()).isEqualTo(10);

    final var validRequest = new Request("2-2.33.2.1.26153", null, 10);
    final var token = new Item("sample.jwt.token", null, UUID.randomUUID());
    when(deliveryService.retrieve(Authentication.P12, "primary-system/1.0", validRequest))
        .thenReturn(new Delivery(List.of(token), null));
    mvc.perform(
            post("/token/deliveries")
                .param("authentication", authentication.path("example").asString())
                .header("x-useragent", userAgent.path("example").asString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(example.toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.popptokens[0].token").value(token.token()));
  }

  private static JsonNode parameter(JsonNode operation, String name) {
    return StreamSupport.stream(operation.path("parameters").spliterator(), false)
        .filter(parameter -> name.equals(parameter.path("name").asString()))
        .findFirst()
        .orElseThrow();
  }
}
