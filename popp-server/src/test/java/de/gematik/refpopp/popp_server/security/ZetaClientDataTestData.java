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

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.provider.Arguments;
import tools.jackson.databind.ObjectMapper;

public final class ZetaClientDataTestData {

  private ZetaClientDataTestData() {}

  public static String clientDataHeader(final String clientId) {
    return encode(
        new ObjectMapper()
            .writeValueAsString(
                Map.of(
                    "client_id", clientId, "product_id", "popp-module", "product_version", "2.1")));
  }

  public static String encode(final String json) {
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(json.getBytes(StandardCharsets.UTF_8));
  }

  public static Stream<Arguments> invalidClientDataHeaders() {
    final var valid = clientDataHeader("client-instance-1");
    final var utf8 = validJson().getBytes(StandardCharsets.UTF_8);
    utf8[validJson().indexOf("client-instance-1")] = (byte) 0xc3;
    return Stream.concat(
        Stream.of(
            Arguments.of("missing", List.of()),
            Arguments.of("empty", List.of("")),
            Arguments.of("blank", List.of(" ")),
            Arguments.of("duplicate", List.of(valid, valid)),
            Arguments.of("comma-combined", List.of(valid + ", " + valid)),
            Arguments.of("invalid alphabet", List.of("%%%")),
            Arguments.of("invalid padding", List.of("e30===")),
            Arguments.of("invalid length", List.of("A")),
            Arguments.of("whitespace in encoding", List.of(valid + "\n")),
            Arguments.of(
                "standard Base64 alphabet",
                List.of(
                    Base64.getEncoder()
                        .encodeToString(
                            validJson()
                                .replace("client-instance-1", "??????")
                                .getBytes(StandardCharsets.UTF_8)))),
            Arguments.of("invalid UTF-8", List.of(Base64.getUrlEncoder().encodeToString(utf8))),
            Arguments.of(
                "UTF-16",
                List.of(
                    Base64.getUrlEncoder()
                        .encodeToString(validJson().getBytes(StandardCharsets.UTF_16))))),
        Stream.of(
                "",
                "{invalid}",
                "null",
                "[]",
                "\"client-instance-1\"",
                "{}",
                "{\"product_id\":\"module\",\"product_version\":\"1\"}",
                "{\"client_id\":\"client\",\"product_version\":\"1\"}",
                "{\"client_id\":\"client\",\"product_id\":\"module\"}",
                validJson().replace("\"client-instance-1\"", "null"),
                validJson().replace("\"client-instance-1\"", "123"),
                validJson().replace("\"client-instance-1\"", "true"),
                validJson().replace("\"client-instance-1\"", "{}"),
                validJson().replace("\"client-instance-1\"", "\"\""),
                validJson().replace("\"client-instance-1\"", "\" \\t\\n\""),
                validJson().replace("\"popp-module\"", "null"),
                validJson().replace("\"popp-module\"", "123"),
                validJson().replace("\"2.1\"", "null"),
                validJson().replace("\"2.1\"", "[]"),
                validJson().replace("}", ",\"platform\":null}"),
                validJson().replace("}", ",\"platform\":123}"),
                validJson().replace("}", ",\"platform\":\"ios\"}"),
                validJson().replace("}", ",\"client_id\":\"other-client\"}"),
                validJson().replace("}", ",\"future\":{\"key\":1,\"key\":2}}"),
                validJson() + " {}")
            .map(json -> Arguments.of("invalid JSON/schema: " + json, List.of(encode(json)))));
  }

  private static String validJson() {
    return "{\"client_id\":\"client-instance-1\",\"product_id\":\"popp-module\","
        + "\"product_version\":\"2.1\"}";
  }
}
