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

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class JwtTokenBuilderTest {
  @Test
  void signsConnectorHeadersAndNestedClaimsAsCompactEs256Jwt() throws Exception {
    final var generator = KeyPairGenerator.getInstance("EC");
    generator.initialize(new ECGenParameterSpec("secp256r1"));
    final var keyPair = generator.generateKeyPair();
    final Map<String, Object> headers =
        Map.of("typ", "JWT", "x5c", List.of("AQID"), "stpl", "BAUG");
    final Map<String, Object> claims =
        Map.of(
            "iat", 1_800_000_000L, "message", Map.of("type", "Scenario", "steps", List.of("step")));

    final var parts =
        new JwtTokenBuilder()
            .buildJwtToken(headers, claims, (ECPrivateKey) keyPair.getPrivate())
            .split("\\.", -1);

    assertThat(parts).hasSize(3);
    final var decoder = Base64.getUrlDecoder();
    final var mapper = new ObjectMapper();
    assertThat(mapper.readTree(decoder.decode(parts[0])))
        .isEqualTo(
            mapper.valueToTree(
                Map.of("alg", "ES256", "typ", "JWT", "x5c", List.of("AQID"), "stpl", "BAUG")));
    assertThat(mapper.readTree(decoder.decode(parts[1])))
        .isEqualTo(mapper.readTree(mapper.writeValueAsBytes(claims)));

    final var verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
    verifier.initVerify(keyPair.getPublic());
    verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
    assertThat(verifier.verify(decoder.decode(parts[2]))).isTrue();
  }
}
