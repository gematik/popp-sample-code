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

import de.gematik.refpopp.popp_client.client.OnlineCheckInTokenDeliveryService;
import de.gematik.refpopp.popp_client.client.OnlineCheckInTokenDeliveryService.Delivery;
import de.gematik.refpopp.popp_client.client.OnlineCheckInTokenDeliveryService.Failure;
import de.gematik.refpopp.popp_client.client.transport.OnlineCheckInTokenClient.Authentication;
import de.gematik.refpopp.popp_client.client.transport.OnlineCheckInTokenClient.Request;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Online check-in", description = "REST token retrieval by the primary system (A_30039)")
public class OnlineCheckInTokenDeliveryController {

  private static final String USER_AGENT_PATTERN = "[a-zA-Z0-9-]{1,20}/[a-zA-Z0-9.-]{1,15}";
  private static final Pattern USER_AGENT = Pattern.compile(USER_AGENT_PATTERN);

  private final OnlineCheckInTokenDeliveryService service;

  public OnlineCheckInTokenDeliveryController(OnlineCheckInTokenDeliveryService service) {
    this.service = service;
  }

  @Operation(
      summary = "Retrieve PoPP tokens after online check-in",
      description =
          """
          The reference client authenticates to ZETA Guard using the selected credentials and
          combines the available batches into one response. Enter the Telematik-ID belonging to
          the selected credentials. Do not send a bearer token or the ZETA-User-Info header.

          This operation performs real token delivery. Successfully delivered tokens are marked
          as delivered and will not be returned again.
          """,
      requestBody =
          @io.swagger.v3.oas.annotations.parameters.RequestBody(
              required = true,
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_VALUE,
                      schema = @Schema(implementation = Request.class),
                      examples =
                          @ExampleObject(
                              name = "Bundled SM-B (P12)",
                              description =
                                  "Select P12 for the bundled test identity. Replace telematikId if"
                                      + " you use different credentials.",
                              value =
                                  """
                                  {"telematikId":"2-2.33.2.1.26153","limit":10}
                                  """))),
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Retrieval completed. The token list can be empty.",
            content =
                @Content(
                    mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = Delivery.class))),
        @ApiResponse(
            responseCode = "400",
            description =
                "Missing or invalid query parameter, client header, or request body. The example"
                    + " applies to an invalid x-useragent value; other validation errors may"
                    + " have no JSON body.",
            content =
                @Content(
                    mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = Delivery.class),
                    examples =
                        @ExampleObject(
                            name = "Invalid client header",
                            value =
                                """
                                {"popptokens":[],"error":{"code":"malformedUserAgent"}}
                                """))),
        @ApiResponse(
            responseCode = "502",
            description =
                "Retrieval failed or was incomplete. Any tokens already received are still"
                    + " returned. If the PoPP service rejects the Telematik-ID with HTTP 403, the"
                    + " response includes upstreamStatus: 403.",
            content =
                @Content(
                    mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = Delivery.class),
                    examples =
                        @ExampleObject(
                            name = "Telematik-ID mismatch",
                            value =
                                """
                                {"popptokens":[],"error":{"code":"upstreamHttpError","upstreamStatus":403}}
                                """)))
      })
  @PostMapping(
      path = "/token/deliveries",
      consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<Delivery> retrieve(
      @Parameter(
              description = "Client software identifier in the format <client ID>/<version>.",
              example = "primary-system/1.0",
              schema = @Schema(pattern = "^" + USER_AGENT_PATTERN + "$"))
          @RequestHeader("x-useragent")
          String userAgent,
      @Parameter(
              description =
                  "Authentication used by the PoPP client at ZETA Guard: P12 uses the configured"
                      + " PKCS#12 file; CONNECTOR uses the SMC-B via the connector.",
              example = "P12")
          @RequestParam("authentication")
          Authentication authentication,
      @RequestBody Request request) {
    if (!USER_AGENT.matcher(userAgent).matches()) {
      return ResponseEntity.badRequest()
          .cacheControl(CacheControl.noStore())
          .body(new Delivery(List.of(), new Failure("malformedUserAgent", null)));
    }
    final var delivery = service.retrieve(authentication, userAgent, request);
    final var status = delivery.error() == null ? HttpStatus.OK : HttpStatus.BAD_GATEWAY;
    return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(delivery);
  }
}
