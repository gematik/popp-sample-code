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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import de.gematik.refpopp.popp_server.hashdb.ASN1StreamParserFactory;
import de.gematik.refpopp.popp_server.hashdb.BatchFlusherFactory;
import de.gematik.refpopp.popp_server.hashdb.CMSSignedDataParserFactory;
import de.gematik.refpopp.popp_server.hashdb.CmsSignatureVerifier;
import de.gematik.refpopp.popp_server.hashdb.EgkEntryProcessor;
import de.gematik.refpopp.popp_server.hashdb.EgkHashImportService;
import de.gematik.refpopp.popp_server.hashdb.EgkTransferEntryParser;
import de.gematik.refpopp.popp_server.hashdb.ImportReportProcessor;
import de.gematik.refpopp.popp_server.hashdb.SignerInfoVerifierBuilder;
import de.gematik.refpopp.popp_server.hashdb.TrustedCertificateFinder;
import de.gematik.refpopp.popp_server.hashdb.file.temp.EgkImportTempFileService;
import de.gematik.refpopp.popp_server.model.EgkEntry;
import de.gematik.refpopp.popp_server.model.EgkEntryState;
import de.gematik.refpopp.popp_server.repository.CertHashRepository;
import de.gematik.refpopp.popp_server.repository.ImportReportRepository;
import java.math.BigInteger;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.bouncycastle.asn1.ASN1Encodable;
import org.bouncycastle.asn1.ASN1Integer;
import org.bouncycastle.asn1.ASN1UTCTime;
import org.bouncycastle.asn1.DERBitString;
import org.bouncycastle.asn1.DEROctetString;
import org.bouncycastle.asn1.DERSequence;
import org.bouncycastle.asn1.DERSet;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.CMSSignedDataGenerator;
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CertHashImportEndpointTest {

  private static final byte[] CVC_HASH = HexFormat.of().parseHex("11".repeat(32));
  private static final byte[] AUT_HASH = HexFormat.of().parseHex("22".repeat(32));
  private static final String SESSION_ID = "cms-import-test";

  @TempDir private Path importDirectory;

  private CertHashRepository certHashRepository;
  private ImportReportRepository importReportRepository;
  private KeyPair trustedKeyPair;
  private X509Certificate trustedCertificate;
  private MockMvc mockMvc;

  @BeforeEach
  void setUp() throws Exception {
    certHashRepository = mock(CertHashRepository.class);
    importReportRepository = mock(ImportReportRepository.class);
    final var trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
    trustStore.load(null, null);
    trustedKeyPair = generateKeyPair();
    trustedCertificate = certificate(trustedKeyPair, "CN=Trusted CMS test signer");
    trustStore.setCertificateEntry("trusted", trustedCertificate);
    final var parserFactory = new CMSSignedDataParserFactory();
    final var verifier =
        new CmsSignatureVerifier(
            trustStore,
            parserFactory,
            new TrustedCertificateFinder(),
            new SignerInfoVerifierBuilder());
    verifier.registerProvider();
    final var service =
        new EgkHashImportService(
            verifier,
            certHashRepository,
            new EgkTransferEntryParser(parserFactory, new ASN1StreamParserFactory()),
            new EgkEntryProcessor(certHashRepository),
            new BatchFlusherFactory(),
            new ImportReportProcessor(importReportRepository));
    mockMvc =
        MockMvcBuilders.standaloneSetup(
                new CertHashImportController(
                    service, new EgkImportTempFileService(), importDirectory.toString()))
            .build();
  }

  @ParameterizedTest
  @EnumSource(RejectedSignature.class)
  void rejectsUnverifiedCmsBeforeDatabaseAccess(final RejectedSignature rejection)
      throws Exception {
    final var content = importContent();
    final byte[] cms =
        switch (rejection) {
          case UNSIGNED ->
              new CMSSignedDataGenerator()
                  .generate(new CMSProcessableByteArray(content), true)
                  .getEncoded();
          case UNTRUSTED -> {
            final var untrustedKeyPair = generateKeyPair();
            yield signedCms(
                content,
                untrustedKeyPair,
                certificate(untrustedKeyPair, "CN=Untrusted CMS test signer"));
          }
          case INVALID_SIGNATURE -> signedCms(content, generateKeyPair(), trustedCertificate);
        };

    mockMvc
        .perform(multipart("/cert-hash/import").file(upload(cms)).param("sessionId", SESSION_ID))
        .andExpect(status().isBadRequest())
        .andExpect(content().string("CMS signature is missing, invalid or not trusted"));

    verifyNoInteractions(certHashRepository, importReportRepository);
    assertThat(importDirectory).isEmptyDirectory();
  }

  @Test
  void verificationExceptionReturnsErrorWithoutDatabaseAccess() throws Exception {
    mockMvc
        .perform(
            multipart("/cert-hash/import")
                .file(upload(new byte[] {1, 2, 3}))
                .param("sessionId", SESSION_ID))
        .andExpect(status().isInternalServerError())
        .andExpect(content().string("Cert hash import failed"));

    verifyNoInteractions(certHashRepository, importReportRepository);
    assertThat(importDirectory).isEmptyDirectory();
  }

  @Test
  void importsTrustedSignedContentAndCleansUp() throws Exception {
    final var persistedEntries = new ConcurrentLinkedQueue<EgkEntry>();
    when(importReportRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    when(certHashRepository.saveAll(any()))
        .thenAnswer(
            invocation -> {
              final Iterable<EgkEntry> entries = invocation.getArgument(0);
              entries.forEach(persistedEntries::add);
              return List.copyOf(persistedEntries);
            });

    mockMvc
        .perform(
            multipart("/cert-hash/import")
                .file(upload(signedCms(importContent(), trustedKeyPair, trustedCertificate)))
                .param("sessionId", SESSION_ID))
        .andExpect(status().isOk())
        .andExpect(content().string("Request to import cert hash file was successful"));

    verify(certHashRepository).saveAll(any());
    assertThat(persistedEntries)
        .singleElement()
        .satisfies(
            entry -> {
              assertThat(entry.getCvcHash()).containsExactly(CVC_HASH);
              assertThat(entry.getAutHash()).containsExactly(AUT_HASH);
              assertThat(entry.getState()).isEqualTo(EgkEntryState.IMPORTED);
            });
    assertThat(importDirectory).isEmptyDirectory();
  }

  private static MockMultipartFile upload(final byte[] cms) {
    return new MockMultipartFile(
        "file", "hashes.cms", MediaType.APPLICATION_OCTET_STREAM_VALUE, cms);
  }

  private static KeyPair generateKeyPair() throws Exception {
    final var generator = KeyPairGenerator.getInstance("EC");
    generator.initialize(new ECGenParameterSpec("secp256r1"));
    return generator.generateKeyPair();
  }

  private static X509Certificate certificate(final KeyPair keyPair, final String subject)
      throws Exception {
    final var name = new X500Name(subject);
    final var now = Instant.now();
    final var holder =
        new JcaX509v3CertificateBuilder(
                name,
                BigInteger.ONE,
                Date.from(now.minusSeconds(60)),
                Date.from(now.plusSeconds(3600)),
                name,
                keyPair.getPublic())
            .build(new JcaContentSignerBuilder("SHA256withECDSA").build(keyPair.getPrivate()));
    return new JcaX509CertificateConverter().getCertificate(holder);
  }

  private static byte[] signedCms(
      final byte[] content, final KeyPair signingKeyPair, final X509Certificate certificate)
      throws Exception {
    final var generator = new CMSSignedDataGenerator();
    generator.addSignerInfoGenerator(
        new JcaSignerInfoGeneratorBuilder(new JcaDigestCalculatorProviderBuilder().build())
            .build(
                new JcaContentSignerBuilder("SHA256withECDSA").build(signingKeyPair.getPrivate()),
                certificate));
    return generator.generate(new CMSProcessableByteArray(content), true).getEncoded();
  }

  private static byte[] importContent() throws Exception {
    final var entry =
        new DERSet(
            new ASN1Encodable[] {
              new ASN1UTCTime(Date.from(Instant.parse("2040-01-01T00:00:00Z"))),
              new DEROctetString(CVC_HASH),
              new DERBitString(AUT_HASH)
            });
    return new DERSequence(new ASN1Encodable[] {new ASN1Integer(1), new DERSequence(entry)})
        .getEncoded();
  }

  private enum RejectedSignature {
    UNSIGNED,
    UNTRUSTED,
    INVALID_SIGNATURE
  }
}
