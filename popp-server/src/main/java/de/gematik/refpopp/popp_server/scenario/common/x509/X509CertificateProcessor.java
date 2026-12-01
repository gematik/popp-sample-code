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

package de.gematik.refpopp.popp_server.scenario.common.x509;

import de.gematik.refpopp.popp_server.certificates.EhcCertificateValidator;
import de.gematik.refpopp.popp_server.certificates.X509CertificateParser;
import org.springframework.stereotype.Component;

/** Parses and validates CH.AUT certificates before extracting scenario-relevant fields. */
@Component
public class X509CertificateProcessor {

  private final X509CertificateParser x509CertificateParser;
  private final EhcCertificateValidator ehcCertificateValidator;
  private final X509DataExtractor x509DataExtractor;

  /**
   * Creates a processor using the supplied certificate parser, validator, and data extractor.
   *
   * @param x509CertificateParser the parser for encoded X.509 certificates
   * @param ehcCertificateValidator validates CH.AUT trust, validity, and profile
   * @param x509DataExtractor the extractor for parsed certificate data
   */
  public X509CertificateProcessor(
      final X509CertificateParser x509CertificateParser,
      final EhcCertificateValidator ehcCertificateValidator,
      final X509DataExtractor x509DataExtractor) {
    this.x509CertificateParser = x509CertificateParser;
    this.ehcCertificateValidator = ehcCertificateValidator;
    this.x509DataExtractor = x509DataExtractor;
  }

  /**
   * Parses and validates encoded certificate data before extracting its scenario-relevant fields.
   *
   * @param sessionId the identifier of the current session
   * @param certificateData the encoded X.509 certificate
   * @return the extracted certificate data
   */
  public X509Data extractCertificateData(final String sessionId, final byte[] certificateData) {
    final var certificate = x509CertificateParser.parse(certificateData, sessionId);
    ehcCertificateValidator.validate(certificate, sessionId);
    return x509DataExtractor.extractFromCertificate(certificate, sessionId);
  }
}
