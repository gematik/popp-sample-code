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

import static de.gematik.pki.gemlibpki.commons.certificate.CertificateProfile.CERT_PROFILE_C_CH_AUT_ECC;
import static de.gematik.pki.gemlibpki.commons.certificate.CertificateProfile.CERT_PROFILE_C_TSL_SIG;

import de.gematik.pki.gemlibpki.commons.tsl.TslConstants;
import de.gematik.pki.gemlibpki.commons.tsl.TslConverter;
import de.gematik.pki.gemlibpki.commons.tsl.TslSignerNonQes;
import de.gematik.pki.gemlibpki.commons.tsl.TspService;
import de.gematik.pki.gemlibpki.commons.utils.P12Container;
import eu.europa.esig.trustedlist.jaxb.tsl.DigitalIdentityListType;
import eu.europa.esig.trustedlist.jaxb.tsl.DigitalIdentityType;
import eu.europa.esig.trustedlist.jaxb.tsl.ExtensionType;
import eu.europa.esig.trustedlist.jaxb.tsl.ExtensionsListType;
import eu.europa.esig.trustedlist.jaxb.tsl.InternationalNamesType;
import eu.europa.esig.trustedlist.jaxb.tsl.MultiLangNormStringType;
import eu.europa.esig.trustedlist.jaxb.tsl.TSPServiceInformationType;
import eu.europa.esig.trustedlist.jaxb.tsl.TSPServiceType;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import javax.xml.datatype.DatatypeFactory;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.OperatorCreationException;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

/** Creates dynamically signed synthetic TSLs for the eGK issuing CA tests. */
public final class EhcTslTestFixture {

  private static final BouncyCastleProvider BC = new BouncyCastleProvider();
  private static final String ADDITIONAL_TYPES = "http://uri.etsi.org/02231/v2/additionaltypes#";

  private final P12Container root;
  private final P12Container signer;

  public EhcTslTestFixture()
      throws GeneralSecurityException, OperatorCreationException, IOException {
    final var now = Instant.now();
    root = certificate("CN=Synthetic TSL root", null, true, KeyUsage.keyCertSign, null, now);
    signer =
        certificate(
            "CN=Synthetic TSL signer",
            root,
            false,
            KeyUsage.nonRepudiation,
            CERT_PROFILE_C_TSL_SIG.getExtKeyUsages().getFirst().getOid(),
            now);
  }

  /** An entry of the synthetic TSL. */
  public record Service(
      X509Certificate certificate, String type, String status, Instant start, boolean egkAutOid) {

    /** A regular eGK issuing CA: PKC type, in accordance, started in the past, with the eGK OID. */
    public static Service egkCa(final X509Certificate certificate) {
      return new Service(
          certificate,
          TslConstants.STI_PKC,
          TslConstants.SVCSTATUS_INACCORD,
          Instant.now().minusSeconds(86400),
          true);
    }

    /** An OCSP signer: OCSP service type, in accordance and started in the past. */
    public static Service ocspSigner(final X509Certificate certificate) {
      return new Service(
          certificate,
          TslConstants.STI_OCSP,
          TslConstants.SVCSTATUS_INACCORD,
          Instant.now().minusSeconds(86400),
          false);
    }

    public Service withType(final String newType) {
      return new Service(certificate, newType, status, start, egkAutOid);
    }

    public Service withStatus(final String newStatus) {
      return new Service(certificate, type, newStatus, start, egkAutOid);
    }

    public Service withStart(final Instant newStart) {
      return new Service(certificate, type, status, newStart, egkAutOid);
    }

    public Service withoutEgkAutOid() {
      return new Service(certificate, type, status, start, false);
    }
  }

  public X509Certificate anchor() {
    return root.getCertificate();
  }

  /** The gemLibPki view of a TSL entry, as provided by the TSL service. */
  public static TspService toTspService(final Service service) {
    return new TspService(tspService(service));
  }

  /** Signed with the signer of this fixture, listing the given services. */
  public byte[] signedTsl(
      final long sequence, final Instant nextUpdate, final List<Service> services) {
    return signedTsl(sequence, nextUpdate, services, signer);
  }

  /** Signed with an unrelated signer that is not issued by the anchor of this fixture. */
  public byte[] signedByUnrelatedSigner(
      final long sequence, final Instant nextUpdate, final List<Service> services)
      throws Exception {
    final var otherRoot =
        certificate("CN=Other root", null, true, KeyUsage.keyCertSign, null, Instant.now());
    final var otherSigner =
        certificate(
            "CN=Other signer",
            otherRoot,
            false,
            KeyUsage.nonRepudiation,
            CERT_PROFILE_C_TSL_SIG.getExtKeyUsages().getFirst().getOid(),
            Instant.now());
    return signedTsl(sequence, nextUpdate, services, otherSigner);
  }

  /** Writes {@code anchor.der} and {@code tsl.xml} into the directory. */
  public void writeTo(final Path directory, final List<Service> services) throws Exception {
    Files.write(directory.resolve("anchor.der"), anchor().getEncoded());
    Files.write(
        directory.resolve("tsl.xml"),
        signedTsl(1, Instant.now().plusSeconds(10 * 86400L), services));
  }

  private byte[] signedTsl(
      final long sequence,
      final Instant nextUpdate,
      final List<Service> services,
      final P12Container activeSigner) {
    final var model = TslConverter.bytesToTslUnsigned(TEMPLATE.getBytes(StandardCharsets.UTF_8));
    model.setId("ID-synthetic-" + sequence);
    model.getSchemeInformation().setTSLSequenceNumber(BigInteger.valueOf(sequence));
    model
        .getSchemeInformation()
        .setListIssueDateTime(
            DatatypeFactory.newDefaultInstance()
                .newXMLGregorianCalendar(Instant.now().minusSeconds(86400).toString()));
    model
        .getSchemeInformation()
        .getNextUpdate()
        .setDateTime(
            DatatypeFactory.newDefaultInstance().newXMLGregorianCalendar(nextUpdate.toString()));
    final var tspServices =
        model
            .getTrustServiceProviderList()
            .getTrustServiceProvider()
            .getFirst()
            .getTSPServices()
            .getTSPService();
    tspServices.add(
        tspService(
            new Service(
                root.getCertificate(),
                TslConstants.STI_PKC,
                TslConstants.SVCSTATUS_INACCORD,
                Instant.now().minusSeconds(86400),
                false)));
    services.stream().map(EhcTslTestFixture::tspService).forEach(tspServices::add);
    final var document = TslConverter.tslToDocUnsigned(model);
    TslSignerNonQes.builder().tslToSign(document).tslSignerP12(activeSigner).build().sign();
    return TslConverter.docToBytes(document);
  }

  private static TSPServiceType tspService(final Service entry) {
    try {
      final var identity = new DigitalIdentityType();
      identity.setX509Certificate(entry.certificate().getEncoded());
      final var identities = new DigitalIdentityListType();
      identities.getDigitalId().add(identity);
      final var name = new MultiLangNormStringType();
      name.setLang("en");
      name.setValue(entry.certificate().getSubjectX500Principal().getName());
      final var names = new InternationalNamesType();
      names.getName().add(name);
      final var information = new TSPServiceInformationType();
      information.setServiceTypeIdentifier(entry.type());
      information.setServiceName(names);
      information.setServiceDigitalIdentity(identities);
      information.setServiceStatus(entry.status());
      information.setStatusStartingTime(
          DatatypeFactory.newDefaultInstance().newXMLGregorianCalendar(entry.start().toString()));
      if (entry.egkAutOid()) {
        final var extensions = new ExtensionsListType();
        final var extension = new ExtensionType();
        extension.setCritical(false);
        final var element =
            TslConverter.bytesToDoc("<root/>".getBytes(StandardCharsets.UTF_8))
                .createElementNS(ADDITIONAL_TYPES, "ExtensionOID");
        element.setTextContent(CERT_PROFILE_C_CH_AUT_ECC.getCertificateType().getOid());
        extension.getContent().add(element);
        extensions.getExtension().add(extension);
        information.setServiceInformationExtensions(extensions);
      }
      final var service = new TSPServiceType();
      service.setServiceInformation(information);
      return service;
    } catch (final GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static P12Container certificate(
      final String subject,
      final P12Container issuer,
      final boolean ca,
      final int usage,
      final String eku,
      final Instant now)
      throws GeneralSecurityException, OperatorCreationException, IOException {
    final var generator = KeyPairGenerator.getInstance("EC", BC);
    generator.initialize(new ECGenParameterSpec("brainpoolP256r1"));
    final var keys = generator.generateKeyPair();
    final var builder =
        new JcaX509v3CertificateBuilder(
            issuer == null
                ? new X500Name(subject)
                : X500Name.getInstance(
                    issuer.getCertificate().getSubjectX500Principal().getEncoded()),
            BigInteger.valueOf(System.nanoTime()),
            Date.from(now.minusSeconds(86400)),
            Date.from(now.plusSeconds(ca ? 315360000 : 31536000)),
            new X500Name(subject),
            keys.getPublic());
    builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(ca));
    builder.addExtension(Extension.keyUsage, true, new KeyUsage(usage));
    final var utils = new JcaX509ExtensionUtils();
    builder.addExtension(
        Extension.subjectKeyIdentifier, false, utils.createSubjectKeyIdentifier(keys.getPublic()));
    builder.addExtension(
        Extension.authorityKeyIdentifier,
        false,
        issuer == null
            ? utils.createAuthorityKeyIdentifier(keys.getPublic())
            : utils.createAuthorityKeyIdentifier(issuer.getCertificate()));
    if (eku != null) {
      builder.addExtension(
          Extension.extendedKeyUsage,
          false,
          new ExtendedKeyUsage(KeyPurposeId.getInstance(new ASN1ObjectIdentifier(eku))));
    }
    final var certificate =
        new JcaX509CertificateConverter()
            .setProvider(BC)
            .getCertificate(
                builder.build(
                    new JcaContentSignerBuilder("SHA256withECDSA")
                        .setProvider(BC)
                        .build(issuer == null ? keys.getPrivate() : issuer.getPrivateKey())));
    return new P12Container(certificate, keys.getPrivate());
  }

  private static final String TEMPLATE =
      """
      <TrustServiceStatusList xmlns="http://uri.etsi.org/02231/v2#" Id="synthetic" TSLTag="http://uri.etsi.org/02231/TSLTag">
        <SchemeInformation>
          <TSLVersionIdentifier>3</TSLVersionIdentifier><TSLSequenceNumber>1</TSLSequenceNumber>
          <TSLType>http://uri.etsi.org/TrstSvc/TSLtype/generic</TSLType>
          <SchemeOperatorName><Name xml:lang="en">Synthetic test operator</Name></SchemeOperatorName>
          <SchemeOperatorAddress>
            <PostalAddresses><PostalAddress xml:lang="en"><StreetAddress>Test 1</StreetAddress><Locality>Test</Locality><PostalCode>00000</PostalCode><CountryName>DE</CountryName></PostalAddress></PostalAddresses>
            <ElectronicAddress><URI>mailto:test@example.invalid</URI></ElectronicAddress>
          </SchemeOperatorAddress>
          <SchemeName><Name xml:lang="en">Synthetic test TSL</Name></SchemeName>
          <SchemeInformationURI><URI xml:lang="en">https://example.invalid/</URI></SchemeInformationURI>
          <StatusDeterminationApproach>http://uri.etsi.org/TrstSvc/TSLType/StatusDetn/passive</StatusDeterminationApproach>
          <PolicyOrLegalNotice><TSLLegalNotice xml:lang="en">Synthetic test data only</TSLLegalNotice></PolicyOrLegalNotice>
          <HistoricalInformationPeriod>3650</HistoricalInformationPeriod>
          <ListIssueDateTime>2026-01-01T00:00:00Z</ListIssueDateTime><NextUpdate><dateTime>2030-01-01T00:00:00Z</dateTime></NextUpdate>
        </SchemeInformation>
        <TrustServiceProviderList><TrustServiceProvider>
          <TSPInformation>
            <TSPName><Name xml:lang="en">Synthetic test provider</Name></TSPName>
            <TSPAddress><PostalAddresses><PostalAddress xml:lang="en"><StreetAddress>Test 1</StreetAddress><Locality>Test</Locality><PostalCode>00000</PostalCode><CountryName>DE</CountryName></PostalAddress></PostalAddresses><ElectronicAddress><URI>mailto:test@example.invalid</URI></ElectronicAddress></TSPAddress>
            <TSPInformationURI><URI xml:lang="en">https://example.invalid/</URI></TSPInformationURI>
          </TSPInformation><TSPServices/>
        </TrustServiceProvider></TrustServiceProviderList>
      </TrustServiceStatusList>
      """;
}
