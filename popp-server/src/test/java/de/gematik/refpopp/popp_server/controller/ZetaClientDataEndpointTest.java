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

package de.gematik.refpopp.popp_server.controller;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import de.gematik.refpopp.popp_server.configuration.ZetaClientDataConfiguration;
import de.gematik.refpopp.popp_server.security.ZetaClientDataInterceptor;
import de.gematik.refpopp.popp_server.security.ZetaClientDataResolver;
import de.gematik.refpopp.popp_server.tokengeneration.MobileCheckInRequestValidator;
import de.gematik.refpopp.popp_server.tokengeneration.PoppTokenGenerationRecordService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest({MobileCheckInController.class, MobileCheckInStatusController.class})
@Import({MobileCheckInRequestValidator.class, ZetaClientDataConfiguration.class})
class ZetaClientDataEndpointTest {

  @Autowired private MockMvc mockMvc;
  @MockitoBean private PoppTokenGenerationRecordService recordService;

  @ParameterizedTest(name = "{0}")
  @MethodSource(
      "de.gematik.refpopp.popp_server.security.ZetaClientDataTestData#invalidClientDataHeaders")
  void rejectsInvalidClientContextOnBothEndpointsBeforeBusinessProcessing(
      final String description, final List<String> headers) throws Exception {
    final var checkIn =
        post("/popp/patient/api/v1/mobile/checkin")
            .contentType(MediaType.APPLICATION_JSON)
            .header("x-useragent", "CLIENT-1/2.1")
            .header("x-kvnr", "L123456789")
            .header("x-iknr", "123456789")
            .content("{\"telematikId\":\"actor\"}");
    final var status =
        get("/popp/patient/api/v1/mobile/checkin/poppStatusRecordId")
            .param("statusrequest", UUID.randomUUID().toString());
    for (final var request : List.of(checkIn, status)) {
      headers.forEach(value -> request.header(ZetaClientDataResolver.HEADER_NAME, value));
      mockMvc
          .perform(request)
          .andExpect(status().isBadRequest())
          .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
          .andExpect(
              content()
                  .json(
                      """
                      {"errorCode":"malformedRequest","errorDetail":"Invalid ZETA-Client-Data header"}
                      """))
          .andExpect(
              request().attribute(ZetaClientDataInterceptor.CLIENT_DATA_ATTRIBUTE, nullValue()));
    }
    verifyNoInteractions(recordService);
  }
}
