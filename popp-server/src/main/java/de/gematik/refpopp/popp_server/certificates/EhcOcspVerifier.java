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

import de.gematik.pki.gemlibpki.commons.error.ErrorCode;
import de.gematik.pki.gemlibpki.commons.exception.GemPkiException;
import de.gematik.pki.gemlibpki.commons.exception.GemPkiRuntimeException;
import de.gematik.pki.gemlibpki.commons.ocsp.OcspSspSupport;
import de.gematik.pki.gemlibpki.commons.ocsp.OcspTransceiver;
import de.gematik.pki.gemlibpki.commons.ocsp.OcspUtils;
import de.gematik.pki.gemlibpki.commons.ocsp.OcspVerification;
import de.gematik.pki.gemlibpki.commons.ocsp.TucPki006OcspVerifier;
import de.gematik.pki.gemlibpki.commons.tsl.TspService;
import de.gematik.pki.gemlibpki.commons.utils.GemLibPkiUtils;
import de.gematik.poppcommons.api.enums.BdeErrorCode;
import de.gematik.poppcommons.api.exceptions.ScenarioException;
import java.security.GeneralSecurityException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.bouncycastle.cert.ocsp.OCSPResp;
import org.bouncycastle.cert.ocsp.OCSPRespBuilder;
import org.jspecify.annotations.NonNull;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Checks the revocation status of the CH.AUT certificate online with OCSP (A_27130, A_23225).
 *
 * <p>The responder URL is taken from the AIA extension of the certificate, which is only trusted
 * after the certificate was validated against a TSL listed eGK issuing CA. The response signer must
 * be an OCSP service of the TSL. An unreachable responder, a timeout, a revoked or unknown
 * certificate and every invalid response reject the certificate; there is no offline fallback and
 * no failure tolerance. The check can only be switched off explicitly with {@code
 * certificates.ehc-ocsp.enabled=false}, which is meant for development and tests.
 */
@Component
@Slf4j
public class EhcOcspVerifier {

  private static final String PRODUCT_TYPE = "PoPP-Service";
  private static final int TIMEOUT_SECONDS = 10;
  private static final int MAX_ATTEMPTS = 4;
  private static final Duration PAUSE_AFTER_STATUS_ERRORS = Duration.ofMinutes(5);
  private static final int PRODUCED_AT_PAST_MILLIS = 12 * 60 * 60 * 1000;
  private static final int PRODUCED_AT_FUTURE_MILLIS = 5 * 60 * 1000;

  private final EhcIssuingCaTslService tslService;
  private final Responder responder;
  private final Clock clock;
  private final boolean enabled;
  private final Map<String, Instant> validResponses = new ConcurrentHashMap<>();
  private final Map<String, Instant> pausedResponders = new ConcurrentHashMap<>();

  /** Sends the OCSP request of a certificate to a responder. */
  @FunctionalInterface
  interface Responder {
    OCSPResp query(X509Certificate certificate, X509Certificate issuer, String url)
        throws GemPkiException;
  }

  @Autowired
  public EhcOcspVerifier(
      final EhcIssuingCaTslService tslService,
      @Value("${certificates.ehc-ocsp.enabled:true}") final boolean enabled) {
    this(tslService, EhcOcspVerifier::queryResponder, Clock.systemUTC(), enabled);
  }

  EhcOcspVerifier(
      final EhcIssuingCaTslService tslService, final Responder responder, final Clock clock) {
    this(tslService, responder, clock, true);
  }

  EhcOcspVerifier(
      final EhcIssuingCaTslService tslService,
      final Responder responder,
      final Clock clock,
      final boolean enabled) {
    this.tslService = tslService;
    this.responder = responder;
    this.clock = clock;
    this.enabled = enabled;
    if (!enabled) {
      log.warn(
          "certificates.ehc-ocsp.enabled=false: the revocation status of eGK certificates is NOT"
              + " checked. Use this only for development and tests.");
    }
  }

  /**
   * Rejects the certificate unless a valid OCSP response confirms the status "good".
   *
   * @param certificate the CH.AUT certificate
   * @param issuer the TSL listed eGK issuing CA that issued the certificate
   * @param sessionId the session for error reporting
   * @throws ScenarioException with OCSP_TIMEOUT or OCSP_NOTREACHABLE if no response was obtained
   * @throws GemPkiException if the response is invalid or the certificate is revoked or unknown
   * @throws GeneralSecurityException if the TSL is unavailable
   */
  public void verify(
      final X509Certificate certificate, final X509Certificate issuer, final String sessionId)
      throws GeneralSecurityException, GemPkiException {
    if (!enabled) {
      log.warn("| {} CH.AUT OCSP check skipped (certificates.ehc-ocsp.enabled=false)", sessionId);
      return;
    }
    final var cacheKey = HexFormat.of().formatHex(certificateHash(certificate));
    final var cached = validResponses.get(cacheKey);
    if (cached != null) {
      if (!clock.instant().isAfter(cached)) {
        log.debug("| {} CH.AUT OCSP status taken from a valid cached response", sessionId);
        return;
      }
      validResponses.remove(cacheKey, cached);
    }

    final var response =
        query(
            certificate,
            issuer,
            OcspSspSupport.extractAiaOcspUrl(PRODUCT_TYPE, certificate),
            sessionId);
    final var now = clock.instant();
    final var verifier = new ResponseVerifier(ocspSigners(now), certificate, issuer, response);
    try {
      verifier.performTucPki006Checks(ZonedDateTime.ofInstant(now, ZoneOffset.UTC));
    } catch (final GemPkiRuntimeException e) {
      throw new GemPkiException(PRODUCT_TYPE, ErrorCode.SE_1031_OCSP_SIGNATURE_ERROR, e);
    }
    validResponses.put(
        cacheKey,
        OcspUtils.getBasicOcspResp(response)
            .getProducedAt()
            .toInstant()
            .plusMillis(PRODUCED_AT_PAST_MILLIS));
  }

  /** Removes expired cache entries and elapsed pauses. */
  @Scheduled(fixedDelay = 1, initialDelay = 1, timeUnit = TimeUnit.HOURS)
  void purgeExpired() {
    final var now = clock.instant();
    validResponses.values().removeIf(now::isAfter);
    pausedResponders.values().removeIf(until -> !now.isBefore(until));
  }

  private OCSPResp query(
      final X509Certificate certificate,
      final X509Certificate issuer,
      final String url,
      final String sessionId) {
    final var pausedUntil = pausedResponders.get(url);
    if (pausedUntil != null && clock.instant().isBefore(pausedUntil)) {
      throw unavailable(
          sessionId, BdeErrorCode.OCSP_NOTREACHABLE, "OCSP responder is paused", null);
    }
    for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
      final OCSPResp response;
      try {
        response = responder.query(certificate, issuer, url);
      } catch (final GemPkiException e) {
        throw unavailable(
            sessionId,
            e.getError() == ErrorCode.TE_1032_OCSP_NOT_AVAILABLE
                ? BdeErrorCode.OCSP_TIMEOUT
                : BdeErrorCode.OCSP_NOTREACHABLE,
            responderMessage(url, "did not answer"),
            e);
      } catch (final GemPkiRuntimeException e) {
        throw unavailable(
            sessionId,
            BdeErrorCode.OCSP_NOTREACHABLE,
            responderMessage(url, "sent an unreadable response"),
            e);
      }
      if (response.getStatus() == OCSPRespBuilder.SUCCESSFUL) {
        pausedResponders.remove(url);
        return response;
      }
      log.warn(
          "| {} OCSP responder {} returned status {} (attempt {}/{})",
          sessionId,
          url,
          response.getStatus(),
          attempt,
          MAX_ATTEMPTS);
    }
    pausedResponders.put(url, clock.instant().plus(PAUSE_AFTER_STATUS_ERRORS));
    throw unavailable(
        sessionId, BdeErrorCode.OCSP_NOTREACHABLE, responderMessage(url, "reports errors"), null);
  }

  private static String responderMessage(final String url, final String problem) {
    return "OCSP responder " + url + " " + problem;
  }

  private ScenarioException unavailable(
      final String sessionId,
      final BdeErrorCode code,
      final String message,
      final Exception cause) {
    log.warn("| {} CH.AUT OCSP check failed: {}", sessionId, message);
    return new ScenarioException(sessionId, "OcspUnavailable", code, cause);
  }

  private List<TspService> ocspSigners(final Instant now) throws CertificateException {
    return tslService.getOcspServices().stream()
        .filter(service -> isValidAt(service.getFirstX509Certificate(), now))
        .toList();
  }

  private static boolean isValidAt(final X509Certificate certificate, final Instant instant) {
    try {
      certificate.checkValidity(Date.from(instant));
      return true;
    } catch (final CertificateException e) {
      return false;
    }
  }

  private static byte[] certificateHash(final X509Certificate certificate) {
    return GemLibPkiUtils.calculateSha256(GemLibPkiUtils.certToBytes(certificate));
  }

  private static OCSPResp queryResponder(
      final X509Certificate certificate, final X509Certificate issuer, final String url)
      throws GemPkiException {
    return OcspTransceiver.builder()
        .productType(PRODUCT_TYPE)
        .x509EeCert(certificate)
        .x509IssuerCert(issuer)
        .ssp(url)
        .ocspTimeoutSeconds(TIMEOUT_SECONDS)
        .tolerateOcspFailure(false)
        .build()
        .getOcspResponse()
        .orElseThrow(
            () -> new GemPkiException(PRODUCT_TYPE, ErrorCode.TE_1029_OCSP_CHECK_REVOCATION_ERROR));
  }

  /**
   * TUC_PKI_006 for the eGK: the signer must be a TSL OCSP service and, as A_23225 only demands,
   * the response needs a good status, the requested CertID and a producedAt of at most 12 hours in
   * the past and 5 minutes in the future. The certHash extension, thisUpdate and nextUpdate are not
   * evaluated.
   */
  private static final class ResponseVerifier extends TucPki006OcspVerifier {

    private final X509Certificate issuer;

    private ResponseVerifier(
        final List<TspService> signers,
        final X509Certificate certificate,
        final X509Certificate issuer,
        final OCSPResp response) {
      super(
          PRODUCT_TYPE,
          signers,
          certificate,
          response,
          false,
          PRODUCED_AT_PAST_MILLIS,
          PRODUCED_AT_FUTURE_MILLIS);
      this.issuer = issuer;
    }

    @Override
    protected void verifyOcspResponseChecks(final @NonNull ZonedDateTime referenceDate)
        throws GemPkiException {
      OcspVerification.verifyStatus(productType, ocspResponse, referenceDate);
      OcspVerification.verifyOcspResponseCertId(productType, ocspResponse, eeCert, issuer);
      OcspVerification.verifyProducedAt(
          productType,
          ocspResponse,
          referenceDate,
          PRODUCED_AT_PAST_MILLIS,
          PRODUCED_AT_FUTURE_MILLIS);
    }
  }
}
