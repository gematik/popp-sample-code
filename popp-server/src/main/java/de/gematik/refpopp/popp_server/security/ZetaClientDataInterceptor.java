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

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.NonNull;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class ZetaClientDataInterceptor implements HandlerInterceptor {

  public static final String CLIENT_DATA_ATTRIBUTE =
      "de.gematik.refpopp.popp_server.security.ZetaClientDataInterceptor.clientData";

  private final ZetaClientDataResolver resolver;

  public ZetaClientDataInterceptor(final ZetaClientDataResolver resolver) {
    this.resolver = resolver;
  }

  @Override
  public boolean preHandle(
      final @NonNull HttpServletRequest request,
      final @NonNull HttpServletResponse response,
      final @NonNull Object handler) {
    final var clientData = resolver.resolve(new ServletServerHttpRequest(request).getHeaders());
    request.setAttribute(CLIENT_DATA_ATTRIBUTE, clientData);
    return true;
  }
}
