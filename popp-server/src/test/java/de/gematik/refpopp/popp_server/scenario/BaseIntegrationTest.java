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

package de.gematik.refpopp.popp_server.scenario;

import de.gematik.refpopp.popp_server.certificates.EhcOcspVerifier;
import de.gematik.refpopp.popp_server.certificates.EhcTslTestFixture;
import de.gematik.refpopp.popp_server.certificates.EhcTslTestFixture.Service;
import de.gematik.refpopp.popp_server.certificates.X509CertificateParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest
public abstract class BaseIntegrationTest {
  private static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer("postgres:18-alpine")
          .withDatabaseName("egk_hash_db")
          .withUsername("poppserver")
          .withPassword("verysafe");
  private static final Path TSL_DIRECTORY = createTslFixture();

  static {
    POSTGRES.start();
  }

  // The online OCSP check of the CH.AUT certificate is covered by EhcOcspVerifierTest; the
  // integration tests stay offline.
  @MockitoBean private EhcOcspVerifier ehcOcspVerifier;

  @DynamicPropertySource
  static void props(final DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", POSTGRES::getUsername);
    registry.add("spring.datasource.password", POSTGRES::getPassword);
    registry.add("certificates.ehc-tsl.location", () -> uri("tsl.xml"));
    registry.add("certificates.ehc-tsl.anchor", () -> uri("anchor.der"));
  }

  private static String uri(final String file) {
    return TSL_DIRECTORY.resolve(file).toUri().toString();
  }

  /**
   * A signed TSL that lists the eGK issuing CAs of the test cards, so the tests need no network.
   */
  private static Path createTslFixture() {
    try {
      final var parser = new X509CertificateParser();
      final var directory = Files.createTempDirectory("ehc-tsl");
      directory.toFile().deleteOnExit();
      new EhcTslTestFixture()
          .writeTo(
              directory,
              List.of(
                  Service.egkCa(
                      parser.parse(
                          new ClassPathResource("certificates/root/GEM.EGK-CA51_TEST-ONLY.der"))),
                  Service.egkCa(
                      parser.parse(
                          new ClassPathResource("certificates/root/GEM.EGK-CA57_TEST-ONLY.pem")))));
      directory.resolve("tsl.xml").toFile().deleteOnExit();
      directory.resolve("anchor.der").toFile().deleteOnExit();
      return directory;
    } catch (final Exception e) {
      throw new IllegalStateException("The eGK TSL test fixture cannot be created", e);
    }
  }
}
