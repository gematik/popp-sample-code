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

import de.gematik.pki.gemlibpki.commons.exception.GemPkiException;
import de.gematik.pki.gemlibpki.commons.exception.GemPkiRuntimeException;
import de.gematik.pki.gemlibpki.commons.validators.CertificateProfileByCertificateTypeOidValidator;
import de.gematik.pki.gemlibpki.commons.validators.CriticalExtensionsValidator;
import de.gematik.pki.gemlibpki.commons.validators.KeyUsageValidator;
import de.gematik.poppcommons.api.enums.BdeErrorCode;
import de.gematik.poppcommons.api.exceptions.ScenarioException;
import java.security.GeneralSecurityException;
import java.security.Provider;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.util.Arrays;
import java.util.Date;
import lombok.extern.slf4j.Slf4j;
import org.bouncycastle.asn1.teletrust.TeleTrusTObjectIdentifiers;
import org.bouncycastle.asn1.x509.AuthorityKeyIdentifier;
import org.bouncycastle.asn1.x509.Certificate;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.SubjectKeyIdentifier;
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Validates the G2 E256 profile and certificate path against the eGK issuing CAs of the TSL and
 * checks the revocation status with OCSP.
 */
@Component
@Slf4j
public class EhcCertificateValidator {

  private static final String PRODUCT_TYPE = "PoPP-Service";
  private static final Provider CRYPTO_PROVIDER = new BouncyCastleProvider();
  private final EhcIssuingCaTslService issuingCaService;
  private final EhcOcspVerifier ocspVerifier;
  private final Clock clock;
  private final KeyUsageValidator keyUsageValidator = new KeyUsageValidator(PRODUCT_TYPE);
  private final CertificateProfileByCertificateTypeOidValidator certificateTypeValidator =
      new CertificateProfileByCertificateTypeOidValidator(PRODUCT_TYPE);
  private final CriticalExtensionsValidator criticalExtensionsValidator =
      new CriticalExtensionsValidator(PRODUCT_TYPE);

  @Autowired
  public EhcCertificateValidator(
      final EhcIssuingCaTslService issuingCaService, final EhcOcspVerifier ocspVerifier) {
    this(issuingCaService, ocspVerifier, Clock.systemUTC());
  }

  EhcCertificateValidator(
      final EhcIssuingCaTslService issuingCaService,
      final EhcOcspVerifier ocspVerifier,
      final Clock clock) {
    this.issuingCaService = issuingCaService;
    this.ocspVerifier = ocspVerifier;
    this.clock = clock;
  }

  public void validate(final X509Certificate certificate, final String sessionId) {
    try {
      final var reference = Date.from(clock.instant());
      certificate.checkValidity(reference);
      validateProfile(certificate);
      final var issuer = validateIssuer(certificate, reference);
      ocspVerifier.verify(certificate, issuer, sessionId);
    } catch (final GeneralSecurityException
        | GemPkiException
        | GemPkiRuntimeException
        | IllegalArgumentException e) {
      log.warn(
          "| {} CH.AUT certificate validation failed (issuer={}): {}",
          sessionId,
          certificate.getIssuerX500Principal(),
          e.getMessage());
      log.debug("| {} CH.AUT validation failure details", sessionId, e);
      throw new ScenarioException(sessionId, "InvalidX509", BdeErrorCode.INVALID_X509, e);
    }
  }

  private X509Certificate validateIssuer(final X509Certificate certificate, final Date reference)
      throws GeneralSecurityException {
    final var authority =
        AuthorityKeyIdentifier.fromExtensions(
            new JcaX509CertificateHolder(certificate).getExtensions());
    if (authority == null || authority.getKeyIdentifierOctets() == null) {
      throw new CertificateException("CH.AUT authority key identifier is missing");
    }

    GeneralSecurityException failure = null;
    for (final var issuer : issuingCaService.getEhcIssuingCas()) {
      if (!certificate.getIssuerX500Principal().equals(issuer.getSubjectX500Principal())) {
        continue;
      }
      try {
        issuer.checkValidity(reference);
        final var usage = issuer.getKeyUsage();
        if (issuer.getBasicConstraints() < 0 || usage == null || usage.length <= 5 || !usage[5]) {
          throw new CertificateException("TSL eGK issuing CA is not a CA");
        }
        final var subject =
            SubjectKeyIdentifier.fromExtensions(
                new JcaX509CertificateHolder(issuer).getExtensions());
        if (subject == null
            || !Arrays.equals(authority.getKeyIdentifierOctets(), subject.getKeyIdentifier())) {
          throw new CertificateException("CH.AUT authority key identifier does not match issuer");
        }
        certificate.verify(issuer.getPublicKey(), CRYPTO_PROVIDER);
        return issuer;
      } catch (final GeneralSecurityException e) {
        failure = e;
      }
    }
    throw new CertificateException(
        "CH.AUT has no valid TSL-listed issuing CA"
            + (failure == null ? "" : ": " + failure.getMessage()),
        failure);
  }

  private void validateProfile(final X509Certificate certificate)
      throws CertificateException, GemPkiException {
    if (certificate.getBasicConstraints() >= 0) {
      throw new CertificateException("CH.AUT must be an end-entity certificate");
    }

    final var algorithm =
        Certificate.getInstance(certificate.getEncoded()).getSubjectPublicKeyInfo().getAlgorithm();
    if (!X9ObjectIdentifiers.id_ecPublicKey.equals(algorithm.getAlgorithm())
        || !TeleTrusTObjectIdentifiers.brainpoolP256r1.equals(algorithm.getParameters())) {
      throw new CertificateException("CH.AUT E256 requires a brainpoolP256r1 public key");
    }

    keyUsageValidator.validateCertificate(certificate, CERT_PROFILE_C_CH_AUT_ECC);
    if (certificate.getExtensionValue(Extension.certificatePolicies.getId()) == null) {
      throw new CertificateException("CH.AUT certificate policies are missing");
    }
    certificateTypeValidator.validateCertificate(certificate, CERT_PROFILE_C_CH_AUT_ECC);

    // gemLibPki 6.1.0 skips all EKU checks when failOnMissingEku is false.
    final var extendedKeyUsage = certificate.getExtendedKeyUsage();
    if (extendedKeyUsage != null
        && CERT_PROFILE_C_CH_AUT_ECC.getExtKeyUsages().stream()
            .anyMatch(usage -> !extendedKeyUsage.contains(usage.getOid()))) {
      throw new CertificateException("CH.AUT extended key usage does not permit clientAuth");
    }

    if (certificate.getCriticalExtensionOIDs() == null) {
      throw new CertificateException("CH.AUT critical extensions are missing");
    }
    criticalExtensionsValidator.validateCertificate(certificate, CERT_PROFILE_C_CH_AUT_ECC);
  }
}
