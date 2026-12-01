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

import de.gematik.refpopp.popp_server.model.PoppTokenGenerationStatus;
import de.gematik.refpopp.popp_server.security.ZetaClientDataResolver;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers mobile check-in response schemas and the internal Guard client-data header.
 *
 * <p>Defines {@code StateSchema} with the status values and {@code ErrorType} with the error
 * response fields from the API contract so that the generated OpenAPI document and Swagger UI can
 * resolve the schema references. This configuration does not perform runtime validation or change
 * the stored check-in status.
 */
@Configuration
public class MobileCheckInOpenApiConfiguration {

  /**
   * Creates a customizer that adds the string schema for {@code pending}, {@code success} and
   * {@code canceled}, along with the error response schema, to the OpenAPI components.
   *
   * @return the customizer registering {@code StateSchema} and {@code ErrorType}
   */
  @Bean
  public OpenApiCustomizer mobileCheckInSchemas() {
    return openApi -> {
      if (openApi.getComponents() == null) {
        openApi.setComponents(new Components());
      }
      final Schema<String> stateSchema = new StringSchema();
      stateSchema.setDescription("The status of PoPP-Token generation");
      stateSchema.setEnum(
          List.of(
              PoppTokenGenerationStatus.PENDING.getValue(),
              PoppTokenGenerationStatus.SUCCESS.getValue(),
              PoppTokenGenerationStatus.CANCELED.getValue()));
      openApi.getComponents().addSchemas("StateSchema", stateSchema);
      openApi.getComponents().addSchemas("ErrorType", errorTypeSchema());
      if (openApi.getPaths() != null) {
        final var checkIn = openApi.getPaths().get("/popp/patient/api/v1/mobile/checkin");
        if (checkIn != null && checkIn.getPost() != null) {
          addClientDataHeader(checkIn.getPost());
        }
        final var status =
            openApi.getPaths().get("/popp/patient/api/v1/mobile/checkin/poppStatusRecordId");
        if (status != null && status.getGet() != null) {
          addClientDataHeader(status.getGet());
        }
      }
    };
  }

  private void addClientDataHeader(final Operation operation) {
    final var parameter =
        new Parameter()
            .name(ZetaClientDataResolver.HEADER_NAME)
            .in("header")
            .required(true)
            .description(
                "Base64URL-encoded UTF-8 client data injected by the trusted ZETA Guard."
                    + " Mobile clients must not set this header. The synthetic example is only"
                    + " for isolated local backend tests, not authentication.")
            .schema(new StringSchema())
            .example(
                Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(
                        ("{\"client_id\":\"client-instance-1\",\"product_id\":\"popp-module\","
                                + "\"product_version\":\"2.1\"}")
                            .getBytes(StandardCharsets.UTF_8)));
    parameter.addExtension("x-injected-by", "ZETA Guard");
    parameter.addExtension("x-client-visible", false);
    operation.addParametersItem(parameter);
  }

  private Schema<Object> errorTypeSchema() {
    final Schema<Object> schema = new Schema<>();
    schema.setType("object");
    schema.setDescription("error object with additional information about the occurred error");
    final var code = new StringSchema();
    code.setDescription("Error condition specifier");
    final var detail = new StringSchema();
    detail.setDescription("additional details regarding the error condition (if applicable)");
    schema.addProperty("errorCode", code);
    schema.addProperty("errorDetail", detail);
    schema.setRequired(List.of("errorCode"));
    return schema;
  }
}
