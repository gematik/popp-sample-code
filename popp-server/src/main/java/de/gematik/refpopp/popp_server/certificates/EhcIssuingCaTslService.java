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
import de.gematik.pki.gemlibpki.commons.tsl.TslConstants;
import de.gematik.pki.gemlibpki.commons.tsl.TslConverter;
import de.gematik.pki.gemlibpki.commons.tsl.TslInformationProvider;
import de.gematik.pki.gemlibpki.commons.tsl.TslReader;
import de.gematik.pki.gemlibpki.commons.tsl.TspService;
import de.gematik.pki.gemlibpki.commons.tsl.TucPki001Verifier;
import eu.europa.esig.trustedlist.jaxb.tsl.DigitalIdentityListType;
import eu.europa.esig.trustedlist.jaxb.tsl.DigitalIdentityType;
import eu.europa.esig.trustedlist.jaxb.tsl.ExtensionsListType;
import eu.europa.esig.trustedlist.jaxb.tsl.InternationalNamesType;
import eu.europa.esig.trustedlist.jaxb.tsl.MultiLangNormStringType;
import eu.europa.esig.trustedlist.jaxb.tsl.TSPServiceInformationType;
import eu.europa.esig.trustedlist.jaxb.tsl.TSPServiceType;
import eu.europa.esig.trustedlist.jaxb.tsl.TrustStatusListType;
import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import javax.xml.datatype.DatatypeFactory;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.w3c.dom.Node;

/**
 * Provides the eGK issuing CAs from the gematik TSL, kept in memory only.
 *
 * <p>The TSL is loaded at startup and refreshed once per refresh interval. It is verified against
 * the pinned TSL signer CA (TUC_PKI_001, without OCSP). Without a valid, unexpired TSL no issuing
 * CA is available and CH.AUT validation fails.
 */
@Component
@Slf4j
public class EhcIssuingCaTslService {

  private static final String PRODUCT_TYPE = "PoPP-Service";
  private static final String HTTPS = "https://";
  private static final int MAX_TSL_BYTES = 10 * 1024 * 1024;
  private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(30);

  private final String tslLocation;
  private final Resource anchorResource;
  private final Duration refreshInterval;
  private final X509CertificateParser certificateParser;
  private final ResourceLoader resourceLoader;
  private final Clock clock;
  private TspService anchorService;
  private final AtomicReference<Snapshot> snapshot = new AtomicReference<>();
  private volatile Instant lastCheck;

  @Autowired
  public EhcIssuingCaTslService(
      @Value("${certificates.ehc-tsl.location}") final String tslLocation,
      @Value("${certificates.ehc-tsl.anchor}") final Resource anchorResource,
      @Value("${certificates.ehc-tsl.refresh-interval:PT24H}") final Duration refreshInterval,
      final X509CertificateParser certificateParser,
      final ResourceLoader resourceLoader) {
    this(
        tslLocation,
        anchorResource,
        refreshInterval,
        certificateParser,
        resourceLoader,
        Clock.systemUTC());
  }

  EhcIssuingCaTslService(
      final String tslLocation,
      final Resource anchorResource,
      final Duration refreshInterval,
      final X509CertificateParser certificateParser,
      final ResourceLoader resourceLoader,
      final Clock clock) {
    this.tslLocation = tslLocation;
    this.anchorResource = anchorResource;
    this.refreshInterval = refreshInterval;
    this.certificateParser = certificateParser;
    this.resourceLoader = resourceLoader;
    this.clock = clock;
  }

  @PostConstruct
  void initialize() {
    if (tslLocation == null || tslLocation.isBlank() || tslLocation.startsWith("http://")) {
      throw new IllegalStateException("An HTTPS, classpath or file TSL location is required");
    }
    anchorService = pinnedAnchor(certificateParser.parse(anchorResource));
    refresh();
  }

  /**
   * Returns the eGK issuing CAs of the current TSL.
   *
   * @throws CertificateException if no unexpired, verified TSL is available
   */
  public List<X509Certificate> getEhcIssuingCas() throws CertificateException {
    return currentSnapshot().issuingCas();
  }

  /**
   * Returns the OCSP signer services of the current TSL that are in accordance.
   *
   * @throws CertificateException if no unexpired, verified TSL is available
   */
  public List<TspService> getOcspServices() throws CertificateException {
    return currentSnapshot().ocspServices();
  }

  private Snapshot currentSnapshot() throws CertificateException {
    final var current = snapshot.get();
    if (current == null || !clock.instant().isBefore(current.nextUpdate())) {
      throw new CertificateException("No valid eGK TSL is available");
    }
    return current;
  }

  @Scheduled(fixedDelay = 15, initialDelay = 15, timeUnit = TimeUnit.MINUTES)
  void refreshIfDue() {
    final var last = lastCheck;
    if (last == null || !clock.instant().isBefore(last.plus(refreshInterval))) {
      refresh();
    }
  }

  synchronized void refresh() {
    try {
      final var bytes = load();
      final var tsl = TslConverter.bytesToTslUnsigned(bytes);
      final var current = snapshot.get();
      if (current != null
          && current.id().equals(tsl.getId())
          && current.sequence().equals(TslReader.getTslSeqNr(tsl))) {
        lastCheck = clock.instant();
        return;
      }
      TucPki001Verifier.builder()
          .productType(PRODUCT_TYPE)
          .currentTrustedServices(List.of(anchorService))
          .currentTslId(current == null ? "" : current.id())
          .currentTslSeqNr(current == null ? BigInteger.ZERO : current.sequence())
          .tslToCheck(bytes)
          .withOcspCheck(false)
          .build()
          .performTucPki001Checks()
          .ifPresent(
              update ->
                  log.warn(
                      "TSL announces a new TSL signer CA (active from {}); update"
                          + " certificates.ehc-tsl.anchor",
                      update.getStatusStartingTime()));
      final var now = clock.instant();
      final var nextUpdate =
          tsl.getSchemeInformation()
              .getNextUpdate()
              .getDateTime()
              .toGregorianCalendar()
              .toInstant();
      if (!now.isBefore(nextUpdate)) {
        throw new CertificateException("TSL is expired (nextUpdate=" + nextUpdate + ")");
      }
      final var loaded =
          new Snapshot(
              tsl.getId(),
              TslReader.getTslSeqNr(tsl),
              nextUpdate,
              issuingCas(tsl),
              activeServices(tsl, TslConstants.STI_OCSP));
      snapshot.set(loaded);
      lastCheck = now;
      log.info(
          "Loaded eGK TSL sequence {} with {} issuing CAs and {} OCSP signers (nextUpdate={})",
          loaded.sequence(),
          loaded.issuingCas().size(),
          loaded.ocspServices().size(),
          nextUpdate);
    } catch (final IOException | GemPkiException | CertificateException | RuntimeException e) {
      log.error("eGK TSL refresh failed; a previously loaded TSL stays in use until it expires", e);
    }
  }

  private List<X509Certificate> issuingCas(final TrustStatusListType tsl) {
    final var result = new ArrayList<X509Certificate>();
    for (final var service : activeServices(tsl, TslConstants.STI_PKC)) {
      final var information = service.getTspServiceType().getServiceInformation();
      if (!authorizedForEgkAut(information)) {
        continue;
      }
      for (final var identity : information.getServiceDigitalIdentity().getDigitalId()) {
        if (identity.getX509Certificate() != null) {
          result.add(certificateParser.parse(identity.getX509Certificate(), "TSL"));
        }
      }
    }
    return List.copyOf(result);
  }

  private List<TspService> activeServices(final TrustStatusListType tsl, final String type) {
    final var now = clock.instant();
    return new TslInformationProvider(tsl)
        .getFilteredTspServices(List.of(type)).stream()
            .filter(
                service -> {
                  final var information = service.getTspServiceType().getServiceInformation();
                  final var start = information.getStatusStartingTime();
                  return TslConstants.SVCSTATUS_INACCORD.equals(information.getServiceStatus())
                      && start != null
                      && !start.toGregorianCalendar().toInstant().isAfter(now)
                      && information.getServiceDigitalIdentity() != null;
                })
            .toList();
  }

  private static boolean authorizedForEgkAut(final TSPServiceInformationType information) {
    if (information.getServiceInformationExtensions() == null) {
      return false;
    }
    final var certificateTypeOid = CERT_PROFILE_C_CH_AUT_ECC.getCertificateType().getOid();
    return information.getServiceInformationExtensions().getExtension().stream()
        .flatMap(extension -> extension.getContent().stream())
        .filter(Node.class::isInstance)
        .map(Node.class::cast)
        .map(Node::getFirstChild)
        .anyMatch(child -> child != null && certificateTypeOid.equals(child.getNodeValue().trim()));
  }

  private byte[] load() throws IOException {
    if (!tslLocation.startsWith(HTTPS)) {
      try (final var input = resourceLoader.getResource(tslLocation).getInputStream()) {
        return readLimited(input.readNBytes(MAX_TSL_BYTES + 1));
      }
    }
    final var client =
        HttpClient.newBuilder()
            .connectTimeout(HTTP_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    final var request =
        HttpRequest.newBuilder(URI.create(tslLocation)).timeout(HTTP_TIMEOUT).build();
    final var response = client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
    try {
      final var result = response.get(HTTP_TIMEOUT.multipliedBy(2).toSeconds(), TimeUnit.SECONDS);
      if (result.statusCode() != 200) {
        throw new IOException("TSL download failed with HTTP status " + result.statusCode());
      }
      return readLimited(result.body());
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("TSL download was interrupted", e);
    } catch (final ExecutionException | TimeoutException e) {
      response.cancel(true);
      throw new IOException("TSL download failed", e);
    }
  }

  private static byte[] readLimited(final byte[] bytes) throws IOException {
    if (bytes.length > MAX_TSL_BYTES) {
      throw new IOException("TSL exceeds " + MAX_TSL_BYTES + " bytes");
    }
    return bytes;
  }

  private static TspService pinnedAnchor(final X509Certificate certificate) {
    try {
      final var identity = new DigitalIdentityType();
      identity.setX509Certificate(certificate.getEncoded());
      final var identities = new DigitalIdentityListType();
      identities.getDigitalId().add(identity);
      final var name = new MultiLangNormStringType();
      name.setLang("en");
      name.setValue(certificate.getSubjectX500Principal().getName());
      final var names = new InternationalNamesType();
      names.getName().add(name);
      final var information = new TSPServiceInformationType();
      information.setServiceTypeIdentifier(TslConstants.STI_PKC);
      information.setServiceName(names);
      information.setServiceDigitalIdentity(identities);
      information.setServiceStatus(TslConstants.SVCSTATUS_INACCORD);
      information.setStatusStartingTime(
          DatatypeFactory.newDefaultInstance()
              .newXMLGregorianCalendar(
                  GregorianCalendar.from(
                      ZonedDateTime.ofInstant(
                          certificate.getNotBefore().toInstant(), ZoneOffset.UTC))));
      information.setServiceInformationExtensions(new ExtensionsListType());
      final var service = new TSPServiceType();
      service.setServiceInformation(information);
      return new TspService(service);
    } catch (final CertificateException e) {
      throw new IllegalStateException("TSL signer CA cannot be encoded", e);
    }
  }

  private record Snapshot(
      String id,
      BigInteger sequence,
      Instant nextUpdate,
      List<X509Certificate> issuingCas,
      List<TspService> ocspServices) {}
}
