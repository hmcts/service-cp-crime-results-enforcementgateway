# Enforcement Hearing Gateway (service)

`service-cp-crime-results-enforcementgateway`

A Common Platform (CP) Spring Boot service that owns the **outbound integration from CP to the
Libra/GoB enforcement system for court hearings**.

It is a thin connection point (constitution Principle I): it validates a request from
`service-cp-crime-results-enforcementworkflow` against its contract, forwards it unchanged to Libra (GoB) via Azure
APIM, and answers with Libra's outcome. It holds no business rules and stores nothing.

- **Hearing confirmation — `POST /confirmedHearing`** (feature 007, CIMD-4531): the workflow sends one `ConfirmedHearing`
  (`caseUrn`, `courtHearingLocation`, `dateOfHearing`, `timeOfHearing`) per enforcement case when Listing confirms or
  changes a hearing; the gateway forwards it to APIM (`libra-confirmedhearing`) and answers 200, or the failure
  statuses below (same kinds as `/hearingResulted`; no `INVALID_RESPONSE`, as nothing is read from Libra's reply).
- **Hearing result — `POST /hearingResulted`** (CIMD-4246): below.

Until feature 007 the gateway itself listened for Listing's `hearing-confirmed` / `hearing-updated` events and decided
which hearings to confirm. That logic now lives in the workflow (its hearing confirmed intake, which reuses this
service's former durable subscription), so the gateway has no event listener, no broker connection and no Progression
or Reference Data calls.

> Owned by the **cp-case-ingestion-and-material** team. This service is the strangler-fig successor for
> the CP↔Libra/GoB enforcement integration currently in the legacy WildFly context
> `cpp-context-staging-enforcement`; that context is unchanged for now and will be migrated
> incrementally. Distinct from the GOB Resulting Workstream service, which owns results→GoB + NOWs.

API contract: [`api-cp-crime-results-enforcementgateway`](https://github.com/hmcts/api-cp-crime-results-enforcementgateway).

Created from the HMCTS template
[`service-hmcts-crime-springboot-template`](https://github.com/hmcts/service-hmcts-crime-springboot-template).
Libra is reached through Azure APIM (`cp.libra.apim-base-url` / `cp.libra.apim-subscription-key`, see
`application.yaml`). At startup the service logs one line beginning `Effective configuration.` with the APIM host
(`StartupPropertiesValidator`).

**Umbrella enforcement feature flag** (`ENFORCEMENT_ENABLED`, `cp.enforcement.enabled`, default `false`; workflow
feature 008, FR-028): one switch for all CCT-1222 enforcement logic. While it is off, `POST /hearingResulted` and
`POST /confirmedHearing` answer `503` with `error: ENFORCEMENT_DISABLED` and call nothing. It is `"true"` in STE only
until go-live (`cpp-aks-deploy`; `"false"` set explicitly in the shared values); the startup line says `enforcement=on|off`.

## Hearing result to Libra — `POST /hearingResulted` (CIMD-4246)

The gateway now also has a synchronous **inbound** endpoint, `POST /hearingResulted`. It is called only by
`service-cp-crime-results-enforcementworkflow`, which holds all the business logic. The gateway is a thin
outbound connection point:

- **Contract**: `postHearingResulted` in `api-cp-crime-results-enforcementgateway`. The generated
  `EnforcementHearingApi` is implemented by `EnforcementHearingController` (both `/hearingResulted` and
  `/confirmedHearing`). Request and response schemas are copied from Libra Gateway Hearing Event API v0.4.0.
- **Flow**: validate against the contract → `LibraClient.resultHearing` → Azure APIM
  (`cppi-v4`, operation `libra-hearingresulted`, `Ocp-Apim-Subscription-Key`) → Libra `POST /hearing/result`.
  Libra's `HearingResultedResponse` is returned **semantically unchanged**: null fields are left out, unknown
  fields are dropped, and timestamps are normalised. Absent optional blocks are never sent as JSON nulls.
- **Responses**: `200` Libra's body; `400` payload doesn't match the contract (`error: INVALID_PAYLOAD`); `415`
  wrong content type. Since workflow feature 008 (CIMD-4635) a Libra failure is answered by its **failure kind**, so
  the workflow knows whether it may send again; Libra's own status and error code stay in `details.libraStatus` /
  `errorCode` / `errorDescription` (`libraStatus` null = no response):
  - `503` `LIBRA_NOT_DELIVERED`: Libra certainly did not get it (connection never opened, TLS handshake failed, or
    Libra/APIM answered 429 or a 5xx other than 504);
  - `422` `LIBRA_REJECTED`: Libra or APIM refused it (4xx other than 429, or a 3xx, not followed);
  - `504` `LIBRA_OUTCOME_UNKNOWN`: no answer in time, the connection broke after sending, or APIM answered 504 (its
    35 s timeout comes before this gateway's 40 s, while a slow Libra may still process it): Libra may have it;
  - `502` `LIBRA_INVALID_RESPONSE`: Libra answered 2xx with an empty or invalid body (it processed the request;
    `/hearingResulted` only);
  - `503` `ENFORCEMENT_DISABLED`: the enforcement feature flag is off (below).
  No retries: the workflow retries or parks (contract `api-cp-crime-results-enforcementgateway` 0.3.0). Unknown request fields are dropped, and the request's
  `uniqueItems` / `additionalProperties: false` aren't enforced (workflow research.md open item 16).
- **Timeouts** (`cp.libra.connect-timeout-ms` 5000 / `cp.libra.read-timeout-ms` 40000, env
  `LIBRA_CONNECT_TIMEOUT_MS` / `LIBRA_READ_TIMEOUT_MS`): part of a budget where each hop gives up before
  its caller. APIM forward 35s < gateway 40s read; gateway 45s total < the workflow's 50s read. These
  also apply to the `confirmedHearing` call.
- **APIM**: the `libra-hearingresulted` operation and a body-returning mock are requested in
  [`docs/LibraApimMockPolicy.md`](docs/LibraApimMockPolicy.md).
- **Access control**: there is no request authentication in iteration 1. The endpoint must be reachable
  only from the enforcement workflow: see [`docs/InboundAccess.md`](docs/InboundAccess.md) (required
  before any deployment beyond local). Service-to-service bearer auth (the PCR Entra pattern) is a later
  step, pending the tech lead's decision.
- **Logging**: `caseUrn` and the outcome only. The payloads carry defendant PII and bank details and are never logged.

## Tech stack

- **Java 25**, **Spring Boot 4**, **Gradle**
- Observability: Spring Boot Actuator, OpenTelemetry, Prometheus
- Hosting: Azure (App Insights, ACR/AKS via the ADO mirror pipeline)

## Prerequisites

- ☕️ **Java 25 or later** on your `PATH`
- ⚙️ **Gradle** (the wrapper pins the version — `gradle/wrapper/gradle-wrapper.properties`)

```bash
java -version
gradle -v
```

## Build & test

```bash
gradle build      # compile + checks + unit/integration tests
gradle test       # unit and integration tests only
```

### Integration test scenarios

The integration tests need no external services: `POST /hearingResulted` and `POST /confirmedHearing` are called
through MockMvc, and WireMock stands in for APIM. Most `/hearingResulted` cases are data-driven: **add a folder, not
test code**. Folders run in name order, and an unknown field in a `scenario.json` fails the test.
`ConfirmedHearingGatewayIntegrationTest` covers the forward (200, 202, 400, 415, and each failure kind: 400/401/302 →
422, 429/500/503 → 503, no answer → 504; no retry); `HearingResultedApimUnreachableIntegrationTest` covers APIM
unreachable → 503 on both endpoints.

**`src/test/resources/scenarios/hearing-resulted/<NN-name>/scenario.json`** (`POST /hearingResulted`)

| Field | Meaning |
|---|---|
| `description` | What the scenario proves |
| `request` | Optional. `set` (JSON pointer → value) and `remove` (JSON pointers) edit `hearingresulted/request.json`; `text` sends a raw body instead; `contentType` defaults to `application/json` |
| `apim` | APIM's reply: `status`, then one of `bodyResource` (a test resource), `body` (JSON) or `bodyText`, and optional `delayMs` (over 1000 ms times out) and `headers`. Omit it when the request must not reach APIM |
| `expected.status`, `expected.apimCalls` | Required: the HTTP status returned and the number of APIM calls |
| `expected.error`, `expected.details` | For non-200: the `error` code, and `details` fields that must be equal (`null` included). Without `error`, the response must have no body (e.g. 415) |
| `expected.response` | For a 200 that is only semantically equal to APIM's body (unknown fields dropped, timestamps normalised): the exact body expected instead |

The runner always checks that APIM receives the request unchanged (array order aside: `nowsDataItems` is a set) with the subscription key, that the
response is valid against the contract (`HearingResultedResponse` for 200, `ErrorResponse` otherwise),
that a 200 is APIM's body unchanged, and that the fixtures' PII and bank details are never logged.

### Static analysis (PMD)

```bash
gradle pmdTest
```

## CI/CD

GitHub Actions workflows live in `.github/workflows`:

- `ci-draft.yml` — build/verify on PRs and branch pushes.
- `ci-released.yml` — on a **published GitHub Release** (`release: [published]`), publishes the
  artefact and triggers the Docker build/deploy via `ci-build-publish.yml` (with a Trivy image scan
  and a release-notes appender that records the published image coordinates).
- `code-analysis.yml`, `codeql.yml`, `secrets-scanner.yml`, `auto-merge-dependabot.yml`.

`main` and `team/*` branches are protected and require at least one approving review.

## Contributing

See [CONTRIBUTING.md](.github/CONTRIBUTING.md). Branch naming: `team/<topic>`.

## License

MIT — see [LICENSE](LICENSE).
