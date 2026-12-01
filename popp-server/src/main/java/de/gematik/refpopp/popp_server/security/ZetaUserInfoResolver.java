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

import de.gematik.refpopp.popp_server.scenario.common.token.UserInfo;
import jakarta.validation.Validator;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

/** Decodes and validates the identity header supplied by the trusted ZETA Guard. */
@Component
public class ZetaUserInfoResolver {

  public static final String HEADER_NAME = "ZETA-User-Info";
  private final ObjectMapper mapper;
  private final Validator validator;

  public ZetaUserInfoResolver(final ObjectMapper mapper, final Validator validator) {
    this.mapper =
        mapper
            .rebuild()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    this.validator = validator;
  }

  public UserInfo resolve(final HttpHeaders headers) {
    final var values = headers.get(HEADER_NAME);
    if (values == null || values.isEmpty()) {
      throw new InvalidZetaUserInfoException("Missing ZETA-User-Info header");
    }
    if (values.size() != 1 || !StringUtils.hasText(values.getFirst())) {
      throw new InvalidZetaUserInfoException(
          "Expected exactly one non-blank ZETA-User-Info header");
    }

    final byte[] decoded;
    try {
      decoded = Base64.getDecoder().decode(values.getFirst());
    } catch (final IllegalArgumentException ex) {
      throw new InvalidZetaUserInfoException("Invalid ZETA-User-Info Base64 encoding");
    }

    final UserInfo userInfo;
    try {
      final var json =
          mapper.readTree(
              StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(decoded)).toString());
      if (json == null || !json.isObject()) {
        throw new InvalidZetaUserInfoException("ZETA-User-Info must contain a JSON object");
      }
      for (final var field :
          new String[] {"identifier", "professionOID", "organizationName", "commonName"}) {
        final var value = json.get(field);
        if (value != null && !value.isNull() && !value.isString()) {
          throw new InvalidZetaUserInfoException("ZETA-User-Info fields must be strings");
        }
      }
      userInfo = mapper.treeToValue(json, UserInfo.class);
    } catch (final JacksonException | CharacterCodingException ex) {
      throw new InvalidZetaUserInfoException("Invalid ZETA-User-Info JSON");
    }

    if (!validator.validate(userInfo).isEmpty()) {
      throw new InvalidZetaUserInfoException(
          "ZETA-User-Info requires non-blank identifier and professionOID");
    }
    return userInfo;
  }
}
