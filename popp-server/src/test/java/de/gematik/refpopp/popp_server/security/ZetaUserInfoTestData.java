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
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.provider.Arguments;
import tools.jackson.databind.ObjectMapper;

public final class ZetaUserInfoTestData {

  private ZetaUserInfoTestData() {}

  public static String userInfoHeader(final String identifier) {
    return encode(
        new ObjectMapper()
            .writeValueAsString(new UserInfo(identifier, "1.2.276.0.76.4.50", null, null)));
  }

  public static String encode(final String json) {
    return Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
  }

  public static Stream<Arguments> invalidIdentityHeaders() {
    return Stream.of(
        Arguments.of("missing header", List.of()),
        Arguments.of("empty header", List.of("")),
        Arguments.of("invalid Base64", List.of("%%%invalid%%%")),
        Arguments.of("invalid JSON", List.of(encode("{invalid}"))),
        Arguments.of("missing identity fields", List.of(encode("{}"))),
        Arguments.of(
            "blank identifier",
            List.of(encode("{\"identifier\":\" \",\"professionOID\":\"1.2.3\"}"))),
        Arguments.of("missing profession", List.of(encode("{\"identifier\":\"actor-a\"}"))),
        Arguments.of(
            "non-string identifier",
            List.of(encode("{\"identifier\":123,\"professionOID\":\"1.2.3\"}"))),
        Arguments.of(
            "duplicate identifier",
            List.of(
                encode(
                    "{\"identifier\":\"actor-a\",\"identifier\":\"actor-b\","
                        + "\"professionOID\":\"1.2.3\"}"))),
        Arguments.of(
            "trailing JSON",
            List.of(encode("{\"identifier\":\"actor-a\",\"professionOID\":\"1.2.3\"} {}"))),
        Arguments.of(
            "conflicting identity headers",
            List.of(userInfoHeader("actor-a"), userInfoHeader("actor-b"))),
        Arguments.of(
            "repeated identity header",
            List.of(userInfoHeader("actor-a"), userInfoHeader("actor-a"))));
  }
}
