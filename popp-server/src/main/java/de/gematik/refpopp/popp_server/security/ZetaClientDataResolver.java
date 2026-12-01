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

package de.gematik.refpopp.popp_server.security;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

/** Decodes the Base64URL client-data schema without changing the Guard's client identifier. */
@Component
public class ZetaClientDataResolver {

  public static final String HEADER_NAME = "ZETA-Client-Data";
  private static final Set<String> PLATFORMS =
      Set.of("android", "apple", "windows", "linux", "other");

  private final ObjectMapper mapper;

  public ZetaClientDataResolver(final ObjectMapper mapper) {
    this.mapper =
        mapper
            .rebuild()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
  }

  public ZetaClientData resolve(final HttpHeaders headers) {
    final var values = headers.get(HEADER_NAME);
    if (values == null || values.size() != 1 || !StringUtils.hasText(values.getFirst())) {
      throw new InvalidZetaClientDataException();
    }

    final byte[] decoded;
    try {
      decoded = Base64.getUrlDecoder().decode(values.getFirst());
    } catch (final IllegalArgumentException ex) {
      throw new InvalidZetaClientDataException();
    }

    try {
      final var json =
          mapper.readTree(
              StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(decoded)).toString());
      if (json == null || !json.isObject()) {
        throw new InvalidZetaClientDataException();
      }
      for (final var field : new String[] {"client_id", "product_id", "product_version"}) {
        if (!json.path(field).isString()) {
          throw new InvalidZetaClientDataException();
        }
      }
      final var clientId = json.get("client_id").asString();
      if (!StringUtils.hasText(clientId)) {
        throw new InvalidZetaClientDataException();
      }
      final var platform = json.get("platform");
      if (platform != null && (!platform.isString() || !PLATFORMS.contains(platform.asString()))) {
        throw new InvalidZetaClientDataException();
      }
      return new ZetaClientData(
          clientId,
          json.get("product_id").asString(),
          json.get("product_version").asString(),
          platform == null ? null : platform.asString());
    } catch (final JacksonException | CharacterCodingException ex) {
      throw new InvalidZetaClientDataException();
    }
  }
}
