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

package de.gematik.refpopp.popp_server.certificates;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.gematik.poppcommons.api.exceptions.CertificateParserException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.bouncycastle.asn1.ASN1Encoding;
import org.bouncycastle.asn1.ASN1Primitive;
import org.bouncycastle.asn1.ASN1Sequence;
import org.bouncycastle.asn1.BERSequence;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;

class X509CertificateParserTest {

  private X509CertificateParser x509CertificateParser;

  @BeforeEach
  void setUp() {
    x509CertificateParser = new X509CertificateParser();
  }

  @Test
  void parseShouldReturnX509Certificate() {
    // given
    final var certificateResource = new ClassPathResource("root.der");

    // when
    final var x509Certificate = x509CertificateParser.parse(certificateResource);

    // then
    assertThat(x509Certificate).isNotNull();
  }

  @Test
  void parseShouldThrowCertificateParserException() {
    // given
    final var certificateResource = new ClassPathResource("nonExistentCertificate.crt");

    // when / then
    assertThrows(
        CertificateParserException.class, () -> x509CertificateParser.parse(certificateResource));
  }

  @Test
  void parseShouldSupportNonClasspathResources() throws IOException {
    final var resource =
        new ByteArrayResource(new ClassPathResource("root.der").getContentAsByteArray());

    assertThat(x509CertificateParser.parse(resource)).isNotNull();
  }

  @Test
  void parseShouldReturnX509CertificateFromByteArray() throws Exception {
    // given
    final var certificate = "root.der";
    final var resource = new ClassPathResource(certificate);
    final var contentAsByteArray = resource.getContentAsByteArray();

    // when
    final var x509Certificate = x509CertificateParser.parse(contentAsByteArray, "sessionId");

    // then
    assertThat(x509Certificate).isNotNull();
    assertThat(x509Certificate.getEncoded()).isEqualTo(contentAsByteArray);
  }

  @ParameterizedTest
  @ValueSource(strings = {"non-minimal-length", "indefinite"})
  void acceptsEquivalentOuterBerEncodingsWithoutModifyingInput(final String encoding)
      throws Exception {
    final var original = new ClassPathResource("root.der").getContentAsByteArray();
    final byte[] alias;
    if ("indefinite".equals(encoding)) {
      alias =
          new BERSequence(ASN1Sequence.getInstance(original).toArray())
              .getEncoded(ASN1Encoding.BER);
    } else {
      assertThat(original[1] & 0x80).isEqualTo(0x80);
      final var output = new ByteArrayOutputStream();
      output.write(original[0]);
      output.write(0x80 | ((original[1] & 0x7f) + 1));
      output.write(0);
      output.write(original, 2, original.length - 2);
      alias = output.toByteArray();
    }
    assertThat(ASN1Primitive.fromByteArray(alias).getEncoded(ASN1Encoding.DER)).isEqualTo(original);
    final var originalAlias = alias.clone();

    final var parsed = x509CertificateParser.parse(alias, "sessionId");

    assertThat(parsed.getEncoded()).isEqualTo(original);
    assertThat(alias).isEqualTo(originalAlias);
  }

  @Test
  void resourceParsingStillAcceptsPemCertificates() throws Exception {
    final var original = new ClassPathResource("root.der").getContentAsByteArray();
    final var pem =
        "-----BEGIN CERTIFICATE-----\n"
            + Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(original)
            + "\n-----END CERTIFICATE-----\n";
    final var resource = new ByteArrayResource(pem.getBytes(StandardCharsets.US_ASCII));
    assertThat(x509CertificateParser.parse(resource).getEncoded()).isEqualTo(original);
  }

  @Test
  void parseShouldThrowCertificateParserExceptionFromByteArray() {
    // given
    final var certificate = "nonExistentCertificate.crt";
    final var contentAsByteArray = certificate.getBytes();

    // when / then
    assertThrows(
        CertificateParserException.class,
        () -> x509CertificateParser.parse(contentAsByteArray, "sessionId"));
  }
}
