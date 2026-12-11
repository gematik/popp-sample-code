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

package de.gematik.refpopp.popp_client.client;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import de.gematik.refpopp.popp_client.client.transport.OnlineCheckInTokenClient;
import de.gematik.refpopp.popp_client.client.transport.OnlineCheckInTokenClient.Authentication;
import de.gematik.refpopp.popp_client.client.transport.OnlineCheckInTokenClient.Item;
import de.gematik.refpopp.popp_client.client.transport.OnlineCheckInTokenClient.Request;
import de.gematik.refpopp.popp_client.client.transport.OnlineCheckInTokenClient.UnexpectedStatusException;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

@Slf4j
@Lazy
@Service
public class OnlineCheckInTokenDeliveryService {

  private final OnlineCheckInTokenClient client;
  private final int maxBatches;

  public OnlineCheckInTokenDeliveryService(
      OnlineCheckInTokenClient client,
      @Value("${popp-client.online-check-in.max-batches}") int maxBatches) {
    if (maxBatches < 1) {
      throw new IllegalArgumentException(
          "popp-client.online-check-in.max-batches must be positive");
    }
    this.client = client;
    this.maxBatches = maxBatches;
  }

  public Delivery retrieve(Authentication authentication, String userAgent, Request request) {
    final var items = new LinkedHashMap<UUID, Item>();
    try {
      for (int count = 0; count < maxBatches; count++) {
        final var batch = client.retrieveBatch(authentication, userAgent, request).get();
        final int previousSize = items.size();
        batch.tokens().forEach(item -> items.putIfAbsent(item.poppStatusRecordId(), item));
        if (!batch.hasMore()) {
          return new Delivery(List.copyOf(items.values()), null);
        }
        if (items.size() == previousSize) {
          log.warn("PoPP token delivery reported more batches without providing new tokens");
          return new Delivery(
              List.copyOf(items.values()), new Failure("batchWithoutProgress", null));
        }
      }
      log.warn("PoPP token delivery reached its batch limit with more tokens pending");
      return new Delivery(List.copyOf(items.values()), new Failure("batchLimitReached", null));
    } catch (ExecutionException e) {
      if (e.getCause() instanceof UnexpectedStatusException status) {
        log.warn("PoPP token delivery stopped at upstream HTTP {}", status.statusCode());
        return new Delivery(
            List.copyOf(items.values()), new Failure("upstreamHttpError", status.statusCode()));
      }
      log.warn("PoPP token delivery failed ({})", e.getCause().getClass().getSimpleName());
      return new Delivery(List.copyOf(items.values()), new Failure("upstreamFailure", null));
    } catch (BeansException e) {
      log.warn(
          "Could not initialize the PoPP token delivery client ({})", e.getClass().getSimpleName());
      return new Delivery(List.copyOf(items.values()), new Failure("upstreamFailure", null));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      log.warn("PoPP token delivery was interrupted");
      return new Delivery(List.copyOf(items.values()), new Failure("deliveryInterrupted", null));
    } catch (CancellationException e) {
      log.warn("PoPP token delivery was cancelled");
      return new Delivery(List.copyOf(items.values()), new Failure("deliveryInterrupted", null));
    }
  }

  @Schema(name = "OnlineCheckInTokenDeliveryResponse")
  public record Delivery(
      @ArraySchema(
              arraySchema =
                  @Schema(
                      description =
                          "All retrieved tokens, including tokens from earlier batches on partial"
                              + " failure.",
                      requiredMode = Schema.RequiredMode.REQUIRED))
          @JsonProperty("popptokens")
          List<Item> tokens,
      @Schema(description = "Present only if retrieval failed or was incomplete.")
          @JsonInclude(JsonInclude.Include.NON_NULL)
          Failure error) {}

  @Schema(name = "OnlineCheckInTokenDeliveryError")
  public record Failure(
      @Schema(
              description = "Machine-readable failure code.",
              requiredMode = Schema.RequiredMode.REQUIRED)
          String code,
      @Schema(description = "HTTP status from the upstream endpoint, if available.")
          @JsonInclude(JsonInclude.Include.NON_NULL)
          Integer upstreamStatus) {}
}
