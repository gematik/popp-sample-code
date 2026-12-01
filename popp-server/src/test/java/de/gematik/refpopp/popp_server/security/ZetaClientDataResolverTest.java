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

import static de.gematik.refpopp.popp_server.security.ZetaClientDataTestData.clientDataHeader;
import static de.gematik.refpopp.popp_server.security.ZetaClientDataTestData.encode;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import tools.jackson.databind.ObjectMapper;

class ZetaClientDataResolverTest {

  private final ZetaClientDataResolver resolver = new ZetaClientDataResolver(new ObjectMapper());

  @ParameterizedTest
  @ValueSource(strings = {"client-instance-1", "  Client-\u00ff  ", "\u00e9", "e\u0301"})
  void readsCaseInsensitiveHeaderAndPreservesClientId(final String clientId) {
    final var headers = new HttpHeaders();
    headers.add("zeta-client-data", clientDataHeader(clientId));

    assertThat(resolver.resolve(headers))
        .isEqualTo(new ZetaClientData(clientId, "popp-module", "2.1", null));
  }

  @ParameterizedTest
  @ValueSource(strings = {"android", "apple", "windows", "linux", "other"})
  void readsOptionalPlatformAndIgnoresUnknownProperties(final String platform) {
    final var header =
        encode(
            "{\"client_id\":\"client\",\"product_id\":\"module\",\"product_version\":\"1\","
                + "\"platform\":\""
                + platform
                + "\",\"future\":{\"value\":true}}");
    assertThat(resolver.resolve(headers(header)))
        .isEqualTo(new ZetaClientData("client", "module", "1", platform));
  }

  @Test
  void acceptsPaddedAndUnpaddedBase64UrlIncludingUrlSpecificCharacters() {
    final var header = clientDataHeader("??????");
    assertThat(header).contains("_");
    final var padded = header + "=".repeat((4 - header.length() % 4) % 4);
    assertThat(padded).isNotEqualTo(header);
    assertThat(resolver.resolve(headers(padded))).isEqualTo(resolver.resolve(headers(header)));
  }

  @Test
  void doesNotImposeSoftwareIdRestrictionsOnClientId() {
    final var clientId = "client/" + "x".repeat(300);
    assertThat(resolver.resolve(headers(clientDataHeader(clientId))).clientId())
        .isEqualTo(clientId);
  }

  @Test
  void acceptsEmptyProductStringsAsAllowedByTheSchema() {
    assertThat(
            resolver.resolve(
                headers(
                    encode(
                        "{\"client_id\":\"client\",\"product_id\":\"\",\"product_version\":\"\"}"))))
        .isEqualTo(new ZetaClientData("client", "", "", null));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource(
      "de.gematik.refpopp.popp_server.security.ZetaClientDataTestData#invalidClientDataHeaders")
  void rejectsInvalidClientDataWithOnlyASafeError(
      final String description, final List<String> values) {
    final var headers = new HttpHeaders();
    values.forEach(value -> headers.add(ZetaClientDataResolver.HEADER_NAME, value));
    headers.add("x-useragent", "CLIENT-1/2.1");

    assertThatExceptionOfType(InvalidZetaClientDataException.class)
        .isThrownBy(() -> resolver.resolve(headers))
        .withMessage("Invalid ZETA-Client-Data header")
        .withNoCause();
  }

  private HttpHeaders headers(final String value) {
    final var headers = new HttpHeaders();
    headers.add(ZetaClientDataResolver.HEADER_NAME, value);
    return headers;
  }
}
