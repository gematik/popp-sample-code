_# PoPP Server

The PoPP server is a simple WebSocket server that handles communication with the client. 
When the connection is established, the server waits for the first message ([StartMessage](../popp-commons/src/main/java/de/gematik/poppcommons/api/messages/StartMessage.java)) from the client. After
receiving the message, the server processes it and sends a response as a [StandardScenarioMessage](../popp-commons/src/main/java/de/gematik/poppcommons/api/messages/StandardScenarioMessage.java)
object containing the first scenario to the client. The client answers with a [ScenarioResponseMessage](../popp-commons/src/main/java/de/gematik/poppcommons/api/messages/ScenarioResponseMessage.java). 
Once all scenarios have been processed, the server generates a
JWT token and sends it to the client as a [TokenMessage](../popp-commons/src/main/java/de/gematik/poppcommons/api/messages/TokenMessage.java).
## Running the application
```bash 
 ../mvnw clean install
 ../mvnw spring-boot:run 
```

Swagger UI is available at http://localhost:8443/swagger-ui/index.html. Check-in, status
and token-delivery requests have prefilled local examples: execute check-in, use its returned
`poppStatusRecordId` for the status query, then retrieve tokens with the delivery example.
Delivered tokens are not returned again; execute check-in again to create another pending record.
The example identity headers simulate ZETA Guard only for isolated backend tests, not authentication.

## How does it work?

The main entry point for the server is the
[WebSocketHandler](src/main/java/de/gematik/refpopp/popp_server/handler/WebSocketHandler.java)
class.
This class is responsible for managing secure WebSocket (TLS) connections and processing messages.
The WebSocketHandler class overrides the handleTextMessage method to to process incoming client
messages. The configuration class for the WebSocketHandler is defined in
the [WebSocketConfig](src/main/java/de/gematik/refpopp/popp_server/configuration/WebSocketConfig.java)
class.

### Scenarios

The eHC scenarios are defined in the [scenarios.yaml](src/main/resources/contact-based-scenarios.yaml) file. 
The [AbstractCardScenarios](src/main/java/de/gematik/refpopp/popp_server/scenario/provider/AbstractCardScenarios.java)
class is responsible for reading and managing these scenarios.


### eGK CH.AUT certificate validation

Both contact and contactless eGK flows validate CH.AUT before the patient identity is extracted,
the hash database is accessed or a token is created. Validation requires a certificate path to an
**eGK issuing CA from the gematik TSL**, current validity of the leaf and its issuing CA, a
brainpoolP256r1 key, policy `oid_egk_aut`, `digitalSignature` key usage and the profile's
critical extensions. If the Extended Key Usage extension is present, it must permit `clientAuth`.
The revocation status is then checked online with OCSP (see below). Certificates from other issuers
and certificates delivered by the client are not trusted. Failures use `INVALID_X509`.

`EhcIssuingCaTslService` provides the issuing CAs: CA/PKC services in status `inaccord` with the
eGK CH.AUT extension OID. It also provides the OCSP signer services of the TSL. The TSL is
verified against the configured TSL signer CA, loaded at startup and refreshed every
`refresh-interval`. The interval uses the ISO 8601 duration format: in the default `PT24H`,
`P` marks a duration, `T` starts the time part, and `24H` means 24 hours. The TSL is kept in
memory only. A failed refresh keeps the previous TSL until its `nextUpdate`. Without a valid TSL,
for example without network access at startup, CH.AUT validation fails. New test cards need no
configuration change if their CA is listed in the TSL. For another TI environment, set `location`
and `anchor` accordingly.

```yaml
certificates:
  ehc-tsl:
    location: "https://download-ref.tsl.ti-dienste.de/ECC/ECC-RSA_TSL-ref.xml"
    anchor: "classpath:certificates/root/GEM.TSL-CA28_TEST-ONLY.der"
    refresh-interval: PT24H
```

`EhcOcspVerifier` checks the CH.AUT certificate online against the OCSP responder named in the
certificate's AIA extension (A_27130, A_23225). The URL is only used after the certificate was
validated against a TSL listed issuing CA. The response must be signed by an OCSP service of the
TSL, must state `good` for the requested certificate and must have been produced at most 12 hours
ago and at most 5 minutes in the future. The `certHash` extension, `thisUpdate` and `nextUpdate`
are not evaluated, because the eGK profile does not require them. The check uses a timeout of 10
seconds and has **no offline fallback and no failure tolerance**: an unreachable responder
(`OCSP_NOTREACHABLE`), a timeout (`OCSP_TIMEOUT`), a revoked or unknown certificate and any
invalid response reject the card. A valid `good` response is reused for up to 12 hours instead of
querying again. After an error status of the responder the request is repeated up to three times;
if all attempts fail, the responder is not queried for 5 minutes. The server therefore needs
network access to the TSL and to the OCSP responders of the card's CA, in test environments
usually the TI reference environment.

For development and tests without access to the responders, the check can be switched off with
`certificates.ehc-ocsp.enabled=false` (environment variable `EHC_OCSP_ENABLED=false`). The default
is `true`. The server then logs a warning at startup and for every skipped check; the revocation
status of eGK certificates is **not** checked and the setting must not be used in a productive
or compliance-relevant environment.
These are **TEST-ONLY** trust settings, not productive trust anchors. The TSL download is
protected by TLS only, and the TSL sequence is not persisted across restarts. This is not full
TI-PKI compliance. The OCSP handling for the APDU signer certificate is unchanged.

### Contact-based Secure Messaging

The contact flow validates the GA1 ephemeral point, derives request-bound ELC keys and uses them
for Secure Messaging on SELECT DF.ESIGN and READ CH.AUT. Both response MACs are verified before
the certificate is parsed, the hash database is accessed or a token is created. Missing
protection, modified responses, wrong counters and replays abort without a plaintext fallback.
Session keys are erased after verification and on errors, connection closure and shutdown.
Other contact commands are not protected, and there is no new server-side request timeout.
Contactless commands are transmitted through a PACE channel established by the client.

### Hash database

SHA-256 is calculated over the unmodified card files (A_27622-01). A BLOCKED entry for either the
CVC hash or the AUT hash takes precedence over pair matches and new entries. DER is not enforced
for the complete CH.AUT file because the specification does not require it.

Accepted limitation: Secure Messaging authenticates the card responses but does not normalize
encodings. If both certificates are presented in equivalent but different BER encodings, their
hashes differ and the pair is treated as new (AD_HOC). This follows from the raw-byte hash model;
closing it needs a specification change. `BerCvcHashBypassIT` documents this behavior.

Real-card acceptance is still outstanding. This is not a productive release.

### JWT Token Configuration

Values can be overridden per environment:

**Development/Production (application-dev.yaml/application.yaml):**

```yaml
jwt-token:
  popp:
    actor-profession-oid: "1.2.276.0.76.4.50"   # Professional affiliation for persisted check-in tokens
    authorization-details: "details"              # Authorization details
```

### Default Values

If no configuration is provided, the following default values are used:
- `actor-profession-oid`: "1.2.276.0.76.4.50"
- `authorization-details`: "details"

WebSocket tokens obtain both `actorId` and `actorProfessionOid` exclusively from the validated
ZETA identity of their logical request session. There is no configurable `actor-id` fallback.
The configured profession OID above applies only to tokens created from persisted check-in records.

### Required ZETA client context for mobile check-in

Both `POST /popp/patient/api/v1/mobile/checkin` and
`GET /popp/patient/api/v1/mobile/checkin/poppStatusRecordId?statusrequest=<UUID>`
require exactly one `ZETA-Client-Data` header injected by the trusted Guard.
It contains Base64URL-encoded UTF-8 JSON, for example:

```json
{"client_id":"client-instance-1","product_id":"popp-module","product_version":"2.1"}
```

The three properties must be strings and `client_id` must be non-blank. The
optional `platform` is one of `android`, `apple`, `windows`, `linux`, `other`.
Unknown fields are ignored. Valid padded and unpadded Base64URL are accepted;
duplicate headers or JSON keys, trailing JSON values, malformed encoding and
invalid fields are rejected with HTTP `400`, `malformedRequest` and
`Invalid ZETA-Client-Data header`, before business processing.

`ZetaClientDataResolver` validates without trimming, case conversion, software-ID
fallback or a default client. `ZetaClientDataInterceptor` makes the immutable
`ZetaClientData` available as the request attribute named by
`ZetaClientDataInterceptor.CLIENT_DATA_ATTRIBUTE`, for example via
`@RequestAttribute`. It does not change the separate `ZETA-User-Info` contract.

New check-ins store the decoded Guard `client_id` unchanged, independently of
the validated software/version information in `x-useragent`. Pending check-ins
for the same patient and Telematik-ID retain their original client binding even
when another client repeats the check-in.

Status lookup uses both the message UUID and that validated Guard `client_id`.
Only an exact match returns the stored `pending`, `success` or `canceled` state,
including after the associated PoPP data has been deleted. Reads do not change
records. A foreign UUID and an unknown UUID both return HTTP `404` with exactly:

```json
{"errorCode":"noResource","errorDetail":"Status identifier unknown for this client"}
```

The JSON body contains only these two fields. Neither the requested UUID, stored
owner, message state nor internal exception details are returned. Invalid client
context still returns `400`; internal status-read failures still return `500`
with a generic response and server-side error logging.

Swagger supplies a synthetic header example for isolated backend tests only.
Mobile clients must not supply this header themselves. The PEP template enables
`pep_forward_client_data on;` and replaces any client-supplied copy. Backend and
debug host ports in Compose are bound only to `127.0.0.1`; production still
requires a trusted Guard-only backend path.

### Required ZETA user identity

The practitioner token-delivery REST endpoint and the token-generation WebSocket handshake
require exactly one `ZETA-User-Info` header. The current server/Guard integration contract is
standard Base64 containing a UTF-8 JSON object:

```json
{
  "identifier": "1-SMC-B-Testkarte--88311000016875",
  "professionOID": "1.2.276.0.76.4.50",
  "organizationName": "Example organization",
  "commonName": "Example name"
}
```

`identifier` is the Telematik-ID verified by the Guard; `identifier` and `professionOID` must
be non-blank JSON strings. The organization and common name are optional strings. Unknown
properties are ignored. Identifiers are preserved without trimming or substituting defaults.
Duplicate headers, duplicate JSON keys, trailing JSON values, malformed encoding and invalid
identity fields are rejected with HTTP `401` and the error code `invalidUserInfo`. A rejected
WebSocket handshake is not upgraded.

`ZetaUserInfoResolver` provides shared decoding and validation. For REST, the validated
`UserInfo` is available as the request attribute named by
`ZetaUserInfoInterceptor.USER_INFO_ATTRIBUTE` (for example via `@RequestAttribute`).
For WebSocket, the handshake attribute is transferred to the existing `ZETA_USER_INFO`
session entry and then to each logical request session.

Token creation also requires that session identity to contain a non-blank identifier and
profession OID. Missing session identity aborts the request with error `79206`; invalid identity
fields abort it with error `79401`. Neither case signs or delivers a token. Successful completion
and scenario errors clear only the logical request state, preserving the connection identity
for subsequent requests. Different WebSocket connections keep independent identities.

For REST token delivery, the body's `telematikId` must exactly match the validated
`UserInfo.identifier`, without trimming or case conversion. The delivery service checks
this before any record lookup, token signing or delivery-status change and uses the
authenticated identifier for all record selection. A mismatch returns HTTP `403` with
the error code `telematikIdMismatch`, regardless of whether records exist for the requested
institution. The stored recipient and the token's `actorId` are not rewritten.

The header must be injected by the trusted Guard, never by a primary-system client. Parsing
does not authenticate a header's source. An exclusively trusted Guard access path is an
operating prerequisite, not enforced by this implementation. The example Compose configuration
publishes the backend port only on `127.0.0.1` for local tests, not as a proof of
production isolation.

### Import Reports API

The server provides REST endpoints to access import operation reports:

#### Endpoints

- `GET /import-reports` - Returns all import reports ordered by start time (newest first)
- `GET /import-reports/{sessionId}` - Returns a specific import report by session ID
- `GET /import-reports/latest` - Returns the most recent import report

These endpoints allow monitoring and troubleshooting of import operations. The response contains detailed information about each import session, including start time, completion status, and operation metrics.

Example curl commands:
```bash
# Get all import reports
curl -X GET http://localhost:5432/import-reports

# Get a specific import report by session ID
curl -X GET http://localhost:5432/import-reports/session123

# Get the latest import report
curl -X GET http://localhost:5432/import-reports/latest
```

Example response:
```json
{
  "sessionId": "session123",
  "startTime": "2023-08-01T14:30:06.258",
  "endTime": "2023-08-01T14:35:12.429",
  "status": "COMPLETED",
  "totalProcessed": 150,
  "successCount": 148,
  "errorCount": 2
}
```
