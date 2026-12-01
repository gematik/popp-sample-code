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
import static org.mockito.Mockito.mock;

import de.gematik.refpopp.popp_server.scenario.common.token.UserInfo;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.util.HashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.socket.WebSocketHandler;
import tools.jackson.databind.ObjectMapper;

class ZetaUserInfoInterceptorTest {

  private ValidatorFactory validatorFactory;
  private ZetaUserInfoInterceptor interceptor;

  @BeforeEach
  void setUp() {
    validatorFactory = Validation.buildDefaultValidatorFactory();
    final var mapper = new ObjectMapper();
    interceptor =
        new ZetaUserInfoInterceptor(
            new ZetaUserInfoResolver(mapper, validatorFactory.getValidator()), mapper);
  }

  @AfterEach
  void closeValidatorFactory() {
    validatorFactory.close();
  }

  @Test
  void providesIndependentRequestScopedIdentities() {
    final var first = request(userInfoHeader("actor-1"));
    final var second = request(userInfoHeader("actor-2"));
    assertThat(interceptor.preHandle(first, new MockHttpServletResponse(), new Object())).isTrue();
    assertThat(interceptor.preHandle(second, new MockHttpServletResponse(), new Object())).isTrue();
    assertThat(first.getAttribute(ZetaUserInfoInterceptor.USER_INFO_ATTRIBUTE))
        .isEqualTo(new UserInfo("actor-1", "1.2.276.0.76.4.50", null, null));
    assertThat(second.getAttribute(ZetaUserInfoInterceptor.USER_INFO_ATTRIBUTE))
        .isEqualTo(new UserInfo("actor-2", "1.2.276.0.76.4.50", null, null));
  }

  @Test
  void invalidRestIdentityDoesNotCreateContext() {
    final var request = request(encode("{}"));
    assertThatExceptionOfType(InvalidZetaUserInfoException.class)
        .isThrownBy(
            () -> interceptor.preHandle(request, new MockHttpServletResponse(), new Object()));
    assertThat(request.getAttribute(ZetaUserInfoInterceptor.USER_INFO_ATTRIBUTE)).isNull();
  }

  @Test
  void makesValidatedIdentityAvailableAsWebSocketHandshakeAttribute() throws Exception {
    final var attributes = new HashMap<String, Object>();
    assertThat(
            interceptor.beforeHandshake(
                new ServletServerHttpRequest(request(userInfoHeader("actor-1"))),
                new ServletServerHttpResponse(new MockHttpServletResponse()),
                mock(WebSocketHandler.class),
                attributes))
        .isTrue();
    assertThat(attributes)
        .containsEntry(
            ZetaUserInfoInterceptor.USER_INFO_ATTRIBUTE,
            new UserInfo("actor-1", "1.2.276.0.76.4.50", null, null));
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"%%%invalid%%%", "e30="})
  void rejectsInvalidWebSocketIdentityBeforeUpgrade(final String header) throws Exception {
    final var response = new MockHttpServletResponse();
    final var serverResponse = new ServletServerHttpResponse(response);
    final var attributes = new HashMap<String, Object>();
    assertThat(
            interceptor.beforeHandshake(
                new ServletServerHttpRequest(request(header)),
                serverResponse,
                mock(WebSocketHandler.class),
                attributes))
        .isFalse();
    serverResponse.flush();

    assertThat(response.getStatus()).isEqualTo(401);
    assertThat(MediaType.parseMediaType(response.getContentType()))
        .isEqualTo(MediaType.APPLICATION_JSON);
    assertThat(
            new ObjectMapper().readTree(response.getContentAsString()).get("errorCode").asString())
        .isEqualTo("invalidUserInfo");
    assertThat(attributes).isEmpty();
  }

  private MockHttpServletRequest request(final String header) {
    final var request = new MockHttpServletRequest();
    if (header != null) {
      request.addHeader(ZetaUserInfoResolver.HEADER_NAME, header);
    }
    return request;
  }
}
