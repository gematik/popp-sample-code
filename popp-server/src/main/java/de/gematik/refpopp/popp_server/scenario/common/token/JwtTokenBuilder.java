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

import java.security.interfaces.ECPrivateKey;
import java.util.Map;
import org.jose4j.jws.AlgorithmIdentifiers;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.lang.JoseException;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Component
class JwtTokenBuilder {
  private final ObjectMapper objectMapper = new ObjectMapper();

  String buildJwtToken(
      final Map<String, Object> headers,
      final Map<String, Object> claims,
      final ECPrivateKey privateKey) {
    try {
      final var jws = new JsonWebSignature();
      headers.forEach(jws.getHeaders()::setObjectHeaderValue);
      jws.setAlgorithmHeaderValue(AlgorithmIdentifiers.ECDSA_USING_P256_CURVE_AND_SHA256);
      jws.setPayloadBytes(objectMapper.writeValueAsBytes(claims));
      jws.setKey(privateKey);
      return jws.getCompactSerialization();
    } catch (final JacksonException | JoseException e) {
      throw new IllegalStateException("Could not create signed JWT", e);
    }
  }
}
