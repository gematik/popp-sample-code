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

package de.gematik.refpopp.popp_server.configuration;

import de.gematik.refpopp.popp_server.security.ZetaClientDataInterceptor;
import de.gematik.refpopp.popp_server.security.ZetaClientDataResolver;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
@Import({ZetaClientDataResolver.class, ZetaClientDataInterceptor.class})
public class ZetaClientDataConfiguration implements WebMvcConfigurer {

  private final ZetaClientDataInterceptor interceptor;

  public ZetaClientDataConfiguration(final ZetaClientDataInterceptor interceptor) {
    this.interceptor = interceptor;
  }

  @Override
  public void addInterceptors(final InterceptorRegistry registry) {
    registry
        .addInterceptor(interceptor)
        .addPathPatterns(
            "/popp/patient/api/v1/mobile/checkin",
            "/popp/patient/api/v1/mobile/checkin/poppStatusRecordId");
  }
}
