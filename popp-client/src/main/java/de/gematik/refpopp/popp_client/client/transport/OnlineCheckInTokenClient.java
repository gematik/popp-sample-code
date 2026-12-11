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

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import de.gematik.refpopp.popp_client.configuration.ZetaClientConfiguration;
import de.gematik.zeta.sdk.network.http.client.HttpClientExtension;
import de.gematik.zeta.sdk.network.http.client.ZetaHttpClient;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.jspecify.annotations.NonNull;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

/** Retrieves a single batch of PoPP tokens from online check-ins via ZETA Guard. */
@Lazy
@Component
public class OnlineCheckInTokenClient {

  private final String deliveryUrl;
  private final ObjectProvider<ZetaHttpClient> p12Client;
  private final ObjectProvider<ZetaHttpClient> connectorClient;
  private final ObjectMapper mapper;

  public OnlineCheckInTokenClient(
      @Value("${popp-server.url}") URI guardUri,
      @Value("${popp-server.token-delivery-path}") String deliveryPath,
      @Qualifier(ZetaClientConfiguration.ZETA_HTTP_CLIENT_P12)
          ObjectProvider<ZetaHttpClient> p12Client,
      @Qualifier(ZetaClientConfiguration.ZETA_HTTP_CLIENT_CONNECTOR)
          ObjectProvider<ZetaHttpClient> connectorClient,
      ObjectMapper mapper) {
    if (guardUri.getHost() == null
        || guardUri.getRawUserInfo() != null
        || !("wss".equalsIgnoreCase(guardUri.getScheme())
            || "https".equalsIgnoreCase(guardUri.getScheme()))) {
      throw new IllegalArgumentException("popp-server.url must be a WSS or HTTPS Guard URL");
    }
    if (!deliveryPath.startsWith("/")) {
      throw new IllegalArgumentException(
          "popp-server.token-delivery-path must be an absolute path");
    }
    this.deliveryUrl =
        UriComponentsBuilder.fromUri(guardUri)
            .scheme("https")
            .replacePath(deliveryPath)
            .replaceQuery(null)
            .fragment(null)
            .build(true)
            .toUriString();
    this.p12Client = p12Client;
    this.connectorClient = connectorClient;
    this.mapper = mapper;
  }

  public CompletableFuture<Batch> retrieveBatch(
      Authentication authentication, String userAgent, Request request) {
    if (userAgent == null || userAgent.isBlank()) {
      throw new IllegalArgumentException("x-useragent is required");
    }
    final var body = mapper.writeValueAsString(Objects.requireNonNull(request));
    final var client =
        switch (authentication) {
          case CONNECTOR -> connectorClient.getObject();
          case P12 -> p12Client.getObject();
        };
    return HttpClientExtension.postAsync(
            client,
            deliveryUrl,
            Map.of("x-useragent", userAgent, "Accept", "application/json"),
            body)
        .thenCompose(
            response -> {
              final int status = response.getStatus().getValue();
              if (status != 200) {
                return CompletableFuture.failedFuture(new UnexpectedStatusException(status));
              }
              return HttpClientExtension.bodyAsText(response).thenApply(this::decodeBatch);
            });
  }

  private Batch decodeBatch(String body) {
    try {
      final Batch batch =
          mapper
              .readerFor(Batch.class)
              .with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
              .readValue(body);
      if (batch != null) {
        return batch;
      }
    } catch (JacksonException ignored) {
      // Do not propagate parsing details that could contain a PoPP token.
    }
    throw new IllegalStateException("Invalid PoPP token delivery response");
  }

  public enum Authentication {
    CONNECTOR,
    P12
  }

  @Schema(name = "OnlineCheckInTokenDeliveryRequest")
  public record Request(
      @Schema(
              description = "Telematik-ID belonging to the selected credentials.",
              requiredMode = Schema.RequiredMode.REQUIRED)
          String telematikId,
      @ArraySchema(
              arraySchema =
                  @Schema(
                      description =
                          "Optional workplace filter. Omit it or use an empty array for all"
                              + " workplaces."))
          @JsonInclude(JsonInclude.Include.NON_NULL)
          List<String> workplaceIds,
      @Schema(
              description = "Maximum number of tokens per upstream batch, not per response.",
              minimum = "1",
              maximum = "100",
              requiredMode = Schema.RequiredMode.REQUIRED)
          int limit) {
    public Request {
      if (telematikId == null || telematikId.isBlank()) {
        throw new IllegalArgumentException("Telematik-ID is required");
      }
      if (limit < 1 || limit > 100) {
        throw new IllegalArgumentException("Token delivery limit must be between 1 and 100");
      }
      workplaceIds = workplaceIds == null ? null : List.copyOf(workplaceIds);
    }
  }

  public record Batch(
      @JsonProperty(value = "popptokens", required = true) List<Item> tokens,
      @JsonProperty(value = "hasmore", required = true) boolean hasMore) {
    public Batch {
      tokens = List.copyOf(tokens);
    }
  }

  @Schema(name = "OnlineCheckInTokenDeliveryItem")
  public record Item(
      @Schema(description = "Signed PoPP token (JWT).") @JsonProperty(required = true) String token,
      @Schema(description = "Workplace identifier, when available.")
          @JsonInclude(JsonInclude.Include.NON_NULL)
          String workplaceId,
      @Schema(description = "Identifier of the PoPP status record.") @JsonProperty(required = true)
          UUID poppStatusRecordId) {
    public Item {
      if (token == null || token.isBlank()) {
        throw new IllegalArgumentException("PoPP token is required");
      }
      Objects.requireNonNull(poppStatusRecordId);
    }

    @Override
    public @NonNull String toString() {
      return "PoPP token delivery item";
    }
  }

  public static final class UnexpectedStatusException extends RuntimeException {
    private final int statusCode;

    private UnexpectedStatusException(int statusCode) {
      super("PoPP token delivery returned HTTP " + statusCode);
      this.statusCode = statusCode;
    }

    public int statusCode() {
      return statusCode;
    }
  }
}
