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

import de.gematik.refpopp.popp_server.controller.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import tools.jackson.databind.ObjectMapper;

/** Makes a validated, request-scoped identity available before REST or WebSocket processing. */
@Component
@Slf4j
public class ZetaUserInfoInterceptor implements HandlerInterceptor, HandshakeInterceptor {

  public static final String USER_INFO_ATTRIBUTE =
      "de.gematik.refpopp.popp_server.security.ZetaUserInfoInterceptor.userInfo";
  public static final String ERROR_CODE = "invalidUserInfo";

  private final ZetaUserInfoResolver resolver;
  private final ObjectMapper mapper;

  public ZetaUserInfoInterceptor(final ZetaUserInfoResolver resolver, final ObjectMapper mapper) {
    this.resolver = resolver;
    this.mapper = mapper;
  }

  @Override
  public boolean preHandle(
      final @NonNull HttpServletRequest request,
      final @NonNull HttpServletResponse response,
      final @NonNull Object handler) {
    final var userInfo = resolver.resolve(new ServletServerHttpRequest(request).getHeaders());
    request.setAttribute(USER_INFO_ATTRIBUTE, userInfo);
    return true;
  }

  @Override
  public boolean beforeHandshake(
      final ServerHttpRequest request,
      final @NonNull ServerHttpResponse response,
      final @NonNull WebSocketHandler handler,
      final Map<String, Object> attributes)
      throws IOException {
    try {
      attributes.put(USER_INFO_ATTRIBUTE, resolver.resolve(request.getHeaders()));
      return true;
    } catch (final InvalidZetaUserInfoException ex) {
      log.warn("Rejecting WebSocket handshake: {}", ex.getMessage());
      response.setStatusCode(HttpStatus.UNAUTHORIZED);
      response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
      mapper.writeValue(response.getBody(), ErrorResponse.of(ERROR_CODE, ex.getMessage()));
      return false;
    }
  }

  @Override
  public void afterHandshake(
      final @NonNull ServerHttpRequest request,
      final @NonNull ServerHttpResponse response,
      final @NonNull WebSocketHandler handler,
      final Exception exception) {}
}
