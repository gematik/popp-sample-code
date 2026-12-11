<img align="right" width="250" height="47" src="Gematik_Logo_Flag_With_Background.png" /> <br />     

# Release Notes popp-sample-code

### Known Issues
- Standard-Kartenleser with Docker is not supported


## Release 2.12.1

### added
- Added `POST /token/deliveries` and Swagger UI support in the PoPP client for retrieving PoPP tokens after online check-ins.

### changed
- Limited pending online check-ins to 100 per KVNR across all Telematik-IDs (A_30143). New records at the limit return HTTP 429.
- Updated the ZETA JVM SDK from 2.0.4 to 2.0.10.

## Release 2.12.0

### changed
- Updated the ZETA PEP image (`ngx_pep`) from 1.3.6 to 2.0.1 and the ZETA PDP image (`keycloak-zeta`)
  from 1.3.5 to 2.0.2 in the standalone Docker Compose configuration.
- Configured the ZETA PDP to use read-only PKCS#12 truststores containing only public Apple App Attest
  and Google Key Attestation root certificates. Client attestation remains enabled.
- Bundled a snapshot of the Google certificate status list at `docker/zeta/attestation/google-certificate-status.json`.
  Docker Compose mounts it read-only, so no separate download is needed to start the stack.

## Release 2.11.0

### fixed
- The signed JWKS (`/.well-known/signed-jwks`) now contains the claims `iss`, `sub`, `iat` and `exp` (24 h validity)
  in addition to `keys` (A_26533).
- The client rejects a signed JWKS without `exp`, with a passed `exp`, or with an `iat` older than 24 h.
- Hash-DB imports now reject CMS packages without a valid trusted signature and return clearer HTTP error responses.
- eGK flows now validate CH.AUT certificates against eGK issuing CAs from the gematik TSL, including OCSP-based revocation checks.
- The gematik TSL is loaded at startup and refreshed daily, allowing new test cards without configuration changes.
- Contact-based eGK flows now protect CH.AUT access with ELC-derived Secure Messaging.
- Hash-DB checks now prioritize BLOCKED CVC/AUT hashes over pair matches and new entries.

### acknowledgements
- Thanks to Lubin Leclanche (Leclanche Web, France) for responsibly reporting the vulnerability
  addressed by the CH.AUT validation and Secure Messaging changes above.

### added
- Added opt-in REST endpoint `PUT /connector/configuration` (`POPP_CLIENT_CONNECTOR_CONFIGURATION_ENABLED=true`)
  to switch the Konnektor configuration at runtime without restarting the PoPP-Client container.

### changed
- Updated the ZETA PEP image (`ngx_pep`) from 1.3.4 to 1.3.6.
- Updated the ZETA PDP image (`keycloak-zeta`) from 1.3.3 to 1.3.5.
- Updated ZETA JVM SDK from 1.3.2 to 2.0.4.
- Enforced application-level recipient binding for REST token delivery: the requested Telematik-ID must exactly
  match the validated ZETA identity before record lookup or signing. Mismatches return HTTP 403.
- REST token delivery and the eGK WebSocket handshake now require exactly one valid `ZETA-User-Info` header;
  missing or invalid identities return HTTP 401. WebSocket tokens use the connection-bound identity without an `actor-id` fallback.
  Header validation does not authenticate its source; a trusted, Guard-only backend access path remains a deployment prerequisite.
- Status queries require the same client ID; foreign and unknown identifiers return the same HTTP 404 response.
  Both mobile endpoints require `ZETA-Client-Data`; pending-record reuse retains the original owner.

### added
- Added executable local Swagger examples for mobile check-in, status queries and token delivery, including matching
  synthetic Guard headers for isolated backend testing.


## Release 2.10.0

### added
- Added REST endpoint `POST /popp/patient/api/v1/mobile/checkin` for creating a pending online check-in record
  from the insured person's identity and the selected Telematik-ID, or reusing an existing pending record.
  The response contains the check-in status and record ID; no PoPP token is generated at this stage.
- Added REST endpoint `POST /popp/practitioner/api/v1/token-deliveries` for retrieving signed PoPP tokens from pending online check-ins,
  with optional workplace filtering and a configurable per-request limit.
- Added REST endpoint `GET /popp/patient/api/v1/mobile/checkin/poppStatusRecordId?statusrequest=<UUID>`
  for retrieving the current status of an existing mobile check-in.

### changed
- Updated ZETA PEP (`ngx_pep`) from 1.3.0 to 1.3.4.
- Updated ZETA PDP (`keycloak-zeta`) from 1.3.1 to 1.3.3.
- Updated ZETA JVM SDK from 1.3.0 to 1.3.2.
- Upgraded the ZETA database from PostgreSQL 16.14 to 17.11-trixie.

## Release 2.9.0

### changed
- Corrected token request handling to conform to the PoPP v1 WebSocket API specification. Token requests are now 
serialized per WebSocket connection, allowing only one active token request at a time. Concurrent processing remains 
supported across separate WebSocket connections.


## Release 2.8.0

### added
- Added REST endpoint `/popp/patient/api/v1/mobile/fhirvzdsearch` for searching healthcare company data via the FHIR VZD service
- Added the PoPP client readiness endpoint `/actuator/health/readiness` for deployment health checks.

### changed
- Added support for processing token requests in parallel on both the client and server sides.
- WebSocket connections now remain open after token retrieval, allowing multiple token requests to use the same session.
  Explicit disconnection is performed by the caller or during shutdown.
- ConnectorScenarioMessages now include an authentic OCSP response in the JWT header, obtained from the OCSP responder 
  responsible for validating the PoPP Service APDU signer certificate.
- Updated ZETA version to 1.3.0

## Release 2.7.1

### added
- Updated ZETA version to 1.2.5
- When using gematik PoPP-Service, ZETA components will now request an OCSP response for the SMC-B.

## Release 2.7.0

### added
- Added support for selecting a specific eGK card via the optional `patientId` field in the `/token` request body.
- Configured card terminal selection using `ct-id` and `ct-slot` takes precedence over the `patientId` request parameter.
- Added support to send ReadCardCertificate, ExternalAuthenticate and VerifyPin requests
- contact-connector now uses the SMC-B from the connector for the ZETA SDK setup
- Updated ZETA version to 1.2.2

### changed
- Changed the local-dev Docker Compose WebSocket endpoint from `/ws` to `/popp/practitioner/api/v1/token-generation-ehc`

## Release 2.5.2 + 2.6.0

### changed
- Replaced hardcoded error code strings with error codes defined in the gemSpec_PoPP_Service specification.
- The Zeta SDK client is now a singleton, and Zeta registration is performed only once. The registration data is stored using the SDK's built-in encrypted storage.
- Updated ZETA version to 1.2.0

### added
- Added support for selecting a specific card slot via ct-slot when multiple card slots are available in a terminal

## Release 2.5.1

### fixed
- contact(less)-virtual now uses correct SubCA CVC from card image used

## Release 2.5.0

### added
- Added support to switch virtual card images during runtime (via /token request)

## Release 2.4.1

### added
- Added support for selecting a specific card terminal via ct-id when multiple terminals are connected to a Konnektor
- Added endpoint (popp-client) for popp token verification: /token/verify

### changed
- Replaced static actorId value with value extracted from the zeta-user-info header
- Updated ZETA version to 1.0.1

## Release 2.4.0

### changed
- Replaced the former Smartcard-library based CVC and trusted-channel handling in PoPP client and server with OpenHealth-based `CvCertificate`, healthcard parsing, and crypto verification APIs
- Reworked trusted CVC directory loading and trusted-channel chain building on the server to use OpenHealth instead of `TrustCenter` and `SecureMessagingConverterSoftware`
- Switched the configured trusted-channel service identity validation to OpenHealth using the configured PKCS#8 key material directly
- Simplified server-side key handling by removing obsolete parser and factory layers around private keys and JCA key store access
- Added support for Contactless Virtual Card

### fixed
- Fixed contact-based and contactless CVC signature verification and nonce verification to use the same OpenHealth-based verification logic across scenarios
- Fixed parsing of `LIST PUBLIC KEY` and `EF.Version2` responses by using OpenHealth parsers instead of local TLV decoding

## Release 2.3.0

### added
- Added Well-Known endpoints for OpenID Federation and signed JWKS:
  - /.well-known/openid-federation (entity statement JWT)
  - /.well-known/signed-jwks (signed JWK set)
- URL for RISE PoPP Service is now public in README and application.yaml

### fixed
- PoPP server health check

## Release 2.2.0

### added
- Added updated trusted CVC identity material for current card and CVCA chains

### changed
- Updated ZETA version to 0.5.1
- Reworked contact-based and contactless scenario handling to use typed scenario and step definitions with centralized APDU resolution
- Simplified server scenario configuration by removing obsolete YAML imports and unused settings

### fixed
- Improved robustness of command building and exception handling around card APDU generation

## Release 2.1.6

### fixed
- Tests in module popp-server are working again

## Release 2.1.5

### changed

- Updated ZETA version to 0.4.2
- Removed static key id for signing PoPP token and JWKS endpoint, instead we calculate the correct key id now

## Release 2.1.4

### changed

- Introduce static key id for signing PoPP token and JWKS endpoint

## Release 2.1.3

## added
- Our PoPP-Service now has a JWKS endpoint

## changed
- We changed how to start our PoPP-Client and PoPP-Service, please look at the README if you have questions
  - This means you can now also start the PoPP-Client locally or with Docker
- Updated the invocations in the swagger UI

## fixed
- getCards gets now the correct EventServiceVersion

## Release 2.1.2

### changed
- ZETA integration
- You can now use PoPP-Service from this project directly or use the RISE PoPP-Service after some configuration changes (see README.md)

## Release 2.0.0

### changed 

- API change: The PoPP token is now returned in the REST response.  
- API break: To generate a PoPP token, use the following POST endpoint instead of GET:
  `POST http://localhost:8081/token`
  See `README.md` for the required request body.
- You no longer need to specify the SOAP services in `application.yaml`; the versions are now read from `connector.sds`.
- Virtual card images are now supported.  
  See `README.md` for details.

### fixed

- it is now possible to skip tests with -DskipTests=true
- Postgres service is starting via docker compose [Issue 13](https://github.com/gematik/popp-sample-code/issues/13)

## Release 1.0.3

### fixed

- supports both CardService versions 8.1 and 8.2 [Issue 2](https://github.com/gematik/popp-sample-code/issues/2)
- Filter GetCards by CardType [Issue 3](https://github.com/gematik/popp-sample-code/issues/3)
- use correct endpoints for CardService requests [Issue 4](https://github.com/gematik/popp-sample-code/issues/4)
- Context added for StartCardSession requests [Issue 5](https://github.com/gematik/popp-sample-code/issues/5)
- TLS with Konnektor now works correctly [Issue 6](https://github.com/gematik/popp-sample-code/issues/6)
- hostname validation can be configured [Issue 7](https://github.com/gematik/popp-sample-code/issues/7)
- sessionId is now used correctly for StopCardSession [Issue 8](https://github.com/gematik/popp-sample-code/issues/8)
- unit tests are now compatible with Windows
- use end entity certificates for hash generation
- Telematik-ID can be changed in server configuration
- responses for CardService now use the correct marshaller

## Release 1.0.2

- initial release

### added

- generate PoPP tokens using a standard PC/SC USB terminal or Konnektor and eHealth card terminal
- configuration of Konnektor connection possible

### fixed 

- TLS connection to Konnektor with ECC is working
