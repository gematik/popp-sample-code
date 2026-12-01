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
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.ObjectMapper;

class ZetaClientDataInterceptorTest {

  private final ZetaClientDataInterceptor interceptor =
      new ZetaClientDataInterceptor(new ZetaClientDataResolver(new ObjectMapper()));

  @Test
  void providesIndependentRequestScopedClientContexts() {
    final var first = request("first-client");
    final var second = request("second-client");

    assertThat(interceptor.preHandle(first, new MockHttpServletResponse(), new Object())).isTrue();
    assertThat(interceptor.preHandle(second, new MockHttpServletResponse(), new Object())).isTrue();
    assertThat(first.getAttribute(ZetaClientDataInterceptor.CLIENT_DATA_ATTRIBUTE))
        .isEqualTo(new ZetaClientData("first-client", "popp-module", "2.1", null));
    assertThat(second.getAttribute(ZetaClientDataInterceptor.CLIENT_DATA_ATTRIBUTE))
        .isEqualTo(new ZetaClientData("second-client", "popp-module", "2.1", null));
  }

  @Test
  void rejectsMissingClientDataWithoutCreatingADefaultContext() {
    final var request = new MockHttpServletRequest();
    request.addHeader("x-useragent", "CLIENT-1/2.1");

    assertThatExceptionOfType(InvalidZetaClientDataException.class)
        .isThrownBy(
            () -> interceptor.preHandle(request, new MockHttpServletResponse(), new Object()));
    assertThat(request.getAttribute(ZetaClientDataInterceptor.CLIENT_DATA_ATTRIBUTE)).isNull();
  }

  private MockHttpServletRequest request(final String clientId) {
    final var request = new MockHttpServletRequest();
    request.addHeader(ZetaClientDataResolver.HEADER_NAME, clientDataHeader(clientId));
    return request;
  }
}
