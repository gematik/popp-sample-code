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

package de.gematik.refpopp.popp_client.token_verification;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import de.gematik.refpopp.popp_client.controller.ErrorCode;
import de.gematik.refpopp.popp_client.controller.PoppTokenValidationException;
import java.security.PublicKey;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.stereotype.Service;

/**
 * Verifies PoPP tokens against federation-provided signing material.
 *
 * <p>The service obtains the entity statement and signed JWKS, verifies the JWKS signature with the
 * entity's embedded public key, and verifies the PoPP token with the matching EC key. It also
 * validates required token header fields and issuer and actor claims.
 */
@Service
@Slf4j
public class PoppTokenVerificationService {

  private static final Duration SIGNED_JWKS_MAX_AGE = Duration.ofHours(24);

  private final EntityStatementClient entityStatementClient;

  private final EntityStatementParser entityStatementParser;

  private final SignedJwksClient signedJwksClient;

  public PoppTokenVerificationService(
      EntityStatementClient entityStatementClient,
      EntityStatementParser entityStatementParser,
      SignedJwksClient signedJwksClient) {
    this.entityStatementClient = entityStatementClient;
    this.entityStatementParser = entityStatementParser;
    this.signedJwksClient = signedJwksClient;
  }

  public PoppTokenVerificationResult verifyToken(@NonNull String token) {
    log.info("| Verifying PoPP token...");
    var entityStatementJwt = entityStatementClient.fetchEntityStatementJwt();
    log.info("| Entity Statement JWT: {}", entityStatementJwt);
    var jwksUri = entityStatementParser.extractSignedJwksUri(entityStatementJwt);
    log.info("| JWKS URI: {}", jwksUri);
    var expectedIssuer = entityStatementParser.extractSubject(entityStatementJwt);
    log.info("| Expected Issuer: {}", expectedIssuer);
    var signedJwks = signedJwksClient.fetchSignedJwks(jwksUri);
    log.info("| Signed JWKS: {}", signedJwks);
    var entitySigningPublicKey = entityStatementParser.extractSigningPublicKey(entityStatementJwt);

    JWTClaimsSet claims;
    log.info("| Verifying PoPP token signature...");
    claims = verify(signedJwks, entitySigningPublicKey, token);
    log.info("| Verifying PoPP token claims...");
    validatePoppClaims(claims, expectedIssuer);
    log.info("| PoPP token successfully verified");

    return new PoppTokenVerificationResult(
        true,
        claims.getIssuer(),
        (String) claims.getClaim("actorId"),
        claims.getIssueTime().toInstant(),
        null);
  }

  private void validatePoppClaims(JWTClaimsSet claimsSet, String expectedIssuer) {

    var issuer = claimsSet.getIssuer();
    if (issuer == null || issuer.isBlank()) {
      throw new PoppTokenValidationException(ErrorCode.TOKEN_MALFORMED, "missing iss claim");
    }

    if (!issuer.equals(expectedIssuer)) {
      throw new PoppTokenValidationException(
          ErrorCode.ISSUER_INVALID, "PoPP token iss does not match entity statement sub");
    }

    String actorId;
    try {
      actorId = claimsSet.getStringClaim("actorId");
    } catch (ParseException e) {
      throw new PoppTokenValidationException(
          ErrorCode.TOKEN_MALFORMED, "actorId claim is not a string", e);
    }

    if (actorId == null || actorId.isBlank()) {
      throw new PoppTokenValidationException(ErrorCode.TOKEN_MALFORMED, "missing actorId claim");
    }
  }

  // A_26449-01: JWKS information older than 24 hours must not be used. A JWKS without exp is
  // rejected regardless of the server version.
  private void verifySignedJwksNotExpired(JWTClaimsSet signedJwksClaims) {
    var now = Instant.now();
    var exp = signedJwksClaims.getExpirationTime();
    if (exp == null) {
      throw new PoppTokenValidationException(
          ErrorCode.TOKEN_MALFORMED, "signed JWKS is missing exp claim");
    }
    if (!exp.toInstant().isAfter(now)) {
      throw new PoppTokenValidationException(ErrorCode.TOKEN_EXPIRED, "signed JWKS is expired");
    }
    var iat = signedJwksClaims.getIssueTime();
    if (iat != null && iat.toInstant().plus(SIGNED_JWKS_MAX_AGE).isBefore(now)) {
      throw new PoppTokenValidationException(
          ErrorCode.TOKEN_EXPIRED, "signed JWKS is older than 24 hours");
    }
  }

  public JWTClaimsSet verify(
      String signedJwksJwt, PublicKey entitySigningPublicKey, String poppToken) {
    try {
      var signedJwks = SignedJWT.parse(signedJwksJwt);

      if (!verifyWithPublicKey(signedJwks, entitySigningPublicKey)) {
        throw new PoppTokenValidationException(
            ErrorCode.SIGNATURE_INVALID, "signed JWKS signature invalid");
      }

      var typ =
          signedJwks.getHeader().getType() != null
              ? signedJwks.getHeader().getType().toString()
              : null;

      if (!"jwk-set+jwt".equals(typ)) {
        throw new PoppTokenValidationException(
            ErrorCode.TOKEN_MALFORMED, "unexpected signed JWKS typ");
      }

      verifySignedJwksNotExpired(signedJwks.getJWTClaimsSet());

      var jwksJson = signedJwks.getPayload().toString();
      var jwkSet = JWKSet.parse(jwksJson);

      var poppJwt = SignedJWT.parse(poppToken);
      verifyPoppJwtHeader(poppJwt);

      var kid = getKid(poppJwt);

      var matchingJwk = jwkSet.getKeyByKeyId(kid);

      if (matchingJwk == null) {
        throw new PoppTokenValidationException(
            ErrorCode.TOKEN_MALFORMED, "no matching JWK for kid " + kid);
      }

      if (!(matchingJwk instanceof ECKey ecKey)) {
        throw new PoppTokenValidationException(
            ErrorCode.TOKEN_MALFORMED, "matching JWK is not an EC key");
      }

      var verifier = new ECDSAVerifier(ecKey.toECPublicKey());

      if (!poppJwt.verify(verifier)) {
        throw new PoppTokenValidationException(
            ErrorCode.SIGNATURE_INVALID, "PoPP token signature invalid");
      }

      return poppJwt.getJWTClaimsSet();

    } catch (ParseException e) {
      throw new PoppTokenValidationException(
          ErrorCode.TOKEN_MALFORMED, "Malformed signed JWKS or PoPP token", e);
    } catch (JOSEException e) {
      throw new PoppTokenValidationException(
          ErrorCode.INTERNAL_ERROR, "JOSE verification failed", e);
    }
  }

  private void verifyPoppJwtHeader(SignedJWT poppJwt) {
    var poppJwtHeader = poppJwt.getHeader();
    if (!JWSAlgorithm.ES256.equals(poppJwtHeader.getAlgorithm())) {
      throw new PoppTokenValidationException(
          ErrorCode.ALGORITHM_INVALID, "unexpected PoPP token alg");
    }
    var type = poppJwtHeader.getType();
    if (type == null || !"vnd.telematik.popp+jwt".equals(type.getType())) {
      throw new PoppTokenValidationException(
          ErrorCode.TOKEN_MALFORMED, "unexpected PoPP token typ");
    }
    var kid = poppJwtHeader.getKeyID();
    if (kid == null || kid.isBlank()) {
      throw new PoppTokenValidationException(ErrorCode.KID_NOT_FOUND, "missing kid");
    }
  }

  private @NonNull String getKid(SignedJWT poppJwt) {
    return poppJwt.getHeader().getKeyID();
  }

  private boolean verifyWithPublicKey(SignedJWT jwt, PublicKey publicKey) throws JOSEException {
    if (publicKey instanceof ECPublicKey ecPublicKey) {
      return jwt.verify(new ECDSAVerifier(ecPublicKey));
    }

    if (publicKey instanceof RSAPublicKey rsaPublicKey) {
      return jwt.verify(new RSASSAVerifier(rsaPublicKey));
    }

    throw new PoppTokenValidationException(
        ErrorCode.PUBLIC_KEY_UNSUPPORTED,
        "Unsupported entity signing public key type: " + publicKey.getAlgorithm());
  }
}
