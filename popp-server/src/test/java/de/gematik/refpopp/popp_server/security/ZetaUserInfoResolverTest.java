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

import static de.gematik.refpopp.popp_server.security.ZetaUserInfoTestData.encode;
import static de.gematik.refpopp.popp_server.security.ZetaUserInfoTestData.userInfoHeader;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import de.gematik.refpopp.popp_server.scenario.common.token.UserInfo;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import tools.jackson.databind.ObjectMapper;

class ZetaUserInfoResolverTest {

  private ValidatorFactory validatorFactory;
  private ZetaUserInfoResolver resolver;

  @BeforeEach
  void setUp() {
    validatorFactory = Validation.buildDefaultValidatorFactory();
    resolver = new ZetaUserInfoResolver(new ObjectMapper(), validatorFactory.getValidator());
  }

  @AfterEach
  void closeValidatorFactory() {
    validatorFactory.close();
  }

  @Test
  void readsCaseInsensitiveHeaderAndPreservesIdentifiersAndOptionalFields() {
    final var headers = new HttpHeaders();
    headers.add(
        "zeta-user-info",
        encode(
            """
            {"identifier":"  1-SMC-B-Testkarte  ","professionOID":"1.2.276.0.76.4.50",
             "organizationName":"Example","commonName":"Name","futureField":"ignored"}
            """));

    assertThat(resolver.resolve(headers))
        .isEqualTo(new UserInfo("  1-SMC-B-Testkarte  ", "1.2.276.0.76.4.50", "Example", "Name"));
  }

  @Test
  void acceptsMissingOptionalFields() {
    assertThat(resolver.resolve(headers(userInfoHeader("actor-1"))))
        .isEqualTo(new UserInfo("actor-1", "1.2.276.0.76.4.50", null, null));
  }

  @Test
  void decodesUtf8OptionalFieldsWithoutChangingTheIdentity() {
    final var userInfo =
        resolver.resolve(
            headers(
                encode(
                    "{\"identifier\":\"actor-1\",\"professionOID\":\"1.2.3\","
                        + "\"organizationName\":\"M\u00fcller\"}")));
    assertThat(userInfo.identifier()).isEqualTo("actor-1");
    assertThat(userInfo.organizationName()).isEqualTo("M\u00fcller");
  }

  @Test
  void rejectsMissingHeader() {
    assertThatExceptionOfType(InvalidZetaUserInfoException.class)
        .isThrownBy(() -> resolver.resolve(new HttpHeaders()))
        .withMessage("Missing ZETA-User-Info header");
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" ", "%%%invalid%%%", "e30=, e30="})
  void rejectsEmptyOrInvalidHeader(final String value) {
    assertThatExceptionOfType(InvalidZetaUserInfoException.class)
        .isThrownBy(() -> resolver.resolve(headers(value)));
  }

  @Test
  void rejectsMultipleIdentityHeadersEvenWhenTheyAreIdentical() {
    final var headers = headers(userInfoHeader("actor-1"));
    headers.add(ZetaUserInfoResolver.HEADER_NAME, userInfoHeader("actor-1"));

    assertThatExceptionOfType(InvalidZetaUserInfoException.class)
        .isThrownBy(() -> resolver.resolve(headers))
        .withMessage("Expected exactly one non-blank ZETA-User-Info header");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "{invalid}",
        "null",
        "[]",
        "\"actor-1\"",
        "{}",
        "{\"professionOID\":\"1.2.3\"}",
        "{\"identifier\":\"actor-1\"}",
        "{\"identifier\":null,\"professionOID\":\"1.2.3\"}",
        "{\"identifier\":\"actor-1\",\"professionOID\":null}",
        "{\"identifier\":\" \",\"professionOID\":\"1.2.3\"}",
        "{\"identifier\":\"\\t\\n\",\"professionOID\":\"1.2.3\"}",
        "{\"identifier\":\"actor-1\",\"professionOID\":\"\"}",
        "{\"identifier\":123,\"professionOID\":\"1.2.3\"}",
        "{\"identifier\":true,\"professionOID\":\"1.2.3\"}",
        "{\"identifier\":{},\"professionOID\":\"1.2.3\"}",
        "{\"identifier\":\"actor-1\",\"professionOID\":123}",
        "{\"identifier\":\"actor-1\",\"professionOID\":\"1.2.3\",\"commonName\":false}",
        "{\"identifier\":\"actor-1\",\"professionOID\":\"1.2.3\",\"organizationName\":[]}",
        "{\"identifier\":\"actor-1\",\"identifier\":\"actor-2\",\"professionOID\":\"1.2.3\"}",
        "{\"identifier\":\"actor-1\",\"professionOID\":\"1.2.3\"} {}"
      })
  void rejectsMalformedOrInvalidIdentityJson(final String json) {
    assertThatExceptionOfType(InvalidZetaUserInfoException.class)
        .isThrownBy(() -> resolver.resolve(headers(encode(json))));
  }

  @Test
  void rejectsMalformedUtf8InsteadOfReplacingIdentityCharacters() {
    final var json = "{\"identifier\":\"X\",\"professionOID\":\"1.2.3\"}";
    final var invalidUtf8 = json.getBytes(StandardCharsets.UTF_8);
    invalidUtf8[json.indexOf('X')] = (byte) 0xc3;
    assertThatExceptionOfType(InvalidZetaUserInfoException.class)
        .isThrownBy(
            () -> resolver.resolve(headers(Base64.getEncoder().encodeToString(invalidUtf8))));
  }

  @Test
  void rejectsUtf16Json() {
    final var json = "{\"identifier\":\"actor-1\",\"professionOID\":\"1.2.3\"}";
    final var header = Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_16));
    assertThatExceptionOfType(InvalidZetaUserInfoException.class)
        .isThrownBy(() -> resolver.resolve(headers(header)));
  }

  private HttpHeaders headers(final String value) {
    final var headers = new HttpHeaders();
    headers.add(ZetaUserInfoResolver.HEADER_NAME, value);
    return headers;
  }
}
