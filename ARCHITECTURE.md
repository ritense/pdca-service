# PDCA app — Architecture

**This document is the single source of truth for the design and workings of
the PDCA app.** Every change to a feature, endpoint, data model, integration,
configuration or flow updates it in the same change. Setup and operation
live in [`README.md`](./README.md); the GZAC case definitions in
[`gzac/case-definitions/README.md`](./gzac/case-definitions/README.md), the
GZAC system processes in
[`gzac/system-processes/README.md`](./gzac/system-processes/README.md), the
local GZAC dev setup in
[`gzac/dev-setup/README.md`](./gzac/dev-setup/README.md) and the
register plugins in [`plugins/README.md`](./plugins/README.md).

**Part 1 — Design core:** [1 Purpose](#1-purpose-and-context) ·
[2 Principles](#2-principles) ·
[3 Components](#3-components-and-responsibilities) ·
[4 Trust model](#4-trust-model) · [5 Data ownership](#5-data-ownership) ·
[6 Main flows](#6-main-flows) ·
[7 Failure and idempotency](#7-failure-and-idempotency-model) ·
[8 Platform dependencies](#8-platform-dependencies)<br/>
**Part 2 — Reference:** [9 API surface](#9-rest-and-data-api-surface) ·
[10 Overlay data model](#10-overlay-data-model) ·
[11 Configuration](#11-configuration) ·
[12 GZAC configuration](#12-gzac-configuration-as-code) ·
[13 Frontend](#13-frontend-surfaces-and-ui-behaviour) ·
[14 Maintaining this document](#14-maintaining-this-document)

# Part 1 — Design core

## 1. Purpose and context

The PDCA app supports plan management along the Plan-Do-Check-Act cycle for
the plans of an inwoner (Werk & Participatie) or an object. It is an
**overlay** on Maykin's Common Ground registers, which are the system of
record for all plan data:

[Open Plan](https://github.com/maykinmedia/open-plan) (plannen with their
subject, positie, hoofddoel, subdoelen and evaluaties; Plannen API v1),
[Open Product](https://github.com/maykinmedia/open-product) (the producttypen
catalog and the products that are a plan's instruments; Producttypen API v1
and Producten API v1, Open Product 1.10 or later),
[Open Klant](https://github.com/maykinmedia/open-klant) (contactmomenten as
klantcontacten; Klantinteracties API v1),
[Open Organisatie](https://github.com/maykinmedia/open-organisatie) (the
medewerkers a plan's betrokkenen refer to; Organisatie API v0) and the
[Objecten API](https://github.com/maykinmedia/objects-api) (the verzoeken by
which a product is requested; Objects API v2).

The app runs inside **Valtimo/GZAC** as an external plugin of the *URL app*
kind: GZAC discovers it by URL, embeds its React bundles as sandboxed iframes
(case tabs, a task form, an admin page and a side panel), runs the dossiers
and processes around the plans, makes the app's documents (the
evaluatieverslag, with the Epistola Document Suite) and brokers the app's
access to the registers through plugin contracts. The app is one Spring Boot service
(Kotlin, Spring Boot 3.5, JDK 21, port 7500) with its own PostgreSQL
database for the overlay: only what the registers do not model.

## 2. Principles

1. **The registers are the source of truth**, in their native shape (Dutch
   camelCase, their own status values — plan `concept`/`vastgesteld`/…,
   subdoel `gepland`/`gestart`/…, product `gereed`/`actief`/… (§5.2) —,
   `{count, results}`). The bundles read them through a thin register proxy
   that passes paths, bodies and status codes through unchanged.
2. **The overlay is minimal and keyed by register uuid**: no copies of
   register data, only what the registers cannot hold, and links (§5).
3. **Registers only through GZAC's register plugin contracts.** The app holds
   no register URL or credential; every register call is a call of that
   register's contract (`nl.ritense.<register>@2`) (§3.3).
4. **Cross-register references are URNs**
   (`urn:pdca:<component>:<resource>:<id>`), formatted and parsed only by
   `PdcaUrn` in the backend and `frontend/src/shared/urn.ts`. Kinds: persoon
   (`urn:pdca:brp:persoon:<bsn>`), object
   (`urn:pdca:objecten:object:<id>`, a subject's `ruimtelijkObject`), klant
   (`urn:pdca:openklant:klant:<bsn>`, a subject's `klant`), medewerker
   (`urn:pdca:openorganisatie:medewerker:<uuid>`, a plan's `eigenaar`),
   producttype (`urn:pdca:openproduct:producttype:<code>`), product
   (`urn:pdca:openproduct:product:<uuid>`, in a subdoel's `producten`),
   facetwaarde (`urn:pdca:openproduct:facetwaarde:<uuid>`, in a
   subdoeltype's `facetten`), contactmoment
   (`urn:pdca:openklant:klantcontact:<uuid>`, in a plan's `contactmomenten`
   and an evaluatie's `contactmoment`) and dossier
   (`urn:pdca:gzac:dossier:uuid:<documentId>`, a plan's `tsaverwijzing` and
   a product's `aanvraag_zaak_urn`). The formats are stored in the
   registers and do not change.
5. **The backend owns the business rules.** Everything that spans several
   objects or carries a rule is a backend use case; the browser writes only
   the single-object edit the access policy allows (§9.2).
6. **One owner per lifecycle.** An instrument is created and ended by its
   instrument dossier only (§6.2); an actie with a GZAC task is completed
   by that task only (§6.8); plan and subdoel statuses change only through
   the backend's use cases (§6.3), and live in Open Plan only.
7. **GZAC dossiers drive processes.** Plan = plan dossier (1:1, created
   together, §6.1); every requested product runs in its own instrument
   dossier (§6.2); every actie is a task of a building block on the plan
   dossier (§6.8); a document is made by a GZAC system process the app
   starts on the plan dossier (§6.6). The app runs no process of its own.
8. **Trust is explicit**: a request is signed by GZAC, a user's call through
   `/data`, or a public file; everything else is refused (§4).
9. **No outbound HTTP inside a database transaction; every multi-step use
   case is safe to repeat** (§7).
10. **Configuration as code, without environment values**: case
    definitions, building blocks and system processes are versioned zips
    in `gzac/`, the document
    templates an Epistola catalog; configuration UUIDs and objecttype URLs
    are resolved at import or read from the registers (§12).

## 3. Components and responsibilities

```mermaid
flowchart LR
    subgraph GZAC["GZAC (8080)"]
        UI["GZAC console<br/>(tabs / tasks / admin / side panel)"]
        ENGINE["process engine<br/>+ Verzoek and Epistola plugins"]
        BROKER["contract broker<br/>/api/v1/plugin-contract/call"]
    end
    subgraph APP["pdca-app (7500)"]
        FE["React bundles<br/>(sandboxed iframes)"]
        API["/data + REST handlers<br/>host API /api/host/*"]
        DB[("PostgreSQL overlay (7503)")]
    end
    subgraph HOST["Valtimo plugin host"]
        OPP["openplan plugin (Wasm)"]
        OPRP["openproduct plugin (Wasm)"]
        OKP["openklant plugin (Wasm)"]
        OBJP["objecten plugin (Wasm)"]
    end
    OP["Open Plan (7501)"]
    OPR["Open Product (7502)"]
    OK["Open Klant (7504)"]
    OBJ["Objecten API (GZAC stack)"]
    OF["Open Formulieren (7505)"]
    EPS["Epistola Suite (4000)"]

    UI -- "iframe + postMessage" --> FE
    FE -- "proxyRequest (postMessage)" --> UI
    UI -- "/data + user token" --> API
    API --> DB
    API -- "contracts nl.ritense.*@2<br/>(serviceToken)" --> BROKER
    BROKER -- "bound provider" --> OPP
    BROKER -- "bound provider" --> OPRP
    BROKER -- "bound provider" --> OKP
    BROKER -- "bound provider" --> OBJP
    OPP --> OP
    OPRP --> OPR
    OKP --> OK
    OBJP --> OBJ
    OBJ -. "notification via Open Notificaties" .-> ENGINE
    FE -. "new tab (form route)" .-> OF
    OF -- "prefill object, verzoek" --> OBJ
    API -- "serviceToken (granted endpoints)" --> GZAC
    ENGINE -- "plugin actions + configuration push<br/>(HMAC-signed)" --> API
    ENGINE -- "document process" --> EPS
```

### 3.1 App backend (`src/main/kotlin/com/ritense/pdca/`)

| Package | Responsibility |
|---|---|
| `config/` | Spring configuration: `PdcaProperties` (`pdca.*`), the security filter chain `SecurityConfig` (§4), the register RestClients (`RegisterClientConfig`), the serviceToken cipher (`ServiceTokenCipher`), startup info |
| `domain/` | JPA entities of the overlay (§10), `ServiceTokenConverter`, `PdcaUrn` (§2) and `Bsn` (elfproef) |
| `plugin/` | The URL-app contract towards GZAC: manifest and host API (`PluginHostController`), bundle files (`BundleController`), pushed configurations (`ConfigurationStore`), the active configuration (`GzacAccess`), plugin actions (`PluginActionController`) and the `/data` entry (`PluginDataController`) |
| `registers/` | The register descriptions (`Register`), the contract transport (`RegisterContractRequestFactory`) with its limiter (`ContractCallLimiter`), the pager (`RegisterPager`), the error mapping (`RegisterException`), the typed gateways per register (`openplan/`, `openproduct/`, `openklant/`, `openorganisatie/`, `objecten/` on `RegisterGateway`), the register proxy (`RegisterProxyController`) and the display-only stubs (`RegisterStubController`, `StubRegisterService`) |
| `repository/` | Spring Data repositories, including the atomic reserve/claim of `PlanIntakeRepository` |
| `security/` | The trust boundary (§4): `HostSignatureVerifier`/`HostSignatureFilter`, `GzacInstances`, `UserVerifier`, `PdcaUser`, `DataRateLimiter`, `DataAccessPolicy`, `PlanScope`, `PlanSlot` (the plan lock, §6.7), `DataDispatch` |
| `service/` | The use cases: `PlanIntakeService` (plan from intake) and `IntakeService` (prefill), `DossierLinkService`, `PlanStructuur` (a plan's structure in Open Plan and the way back from a positie or (sub)doel to its plan, §5.1), `ConfiguratieService` (the Open Plan configuratie of a plan case type and its types), `InstrumentAanvraagService` (verzoeken), `IngeplandInstrumentService` (ingeplande instrumenten and the job that requests them) and `InstrumentActionService` (plugin actions), `PlanConcept` (whether a plan is in concept), `PlanLifecycleService`, `DoelLifecycleService`, `InstrumentLifecycleService` (instruments as products, and the reconciliation that starts subdoelen), `PlanOverlayService`, `ContactmomentService` and `KlantcontactService`, `EvaluatieService` (the evaluaties in Open Plan), `EvaluationSessionService`, `DocumentAanvraagService` (document requests and their plugin actions) and `DocumentGegevensService` (the data snapshot of a document), `PlanNamenService` (the inwoner and casemanager of a plan by name), `BetrokkeneService` and `MedewerkerService` (the medewerkers of Open Organisatie, §6.9), `ActionService` and `ActieTaakService` (an actie as GZAC task), `PhaseConfigService`, and `GzacClient` (all GZAC calls) |
| `web/rest/` | REST resources under `/api/v1/pdca/*` and `/api/v1/admin/*` (§9) and `ErrorResponseAdvice` (§7) |

Controllers only map HTTP to service calls; the rules live in the services.

### 3.2 React bundles (`frontend/`)

Six bundles, one per GZAC surface (§13): three case tabs, the PDCA Beheer
page, the create-plan task form and the evaluation side panel. Vite builds
them into `src/main/resources/static/bundles/react/`; `./gradlew build`
runs that build before packaging, so the jar always carries them, and
`BundleController` serves them at `/plugins/pdca/{version}/bundles/*`. A
bundle fetches nothing but its own files from the app and nothing from third
parties; every API call goes through the GZAC host to `/data` (§4.4).

A bundle paints itself like the GZAC around it. The host sends which Carbon
theme it runs (white, g10, g90 or g100) over the bridge, and `PdcaRoot`
applies it. The brand colours cannot travel the same way: GZAC writes the
`--vcds-color-*` ramp an administrator sets under *Appearance* as inline
styles on its own document, which a sandboxed iframe cannot read. So the app
reads the ramp from GZAC (`GET /api/v1/admin-settings/accent-colors`, a
granted endpoint) and the bundle applies it to its own root. Both ends are
optional: without the grant, or when GZAC does not answer, `gzac-theme.css`
keeps GZAC's default ramp, which it maps onto Carbon's interactive, link,
focus and button tokens the way the Valtimo frontend does.

### 3.3 Register plugins and contracts (`plugins/`)

Each register has its own contract and its own external plugin, a Wasm
plugin on a Valtimo plugin host that holds the register URL and token (its
only egress target) and makes the HTTP request. Each contract offers exactly
the resources and operations the app uses:

| Register | Contract | Plugin | API path | Resource: operations |
|---|---|---|---|---|
| Open Plan | `nl.ritense.openplan@4` | `openplan` | `/plannen/api/v1` | `plan`, `positie`, `doel`: list, get, create, update; `evaluatie`: list, create, update; `subdoel`: list, get, create, update, delete; `subject`: get, create; `doeltype`, `subdoeltype`, `positietype`, `evaluatietype`, `configuratie`: list |
| Open Product | `nl.ritense.openproduct@3` | `openproduct` | `/producttypen/api/v1`; `producten` under `/producten/api/v1` | `producttypen`: list, get; `acties`: list; `facettypen`: list; `producten`: list, get, create, update |
| Open Klant | `nl.ritense.openklant@2` | `openklant` | `/klantinteracties/api/v1` | `klantcontacten`: list, get, update; `maak-klantcontact`: create; `partijen`: list, create |
| Open Organisatie | `nl.ritense.openorganisatie@1` | `openorganisatie` | `/organisatie/api/v0` | `medewerkers`: list, get; `organisatorische-eenheid`: list (read-only; listings take only `page` and `pageSize`) |
| Objecten API | `nl.ritense.objecten@2` | `objecten` | `/api/v2` | `objects`: list (the configured verzoek objecttype), create (the verzoek objecttype and, when configured, the prefill objecttype) |

The five plugins (`openplan` 4.0.0, `openproduct` 3.0.0, `objecten` 2.1.0, `openklant` 2.0.0, `openorganisatie` 1.0.0) share one core (`plugins/register-core/`):
the contract handler and the configuration screen. A plugin is its manifest
plus a `RegisterSpec` (contract, API path, configuration properties and the
allowlist), so a request outside the allowlist is refused in the plugin
before it leaves the plugin host. A resource may live under another API of
the same register (`ResourceRule.apiPath`, as the producten of Open
Product): the plugin calls it there, and the app's `Register` names the
same path per resource (`resourceApiPaths`), so a request reaches a
resource only under its own API path. A contract that loses a resource gets a
new major (`nl.ritense.openplan@4` is the contract on Open Plan's Plannen
API v1). `RegisterContractFootprintTest` keeps the
allowlists exactly as wide as the app's use: it calls every public gateway
method against a recording transport, translates the register proxy routes
(§9.2) the same way, and fails when the app uses a resource, operation or
query parameter a plugin does not allow, or a plugin allows an operation the
app never uses. The `objecten` plugin adds
`type=<verzoek objecttype>` to every listing and creates only objects of the
verzoek objecttype or its optional prefill objecttype (§6.2, the form
route), so its Objecten API token serves nothing else. Build,
error codes and installation: [`plugins/README.md`](./plugins/README.md).

Inside the app:

- **One transport per register.** Each register has one RestClient
  (`openPlanRestClient`, …) with the placeholder base URL
  `http://<register>.contract` and a `RegisterContractRequestFactory`, so
  code issues ordinary register API requests. The factory maps a request
  onto an operation by path and query only (so the registers' absolute
  `next` links work too): GET on a collection `list`, GET on
  `/<resource>/<uuid>` `get`, POST on a collection `create`, PATCH on an
  object `update`, DELETE on an object `delete`, with payload
  `{resource, uuid?, query?, body?}`; any other shape is a local 400. It
  posts the call to `POST /api/v1/plugin-contract/call` with the active
  configuration's serviceToken; GZAC resolves the bound provider from it.
- **Responses are reproduced.** The plugin answers `{status, body}` with the
  register's own status and body, also for 4xx/5xx, and the factory turns
  that back into an HTTP response, so `invalidParams` and 404s arrive as
  from the register itself.
- **Typed gateways.** Services reach a register only through its gateway
  (`OpenPlanGateway`, `OpenProductGateway`, `OpenKlantGateway`,
  `ObjectenGateway`): encoded URIs, typed DTOs in the register's shape,
  server-side filters where the register has them. Only the proxy uses the
  RestClients directly.
- **Binding.** The administrator binds each contract when activating the
  PDCA configuration in GZAC (preselected when exactly one provider exists);
  GZAC pushes the bound contracts as `grantedContracts`, so the app tells
  "register not bound" from "GZAC unreachable" without calling GZAC.

### 3.4 GZAC

- **Host.** GZAC discovers the app at `GET /api/host/plugins` (manifest:
  plugin `pdca`, "PDCA Planbeheer", version `0.2.0`, capabilities
  `gzac_api` and `frontend_data`, granted endpoints, contracts, bundles and
  actions), pushes configurations and announces its frontend origins
  (§4.3), embeds the bundles and relays their API calls to `/data` (§4.4).
- **Contract broker** (§3.3) and **process engine**: the case definitions
  in `gzac/` (§12) run the intake, the plan dossier and the instrument
  dossier, which calls back with the plugin actions `aanmaak-instrument` and
  `update-instrument`; GZAC's Verzoek plugin turns a verzoek into an
  instrument dossier (§6.2). The building block `pdca-taak` (§12), started
  by the app on a plan dossier for every new actie, is its task and calls
  back with `actie-taak-gestart` and `actie-gereed` (§6.8). The global
  system process `pdca-document` (§12), started by the app on a plan
  dossier, makes a document with GZAC's Epistola plugin and calls back with
  `document-aanvraag-ophalen` and `document-gereed` (§6.6).
- **Configuration properties.** The PDCA configuration in GZAC has two
  properties of its own (manifest `configurationSchema`, pushed with the
  configuration, §4.3): `documentProces` ("Documentproces"), the key of the
  GZAC process that makes documents (default `pdca-document`; blank switches
  document generation off), and `formulierenUrl` ("Open Formulieren"), the
  address of Open Formulieren. The latter is marked `x-external-link` in
  the manifest: GZAC lets the plan page open a form of a `formulier`
  product in a new tab only within that address (§6.2, §13.2); the app
  itself never reads it. Blank: the page shows the form's link to copy.
- **GZAC API for the app.** The app calls GZAC with the pushed serviceToken,
  limited to the endpoints the manifest grants
  (`PluginHostController.GRANTED_ENDPOINTS`, the single source):

  | Endpoint | Used for |
  |---|---|
  | `POST /api/v1/process-document/operation/new-document-and-start-process` | create the plan dossier |
  | `GET /api/v1/document-definition/*` | the case definition version tag of a case type |
  | `GET /api/management/v1/document-definition` | the case-type lists of PDCA Beheer; with the user's token, the admin check |
  | `GET /api/v1/document/*` | read a dossier (intake, plan dossier existence, the dossier type behind `aanmaak-instrument`); with the user's token, dossier access |
  | `GET /api/management/v1/case/*` | the dossier content when `/api/v1/document/*` omits it (GZAC without `valtimo.includeDocumentContentInResponse`) |
  | `POST /api/v1/document-search` | find the plan dossier of a plan (case type + `planId`) before creating one |
  | `POST /api/v1/process-document/operation/modify-document-and-start-process` | start the document process on the plan dossier (§6.6) |
  | `GET /api/management/v1/case-definition/*/version/*/startable-item` | the task building block a plan case type links, with its process definition (§6.8) |
  | `GET /api/management/v1/case-definition/*/version/*/startable-item/*/version/*/properties` | that building-block link's mappings |
  | `PUT /api/management/v1/case-definition/*/version/*/startable-item/*/version/*` | map the PDCA plugin to the active configuration on that link |
  | `GET /api/v1/process-definition/*/start-form` | the building block's start-form link |
  | `POST /api/v1/process-link/*/form/submission` | start the building block on the plan dossier through its start form |

  The dev values of the local GZAC setup (`gzac/dev-setup/dev-values.json`)
  repeat these grants and the configuration properties;
  `GzacConfigurationTest` fails when its grants, properties, contract
  bindings or register plugin properties and capabilities differ from what
  the app and the plugins declare, and when the case definitions, building
  blocks or system processes drift from the manifest: a process link's
  action, properties or result mapping not declared (or the action not
  handled by `PluginActionController`), a tab or process link naming
  another plugin, plugin version, configuration or an undeclared bundle, a
  building block's PDCA link naming a configuration, a PDCA action of a
  system process not run as an asynchronous job with retries, a building
  block or system process zip that differs from its source, a case
  definition or building block whose directory, `versionTag` and BPMN
  version tag disagree on its version, or a plan case type whose link to
  the task building block or `/bouwblokStart` does not carry the start
  data the app submits.
- **Manifest versioning.** The manifest keeps version `0.2.0` when its
  footprint changes: GZAC pins a hash of the manifest and asks the
  administrator to review and accept the change, after which the existing
  configuration, its tabs and process links keep working; GZAC binds a newly
  declared contract itself when exactly one provider exists. Until the
  administrator has accepted a newly granted endpoint (such as the document
  search) the app's calls to it are refused, and the use case that needs it
  answers 502 asking for exactly that; a document process that cannot be
  started leaves its verslag MISLUKT (§6.6).

## 4. Trust model

### 4.1 Callers and routes

Every request the app accepts is **signed by GZAC**, a **user's call through
`/data`**, or a **public file**. Everything else is refused by
`SecurityConfig`: 401 without credentials, 403 outside the caller's reach.

| Caller | Route | Authenticated by | Authorized by |
|---|---|---|---|
| GZAC backend | `/api/host/**`, `POST /plugins/pdca/{version}/actions/{key}` | HMAC signature with the host secret (§4.2) | the signature; a push or announcement also by the allowed base URLs; an action also by the active configuration |
| GZAC frontend, for a bundle | `POST /plugins/pdca/{version}/data` | the user token in the body, introspected at GZAC | the active configuration, the rate limit and the access policy (§4.4) |
| Browser | `GET /plugins/pdca/{version}/bundles/**`, `GET /plugins/pdca/{version}/plugin-manifest` | — (public) | — |
| GZAC health poll | `GET /health` | — | — |
| Anyone, any other path (including `/api/v1/**` and the register proxy called directly) | — | 401 | — |

The REST handlers under `/api/v1/**` and the register proxy are reachable
only through an internal forward that `/data` makes for a verified user
(§4.4). In the other direction the app calls GZAC with the pushed
**serviceToken** for its own work (granted endpoints and contract calls)
and with the **user's token** for every question about the user.

### 4.2 GZAC's signature

GZAC signs every call to the app except the health poll with
`X-Valtimo-Signature`: lowercase hex HMAC-SHA256 over
`{METHOD}\n{path}\n{timestamp}\n{sha256-hex(body)}`, with the ISO-8601
timestamp in `X-Valtimo-Timestamp`; the path is without query string.
`HostSignatureFilter` reads the body once (at most 1 MB, else 413), verifies
it against exactly those bytes and hands them on to the controller. It
compares in constant time, accepts a timestamp within
`pdca.host.signature-tolerance` (5 minutes) of its own clock and refuses a
signature it already accepted for a state-changing request (a replay; the
memory is per replica). A missing or wrong signature is a bare 401; the app
logs method, path and reason, never the signature.

The key is `pdca.host.secret` (`PDCA_HOST_SECRET`, at least 16 characters,
else the app does not start): the secret entered for the PDCA integration in
GZAC. Its default `dev-only-insecure-secret` is the documented local-dev
secret (also the dev descriptor's default); the app logs a WARN at startup
while it is in use.

### 4.3 Configurations, GZAC instances and GZAC access

- **Configuration push.** When a PDCA configuration is created or saved, and
  on every discovery poll, GZAC pushes `configId`, `serviceToken`,
  `gzacBaseUrl`, `title`, properties, event subscriptions and
  `grantedContracts` to `POST /api/host/configurations/{configId}`. The app
  persists it (`StoredPluginConfiguration`), logs configId, title, GZAC host
  and granted contracts only, and never returns the token
  (`GET /api/host/configurations` lists configurations without it).
- **The serviceToken at rest** is encrypted with AES-256-GCM
  (`ServiceTokenConverter`; stored as `v1:` + base64 of IV and ciphertext),
  with a key derived by PBKDF2-HMAC-SHA256 from `pdca.encryption.secret`
  (`PDCA_ENCRYPTION_SECRET`; the local-dev default triggers a startup WARN).
  A stored token that does not decrypt (another secret) reads as absent
  until GZAC's next push.
- **The active configuration.** Exactly one pushed configuration is used,
  and which one never depends on push order (`GzacAccess`,
  `ActiveConfigurationSelector`): `pdca.gzac.configuration-id`
  (`PDCA_GZAC_CONFIGURATION_ID`) names it; without that property GZAC must
  have pushed exactly one configuration with a serviceToken. None, a named
  one not pushed, or several without a name make every GZAC and register
  call answer 503 with the reason (several also log an ERROR naming the
  configIds). `/data` and the plugin actions accept only calls for the
  active configuration.
- **GZAC address.** The pushed `gzacBaseUrl` is GZAC's server-to-server
  callback URL; `pdca.gzac.base-url` (`GZAC_URL`, no default) overrides it
  where the app sees GZAC under another address (the compose container via
  `host.docker.internal`). The app holds no GZAC credentials of its own.
- **Pinning GZAC.** With `pdca.gzac.allowed-base-urls`
  (`PDCA_GZAC_ALLOWED_BASE_URLS`) set, a push or announcement naming another
  `gzacBaseUrl` is refused (403), so even a holder of the host secret cannot
  point the app at another GZAC.
- **Instance announcements.** GZAC announces itself with
  `PUT /api/host/gzac-instances` (`{gzacBaseUrl, frontendOrigins}`) on
  registration and every discovery poll; the app keeps those origins in
  memory (`GzacInstances`, at most 20 per instance) and adds them to the
  configured `pdca.gzac.frontend-origins` (§4.6).

### 4.4 A call through `/data`, end to end

1. The bundle posts `proxyRequest {correlationId, target: "plugin", method,
   path, query, body}` to its parent window (bridge `pluginData`).
2. GZAC's frontend accepts it only from its own iframe and posts
   `{configurationId, method, path, query, body, context, userToken}` to
   `{app}/plugins/pdca/{version}/data` — a cross-origin `fetch` from the
   GZAC frontend's origin. The user token is a downscoped token GZAC mints
   per user and configuration (at most 15 minutes, refreshed by GZAC); it
   never enters the iframe. `context` is the surface's context (dossier,
   case type). GZAC passes the answer's status and body back unchanged.
3. `PluginDataController` refuses a query string of its own or an unreadable
   body (400), a body over 1 MB (413), no active configuration (503), a
   call for another configuration (403) and a missing token (401).
4. `UserVerifier` answers from its cache, keyed by the token's SHA-256: a
   verified user for at most 60 seconds and never beyond the token's
   expiry, a refused token for 30 seconds (401 without asking GZAC). Only
   on a miss does the call cost an introspection, and only then is it
   counted against the **introspection buckets** — first its client
   address's, then the configuration's (429 over either, before GZAC is
   asked). The token is then introspected at
   `GET {gzac}/api/v1/external-plugin/user-token/introspect`
   (`{subject, configurationId, expiresAt}`, no roles). A refused or expired
   token, or one for another configuration, is a 401; an unreachable GZAC a
   503 — every check fails closed. Then every call of the verified user is
   counted against the **user's bucket**.
5. `DataAccessPolicy` matches the call against its route table: method, a
   path of plain segments (no `.`/`..`, nothing encoded) and only that
   route's query parameters. No match is a 403. The route resolves to a
   requirement — any user, admin, or "can read these dossiers"
   (`PlanScope`) — which `UserVerifier` checks (§4.5). A route that changes
   a locked part of a plan names that plan, and `PlanSlot` refuses the call
   (409) unless the plan is in concept or the user evaluates it (§6.7).
6. The controller forwards the call inside the servlet container to its
   path, with the call's method and JSON body and none of the browser's
   headers, as the verified user (`PdcaUserAuthentication`, read by handlers
   through `CurrentUser`), marked with a `DataDispatch`. Only such a forward
   passes `SecurityConfig` to `/api/v1/**` and the register proxy. The
   handler's status and body are the answer of `/data`.

**Rate limit** (`DataRateLimiter`): token buckets, each holding at most its
limit and refilling at that limit per window (`pdca.data.rate-limit`, per
minute by default; 0 switches a bucket off). Over a limit: 429 with
`Retry-After` and the Dutch `detail` "Te veel aanvragen; probeer het over
een moment opnieuw".

| Bucket | Counts | Default |
|---|---|---|
| per client address | calls that cost an introspection (token not cached) | 300 |
| per configuration | the same calls, all addresses together | 6000 |
| per user | every call of a verified user | 600 |

The configuration id is visible to every GZAC user, so anyone can post
`/data` calls with made-up tokens. Such a flood is answered from the
refused-token cache when it repeats a token, stops at its own address's
bucket when it does not, and can at most use up the configuration's
introspections: users whose token is cached are not counted there and keep
working; only tokens new in that window wait. The client address is the
TCP peer, or behind a reverse proxy the browser's address from the
proxy's `X-Forwarded-For` (`SERVER_FORWARD_HEADERS_STRATEGY=native`, the
chart's default); behind a proxy without it all browsers share the proxy's
bucket. The buckets live in memory per replica, so with several replicas
the effective limit multiplies.

### 4.5 Who may do what

The complete route table is in §9.2. In short:

- **Any verified user** — reference data, the display stubs and the user's
  own evaluation session (whose handlers act for that user only).
- **Plan data** — the user must be able to read the plan's dossier.
  `PlanScope` resolves the target to its plan(s) — a subject through the
  overlay's subject index; a positie, (sub)doel or instrument through its
  overlay row, else up the register structure (`PlanStructuur`, §5.1; an
  instrument through the subdoel whose `producten` list it); a
  contactmoment, actie, betrokkene, evaluation session, document request or
  ingepland instrument through the overlay; an upsert also through the
  `planUuid` in its body — and each plan to its dossier
  (`plan_details.dossier_id`). No dossier, no access (403).
- **Dossier routes** — the plan of a dossier, the prefill, plan creation and
  an evaluation start check the dossier they name.
- **PDCA Beheer** — GZAC administrators. The introspection carries no roles,
  so the user's token asks
  `GET /api/management/v1/document-definition?page=0&size=1`, which GZAC
  opens only to `ROLE_ADMIN`.
- **Dossier access** is asked as the user (`GET /api/v1/document/{id}` with
  the user token, so GZAC applies the user's PBAC; 4xx is no access, an
  outage 503). Granted access is cached per (user, dossier) for 2 minutes,
  the admin answer per token for at most 5 minutes.
- **Register proxy** — only the reads the bundles make and one
  field-checked single-object edit (the toelichting bij het hoofddoel);
  every write with a business rule is a backend use case without proxy
  route.
- **Plan lock** — on top of plan access, the locked parts of a plan past
  its concept status change only in the user's own evaluation of it (§6.7).

### 4.6 Browser headers

- **Framing**: CSP `frame-ancestors` lists the GZAC frontend origins —
  `pdca.gzac.frontend-origins` (`PDCA_GZAC_FRONTEND_ORIGINS`, default
  `http://localhost:4200`) plus the announced ones; `'none'` when there are
  none. There is no `X-Frame-Options`.
- **CORS**: `/data` answers CORS to those same origins (POST,
  `Content-Type`, no credentials); the bundle files and the manifest to `*`
  (GET), because the sandboxed iframe loads its scripts, styles and fonts
  with `Origin: null` and the GZAC frontend reads the manifest. No other
  path answers CORS.
- **No ambient credentials**: no sessions or cookies, so CSRF has nothing to
  abuse; every state-changing request carries a signature or a user token
  in its body.

### 4.7 Secrets

| Secret | Source | In the app |
|---|---|---|
| Host secret | entered for the PDCA integration in GZAC | `PDCA_HOST_SECRET`; verifies GZAC's signatures |
| serviceToken | pushed by GZAC with the configuration | encrypted at rest with `PDCA_ENCRYPTION_SECRET`; the app's own GZAC and contract calls |
| User token | minted per user by GZAC's frontend, sent with every `/data` call | in memory only; caches keyed by its hash |
| Register URLs and tokens | the register plugin configurations in GZAC | never |

Credentials are never logged: not the serviceToken, a user token, a
signature or GZAC's answers about a user.

## 5. Data ownership

### 5.1 Who holds which fact

| Fact | Source of truth | Notes |
|---|---|---|
| Plan: naam (the titel, unique), omschrijving, status (§5.2), startdatum and einddatum, beoogde einddatum, the reason of a status change (`redenWijziging`, `toelichtingReden`: why it was closed), casemanager (`eigenaar`, medewerker URN), plan dossier (`tsaverwijzing`, dossier URN), contactmomenten (contactmoment URNs) | Open Plan | `plan.zaken` is not used |
| Subject of a plan: a persoon (`bsn`, and `klant` URN) or a fysiek object (`ruimtelijkObject` URN) | Open Plan | one per plan; indexed in `PlanDetails` |
| Positie of the subject: positietype, `naam` (the positietype's) | Open Plan | one per plan |
| Hoofddoel (the doel under the positie): doeltype, `naam` (the doeltype's), `omschrijving` (the toelichting bij het hoofddoel), status, dates, interne and externe toelichting (`notitieIntern`, `notitieExtern`) | Open Plan | one per plan |
| Subdoelen under the hoofddoel: subdoeltype, `naam` (the subdoeltype's, numbered " (2)", " (3)" when it repeats), `omschrijving`, status, `startdatum`/`einddatum` (actual) and `beoogdeStartdatum`/`beoogdeEinddatum` (planned), `toelichtingReden`, interne and externe toelichting, `producten` (the instruments as product URNs) | Open Plan | |
| Evaluaties: one per contactmoment (`contactmoment` URN), with evaluatietype, naam, datum, status and the posities, doelen and subdoelen it touched | Open Plan | written by the app (§6.5) |
| Instruments: products with naam, status, `start_datum`/`eind_datum`, producttype, eigenaar (bsn), aanvraag zaak (the instrument dossier's URN and address), hours spent (`verbruiksobject` `{"uren": n}`) | Open Product | created and ended by the instrument dossier (§6.2) |
| Reference data: domeinen, configuraties (one per plan case type, named by its `configuratieNaam`, §10.2), and per configuratie its positietypen, doeltypen (the hoofddoelen), subdoeltypen (their `facetten` are the `doelcategorie` facet values they offer products for) and evaluatietypen | Open Plan | seeded with fixed uuids (`docker/openplan/reference_data.py`) |
| Medewerkers with their functies, and the organisatorische eenheden those functies belong to | Open Organisatie | read-only; the app keeps them for a minute at a time (the directory, §6.9) |
| Producttypen, their `doelcategorie` facet values and doelgroep, the `StartInstrument` actie and parameter `startStatus`, the product statuses they allow (an instrument needs `gereed`, `actief`, `verlopen` and `ingetrokken`) and the `verbruiksobject` schema | Open Product | decide what can be requested and how (§6.2) |
| Contactmomenten (planned and taken place) with onderwerpobject and betrokkene partij; their `inhoud` is the klantbeeld entry | Open Klant | klantcontacten (§6.4) |
| Verzoeken (product requests) | Objecten API | the app keeps no record of them (§6.2) |
| Ingeplande instrumenten: a product chosen for a subdoel, not requested yet, with its startdatum | overlay `IngeplandInstrument` | deleted once its verzoek is filed (§6.2) |
| Plan ↔ plan dossier, plan ↔ intake, case type, subdoelgroep, and an index of the plan's subject (subject uuid, persoon or object, bsn or object id) | overlay `PlanDetails` | the index exists because Open Plan cannot filter plans by subject: it carries the one-active-plan rule (§6.1) and the way back from a subject to its plan |
| Progress of plan creation from an intake | overlay `PlanIntake` | reservation and lease (§6.1) |
| Voortgangsstatus and sort order of the hoofddoel and the subdoelen | overlay `DoelDetails` | Open Plan offers no voortgang over its API |
| Resultaat (behaald or gefaald), effectiveness, notes and abort reason of an instrument | overlay `InstrumentDetails` | keyed by product uuid |
| Planned date, deelnemers, actiepunten, originating evaluation of a contactmoment | overlay `ContactmomentDetails` | keyed by klantcontact uuid |
| Which medewerkers are betrokkene of a plan, and which one is the casemanager | overlay `InvolvedParty` | references by medewerker uuid, no copies (§6.9); the casemanager mirrored to Open Plan `plan.eigenaar` |
| Acties | overlay `Action` | each one a task of the building block `pdca-taak` on the plan dossier, which ends it (§6.8) |
| Evaluation sessions with their deelnemers and gespreksverslag (of any length, or why there is none), and the plan changes recorded in them | overlay `EvaluationSession`, `EvaluationChange` | the klantcontact gets only the klantbeeld entry made from the gespreksverslag (§6.4), the evaluatie in Open Plan only its status, date and the parts of the plan it touched (§6.5) |
| Generated documents (the evaluatieverslag PDF) and their requests | overlay `DocumentAanvraag` | the data snapshot only while the request is open (§6.6) |
| Document templates (catalog `pdca-documenten`, template `evaluatieverslag`) | Epistola Suite | authored in `gzac/epistola/` (§12) |
| Case configuration per case type | overlay `PhaseConfig` (§10.2) | |
| Pushed plugin configurations | overlay `StoredPluginConfiguration` | token encrypted |
| Announced GZAC frontend origins | app memory | re-announced on every poll |
| Dossiers, processes, tasks, users, PBAC, admin role | GZAC | |
| Register URLs and tokens | register plugin configurations in GZAC | |
| Subject display data (BRP persoon, object) | out of scope | display-only stubs with demo data when `pdca.display-stubs.enabled` |

**The plan's structure.** In Open Plan a plan holds one subject, the subject
one positie, the positie one doel — the plan's **hoofddoel** — and the
hoofddoel its subdoelen; the evaluaties hang under the plan. The
instruments are products in Open Product, which a subdoel lists by product
URN in `producten`. `PlanStructuur` walks this tree: down from the plan
through the overlay's subject index and the registers' filters (`positie`
by `subject__uuid`, `doel` by `positie__uuid`, `subdoel` by `doel__uuid`),
up from a (sub)doel or positie to its plan through the overlay row
(`doel_details.plan_uuid`), then its own memory of earlier answers, then
the register (subdoel → doel → positie → subject → the overlay's subject
index). These relations never change once created.

**The configuratie of a plan case type.** Each plan case type names its
Open Plan configuratie (`configuratieNaam`, §10.2); `ConfiguratieService`
resolves the name to the configuratie's uuid once and keeps it. The
configuratie's positietypen, doeltypen, subdoeltypen and evaluatietypen are
the choices a plan of that case type has: the intake checks its values
against them (§6.1), the use cases accept only those (§6.3), and the bundles
filter Open Plan's type lists on the configuratie they read with
`GET /api/v1/pdca/configuratie/{caseDefinitionKey}` (`{uuid, naam}`):
`configuraties__uuid` on the doeltypen, subdoeltypen and evaluatietypen,
and the `configuraties` a positietype lists for the positietypen, which
Open Plan cannot filter that way.

### 5.2 One status vocabulary

The status of a doel, instrument, actie, plan and contactmoment is shown with
the same words everywhere (`frontend/src/shared/labels.ts`):

| Object | Gepland | Gestart | Afgerond | Afgebroken |
|---|---|---|---|---|
| Subdoel | Open Plan `gepland` | `gestart` | `behaald` | `afgebroken`; with the toelichting why it was not achieved it is *Niet behaald* (§6.3) |
| Hoofddoel | `gepland` | `gestart` (from the plan's creation on) | `behaald` | `afgebroken` |
| Instrument | Open Product `gereed` | `actief` | `verlopen` (overlay resultaat `gefaald`: *Niet behaald*) | `ingetrokken` |
| Actie | PLANNED | IN_PROGRESS | COMPLETED | — (plus *Ter beoordeling* PENDING_REVIEW, *Afgekeurd* REJECTED, and *Vervallen* CANCELLED for a task ended as not needed) |

The **plan** has a lifecycle of its own in Open Plan: `concept` (built by
the intake, everything may still change, §6.7) → `vastgesteld` ⇄ `pauze` →
`afgerond` or `afgebroken`, and a closed plan can be reopened as
`vastgesteld` (§6.3). The tabs show it with those words; *Afgerond* and
*Afgebroken* are the same words as above.

An **ingepland** instrument — chosen for a subdoel, not requested yet
(§6.2) — is *Gepland* too, *Gepland (concept)* while the plan is in
concept; it has no Dossier button and shows the date from which it is
requested.

A contactmoment is *Afgerond* when `indicatieContactGelukt` is true,
*Gepland* (or *Verlopen* once its date passed) when it is null, *Niet
gelukt* when false.

**Voortgangsstatus** — next to its lifecycle, a running hoofddoel or subdoel
says how it is going: one of the plan case type's voortgangsstatussen
`{code, naam, betekenis}` (§10.2). The standard list:

| Voortgangsstatus | `betekenis` |
|---|---|
| *Starten* | `NEUTRAAL` |
| *Mee bezig* | `GAAT_GOED` |
| *Hetzelfde gebleven* | `LET_OP` |
| *Achteruit gegaan*, *Gestopt* | `GAAT_NIET_GOED` |
| *Behaald*, *Behaald en beter dan verwacht* | `GAAT_GOED` |

The `code` is stored in the doel's overlay row, the `betekenis` gives
colour (green, teal, magenta, red) and KPI: the Voortgang tile counts
`GAAT_GOED` as op koers, `LET_OP` and `GAAT_NIET_GOED` as vraagt aandacht,
and `NEUTRAAL` only as beoordeeld. It can only be set while the doel is
`gepland` or `gestart` in Open Plan (409 otherwise) and must be in the
plan's list (400); it never changes the register status — the voortgang
*Behaald* or *Gestopt* leaves the subdoel Gestart until it is completed or
aborted. A doel whose status was removed from the list keeps
showing it (grey).

The voortgang is explained with an **interne toelichting** (for colleagues
only) and an **externe toelichting** (may be shared with the inwoner), the
(sub)doel's `notitieIntern` and `notitieExtern` in Open Plan (at most 1000
characters each), which `PUT /doeldetails` writes there; both can be edited
with or without a status, also on a closed doel. In an evaluation (§6.5)
the externe toelichting is the reason of the recorded `VOORTGANG` change
when it changed with the voortgang, or an `EXTERNE_TOELICHTING` change of
its own on a doel without a voortgangsstatus; the interne toelichting is an
`INTERNE_TOELICHTING` change, which the evaluatieverslag leaves out
(§6.6). The intake's toelichting of a subdoel becomes its externe
toelichting (`notitieExtern`).

**Casemanager** — the betrokkene with `isPrimary`, at most one per plan
(partial unique index); a plan may have none. `BetrokkeneService` writes it
to Open Plan as `plan.eigenaar`
(`urn:pdca:openorganisatie:medewerker:<medewerker uuid>`, empty when none)
first, then updates the betrokkenen in one transaction, and sets Open Plan
back to the previous casemanager when that fails. Betrokkenen themselves
are described in §6.9.

## 6. Main flows

### 6.1 Intake → plan

A plan and its plan dossier come into existence together, in one way only:
the `create-plan` task form on the last user task of an **intake dossier**
calls `POST /api/v1/pdca/plan-intake` (`PlanIntakeService`). Plan dossiers
have no user tasks and cannot be started by hand (§12). The plan starts in
`concept`: the plan tabs can still change everything (§6.7) until the user
establishes it (`vaststellen`, §6.3).

- **Case types.** The intake case type's configuration names the plan case
  type (`planCaseDefinitionKey`) and the prefill mapping; without
  `planCaseDefinitionKey` a dossier is no intake and `POST /plan-intake`
  refuses it (400). The plan case type's configuration names its Open Plan
  configuratie (§5.1), which the plan's types come from; without one, or
  one Open Plan does not know, the call is refused (400). The plan is never
  linked to the intake dossier itself: the app creates a **new plan
  dossier** of the plan case type.
- **Prefill.** `GET /dossiers/{id}/plan-prefill` (`IntakeService`) reads the
  intake dossier's content through GZAC (no content is an explicit error)
  and maps it to a proposal, from just a bsn up to a complete plan. When it
  fails the form shows the reason and offers no plan creation. The form
  fills empty plan administration with defaults (titel "Plan – <naam>",
  startdatum today, one evaluation six weeks on).
- **One active plan per inwoner per plan case type.** `POST /plan-intake`
  refuses a person intake while one exists: the overlay's subject index
  (bsn and case type) gives the candidates, the register status decides
  (any status but `afgerond` and `afgebroken` is active). Reopening a plan
  applies the same rule.

What the call writes, in this order:

- in Open Plan the **plan** (`concept`; `naam` the titel, `omschrijving`
  the intake's toelichting, `startdatum`, `beoogdeEinddatum` from the
  intake's `streefEinddatum`, `eigenaar` the casemanager's medewerker URN),
  its **subject** (a persoon with `bsn` and `klant` URN, or a
  `fysiek_object` with `ruimtelijkObject` URN) and, with the subject, the
  plan's overlay row with the subject index;
- the **positie** of the subject (`naam` the positietype's) and under it the
  **hoofddoel** (`naam` the doeltype's, `omschrijving` the intake's
  toelichting, `gestart` from the plan's startdatum), with an overlay row
  that sorts first;
- the **subdoelen** under the hoofddoel, in request order, each named after
  its subdoeltype (" (2)", " (3)" when the type repeats; a subdoel naam is
  unique under its doel), with its overlay row: a `gepland` one with its
  beoogde startdatum (its own, else the plan's), a `gestart` one with that
  date as startdatum, an `afgerond` one `behaald` — or with resultaat
  `gefaald` `afgebroken` with the toelichting *Niet behaald* — ended today;
  each with its beoogde einddatum, its beschrijving as `omschrijving` and
  its toelichting as externe toelichting;
- the **contactmomenten** (§6.4), each with its overlay row and its
  evaluatie in Open Plan (`gepland`, or `behaald` for one that took place,
  §6.5);
- the **betrokkenen** (§6.9), the **plan dossier** and the **ingeplande
  instruments** (below).

An end date that would equal its start date is left out, here and in every
use case: Open Plan and Open Product want an end strictly after the start.

`POST /plan-intake` is **safe to repeat and never reports a half-built plan
as done**:

1. **Validate first.** Everything that can be checked is checked before the
   first write, and every problem is reported in one 400: the positie,
   hoofddoel and subdoelen against the positietypen, doeltypen and
   subdoeltypen of the configuratie (subdoelen need a hoofddoel, a
   hoofddoel a positie), statuses and resultaten, dates (a subdoel's
   beoogde einddatum against the rules of §6.3, except for an afgerond
   subdoel, and after its startdatum — without one a subdoel starts on the
   plan's startdatum; an afgerond subdoel not started in the future; an
   instrument's startdatum a valid date; form.io date values are read by
   their date part), lengths (titel ≤ 255, toelichtingen and evaluation
   notes ≤ 1000, the registers' limits), the status of each evaluation
   (`gepland` or `afgerond`), the betrokkenen (medewerkers Open Organisatie
   knows, each once), the subject, the one-active-plan rule (plans of this
   intake excepted) and the titel: plan names are unique in Open Plan, so a
   titel another plan has is refused (*"er bestaat al een plan met deze
   titel"*).
2. **Reserve.** A `PlanIntake` row keyed by the intake dossier is inserted
   (`ON CONFLICT DO NOTHING`) and claimed in one atomic update with a random
   claim token and a lease of ten minutes, before any register write. A
   second request while the claim holds gets 409 *"Het plan wordt al
   aangemaakt; …"*; a crashed request's claim expires with its lease. The
   holder renews the lease before every step (and every verzoek), and every
   later write of the row — renewing, recording the plan uuid, GEREED,
   releasing — is one conditional update on its token; the row is never
   saved as a whole. A request whose lease ran out and was claimed by
   another stops at its next write with the same 409 and changes nothing,
   not even the other's claim.
3. **Build, resuming.** Each step first looks up what an earlier attempt
   left: the plan from the reservation (a plan with this titel without
   overlay row — one whose creation answer got lost — is adopted); the
   overlay row, which records the subject as soon as it is created (Open
   Plan cannot list a plan's subjects, so a lost answer there leaves one
   unused subject behind); the positie of the subject; the hoofddoel under
   the positie; the subdoelen per subdoeltype, in creation order, so two
   subdoelen of one type stay two; the contactmomenten per date and state
   (§6.4) and the evaluatie of each by its contactmoment URN; the
   betrokkenen (by medewerker uuid, §6.9); the plan dossier through
   `DossierLinkService.ensurePlanDossier` (with subject line `onderwerp`,
   the first column of the plan case lists; before creating one it searches
   GZAC for a dossier of the plan case type whose `planId` is this plan —
   one whose creation answer got lost, or whose link was not saved — and
   links that instead; the plan's `tsaverwijzing` gets the dossier URN);
   and finally the ingeplande instruments (§6.2), per subdoel and product,
   counting a verzoek the app filed for one meanwhile, so a retry plans
   only what is missing. A temporary failure fails the call and leaves the
   reservation IN_AANMAAK; submitting again completes it (`hervat: true`).
4. **Done.** Only then is the reservation GEREED, and only a GEREED plan is
   reported as existing: a repeat submission gets that plan back
   (`bestaand: true`). A GEREED plan that no longer exists in Open Plan
   frees the intake for a new plan; its old overlay (including evaluations)
   is removed then. Every successful answer carries the plan dossier, so the
   task form completes its task only on a complete plan.

**Instruments of the intake** are not requested by the call: the plan is in
concept, so each row becomes an ingepland instrument (§6.2, by producttype
code), requested from its startdatum once the plan is vastgesteld, and
then gets its own instrument dossier. Its startdatum is the row's own, else
its subdoel's, else the plan's; it may lie after the subdoel's beoogde
einddatum. A row names its subdoel by subdoeltype name (no name or a
duplicate subdoeltype: the first match, with a warning; an unknown name:
not planned, a warning). A product is planned once per subdoel: a second
row for the same subdoel and product is dropped up front with a warning
(*"Instrument '<code>' staat meer dan eens onder subdoel '<doel>'; één keer
gepland"*). A row under an afgerond subdoel, or one the registers refuse
(unknown producttype, no `StartInstrument` actie), becomes a warning
(*"Instrument '<code>' niet gepland: <reden>"*) instead of failing the plan;
the answer counts the rows covered (`instrumentenIngepland`).

**Back into the intake.** The task form submits its result `doc:`-prefixed
(`doc:planId`, `doc:planTitel`, `doc:planDossierId`), so it lands in the
intake document and outlives the process (unprefixed keys would become
process variables); the intake's *Aangemaakt plan* widget links to the plan
dossier. The form's request to navigate there is usually skipped by GZAC
because it follows the slow creation call (§13.2). The plan tabs find the
plan of their dossier with `GET /dossiers/{id}/plan` (404: no plan);
nothing links, unlinks or creates a dossier on read. The intake case types
themselves (DVKM decision table, phase statuses, widget summary tab) are
described in
[`gzac/case-definitions/README.md`](./gzac/case-definitions/README.md).

### 6.2 Instrument request → verzoek → instrument dossier

An instrument is a **product** in Open Product, listed by its product URN
in the `producten` of its subdoel. Requesting a product (an Open Product
producttype) for a subdoel is **the only way an instrument gets into a
plan**, from the plan page ("Instrument aanvragen") and for the instruments
of an intake (§6.1). The app holds no configuration for it: the registers
say what can be requested and how, the Objecten API carries the request,
and GZAC runs one dossier type for every product, which creates and ends
the product (`InstrumentAanvraagService`, `InstrumentActionService`). A
product is requested only for a **vastgesteld** plan and from the
instrument's **startdatum**; until then it is ingepland (see *Ingeplande instrumenten*
below), so not every instrument runs at once. A product that needs data the
plan does not hold is requested through a prefilled **Open Formulieren
form** instead (see *The form route* below); from the verzoek on there is
no difference.

```mermaid
sequenceDiagram
    participant UI as Plan page / plan-intake
    participant APP as pdca-app
    participant OP as Open Product
    participant OBJ as Objecten API
    participant N as Open Notificaties
    participant G as GZAC (Verzoek plugin, instrument-verzoek)
    participant PL as Open Plan

    UI->>APP: POST /api/v1/pdca/instrumenten/start {doelUuid, producttypeUuid, startdatum}
    Note over APP: plan in concept or later date: ingepland (201), requested on its date
    APP->>OBJ: open verzoek for this subdoel + product? (409 if so)
    APP->>OP: producttype + its acties (StartInstrument)
    APP->>OBJ: POST /api/v2/objects (verzoek)
    APP-->>UI: 202 {objectUrl, productTitel}
    UI->>APP: poll GET /instrumenten/verzoeken ("Aangevraagd")
    OBJ-->>N: notification (kanaal objecten)
    N-->>G: webhook
    G->>G: dossier from the verzoek data, start instrument-verzoek
    G->>APP: aanmaak-instrument
    APP->>OP: product (gereed or actief), aanvraag zaak = this dossier
    APP->>PL: subdoel.producten += product URN; subdoel gestart with an actief product
    APP-->>G: {instrumentUuid} (the product uuid)
    G->>G: user task "Instrument uitvoeren en beëindigen"
    G->>APP: update-instrument (afgerond + resultaat, or geannuleerd + reden)
    APP->>OP: product verlopen / ingetrokken
```

- **What can be requested.** A producttype carrying an actie named
  `StartInstrument` of type `api` or `formulier` (the create-plan form only
  those of type `api`, since its instruments are ingepland), whose allowed
  product statuses include the four an instrument goes through (§5.2). The
  catalog the plan page and the create-plan form load is scoped by Open
  Product's facets: the facettype **`doelcategorie`** (read once, by name)
  holds the categories a subdoel can offer products for, and the listing
  asks only for the producttypen carrying one of its values
  (`facetwaarden__uuid__in`); without the facettype the plan page says so
  and offers nothing, the create-plan form offers no instruments. Under a
  subdoel the page offers those that fit it: a `doelcategorie` value the
  subdoel's subdoeltype lists in its `facetten` (facetwaarde URNs; a
  subdoeltype without facetten scopes nothing) and a **doelgroep** matching
  the plan's subject (persoon → `burgers`, object →
  `bedrijven_en_instellingen`; none fits everywhere).
- **The start recipe** is the actie itself, typed as Open Product types its
  acties: an **`api`** actie with method `post` files a verzoek, a
  **`formulier`** actie opens a form; another type, or `api` without
  `post`, is a 422. Its `url` (Open Product's `direct_url`) is the Objecten
  API for `api` (informational: the app files through its `objecten`
  contract) and the form for `formulier`. Its `mapping` has the shape Open
  Product validates for these types: the `static` map holds `objecttype`
  (the verzoek objecttype URL — environment-specific, so it lives in the
  register) and `objecttypeVersion` (default 1) for `api`, or
  `prefillObjecttype` (the prefill objecttype URL) and
  `prefillObjecttypeVersion` (default 1) for `formulier`; every other
  static entry is copied into the verzoek data; `variabelen` maps, under
  the sources `plan`, `doel` (the subdoel) and `producttype`, a verzoek field onto a
  value of that register object (its path, e.g. `$.uuid`; a leading
  `data.` on the field is dropped), and another source is skipped with a
  WARN; a mapping, once given, needs at least one variable. The
  producttype parameter `startStatus`
  (`actief`, or `gepland`) says whether the product starts at once. A
  missing actie, objecttype, form url or prefill objecttype is a 422 with
  the reason.
- **The verzoek.** `POST /instrumenten/start` with a `startdatum` of today
  (the default) on a vastgesteld plan creates an object with
  `record.data = {type: "instrument", bsn?, data}` (the shape GZAC's Verzoek
  plugin expects; `bsn` only for a persoon plan), `data` holding
  `planUuid`, `doelUuid` (the subdoel), `subjectId` (the bsn or object id),
  `productTypeUuid`, `productTypeCode`, `productTitel`, `productUrn` (the
  producttype URN), `startStatus`, `startdatum` (the planned start; one
  that passed while the plan was in concept becomes the day of filing),
  `aangevraagdOp`, `ingeplandInstrumentId` (for an ingepland one) and the
  recipe's extras. It answers 202 `{verzoek}` and keeps nothing; a request
  for a later date, or on a plan in concept, is ingepland instead (201
  `{ingepland}`). It refuses a startdatum in the past (400) and (409) a
  subdoel that is no longer `gepland` or `gestart`, a plan that is neither
  `concept` nor `vastgesteld`, and a subdoel and product with an open
  verzoek; filing itself refuses a plan in concept, whoever asks. The check
  and the filing run under an in-memory lock per subdoel and product, so
  two concurrent requests on one replica cannot both pass the check; with
  several replicas, two requests for the same subdoel and product that
  reach different replicas at the same moment can still both be filed (each
  becomes its own dossier).
- **The instrument dossier.** GZAC's Verzoek plugin matches `type`
  `instrument`, creates an `instrument-verzoek` dossier with the verzoek
  data as document and starts its process: `aanmaak-instrument` → user task
  (afronden with resultaat, or annuleren with a reason) →
  `update-instrument` → end. The process is the same for every product: it
  passes on what the verzoek data names. All three
  service tasks are asynchronous jobs retried every minute, five times
  (§7.4): completing the user task always succeeds for the behandelaar,
  and the instrument's status in the plan follows shortly after, once the
  job has run.
- **`aanmaak-instrument`** (`doelUuid` the subdoel, `titel` the product
  naam, `product` the producttype URN, all three required; optional
  `status`, `startdatum`, `planUuid`) creates the product in Open Product:
  of the named producttype, owned by the plan's inwoner (`eigenaren` with
  the bsn; an object plan, which has none, names a fixed administrative
  contact bsn), with the calling dossier as its aanvraag zaak —
  `aanvraag_zaak_urn` the dossier URN, `aanvraag_zaak_url` the dossier's
  address in the GZAC frontend
  (`<frontend origin>/cases/<caseDefinitionKey>/document/<documentId>`;
  the origin GZAC announced, else the first configured one, the case type
  read from the document). Status `actief` (the default) makes it `actief`
  from its startdatum or today, whichever comes first; `gepland` makes it
  `gereed`, with the verzoek's `startdatum` when that lies ahead, on which
  day Open Product activates it itself (an unreadable date is refused,
  `STARTDATUM_ONGELDIG`). The product's URN is then added to the subdoel's
  `producten` (once, on a fresh read), the product gets its overlay row,
  and an `actief` product starts its subdoel (§6.3). It is
  **retry-safe**: it first looks up the product whose `aanvraag_zaak_urn`
  is this dossier and continues with the one an earlier attempt created.
  It refuses (422) a subdoel that is no longer `gepland` or `gestart`, a
  plan that is not `vastgesteld`, and a producttype Open Product does not
  know, and returns the product uuid as `instrumentUuid`, the declared
  output, mapped to `doc:/instrumentUuid`.
- **`update-instrument`** (`instrumentUuid` the product, `status`
  `afgerond` with optional `resultaat` behaald/gefaald, or `geannuleerd`;
  optional `toelichting`, `planUuid`) ends the product: `afgerond` makes it
  `verlopen` from today, `geannuleerd` `ingetrokken`. The resultaat
  (default behaald) goes to the overlay with the toelichting
  (`effectiviteitToelichting`, or `afbreekReden`). The requested end state
  already reached is a success without a write; an otherwise ended product
  is refused (`INSTRUMENT_NIET_ACTIEF`). Completing also starts a subdoel
  still `gepland` (§6.3). Answers and retries: §7.4.
- **One owner per instrument.** Every instrument is created and ended by
  its instrument dossier, and only there: the plan page shows its status
  and a **Dossier** button (navigating to the dossier the product's
  aanvraag zaak names) and has no way to complete or abort it. The plan
  page can only start a `gereed` instrument early
  (`POST /instrumenten/{uuid}/starten`, §6.3).
- **The instruments of a plan.** `GET /instrumenten?planUuid=` answers them
  in one call, so the bundles read no products themselves: per product the
  product, the subdoel that lists it, its overlay row and its dossier
  (`{documentId, caseDefinitionKey, url}`, parsed from the aanvraag zaak).
  A product Open Product no longer knows is left out.
- **Open verzoeken.** A verzoek leaves no record in the app, so its state is
  read back: per subdoel and producttype (`productUrn`), the verzoeken in
  the Objecten API (listed with a `data_attrs` filter on the plan) that
  outnumber the products of that producttype the subdoel lists are
  **open**, the oldest counting as fulfilled first.
  `GET /instrumenten/verzoeken?planUuid=` lists them with `aangevraagdOp`
  and `minutenOpen` (§13.3). With the 409 above and the per-subdoel count in
  plan creation, neither a slow notification route nor a retry files
  duplicates. The app does not check the dossier type's process links
  (§12): a verzoek filed before they are in place waits to be picked up.

**The form route.** For a producttype whose `StartInstrument` actie has
type `formulier`, the app prefills and Open Formulieren files: the same
`POST /instrumenten/start` puts a **prefill object** in the Objecten API and
answers 200 `{formulier: {url, productTitel, prefillObjectUrl}}`; the plan
page opens the form in a new tab (§13.3) and the form files the verzoek on
submission.

```mermaid
sequenceDiagram
    participant UI as Plan page
    participant APP as pdca-app
    participant OBJ as Objecten API
    participant OF as Open Formulieren (new tab)
    participant G as GZAC (Verzoek plugin, instrument-verzoek)

    UI->>APP: POST /api/v1/pdca/instrumenten/start {doelUuid, producttypeUuid}
    APP->>OBJ: open verzoek for this doel + product? (409 if so)
    APP->>OBJ: POST /api/v2/objects (InstrumentPrefill)
    APP-->>UI: 200 {formulier: {url?initial_data_reference=<uuid>, productTitel}}
    UI->>OF: new tab with the form url
    OF->>OBJ: GET the prefill object (Objects API prefill)
    Note over OF: the user completes the form and submits it
    OF->>OBJ: POST /api/v2/objects (InstrumentVerzoek, type instrument)
    OBJ-->>G: notification, then as for any verzoek
    UI->>APP: GET /instrumenten/verzoeken on returning to the tab ("Aangevraagd")
```

- **The prefill object** has the verzoek's shape, `{type: "instrument",
  bsn?, aangevraagdDoor, data}`, with `data` exactly what the app would file
  as verzoek (startdatum today) and `aangevraagdDoor` the GZAC login of the
  user who opened the form. Its objecttype `InstrumentPrefill`
  (`gzac/objecttypen/instrument-prefill.schema.json`) is the actie's
  `prefillObjecttype`. The form url is the actie's `url` with
  `initial_data_reference=<uuid of the object>` added. The app keeps
  nothing.
- **The form** reads the object through Open Formulieren's Objects API
  prefill (objecttype `InstrumentPrefill`), shows the data, asks what is
  missing and registers an `InstrumentVerzoek` object with `type`, `bsn`
  and `data` copied from the prefill object plus its own fields. The
  ownership check of that prefill needs either `skip_ownership_check`
  (Open Formulieren 3.0+; the object holds nothing the user does not see on
  the plan page, and its uuid is known only to whoever opened the form) or
  a login on the form with `auth_attribute_path` = `aangevraagdDoor`.
  Open Formulieren must reach the Objecten API at the address GZAC's object
  management uses for it: the Objecten API writes object URLs on the host
  of the request, and GZAC only fetches an object whose URL starts with its
  configured Objecten API URL. The local compose stack runs such a form
  (`docker/openforms/setup.py`) for `FINANCIELE-INTAKE`.
- **Nothing is requested before submission.** A prefill object is no
  verzoek and counts nowhere: a form that is never submitted leaves no open
  verzoek, and the product can be chosen again. Prefill objects are not
  cleaned up. The checks of a request (plan vastgesteld, subdoel `gepland`
  or `gestart`, no open verzoek for the subdoel and product, the plan lock
  §6.7) apply when the form is opened; what the form files later is not
  checked by the app, so two forms opened for the same subdoel and product
  can both be submitted and become two dossiers.
- **No planning.** Nobody fills in a form for the job, so a `formulier`
  product cannot be ingepland: a later startdatum, a plan in concept and an
  intake instrument get 422 *"'<titel>' wordt via een formulier aangevraagd
  en kan niet worden ingepland; open het formulier op de dag dat het
  instrument start, als het plan is vastgesteld"*.
- **In an evaluation** the opening is recorded as
  `PRODUCT_FORMULIER_GEOPEND` ("Formulier geopend voor instrument"); the
  verzoek the form files does not pass through the app.

**Ingeplande instrumenten** (`IngeplandInstrumentService`). A product chosen
for a subdoel that is not requested yet is a row of the overlay
(`IngeplandInstrument`: plan, subdoel, producttype, `productUrn`,
startdatum): no verzoek, dossier or product exists until it is due. It is
not a copy of register data — the fact exists only in the app until the
verzoek is filed, and then the row is deleted.

```mermaid
stateDiagram-v2
    [*] --> Gepland: plan page (later date, or plan in concept) / intake
    Gepland --> Aangevraagd: startdatum reached and plan vastgesteld (job) / Nu aanvragen
    Gepland --> Gepland: startdatum changed
    Gepland --> NietAangevraagd: registers refuse
    NietAangevraagd --> Gepland: Opnieuw proberen
    Gepland --> [*]: removed / subdoel removed, completed or aborted / plan closed
    NietAangevraagd --> [*]: removed
    Aangevraagd --> [*]: verzoek filed, row deleted
```

- **Planning** checks the producttype as a request would (a `StartInstrument`
  actie of type `api` with an objecttype; 422, also for a `formulier`
  product), so a product that cannot be requested is refused now and not
  on its date. One per subdoel and
  product (unique key; 409 *"'<titel>' is voor dit doel al ingepland"*); a
  product with an open verzoek can still be planned for later. The plan
  page's startdatum is not in the past and may lie after the subdoel's
  beoogde einddatum.
- **The job** (`vraagAanWatKlaarStaat`, every minute) takes the rows whose
  startdatum has come and that carry no refusal, skips those of a plan that
  is not vastgesteld (`PlanConcept`, the plan's status in Open Plan: a
  plan in concept, and a paused plan until it resumes) and files the
  verzoek of each through `InstrumentAanvraagService.startIngepland`, then
  deletes the row. So establishing the plan requests everything due within
  about a minute.
- **Once, also with several replicas.** A row is claimed before it is filed
  (a conditional update with a five-minute lease), so of two replicas, or
  the job and a user, only one files it; the verzoek carries the row id, so
  a row whose verzoek was filed but not yet deleted is only deleted on the
  next attempt (`isIngediend`, a `data_attrs` lookup).
- **Refusals and failures.** A business refusal (4xx: no `StartInstrument`
  actie any more, a product that became a `formulier` product, an open
  verzoek for the same subdoel and product, a subdoel ended meanwhile) is
  stored on the row (`fout`) and the job leaves it
  alone; the plan page shows *"Niet aangevraagd: <reden>"* and *Opnieuw
  proberen*, which moves the date to today (`PATCH`, which also clears the
  refusal). A temporary failure releases the claim and is tried on the next
  run.
- **Managing them**: `GET /instrumenten/ingepland?planUuid=`,
  `PATCH /instrumenten/ingepland/{id}` (`{startdatum}`, not in the past),
  `POST …/{id}/aanvragen` (now, with today as startdatum; 409 in concept)
  and `DELETE …/{id}`; the last three refuse a row being filed (409).

### 6.3 Plan, doel and instrument lifecycle

Every lifecycle step is a backend use case (`PlanLifecycleResource`), one
endpoint per user intent; the browser writes no multi-object change to the
registers itself. Every status change of a plan or subdoel after its
creation carries Open Plan's `redenWijziging` `wijzigen` and, where there is
one, its explanation as `toelichtingReden`. Each step leaves an object that
already has the requested state as it is, so a retry after a failure
completes what is missing.

- **Plan status** (`PlanLifecycleService`): `POST /plannen/{uuid}/vaststellen`
  (`concept` → `vastgesteld`; from then on the plan lock applies, §6.7),
  `…/pauzeren` (`vastgesteld` → `pauze`) and `…/hervatten` (`pauze` →
  `vastgesteld`); a plan in another status is refused (409). No step moves a
  plan back to concept. A paused plan gets no new instruments: requests
  (§6.2) and `aanmaak-instrument` refuse it.
- **The plan's beoogde einddatum** (`PATCH /plannen/{uuid}`,
  `{beoogdeEinddatum}`), refused on a closed plan (409) and bound by the
  subdoelen (below).
- **Positie** (`PUT /plannen/{uuid}/positie`, `{positietypeUuid}`): moves
  the plan's positie to another positietype of its configuratie (400 for
  any other); the positie keeps its uuid and takes the type's naam. The
  answer says whether it changed, with the names before and after, so a
  running evaluation records it (subject `POSITIE`, §6.5).
- **Hoofddoel.** One per plan, created by the intake and `gestart` from the
  plan's start; no use case switches, ends or removes it. Its
  `omschrijving`, the toelichting bij het hoofddoel, is the one register
  field the bundles write themselves: proxy `PATCH doel/{uuid}` with only
  `omschrijving` and `redenWijziging` `wijzigen` (§9.2).
- **Subdoel** (`DoelLifecycleService`): add (`POST /doelen`, `{planUuid,
  subdoeltypeUuid, omschrijving?, beoogdeStartdatum?, beoogdeEinddatum?}`:
  `gepland` under the hoofddoel, a subdoeltype of the plan's configuratie
  (400 otherwise), named after it — " (2)", " (3)" when the plan has that
  name already — with its overlay row last in the plan's order; 409 on a
  closed plan); edit (`PATCH /doelen/{uuid}`: its omschrijving and beoogde
  dates; its subdoeltype, and so its naam, is fixed once it exists); start
  (`POST /doelen/{uuid}/starten`: `gepland` → `gestart` with today as
  startdatum); complete (`POST /doelen/{uuid}/afronden`, `{behaald,
  toelichting}`: `behaald`, or — not achieved — `afgebroken` with the
  required toelichting as `toelichtingReden`, *Niet behaald*); abort with a
  reason (`POST /doelen/{uuid}/afbreken`, `{reden}`: `afgebroken` with the
  reason as `toelichtingReden`); and remove (`DELETE /doelen/{uuid}`).
  Completing and aborting set today as einddatum and refuse (409) a
  subdoel that is no longer `gepland` or `gestart`; all three drop its
  ingeplande instruments, which have not started.
- **Nothing runs without its subdoel.** Aborting and removing are refused
  (409 *"Sluit eerst af wat nog loopt onder dit subdoel: …"*, naming each
  item) while a product the subdoel lists is `gereed` or `actief` (its
  instrument dossier ends it), a verzoek of it waits for its instrument
  (§6.2) or an actie of it has an open GZAC task (§6.8). Nothing is
  cancelled along with the subdoel: what runs is ended first, where it is
  managed. When the verzoeken cannot be read the refusal stands (fail
  closed). Removal takes the overlay rows of its instruments first, then
  the subdoel in Open Plan, then its own overlay row and acties, so a retry
  completes an interrupted removal; the products themselves stay in Open
  Product, ended by their dossiers.
- **A subdoel starts with its first started instrument.** Whenever an
  instrument is created `actief` (`aanmaak-instrument`), started from the
  plan page or completed (`update-instrument`), the subdoel that lists it
  becomes `gestart` from today when it is still `gepland`
  (`InstrumentLifecycleService.startSubdoel`). Open Product activates a
  `gereed` product on its `start_datum` by itself, which the app does not
  hear about; a scheduled reconciliation
  (`InstrumentLifecycleService.startGeactiveerde`, every five minutes)
  starts every subdoel still `gepland` that lists an `actief` product,
  looking only at plans with an instrument that has no resultaat yet.
  Starting is idempotent, so replicas running it at once do no harm, and a
  plan that fails is tried on the next run. The plan page records the
  subdoelen the backend reports as started in a running evaluation.
- **Instrument** (`InstrumentLifecycleService`): the plan page can only start
  a `gereed` instrument early (`POST /instrumenten/{uuid}/starten`: the
  product `actief` from today, its subdoel along with it; an `actief` one
  only gets its subdoel started, an ended one is refused, 409). Completing
  and aborting belong to its instrument dossier (§6.2).
- **Dates of a subdoel.** Open Plan holds what is planned —
  `beoogdeStartdatum` and `beoogdeEinddatum`, the order in which the
  subdoelen come up, set when a subdoel is added or by the intake and
  editable with it — and what happened — `startdatum` and `einddatum`, set
  by starting and ending it. The beoogde einddatum lies after the beoogde
  startdatum (400). `SubdoelEinddatumValidator` holds the rules with the
  plan's beoogde einddatum, from both sides: a new or changed beoogde
  einddatum of a subdoel is not in the past and not after the plan's
  (`POST`/`PATCH /doelen`, 400; no upper bound when the plan has none; an
  unchanged date that has since passed does not block saving the other
  fields), and the plan's beoogde einddatum cannot move before that of a
  subdoel still `gepland` or `gestart` (`PATCH /plannen/{uuid}`, 409; ended
  subdoelen no longer count). The forms apply the same rules before saving.
- **Closing a plan** (`POST /plannen/{uuid}/afronden|afbreken`, reason
  optional resp. required, at most 1000 characters) sets the register
  status with today as `einddatum` and the text as `toelichtingReden`.
  `GET /plannen/{uuid}/afsluitcheck` reports what is still open: subdoelen
  still `gepland` or `gestart`, open verzoeken and open actie tasks only
  warn — closing leaves them — but a product still `gereed` or `actief`
  blocks closing (409 *"Sluit eerst de instrumentdossiers af: …"*): its
  dossier has to end it first. Closing drops the plan's ingeplande
  instruments (the afsluitcheck counts them, `ingeplandeInstrumenten`);
  reopening does not bring them back. A verzoek whose dossier only appears
  after the plan closed fails in `aanmaak-instrument`. A closed plan cannot
  be closed the other way (409).
- **Reopening a plan** (`POST /plannen/{uuid}/heractiveren`) makes it
  `vastgesteld` again with `einddatum` and reason cleared, under the
  one-active-plan rule (409).

### 6.4 Contactmomenten

A contactmoment of a plan is a **klantcontact** in Open Klant, so it is part
of the inwoner's klantbeeld; the overlay row `ContactmomentDetails` keeps
the PDCA side. `KlantcontactService` writes one in a single
`POST /maak-klantcontact`:

- the klantcontact — kanaal `gesprek`, onderwerp `Evaluatie: <plan naam>`
  (every contactmoment of a plan is an evaluation), its `inhoud` (the
  klantbeeld entry, below), `vertrouwelijk` true, `taal` `nld`,
  `plaatsgevondenOp` the moment of the conversation;
- an onderwerpobject pointing at the plan (`codeRegister` `open-plan`,
  `codeObjecttype` `plan`, `codeSoortObjectId` `uuid`, `objectId` the plan
  uuid);
- for a persoon plan, the inwoner as betrokkene (rol `klant`): the partij
  with that bsn, created with only its identificator when Open Klant does
  not know it. Object plans get no betrokkene.

**The `inhoud` is the klantbeeld entry** of the contactmoment, at most 1000
characters (Open Klant's limit). For a planned contactmoment it is the
agenda, for one recorded by the intake its notitie; those texts have no
other home, so a longer one is refused (400 *"De tekst is te lang: …"*).
For a completed evaluation it is made from the gespreksverslag, which lives
in the overlay and has no limit (§6.5): the text itself when it fits,
otherwise its beginning, cut at a word boundary, followed by *"[…] Het
volledige gespreksverslag staat bij de evaluatie van het plan."*
(`KlantcontactService.klantbeeldInhoud`); an evaluation without
gespreksverslag writes *"Geen gespreksverslag: <toelichting>"*.

Contactmomenten are created by plan creation (§6.1), by completing an
evaluation (§6.5) and from the plan tabs (`POST /contactmomenten`, planned
with `afgerond` false or taken place with `afgerond` true). A **planned**
contactmoment has `indicatieContactGelukt` null and `plaatsgevondenOp` at
12:00 on the planned date in the app's time zone (one rule for every route,
`ContactmomentService`); the overlay keeps `geplandeDatum`.
`PATCH /contactmomenten/{uuid}` with `{datum}` reschedules it (409 once it
took place). Contactmomenten cannot be deleted: they are a record in the
klantbeeld. The tabs read them natively through the proxy, filtered on the
plan's onderwerpobject.

**Every contactmoment is also an evaluatie in Open Plan** (`EvaluatieService`):
one per contactmoment, found by its contactmoment URN
(`evaluatie.contactmoment`), whose URN the plan lists in `contactmomenten`
as well. Planning a contactmoment — from a tab or by the intake — creates
its evaluatie `gepland` on that date, and rescheduling moves the
evaluatie's `datum` along; one that took place, recorded directly or by the
intake, gets its evaluatie `behaald`; completing an evaluation session
records it (§6.5). The evaluatie is named *"Evaluatie dd-MM-yyyy <first
eight characters of the contactmoment uuid>"* (unique in Open Plan) and
gets the first evaluatietype of the plan's configuratie. Every step finds
the evaluatie an earlier attempt wrote, and creates a missing one, so a
later step of the same contactmoment repairs an earlier failure. From the
tabs Open Klant and the overlay are written first; an evaluatie Open Plan
refuses is logged and does not fail the call. Plan creation, which resumes
(§6.1), fails on it instead.

### 6.5 Evaluation

An evaluation is the set of changes made to the plan while it runs, plus the
contactmoment information (deelnemers, gespreksverslag). Changes are
made in the plan tabs as always and take effect immediately: an evaluation
is no transaction and cannot be rolled back. Once the plan has left its
concept status, its substance (positie, subdoelen, their texts and dates,
instrument requests) changes only in an evaluation (§6.7). The
conversation is recorded in three places: the klantcontact in Open Klant
(§6.4), the evaluatie in Open Plan and the session in the overlay. It runs in
GZAC's app-wide side panel (bundle `evaluation`, offered with `offerPanel`), which survives
navigation; closing the panel only hides it.

- **Session = user + plan** (`EvaluationSessionService`). The session
  endpoints act for the verified user only, so a running session is visible
  to its owner alone; at most one RUNNING session per user (a second start
  is a 409 with the running one).
- **Start** (`POST /evaluation-sessions`, the tab's dossier must be
  readable) — the session carries out the planned contactmoment passed as
  `geplandContactmomentUuid`, else the plan's earliest due one not taken by
  another running session, if any. It starts with its **deelnemers** filled
  in: those the intake recorded on the planned contactmoment it carries
  out, else the plan's inwoner (the subject of a persoon plan; an object
  takes part in no conversation) and its casemanager, named as the
  evaluatieverslag names them (`PlanNamenService`, best effort: a name the
  registers cannot give is left out, and the start never fails on it). The
  user edits them like any other draft field.
- **Recording changes** — after every successful plan change a tab posts it
  to `…/current/changes` (a no-op without a running session on that plan; a
  failure never blocks the change): subject (the plan, its positie,
  hoofddoel, a subdoel, an instrument by product uuid, or an actie),
  `soort`, `vanWaarde`/`naarWaarde` and an optional reason
  (`toelichting`). With
  `samenvoegen` a later change of the same kind on the same subject updates
  the earlier one, and a value changed back drops out unless a new reason
  comes with it. A change for another plan is a 409.
- **Sync** — panel and tabs are separate opaque-origin iframes and cannot
  message each other; they poll the backend every 3 seconds while a session
  runs, and every plan tab re-offers the panel on load when the user's
  running session belongs to its dossier.
- **Complete** (`…/current/complete`) needs the gespreksverslag, of any
  length, or `geenVerslag` with the toelichting why there is none (400
  otherwise: *"Vul het gespreksverslag in, of geef aan dat er geen
  gespreksverslag is"* / *"Geef aan waarom er geen gespreksverslag is"*);
  the field that does not apply is cleared, so a text typed before the box
  was ticked is dropped and the record is unambiguous. It records the
  contactmoment as taken place at the session's start — the planned
  klantcontact it carries out, or a new one — with the klantbeeld entry of
  the gespreksverslag as `inhoud` (§6.4) and deelnemers and
  `evaluationSessionId` in its overlay row. Once
  the session is completed — the evaluation is final then — the app
  requests its **evaluatieverslag** (§6.6); the panel shows it as it is
  being made. Document generation never fails the completion.
  After the overlay commit the contactmoment's **evaluatie in Open Plan**
  (§6.4) becomes `behaald` on the date of the conversation, listing the
  posities, doelen (the hoofddoel) and subdoelen the session's recorded
  changes touched, and, without gespreksverslag, the omschrijving
  *"Geen gespreksverslag: <toelichting>"*. A refusal of Open Plan there is
  logged and does not undo the completion: the conversation and its
  changes are recorded already. The gespreksverslag, the deelnemers and
  the changes themselves stay in the overlay and Open Klant.
  **Cancel** (`…/current/cancel`) writes nothing to Open Klant or Open
  Plan, as starting does not either; the recorded
  changes stay with the cancelled session, which is never shown, and the
  plan changes themselves stay. A session that changed a locked part of the
  plan (`vastgesteldGewijzigd`, §6.7) is not cancelled (409 *"In deze
  evaluatie zijn vastgestelde delen van het plan gewijzigd; rond de
  evaluatie af, …"*); the panel then offers only completing it and says
  why, following the flag with its poll.
- **History** — `GET /evaluaties?planUuid=` lists completed evaluations with
  their changes and reasons; running ones never appear there. The Evaluaties
  tab shows each one's gespreksverslag from the session (the full text, or
  why there is none) and its evaluatieverslag with it.

### 6.6 Document generation

The app has GZAC make its documents — the evaluatieverslag of a completed
evaluation, a PDF shared with the inwoner — in a GZAC **system process**: a
global BPMN process outside any case definition, whose key is the PDCA
configuration property `documentProces` (default `pdca-document`, §3.4).
The app knows nothing of how the document is made; the shipped process
`pdca-document` renders it with the Epistola Document Suite (§12). Any
process that honours the contract works: it is started on the plan dossier,
calls `document-aanvraag-ophalen` first and ends with `document-gereed`
(`DocumentAanvraagService`).

```mermaid
sequenceDiagram
    participant UI as Side panel / Evaluaties tab
    participant APP as pdca-app
    participant G as GZAC (system process pdca-document)
    participant EP as Epistola Suite

    UI->>APP: POST /evaluation-sessions/current/complete
    APP->>APP: data snapshot; complete + DocumentAanvraag AANGEVRAAGD (one transaction)
    APP->>G: modify-document-and-start-process {documentProces, plan dossier}
    G-->>APP: processInstanceId (recorded on the request)
    G->>APP: document-aanvraag-ophalen
    APP-->>G: variables pdcaAanvraagId, pdcaBestandsnaam, pdcaGegevens (BEZIG)
    G->>EP: epistola-generate-document (pdca-documenten / evaluatieverslag)
    EP-->>G: message EpistolaDocumentGenerated
    G->>G: epistola-download-document (pdcaDocumentInhoud)
    G->>APP: document-gereed {aanvraagId, uitkomst GEREED, inhoud base64}
    UI->>APP: poll GET /documenten?planUuid (every 3 s while open)
    UI->>APP: GET /documenten/{id}/inhoud (base64 PDF, drawn with pdf.js)
```

- **Request.** Completing an evaluation takes the data snapshot (it reads
  the registers, so before any transaction) and records a `DocumentAanvraag`
  (soort `EVALUATIEVERSLAG`, bron the evaluation session, the plan dossier,
  the snapshot and file name `evaluatieverslag-<date>.pdf`) **in the same
  transaction as the completion**: whoever sees the evaluation completed
  also sees its verslag being made. After the commit the app starts the
  process with the granted `modify-document-and-start-process` (§3.4) on
  the plan dossier, with empty content, and records the
  `processInstanceId` GZAC answers with on the request. A start that fails
  ends the request MISLUKT (*"Het documentproces kon niet worden gestart"*)
  unless a process claimed it meanwhile. Either way the completion stands.
  With `documentProces` blank nothing is requested. A document has at most
  one open request (a partial unique index on soort and bron).
- **The process pulls its data.** GZAC's start endpoint ignores process
  variables passed with it, so the app cannot hand the data over at start.
  The process's first task calls `document-aanvraag-ophalen` (no
  properties). Its request is the one recorded with its
  `processInstanceId`; when the start's answer is not recorded yet (the
  first job can run before it is), the process claims the **oldest request
  of its dossier that no process has**, younger than the ten-minute
  timeout (`documentId` of the action call, the process's business key;
  `FOR UPDATE SKIP LOCKED`, so two processes claiming at once each get
  their own). When the start is recording its answer at that very moment,
  that row is held, so neither lookup finds it; the claim then locks the
  dossier's unclaimed requests and its own without skipping, waits for the
  start's commit and takes the request that now carries its process id.
  The process id is unique on the requests, and a start's
  answer is not recorded on a request another process has. The request
  becomes BEZIG and the action answers with the process variables
  `pdcaAanvraagId`, `pdcaBestandsnaam` and `pdcaGegevens` (the `variables`
  channel of the action answer, §7.4); a retry gets the same request.
- **The data snapshot** (`DocumentGegevensService`, `pdcaGegevens`) is the
  template's data model: `schemaVersie` (3), `titel`, `gemaaktOp`, `plan`
  (titel, inwoner, casemanager), `evaluatie` (datum, deelnemers,
  verslag — the gespreksverslag, of any length — and
  `geenVerslagToelichting`, why there is none, empty otherwise; the GZAC
  login of the user is not in it, as it means nothing to the inwoner),
  `wijzigingen` (onderdeel, omschrijving, toelichting, grouped per
  onderdeel, worded as the panel words them) and `actiepunten`. The
  template prints the gespreksverslag as paragraphs, or *"Er is geen
  gespreksverslag gemaakt: <toelichting>"*, or *"Geen gespreksverslag
  vastgelegd."* for an older evaluation with neither. Every key is always
  present and every text a string; a register lookup that fails leaves its
  field empty. The
  inwoner is the display stub's name of the plan subject (with
  `pdca.display-stubs.enabled`, §5.1), or else the `naam` the plan dossier
  carries from the intake (`PlanNamenService`, which also names the
  deelnemers a new evaluation starts with, §6.5). It is taken
  when the evaluation is completed, so the document shows the evaluation as
  it was then. The verslag is shared with the inwoner, so data marked
  internal never enters it: changes of soort `INTERNE_NOTITIE` and
  `INTERNE_TOELICHTING` are left out. The snapshot is a temporary copy, kept in
  `document_aanvraag.gegevens` only until the request ends; the process
  removes `pdcaGegevens` and the PDF from its variables when it ends.
- **The outcome.** `document-gereed` (`aanvraagId`, `uitkomst` `GEREED` or
  `MISLUKT`, `inhoud` the base64 PDF — required and checked for the PDF
  signature with GEREED —, optional `bestandsnaam` and `foutmelding`) is
  only taken from the process that has the request (its
  `processInstanceId` and dossier). GEREED stores the PDF in
  `document_aanvraag.inhoud`; MISLUKT records *"Het document kon niet worden
  gemaakt"* and only logs the generator's own `foutmelding`, which is not
  for the user. Both clear the snapshot. A request that already ended stays
  as it is.
- **One document per evaluation.** The app keeps the latest request per
  soort and bron; when a request is GEREED, the older ended requests of the
  same evaluation are deleted. `GET /documenten?planUuid=` lists the latest
  per evaluation without snapshot or PDF, `GET /documenten/{id}/inhoud`
  returns the PDF base64 (404 until GEREED), and `POST /documenten`
  (`{soort, bronUuid}`) requests it again from the current data — the
  bundles' **"Opnieuw maken"** after a failure and **"Verslag maken"** for an
  evaluation without one. While the document is being made it returns that
  request instead of a second one; 422 when document generation is off.
  `GET /documenten/instellingen` tells the bundles whether documents can be
  made at all, so they only offer "Verslag maken" when it works. Deleting a
  plan deletes its requests and documents.
- **Timeout.** Every minute the app ends the requests still open
  (AANGEVRAAGD or BEZIG) ten minutes after their last update as MISLUKT
  (*"Het document is niet op tijd gemaakt"*) and clears their snapshot, so a
  stuck or never started process neither keeps the bundles waiting nor
  leaves a request a later process could pick up. A late GEREED of the
  request's own process still lands.
- **Size.** The PDF travels base64 in the signed `document-gereed` call,
  whose body the app accepts up to 1 MB (§4.2), and in the `/data` response
  of `…/inhoud`; that bounds a document to roughly 750 KB.

### 6.7 Plan lock

Once a plan is established, its substance changes only in an evaluation, so
the inwoner is informed of a change and the evaluation records it with its
reason (§6.5). While the plan is still in concept anything goes.

- **Concept** is the plan's Open Plan status `concept`, the status plan
  creation gives it (§6.1); `vastgesteld`, `pauze`, `afgerond` and
  `afgebroken` are past concept (`PlanConcept`). No route moves a plan back
  to concept, so establishing it is final.
- **Locked parts**: adding a subdoel (`POST /doelen`), editing its
  omschrijving and beoogde dates (`PATCH /doelen/{uuid}`), completing,
  aborting and removing it (`POST /doelen/{uuid}/afronden`,
  `…/afbreken`, `DELETE /doelen/{uuid}`), the toelichting bij het
  hoofddoel (proxy `PATCH doel/{uuid}`), the plan's beoogde einddatum
  (`PATCH /plannen/{uuid}`) and positie (`PUT /plannen/{uuid}/positie`),
  instrument requests (`POST /instrumenten/start`) and the ingeplande
  instruments (`PATCH`/`DELETE /instrumenten/ingepland/{id}`,
  `…/aanvragen`). Free: voortgang with its interne and externe toelichting,
  starting a subdoel or an instrument, instrument registrations, acties,
  betrokkenen, contactmomenten, and the plan's status steps (establishing,
  pausing, resuming, closing, reopening).
- **Who may change them**: a user with a running evaluation session on
  that plan (§6.5) — sessions are per user, so a colleague's evaluation
  unlocks nothing.
- **Enforcement**: each locked route of `DataAccessPolicy` names the plan
  it changes (`slot`, from its path or body), and `/data` checks it with
  `PlanSlot` after authorization, reading the plan's status from Open Plan
  (a plan Open Plan does not know is left to the handler): 409 *"Dit deel
  van het plan is vastgesteld en verandert alleen tijdens een evaluatie;
  …"*. One place
  covers the use cases and the register proxy alike. Plan creation, the
  plugin actions and the job that requests ingeplande instruments do not
  pass `/data` and are not locked: an instrument dossier still ends its
  instrument.
- **Such an evaluation is completed.** When `PlanSlot` lets a locked
  change through for an evaluation, it first records that on the session
  (`vastgesteldGewijzigd`, set only by a conditional update while the
  session runs); a session that has just ended refuses the change after
  all. That evaluation can no longer be cancelled (§6.5): completing it
  records the change with the conversation and the inwoner, cancelling
  would leave it without either. Cancelling is a conditional update as
  well, so a locked change let through at the same moment either keeps the
  session running or is refused. When the handler then refuses the change
  (4xx), nothing changed and `/data` takes the record back, unless an
  earlier change had made it already; a 5xx keeps it, as part of the
  change may have been made. Two locked changes of one evaluation at the
  same moment of which the recording one is refused also take back the
  other's record.
- **The tabs** apply the same rule (`shared/planSlot.tsx`) and disable the
  locked actions with the hint *"Wijzig je tijdens een evaluatie"* (§13.3).

### 6.8 Acties as GZAC tasks

Every actie added to a plan — on the Doelen tab or from an actiepunt of an
evaluation, both `POST /acties` — becomes a task in GZAC: the building block
`pdca-taak` (§12) on the plan dossier, whose one user task carries the
actie's title, description and deadline. It shows in the dossier's task
list and GZAC's task sidebar and lists, with the deadline as its due date,
and GZAC's task functions apply to it. The task owns the actie's status
(`ActieTaakService`, `ActionService`):

```mermaid
sequenceDiagram
    participant UI as Doelen tab / Evaluaties tab
    participant APP as pdca-app
    participant G as GZAC (plan dossier, building block pdca-taak)

    UI->>APP: POST /api/v1/pdca/acties
    APP->>APP: save the actie
    APP->>G: startable items of the plan case type (pdca-taak, process definition)
    APP->>G: link properties; map external-plugin:pdca@0.2.0 if missing
    APP->>G: start-form link, then submit it on the plan dossier (bouwblokStart)
    G->>APP: actie-taak-gestart (synchronous, records the process on the actie)
    G-->>APP: submission answered
    APP-->>UI: 201 actie (taakProcessInstanceId)
    Note over G: user task "<titel>", due <deadline>, form pdca-taak-afronden
    G->>APP: actie-gereed {actieId, uitkomst, resultaat} (async, retried)
    APP->>APP: actie COMPLETED (uitgevoerd) or CANCELLED (vervallen)
```

- **The building block is a task of its own.** Its start data — `titel`,
  `omschrijving`, `deadline` — lands in its document, and the user task
  takes its name and due date from there (a deadline is a date or a
  date-time; an empty one sets none). Only when the start data names an
  actie (`actieId`) does it report to the plan: a gateway runs
  `actie-taak-gestart` before the task and `actie-gereed` after it.
  Without one it is an ordinary task with a title given at its start; the
  plan case types do not offer it to users (`startableByUser` false), so
  there it is always the task of an actie.
- **Starting.** After saving the actie, outside any transaction, the app
  looks up the task building block among the plan case type's startable
  items (also those not startable by users) and its main process
  definition. GZAC's case import keeps a building-block link's plugin
  configuration mappings as they are in the zip, so the zips ship them
  empty and the app maps `external-plugin:pdca@0.2.0` to the active
  configuration on the link when it is not (resending the link's input and
  output mappings, which GZAC replaces as a whole). It then submits the
  building block's start form on the plan dossier — the only way to start a
  building block on a dossier; GZAC's start-by-key endpoints cannot find a
  building block's process — with `bouwblokStart` = `actieId`, `titel`,
  `omschrijving`, `deadline` (`yyyy-MM-dd`), `planUuid`, `doelUuid`, every
  field also when empty: the form writes them to the plan dossier document,
  which keeps what the previous start left there. The case type's
  building-block link copies them into the building block's own document.
  The title holds at most 255 characters, the length of a GZAC task name
  (400 otherwise).
- **No actie without its task.** The submission answers no process
  instance, so the building block's first service task,
  `actie-taak-gestart`, runs synchronously within it and records its
  process on the actie (`taakProcessInstanceId`, unique). When GZAC refuses
  the start (an error answer of its own, 4xx or 500, or errors in its
  answer: it rolled the start back), the actie is removed again and the
  failure stands. When the outcome is unknown (no answer, or 502/503/504
  from a gateway in front of GZAC, which may still be starting), or
  anything before the start fails (no plan dossier: 409; the case type
  does not link the building block, a missing grant: 502), the actie is
  kept if its process reported itself and removed otherwise. That removal
  is conditional on no process being recorded, so it and the report
  exclude each other: a report that comes in after the removal finds no
  actie, `actie-taak-gestart` fails and GZAC rolls that start back, so no
  task is left without its actie.
- **Ending.** The user completes the task with its form
  (`pdca-taak-afronden`): an uitkomst — *uitgevoerd*, or *vervallen* when
  the task is no longer needed — and a required resultaat or reason. The
  asynchronous `actie-gereed` (retried like the instrument dossier's
  actions, §7.4) sets the actie COMPLETED or CANCELLED with that resultaat
  and today as end date. It is taken only from the process recorded on the
  actie; an actie that has ended already stays as it is.
- **One owner.** An actie with a task keeps its status, result and what
  its task shows: `PATCH /acties/{id}` changing its title, description,
  deadline, status, end date or result, and `…/approve|reject`, are refused
  (409) — GZAC cannot rename a task. Its uitvoerder and priority stay
  editable. The Doelen tab shows such an actie's status with *Taak in
  GZAC* while the task is open and no status buttons (§13.3). An actie from
  before has no task and keeps the plan page's status steps.
- **No loose tasks.** A subdoel with an open actie task cannot be aborted or
  removed (§6.3); ending the task as *vervallen* clears the way. The
  close-plan check warns about open tasks.

### 6.9 Betrokkenen from Open Organisatie

The betrokkenen of a plan are **medewerkers of Open Organisatie**: the
register where a municipality keeps its medewerkers (name, e-mail,
telephone, `datumUitDienst`) with their functies and the organisatorische
eenheden those functies belong to. PDCA adds a medewerker to a plan or
removes it, and marks one betrokkene as the casemanager (§5.2); nothing
about the medewerker is entered or kept in PDCA.

- **The overlay holds references.** `InvolvedParty` is `planUuid`,
  `medewerkerUuid` (unique per plan) and `isPrimary`. Every view reads what
  it shows about a betrokkene (`naam`, `email`, `telefoon`, `functie`,
  `organisatie`) from the register; a medewerker the register no longer
  knows is answered with `bekend: false` and empty fields, so the plan still
  shows that someone was involved, by uuid, and the reference can be
  removed.
- **The directory.** The Organisatie API offers no filter the app can
  search by (no name or e-mail filter on `medewerkers`; a functie does not
  name its medewerker), so `MedewerkerService` reads the medewerkers (each
  with its functies embedded) and the organisatorische eenheden (each with
  the functies that belong to it) whole, in pages of 500, joins them and
  keeps the result for `pdca.registers.medewerkerDirectoryTtl` (60 s). A
  medewerker's `functie` is the `functieOmschrijving`s of the functies held
  today (begun, not ended), its `organisatie` the eenheden of those
  functies; `actief` is false once `datumUitDienst` has passed, and such a
  medewerker is still named on existing plans but no longer offered. A
  medewerker the directory does not hold is looked up in the register once
  (`find`) before it is refused as unknown, so one added a moment ago can
  be chosen right away. A page view costs at most one refresh of the
  directory; an Open Organisatie that cannot be read fails the betrokkenen
  call with the register's error (503 *"Open Organisatie is niet gekoppeld
  …"* when the contract is not bound), like every other register.
- **Picking.** The bundles search the directory through
  `GET /api/v1/pdca/medewerkers?zoek=<text>` (name or e-mail, at most 20
  active medewerkers) and read one with `GET …/medewerkers/{uuid}`; there
  is no register proxy route for Open Organisatie.
- **From the intake.** The intake forms record who the betrokkenen are
  (`naam`, `email`) and which one is the casemanager; the create-plan form
  resolves each row to a medewerker and submits
  `betrokkenen: [{medewerkerUuid, casemanager}]`. `PlanIntakeService`
  checks every uuid against the directory and refuses duplicates before it
  writes anything (400 naming the medewerker), writes the casemanager's URN
  as `plan.eigenaar` when it creates the plan and the references in one
  transaction (§6.1).
- **Names elsewhere.** The evaluatieverslag's `plan.casemanager` (§6.6) and
  the deelnemers a new evaluation starts with (§6.5) take the casemanager's
  name from the directory (`PlanNamenService`, best effort). Evaluation
  changes record names as text at the time of the change
  (`BETROKKENE_TOEGEVOEGD`/`BETROKKENE_VERWIJDERD`: "naam (functie)",
  `CASEMANAGER`: the names before and after).

## 7. Failure and idempotency model

### 7.1 Error responses

- Every error body of the app's own API is `{"detail": "<Dutch message>"}`
  (`ErrorResponseAdvice`): a deliberate `ResponseStatusException` carries
  its reason, failed bean validation the constraints' messages
  (`Ongeldige invoer: …`), Spring MVC errors a fixed message per status,
  anything unexpected a 500 with a fixed message, logged with stack trace.
  Spring's fallback error page shows no message or stack trace.
- Reasons never contain downstream bodies or exception messages: register
  and GZAC failures are logged and answered with fixed messages. The only
  register text that reaches the user is a validation error's
  `invalidParams` (field and reason).
- `/data` answers with the status and body of the handler it forwarded to;
  its own refusals (§4.4) are `{detail}` too. A missing or wrong GZAC
  signature is a bare 401. The plugin actions keep their own contract
  answer (§7.4).

### 7.2 Registers and GZAC

- **Timeouts** — every outbound call (GZAC, and the registers through the
  broker) has a connect and read timeout
  (`spring.http.client.connect-timeout`/`read-timeout`, 5 s / 30 s). A
  timeout or an unreachable GZAC answers 503.
- **Contract concurrency** — GZAC runs at most 8 contract calls per calling
  configuration at a time and refuses the rest with
  `TOO_MANY_CONCURRENT_CALLS`. All register calls share the one active
  configuration, so `ContractCallLimiter` lets at most 6 run at once
  (leaving room for the dossier processes' own calls); a caller waits at
  most 30 s for its turn (then 503), and a call GZAC still refuses is
  retried up to 3 times after a jittered pause starting at 200 ms and
  doubling. GZAC refuses before delivering, so the retry is safe for every
  operation.
- **Register errors** (`RegisterException`, one mapping for all gateways):
  the register's 404 is 404 (a `find…` method answers null instead), its
  other 4xx a rejection (400/409/422 with the `invalidParams`), its 429/503
  *unavailable* (503), anything else *failed* (502).
- **Contract errors** — a failure of the contract chain becomes a
  `{"detail"}` response with a fixed Dutch message naming the register and
  error code, marked `X-Pdca-Contract-Error`. 503: no active configuration,
  contract not in `grantedContracts` (*"Open Klant is niet gekoppeld: …"*,
  without calling GZAC), GZAC unreachable or refusing the serviceToken,
  `NO_PROVIDER_BOUND`, `PROVIDER_UNAVAILABLE`, `PROVIDER_UNREACHABLE`,
  `TOO_MANY_CONCURRENT_CALLS` (after the retries),
  `CONTRACT_DEADLINE_EXCEEDED`, and a GZAC without the contract endpoint
  (*"Deze GZAC-versie ondersteunt geen plugincontracten …"*). 502: every
  other contract error, such as `PROVIDER_ERROR` (a register plugin's own
  failure).
- **One pager** — backend listings follow `next` links up to
  `pdca.registers.max-pages` (50) pages; a longer listing fails (ERROR log,
  502) instead of working on part of it.

### 7.3 Transactions and retries

- **No outbound HTTP inside a transaction.** Services call registers and
  GZAC outside any database transaction and keep the transactional part to
  the repository work around them. Where a register and the overlay change
  together, the register is written first and the overlay follows; the
  casemanager change sets Open Plan back when the overlay write fails.
- **Multi-step use cases are safe to retry.** No transaction spans the
  registers, so every use case that writes several objects is ordered so a
  failure halfway leaves a state the next attempt completes, and each step
  looks up what is already there before it writes:

  | Use case | How it resumes |
  |---|---|
  | Plan from intake (§6.1) | validate-then-write, reservation with lease, resume per step, GEREED only when complete |
  | Subdoel removal (§6.3) | the instruments' overlay rows first, then the subdoel, then its own rows; a subdoel already gone only gets its overlay cleaned up |
  | Plan and subdoel status steps (§6.3) | an object already in the requested state is left as it is |
  | Actie as GZAC task (§6.8) | the actie is saved first; a start GZAC refuses removes it again, a start with unknown outcome keeps it when its process reported itself and removes it otherwise, conditionally, so a later report is refused and GZAC rolls that start back; `actie-taak-gestart` and `actie-gereed` take only the actie's own process and leave an actie that has ended alone |
  | Instrument request (§6.2) | 409 while a verzoek for that subdoel and product is open |
  | Ingepland instrument requested (§6.2) | a claim with lease per row; the verzoek carries the row id, so a row whose verzoek was filed is only deleted on the next attempt; a refusal stays on the row |
  | `aanmaak-instrument` | continues with the product whose `aanvraag_zaak_urn` is this dossier; the subdoel lists the product URN once |
  | `update-instrument` | the requested end state already reached is a success without a write; the overlay row is written after the register |
  | A subdoel starting with its instrument (§6.3) | only a `gepland` subdoel is started; the reconciliation repeats on every run |
  | Evaluatie in Open Plan (§6.4, §6.5) | found by its contactmoment URN, created when missing; the plan lists the contactmoment URN once |
  | Evaluatieverslag (§6.6) | the request is committed with the completion, before the process starts; `document-aanvraag-ophalen` returns this process instance's request; `document-gereed` is only taken from that process and leaves an ended request as it is; "Opnieuw maken" returns the request still being made, otherwise records a new one |

### 7.4 Plugin action answers

GZAC has no BPMN-error channel for external plugin actions: it turns every
non-2xx answer into a failed job carrying `errorCode` and `errorMessage`.

| Answer | When | What GZAC does |
|---|---|---|
| 200 `{status: "completed", result?, variables?}` | done, also a retry that finds the work done | continues; `result` (declared outputs, `aanmaak-instrument`) goes through the result mapping, `variables` (`document-aanvraag-ophalen`) become process variables |
| 422 `{status: "error", errorCode, errorMessage}` | a refusal a retry does not change: for the instrument actions `DOEL_NIET_ACTIEF` (the subdoel no longer `gepland` or `gestart`), `PLAN_NIET_ACTIEF` (the plan not `vastgesteld`), `INSTRUMENT_NIET_ACTIEF` (the product ended otherwise), `DOEL_ONBEKEND`, `PLAN_ONBEKEND`, `PRODUCTTYPE_ONBEKEND`, `INSTRUMENT_ONBEKEND`, `DOSSIER_ONTBREEKT` (no calling dossier), invalid properties (`<PROPERTY>_ONTBREEKT`, `<PROPERTY>_ONGELDIG`, such as `PRODUCT_ONTBREEKT` and `STARTDATUM_ONGELDIG`), `REGISTER_WEIGERT`; for every action `GEWEIGERD` and `CONFIGURATIE_NIET_ACTIEF` (a call for another configuration); for the document actions `GEEN_AANVRAAG` (no request for this process, or it already ended), `AANVRAAG_HOORT_NIET_BIJ_PROCES` (the request belongs to another process or dossier), `AANVRAAGID_ONTBREEKT`, `AANVRAAG_ONBEKEND`, `UITKOMST_ONGELDIG`, `INHOUD_ONTBREEKT`, `INHOUD_ONGELDIG` (not base64 or not a PDF); for the actie actions `GEEN_PROCES`, `ACTIEID_ONTBREEKT`, `ACTIE_ONBEKEND` (the actie is gone), `ACTIE_HEEFT_AL_EEN_TAAK` (another process carries it), `ACTIE_HOORT_NIET_BIJ_PROCES`, `UITKOMST_ONGELDIG` (neither uitgevoerd nor vervallen) | the job fails; after its retries an incident |
| 503 `{status: "error", errorCode, errorMessage}` | temporary: `REGISTER_ONBEREIKBAAR`, `DOSSIER_ONBEREIKBAAR`, `TIJDELIJK_NIET_BESCHIKBAAR` (also while no configuration is active) | the job is retried; after its retries an incident an administrator retries |

The instrument dossier runs every plugin action — `aanmaak-instrument` and
both `update-instrument` tasks — as an asynchronous job (`asyncBefore`) with
`failedJobRetryTimeCycle` `R5/PT1M`, so a short outage passes without an
incident and never fails the behandelaar's form submission: the user task
completes at once and the instrument's status in the plan follows when the
job has run (usually within seconds). A refusal (422) or an outage that
outlasts the five retries becomes an incident on the dossier, which an
administrator retries once the cause is fixed; both actions are safe to
repeat. The system process `pdca-document` runs its PDCA tasks the same way
(`asyncBefore`, `R5/PT1M`); an incident there leaves the request open,
which the document listing reports as not made in time after ten minutes
(§6.6). The building block `pdca-taak` runs `actie-gereed` the same way, so
completing the task always succeeds for the user; its
`actie-taak-gestart` runs synchronously within the app's start on purpose
(§6.8), so a failure there fails that start instead of becoming an
incident.

### 7.5 Frontend

A bundle's call resolves with status 0 when GZAC does not answer within 30
seconds, so no page waits forever; the one call known to take longer, plan
creation from an intake (§6.1), waits up to three minutes, within the
backend's claim lease. Every data source on a page has its own state; a
failure is never turned into an empty list (§13.2).

## 8. Platform dependencies

- **Open Plan with Plannen API v1** (plan → subject → positie → doel →
  subdoel, with evaluaties and configuraties). Maykin publishes no versioned
  image of it, so the dev stack builds Open Plan from source, pinned on a
  commit (README).
- **Open Product 1.10 or later.** The start recipe is a typed actie (`api`
  or `formulier`) and the catalog is scoped through the facettype
  `doelcategorie` (§6.2); an older Open Product has neither. The
  instruments are products of its Producten API: found by
  `aanvraag_zaak_urn`, with the producttype's allowed statuses and its
  `verbruiksobject` schema for the hours, and activated by Open Product
  itself on their `start_datum` (§6.3). The dev stack runs
  `maykinmedia/open-product:1.10.0` (Producttypen API 1.8).
- **Valtimo/GZAC with external plugin contracts.** The app needs the plugin
  contract broker (`POST /api/v1/plugin-contract/call`) and user-token
  introspection (`GET /api/v1/external-plugin/user-token/introspect`). Both
  exist on Valtimo's `feature/external-plugin-contracts` branch and are not
  in a released Valtimo version yet. Without them the app starts, but every
  register call and every `/data` call fails (503).
- **Building block tasks and GZAC's Epistola plugin (pending upstream).**
  Completing the task of an actie (§6.8) — like any building block's user
  task — fails (500, the task stays open) while GZAC runs an Epistola
  plugin whose letter-composer write-back looks up the active case
  definition of the task's document on every task completion: a building
  block document has none, and the failed lookup inside a transactional
  service rolls the task submission back although the plugin catches it.
  Seen with Epistola plugin 0.21.0; it needs a plugin version that skips
  documents without case definition. Starting the task is not affected.
- **Iframe navigation (optional, pending upstream).** Navigating GZAC from a
  bundle (the instrument's Dossier button, the jump after plan creation)
  needs a `navigate` handler in GZAC's frontend that is not part of Valtimo
  yet. A GZAC without it ignores the event; everything else works and the
  user navigates by hand.
- **New tab from a bundle (pending upstream).** Opening the form of a
  `formulier` product in a new tab (§6.2, §13.2) needs GZAC's handler for
  the plugin SDK's `openExternal` event and the manifest keyword
  `x-external-link` it reads, implemented on Valtimo branch
  `feature/external-plugin-open-external` (frontend, backend and SDK) and
  not in a released Valtimo version yet. GZAC opens the form only within
  the *Open Formulieren* URL of the PDCA configuration (§3.4). A GZAC
  without the handler never answers, and the page shows the form's link to
  copy and open by hand.
- **Plugin SDK from a Valtimo checkout.** The register plugins build against
  the plugin SDK in `<valtimo>/plugin-host/plugin-sdk` until a published SDK
  exists (README, "Development").
- **A Valtimo plugin host** with the four register plugins uploaded,
  configured and bound. The plugin host must reach the registers itself (in
  local development over `host.docker.internal`, with plain http and
  private addresses allowed).
- **The verzoek route** additionally needs the GZAC stack's Objecten API,
  Objecttypen API and Open Notificaties, and GZAC's Verzoek plugin
  configured for the `InstrumentVerzoek` objecttype
  ([`gzac/case-definitions/README.md`](./gzac/case-definitions/README.md),
  "Setting up the verzoek route in GZAC"). The form route also needs Open
  Formulieren (3.0 or later for `skip_ownership_check`) with a form per
  `formulier` product, the `InstrumentPrefill` objecttype and the
  `objecten` plugin's `prefillObjecttypeUrl`.
- **Document generation** with the shipped process `pdca-document` needs a
  GZAC with the Epistola plugin and an Epistola Document Suite whose tenant
  holds the catalog `pdca-documenten`. The Valtimo dev app on its Epistola
  branch provides both: the plugin (backend jar and frontend module), the
  Suite containers (on port 4000) and an autodeployed "Epistola Document
  Suite" configuration. Elsewhere an administrator imports the process zip
  once, mapping its PDCA and Epistola placeholders, and imports the catalog
  into the tenant
  ([`gzac/system-processes/README.md`](./gzac/system-processes/README.md)).
  Without them the evaluation still completes; its verslag ends MISLUKT,
  and a blank `documentProces` switches document generation off.
- **Downloads from a bundle** need `allow-downloads` in the sandbox of
  GZAC's plugin iframe, which the Valtimo branch with Epistola has. Without
  it the browser silently ignores the verslag's "Downloaden" button; showing
  the verslag works either way.
- **Dossier content.** GZAC serializes a document's content on
  `GET /api/v1/document/{id}` only with
  `valtimo.includeDocumentContentInResponse: true`; otherwise the app reads
  it from the case inspection endpoint (granted, §3.4).

---

# Part 2 — Reference

## 9. REST and `/data` API surface

### 9.1 Host contract and public routes

| Method | Path | Purpose | Caller |
|---|---|---|---|
| GET | `/health` | health poll | public |
| GET | `/plugins/pdca/{version}/plugin-manifest` | the manifest, for the GZAC frontend | public |
| GET | `/plugins/pdca/{version}/bundles/{file}`, `…/bundles/assets/{file}`, `…/bundles/chunks/{file}` | bundle files | public |
| GET | `/api/host/plugins` | discovery: `[{pluginId, version, manifest}]` | GZAC-signed |
| GET | `/api/host/configurations` | pushed configurations, without token | GZAC-signed |
| POST | `/api/host/configurations/{configId}` | configuration push (§4.3) | GZAC-signed, allowed base URL |
| DELETE | `/api/host/configurations/{configId}` | remove a configuration | GZAC-signed |
| PUT | `/api/host/gzac-instances` | announce frontend origins | GZAC-signed, allowed base URL |
| POST | `/plugins/pdca/{version}/actions/{actionKey}` | `aanmaak-instrument`, `update-instrument` (§6.2); `document-aanvraag-ophalen`, `document-gereed` (§6.6); `actie-taak-gestart`, `actie-gereed` (§6.8) | GZAC-signed, active configuration |
| POST | `/plugins/pdca/{version}/data` | the bundles' only API entry (§4.4) | user token via GZAC's frontend |

### 9.2 Routes reachable through `/data`

`DataAccessPolicy` is the allowlist: a call that matches no row (method,
path, query parameters) is a 403. *Caller*: **user** = any verified user;
**plan** = the user can read the dossier of the plan the call addresses
(resolved as in §4.5); **dossier** = the user can read the named dossier;
**admin** = GZAC administrator. Paths below `/api/v1/pdca` are shortened to
`…`.

**Overlay and use cases** (`/api/v1/pdca`)

| Method | Path | Purpose | Caller |
|---|---|---|---|
| GET | `…/accent-colors` | GZAC's accent colour ramp for the bundles (§3.2) | any user |
| PUT | `…/plandetails/{planUuid}` | edit the plan's overlay row (its subdoelgroep; partial; 404 without row) | plan |
| GET | `…/configuratie/{caseDefinitionKey}` | the Open Plan configuratie of a plan case type, `{uuid, naam}` (§5.1); 400 when none is set or Open Plan does not know it | any user |
| GET | `…/voortgangstatussen[?planUuid]` | voortgangsstatussen of the plan's case type; without plan the standard list | user / plan |
| GET | `…/doeldetails?planUuid` | overlay rows of the plan's hoofddoel and subdoelen | plan |
| PUT | `…/doeldetails/{doelUuid}` | create or partially update a (sub)doel's voortgangsstatus and sortering, and write its interne and externe toelichting to Open Plan (§5.2) | plan (of the doel and body `planUuid`) |
| GET | `…/instrumentdetails?planUuid` | overlay rows of the plan's instruments | plan |
| PUT | `…/instrumentdetails/{instrumentUuid}` | create or partially update an instrument's row (keyed by product uuid) (effectiveness, notes); the hours spent go to the product's `verbruiksobject` in Open Product | plan (of the instrument and body `planUuid`) |
| GET | `…/contactmomentdetails?planUuid` | overlay rows of the plan's contactmomenten | plan |
| POST | `…/contactmomenten` | create a contactmoment, taken place or planned (§6.4) | plan (body `planUuid`) |
| PATCH | `…/contactmomenten/{uuid}` | reschedule a planned contactmoment | plan (overlay) |
| GET | `…/evaluaties?planUuid` | completed evaluations with their changes | plan |
| GET | `…/documenten?planUuid` | the plan's documents, the latest request per evaluation (§6.6) | plan |
| GET | `…/documenten/instellingen` | whether documents can be made (`{actief}`) | any user |
| GET | `…/documenten/{id}/inhoud` | a finished document, base64 (404 until GEREED) | plan (of the request) |
| POST | `…/documenten` | make an evaluatieverslag (again) from the current data, or the request still being made; 422 when document generation is off | plan (of the evaluation session in body `bronUuid`) |
| GET | `…/acties?planUuid` | acties of the plan | plan |
| POST | `…/acties` | create an actie under a doel and start its GZAC task (§6.8); an `instrumentUuid` it supports must be a product its subdoel lists, the title at most 255 characters (400 otherwise) | plan (of body `doelUuid`) |
| PATCH | `…/acties/{id}` | edit an actie; status only forward up to PENDING_REVIEW; for an actie with a GZAC task only uitvoerder, priority and start date (409 otherwise) | plan |
| POST | `…/acties/{id}/approve`, `…/acties/{id}/reject` | leave PENDING_REVIEW; 409 for an actie with a GZAC task | plan |
| GET | `…/betrokkenen?planUuid` | betrokkenen of the plan, with what Open Organisatie knows about each (§6.9), the casemanager first | plan |
| POST | `…/betrokkenen` | add a medewerker (`medewerkerUuid`) as betrokkene (`isPrimary` = casemanager); 400 when Open Organisatie does not know it, 409 when already a betrokkene | plan (body `planUuid`) |
| PUT | `…/betrokkenen/{id}/casemanager` | make it the casemanager; returns the plan's betrokkenen | plan |
| DELETE | `…/betrokkenen/{id}` | remove (the casemanager: plan left without one) | plan |
| GET | `…/medewerkers?zoek` | the active medewerkers of Open Organisatie whose name or e-mail contains the text (blank: the first by name), at most 20 | any user |
| GET | `…/medewerkers/{uuid}` | one medewerker, also one that has left (404: unknown) | any user |
| GET | `…/dossiers/{documentId}/plan` | the plan of a plan dossier (404: none) | dossier |
| GET | `…/dossiers/{documentId}/plan-prefill` | create-plan prefill from an intake dossier | dossier |
| POST | `…/plan-intake` | create plan + plan dossier from an intake (§6.1) | dossier (body `documentId`) |
| POST | `…/instrumenten/start` | request a producttype for a subdoel (body `doelUuid`) from a `startdatum`: file the verzoek (202), prepare the form of a `formulier` product (200 `{formulier}`) or plan it (201) (§6.2); locked (§6.7) | plan (of body `doelUuid`) |
| GET | `…/instrumenten/verzoeken?planUuid` | the plan's open verzoeken | plan |
| GET | `…/instrumenten/ingepland?planUuid` | the plan's ingeplande instruments | plan |
| PATCH | `…/instrumenten/ingepland/{id}` | move to another `startdatum`, clearing a refusal; locked | plan (of the row) |
| POST | `…/instrumenten/ingepland/{id}/aanvragen` | request it now (202); 409 in concept; locked | plan (of the row) |
| DELETE | `…/instrumenten/ingepland/{id}` | remove it; locked | plan (of the row) |
| GET | `…/instrumenten?planUuid` | the plan's instruments: per product the product, its subdoel, its overlay row and its dossier (§6.2) | plan |
| POST | `…/instrumenten/{uuid}/starten` | start a `gereed` instrument early (§6.3) | plan (of the instrument) |
| POST | `…/doelen` | add a subdoel (`{planUuid, subdoeltypeUuid, omschrijving?, beoogdeStartdatum?, beoogdeEinddatum?}`, §6.3); locked (§6.7) | plan (body `planUuid`) |
| PATCH | `…/doelen/{uuid}` | edit a subdoel's omschrijving and beoogde dates; locked | plan (of the subdoel) |
| POST | `…/doelen/{uuid}/starten` | start a subdoel | plan (of the subdoel) |
| POST | `…/doelen/{uuid}/afronden` | complete a subdoel (`{behaald, toelichting}`); locked | plan (of the subdoel) |
| POST | `…/doelen/{uuid}/afbreken` | abort a subdoel (`{reden}`); 409 while something under it still runs; locked | plan (of the subdoel) |
| DELETE | `…/doelen/{uuid}` | remove a subdoel; 409 while something of it still runs; locked | plan (of the subdoel) |
| PATCH | `…/plannen/{uuid}` | set the plan's beoogde einddatum (`{beoogdeEinddatum}`); locked | plan |
| PUT | `…/plannen/{uuid}/positie` | move the plan's positie to another positietype (`{positietypeUuid}`); locked | plan |
| POST | `…/plannen/{uuid}/vaststellen`, `…/pauzeren`, `…/hervatten` | the plan's status steps (§6.3) | plan |
| GET | `…/plannen/{uuid}/afsluitcheck` | what is still open before closing | plan |
| POST | `…/plannen/{uuid}/afronden`, `…/afbreken`, `…/heractiveren` | close or reopen the plan | plan |
| POST | `…/evaluation-sessions` | start an evaluation (§6.5) | dossier (`context.documentId`) |
| GET | `…/evaluation-sessions/current` | the user's running session | user (own) |
| POST | `…/evaluation-sessions/current/draft` | save the contactmoment fields | user (own) |
| GET, POST | `…/evaluation-sessions/current/changes` | read / record plan changes | user (own) |
| POST | `…/evaluation-sessions/current/change-toelichting` | set the reason of a change | user (own) |
| POST | `…/evaluation-sessions/current/complete`, `…/cancel` | end the session | user (own) |
| GET | `…/case-definitions` | GZAC case types, for PDCA Beheer | admin |
| GET | `…/case-definitions/{key}/document-paths` | document paths, for the prefill mapping editor | admin |

**Case configuration** (`/api/v1/admin/phase-configs`, §10.2)

| Method | Path | Purpose | Caller |
|---|---|---|---|
| GET | `/api/v1/admin/phase-configs/{caseDefKey}` | one case type's configuration (the tabs read it) | user |
| GET | `/api/v1/admin/phase-configs` | all configurations | admin |
| POST | `/api/v1/admin/phase-configs` | create | admin |
| PUT, DELETE | `/api/v1/admin/phase-configs/{caseDefKey}` | update, delete | admin |

**Display stubs** — `GET /api/v1/registers/personen/{bsn}` and
`GET /api/v1/registers/objecten/{objectId}`: fixed demo data for the
subject's display record (BRP and objects are out of scope), any user. They
answer 404 for an id they do not know, and for every id unless
`pdca.display-stubs.enabled` is set; the bundles then show the subject's id,
without an error (only another failure shows one). An id that is not one plain path segment
(`[A-Za-z0-9._~-]`) cannot reach them through `/data` (the policy refuses
the path): the bundles answer it as not found (404) themselves, without a
call, so the create-plan form falls back to what the intake recorded.

**Register proxy** (`RegisterProxyController`, passes the register's answer
through; `page` and `pageSize` are accepted on every listing)

| Method | Path | Query | Caller and restrictions |
|---|---|---|---|
| GET | `/openplan/plannen/api/v1/{doeltype,subdoeltype,evaluatietype}` | `configuraties__uuid` | user |
| GET | `/openplan/plannen/api/v1/positietype` | — | user |
| GET | `/openproduct/producttypen/api/v1/producttypen` | `facetwaarden__uuid__in` | user |
| GET | `/openproduct/producttypen/api/v1/facettypen` | `naam__iexact` | user |
| GET | `/openplan/plannen/api/v1/plan/{uuid}` | — | plan |
| GET | `/openplan/plannen/api/v1/positie` | `subject__uuid` (required) | the plan of that subject |
| GET | `/openplan/plannen/api/v1/doel` | `positie__uuid` (required) | the plan of that positie |
| PATCH | `/openplan/plannen/api/v1/doel/{uuid}` | — | plan; only `omschrijving` (the toelichting bij het hoofddoel) and `redenWijziging`, which must be `wijzigen`; locked (§6.7) |
| GET | `/openplan/plannen/api/v1/subdoel` | `doel__uuid` (required) | the plan of that doel |
| GET | `/openplan/plannen/api/v1/evaluatie` | `plan__uuid` (required) | plan |
| GET | `/openklant/klantinteracties/api/v1/klantcontacten` | the plan's onderwerpobject (`…ObjectId`, `…CodeObjecttype=plan`, `…CodeRegister=open-plan`) | plan |

The Objecten API has no proxy route; only the backend uses it.

A body field the policy checks (`redenWijziging` above, the `planUuid` of
an overlay upsert, the `documentId` of plan creation) must be a non-blank
string when present; an explicit `null` passes only where it means
something (no `planUuid`). Anything else — a number, an
object, an empty string — is refused (403), so no value reaches a register
or handler without having been checked.

## 10. Overlay data model

The schema is managed by Liquibase changelogs
(`src/main/resources/config/liquibase/`, applied at boot) and validated
against the entities at boot (`spring.jpa.hibernate.ddl-auto: validate`), so
drift stops the app. Seed changelogs provide the case configurations of
the demo case types, with the names of the Open Plan configuraties the
register seed creates.

### 10.1 Entities (`domain/`)

| Entity (table) | Key | Holds |
|---|---|---|
| `PlanDetails` (`plan_details`) | `planUuid` | the subject index — `subjectUuid` (the subject in Open Plan), `subjectType` (PERSON or OBJECT), `subjectSleutel` (the bsn or object id; indexed with the case type for the one-active-plan rule) —, `caseDefinitionKey`, `dossierId` (plan dossier, unique), `intakeDossierId` (unique: one plan per intake), `subdoelgroep` |
| `PlanIntake` (`plan_intake`) | `intakeDossierId` | plan creation from an intake: `status` IN_AANMAAK → GEREED, `planUuid` once created, `claimToken` + `claimedUntil` (the owned claim and its lease; every write is a conditional update on the token) |
| `DoelDetails` (`doel_details`) | `doelUuid` (the hoofddoel's or a subdoel's uuid) | `planUuid`, `voortgangStatus` (a code of the plan's list, §5.2), `sortering` (the hoofddoel −1, the subdoelen 0 and up) |
| `InstrumentDetails` (`instrument_details`) | `instrumentUuid` (column `product_uuid`: the product in Open Product) | `planUuid`, `resultaat` (behaald or gefaald, once `update-instrument` completed it), `effectiviteitScore` (1–5) and `effectiviteitToelichting`, `afbreekReden`, `interneNotitie`, `externeNotitie` |
| `IngeplandInstrument` (`ingepland_instrument`) | id | a product chosen for a subdoel, not requested yet (§6.2): `planUuid`, `doelUuid` (the subdoel), `producttypeUuid`, `productUrn` (the producttype URN; unique per subdoel), `startdatum`, `fout` (the registers' last refusal), `geclaimdTot` (the lease of the request filing it), `aangemaaktOp`; deleted once its verzoek is filed |
| `ContactmomentDetails` (`contactmoment_details`) | `contactmomentUuid` (= klantcontact uuid) | `planUuid`, `geplandeDatum`, `deelnemers`, `actiepunten`, `evaluationSessionId` |
| `InvolvedParty` (`involved_party`) | id | `planUuid`, `medewerkerUuid` (the medewerker in Open Organisatie; unique per plan), `isPrimary` (the casemanager; at most one per plan, partial unique index), `createdAt` |
| `Action` (`action`) | id | `doelUuid` (a subdoel or the hoofddoel), optional `instrumentUuid` (column `product_uuid`) and `contactmomentUuid`, title, description, `ActionStatus` (PLANNED → IN_PROGRESS → PENDING_REVIEW → COMPLETED/REJECTED; with a task only → COMPLETED or CANCELLED by the task), assignee name, priority, dates, result, `taakProcessInstanceId` (the GZAC process of its task, §6.8; unique) |
| `EvaluationSession` (`evaluation_session`) | id | `dossierId`, `planUuid`, `caseDefinitionKey`, `userLogin`, `EvaluationSessionStatus` (RUNNING → COMPLETED/CANCELLED; at most one RUNNING per user), start/end, `deelnemers` (filled in at the start, §6.5), `verslag` (the gespreksverslag, of any length), `geenVerslag` and `geenVerslagToelichting` (no gespreksverslag, and why), `geplandContactmomentUuid`, `contactmomentUuid`, `vastgesteldGewijzigd` (a locked part of the plan was changed in it, §6.7; never written by a save) |
| `EvaluationChange` (`evaluation_change`) | id | `sessionId`, `subjectType` (PLAN, POSITIE, HOOFDDOEL, SUBDOEL, INSTRUMENT, ACTIE), `subjectUuid` (the register uuid; the product uuid of an instrument, the overlay id of an actie), `subjectTitel`, `soort`, `vanWaarde`, `naarWaarde`, `toelichting` |
| `DocumentAanvraag` (`document_aanvraag`) | id | a document made by the document process (§6.6): `planUuid`, `dossierId` (the plan dossier the process runs on), `soort` (EVALUATIEVERSLAG), `bronUuid` (the evaluation session), `status` (AANGEVRAAGD → BEZIG → GEREED/MISLUKT), `processInstanceId` (its GZAC process; unique), `gegevens` (JSON data snapshot, cleared when the request ends), `bestandsnaam`, `mediatype`, `inhoud` (the PDF, GEREED only), `foutmelding` (MISLUKT only), `aangevraagdDoor`, `aangevraagdOp`, `bijgewerktOp`; at most one open request per (`soort`, `bronUuid`) |
| `PhaseConfig` (`phase_config`) | id, unique `caseDefinitionKey` | the case configuration (§10.2) |
| `StoredPluginConfiguration` (`plugin_configuration`) | `configId` | pushed configuration: `title`, `properties`, `serviceToken` (encrypted), `gzacBaseUrl`, `eventSubscriptions`, `grantedContracts`; never returned by any API |

**Writing overlay rows.** The `PUT` endpoints of `PdcaResource`
(`PlanOverlayService`) are partial updates: an absent field keeps its value,
an explicit `null` clears it. A plan's row is created only by plan creation
(§6.1). A new doel, instrument or contactmoment row names its plan, which is
checked against the register object (the (sub)doel's plan through the plan
structure, §5.1, the instrument's through the subdoel that lists it, the
klantcontact's onderwerpobject; 400 otherwise), before the transaction that
writes it. The register fields among them — a (sub)doel's interne and
externe toelichting, an instrument's hours — are written to the register
first, also outside that transaction. An instrument's resultaat and abort
reason change only through `update-instrument` (§6.2); a contactmoment row
only with its contactmoment (§6.4). Overlay rows have no delete endpoints:
they go with their register object through the lifecycle use cases.

### 10.2 Case configuration (`PhaseConfig`)

`PhaseConfig` is the configuration of one GZAC case type, edited in PDCA
Beheer; the name is historical and it holds no phases. Its fields (JSON
text columns, apart from the name):

- `configuratieNaam` — set on a plan case type: the name of the Open Plan
  configuratie of its plans, whose types are a plan's choices (§5.1);
  resolved by name at runtime, so no environment-specific uuid is stored;
- `voortgangStatussen` — `[{code, naam, betekenis}]` in display order;
  empty = the standard list (`VoortgangStatusOptie.STANDAARD`, §5.2);
  `betekenis` is `GAAT_GOED`, `NEUTRAAL`, `LET_OP` or `GAAT_NIET_GOED`.
  `PhaseConfigService` validates on save (every status named, names unique
  ignoring case, none named like a lifecycle label a doel shows: Gepland,
  Gestart, Afgerond, Afgebroken, Niet behaald) and assigns the code of a new
  status once, from its name (`Wacht op inwoner` → `WACHT_OP_INWONER`);
- `subdoelMapping` — hoofddoeltype name → subdoeltype names that may be
  chosen under it. The register relates neither to the other (both only
  belong to the configuratie), so this catalog lives here until Open Plan
  models it. Empty (or no entry for the
  hoofddoel) means all subdoeltypen; an already-chosen subdoel stays
  selectable. The goals tab and the create-plan form read it live; the W&P
  intake's form.io form carries a copy (it cannot reach the app's API);
- `prefillMapping` — document path per plan field, for an intake case type
  (empty = default paths);
- `planCaseDefinitionKey` — set on an intake case type: the plan case type
  of the plans it creates (§6.1).

An update (`PUT …/phase-configs/{caseDefKey}`) is a partial update like the
overlay's: an absent field keeps its value, an explicit `null` clears it.
PDCA Beheer sends `null` for what a form leaves empty, so clearing the plan
case type turns an intake case type back into a plan case type.

## 11. Configuration

All settings are environment variables bound to `pdca.*`, `spring.*`,
`server.*` and `logging.*` in `src/main/resources/application.yml`; the
table with defaults and meaning is in
[`README.md`, "Configuration"](./README.md#configuration). The property
groups: `pdca.gzac` (base-url override, active configuration id, allowed
base URLs, frontend origins), `pdca.host` (host secret, signature
tolerance), `pdca.encryption`, `pdca.registers` (pager, contract
limiter and the medewerker directory's time to live, §6.9), `pdca.data.rate-limit`, `pdca.display-stubs`, and Spring's
datasource and HTTP client timeouts. There is no register configuration:
register URLs and tokens live in the register plugin configurations in GZAC.
The functional settings kept in GZAC are the PDCA configuration properties
`documentProces` and `formulierenUrl` (§3.4), pushed with the
configuration; the app holds no Epistola or Open Formulieren settings.

## 12. GZAC configuration as code

- **`gzac/case-definitions/`** — five case types as importable zips built
  from their source json (`./gradlew buildGzacZips`; source and zip are
  committed together): the plan case types `inwonerplan` and
  `binnenhof-renovatie`, the intake case types `intake-werk-participatie`
  and `renovatie-intake`, and the instrument dossier `instrument-verzoek`;
  `gzac/objecttypen/` holds the JSON schemas of the verzoek objecttype
  `InstrumentVerzoek` and the prefill objecttype `InstrumentPrefill`
  (§6.2). Plan
  dossiers have no tasks of their own: their process is start → end, the
  app creates them and `startableByUser` is false. The plan case types
  link the task building block (below) with input mappings from
  `/bouwblokStart`, which their schemas declare.
- **`gzac/bouwblokken/`** — building blocks as importable zips, built by
  `./gradlew buildGzacZips` like the case zips: `pdca-taak.zip`, one task
  with a title, description and deadline given at its start, the task of
  an actie when its start data names one (§6.8;
  `config/building-block/pdca-taak/1-0-0/`, final): its document, the
  process `pdca-taak` (`BB:pdca-taak:1.0.0`), the start form and the task's
  form (uitkomst and resultaat), and its two PDCA links, which name the
  plugin but no configuration (GZAC resolves it through the case type's
  building-block link, which the app maps). A case type that links it maps
  the start data from `/bouwblokStart` into its document. It is imported
  before the case types that link it.
- **The PDCA couplings ship in the zips** (the plan case tabs, the
  `create-plan` task-form link, the instrument dossier's three
  plugin-action links) with the fixed placeholder configuration id
  `00000000-0000-4000-8000-00000000dca0`, which GZAC's import maps to the
  real "PDCA Planbeheer" configuration.
- **Released versions are immutable** (`"final": true`); every change goes
  into a new version directory `config/case/<key>/<x-y-z>/` (for a building
  block `config/building-block/<key>/<x-y-z>/`).
- **`gzac/system-processes/`** — global processes outside any case
  definition, imported through Process management: `pdca-document.zip`
  (`config/global/bpmn/pdca-document.bpmn` and its process links, built by
  `./gradlew buildGzacZips` like the case zips). Its PDCA links carry the
  same placeholder as the case zips, its Epistola links
  (`epistola-generate-document`, `epistola-download-document`) the
  placeholder `00000000-0000-4000-8000-0000dca00005`; the import's
  `pluginConfigurationMappings` map both. The BPMN has no version tag: GZAC
  deploys a new version only for a changed BPMN, and an import replaces the
  latest version's process links, so importing again is safe.
- **`gzac/epistola/catalogs/pdca-documenten/`** — the authored Epistola
  catalog with the theme `pdca` and the template `evaluatieverslag`, whose
  data model is the snapshot of §6.6. It is imported into the Suite tenant
  of GZAC's Epistola configuration as `local/<tenant>/pdca-documenten`
  (Epistola API v2); the import installs the release of its
  `catalog.json`, so a change to the catalog raises that version.
- **`gzac/dev-setup/`** — the local dev setup: a small Kotlin program
  (Gradle source set `devSetup`) that configures a running local GZAC (a
  Valtimo checkout's dev app with its gzac-docker-compose stack) through
  GZAC's admin REST API, logged in as the dev administrator, with the values
  of `dev-values.json`: the register plugins (upload, configurations), the
  verzoek route (objecttype, object management, Verzoek plugin, Notificaties
  callback), the Epistola templates (the catalog imported, with its release, into
  the Suite tenant, called directly with the tenant's API key), the app's
  registration, the task building block and, once GZAC has discovered the
  running app, its
  configuration with grants, properties and contract bindings, the case zips
  (placeholder mapped, `instrument-verzoek` with the stack's zaak type link)
  and the document process (both placeholders mapped, the Epistola one to
  the dev app's Epistola configuration). Every step looks up and creates or updates, so it can be run
  again at any time; a `--check` mode reports, without changing anything,
  what GZAC still lacks. `./gradlew gzacDevSetup` runs it in the
  foreground; `bootRunWithDocker` prints a checklist of the local GZAC
  (Valtimo checkout, Docker, `host.docker.internal`, GZAC backend and
  frontend, the check), offers the setup when something is left to do and
  then runs it in the background next to the app, waiting for GZAC and for
  the app, so either may start first.

Details, versions and the manual setup steps:
[`gzac/case-definitions/README.md`](./gzac/case-definitions/README.md),
[`gzac/system-processes/README.md`](./gzac/system-processes/README.md) and
[`gzac/dev-setup/README.md`](./gzac/dev-setup/README.md).

## 13. Frontend surfaces and UI behaviour

### 13.1 Bundles and surfaces

| Bundle (`frontend/src/`) | Manifest key | GZAC surface | Purpose |
|---|---|---|---|
| `plan-overview` | `plan-overview` | case tab *Planoverzicht* | plan header and status actions, KPIs, plan data (positie, hoofddoel), betrokkenen |
| `plan-goals` | `plan-goals` | case tab *Doelen* | hoofddoel and subdoelen with their voortgang and toelichting, instruments with their notes, acties |
| `plan-evaluations` | `plan-evaluations` | case tab *Evaluaties* | planned and past evaluations with their evaluatieverslag, start of an evaluation |
| `pdca-admin` | `pdca-admin` | page *PDCA Beheer* | case configuration per case type, including its Open Plan configuratie |
| `create-plan` | `create-plan` | task form | prefilled plan creation from an intake (§6.1) |
| `evaluation-panel` | `evaluation` | side panel | the running evaluation (§6.5); once completed, its evaluatieverslag and planning the next one |

GZAC loads each bundle as an iframe sandboxed with `allow-scripts
allow-forms` (no `allow-same-origin`; `allow-downloads` too where the
platform has it, §8), so each runs at an opaque origin of its own and can
reach nothing but its parent window. UI language is Dutch;
components are Carbon. Carbon's styles are compiled per used component
(`shared/styles/carbon.scss`), and the IBM Plex fonts are served with the
bundles, so nothing is loaded from third parties.

### 13.2 Bridge, data access and errors

- **Bridge** (`shared/bridge.ts`, the `valtimo-plugin`/`valtimo-host`
  postMessage protocol): host messages are accepted only from
  `window.parent` and, after `init`, only from `init`'s origin; correlation
  ids are random UUIDs. `init` is authoritative: a bundle starts when it
  arrives, however late (*"Wachten op GZAC…"* after 1.5 s). `pluginData`
  carries every API call (§4.4), `submitTask` completes the task form,
  `offerPanel` offers the side panel, `navigateHost` posts the plugin SDK's
  `navigate` event; a `ResizeObserver` reports the content height and the
  theme follows GZAC's.
- **Navigation** — the sandbox blocks navigating the page, so only
  `navigateHost` can move GZAC, and GZAC (with the pending handler, §8)
  follows it only for case routes and while the user's click is still
  active. A jump posted from a click works (the instrument's Dossier
  button); one after a slow call is skipped (after plan creation).
- **New tab** — the sandbox blocks `window.open` too, so the form of a
  `formulier` product is opened by GZAC: once the backend has prepared it,
  `openExternalHost` posts the plugin SDK's `openExternal` event with the
  form url, and GZAC opens it in a new tab (no `opener`) only when the url
  lies within the *Open Formulieren* URL of the PDCA configuration
  (manifest `x-external-link`, §3.4) and the user's click is still active,
  then answers `openExternalResult`. When it does not open the form —
  outside that URL, the click expired during a slow request, the browser
  refused the tab, or a GZAC from before the event that never answers
  (`unsupported` after two seconds) — a modal shows the link to copy, with
  the reason (no browser dialog, see below).
- **No browser dialogs** — without `allow-modals` the bundles never use
  `alert`/`confirm`/`prompt` (ESLint `no-alert`); confirmations are Carbon
  modals.
- **One HTTP client** (`shared/http.ts`) on top of `pluginData`: a failed
  call rejects with `HttpError {status, detail, body}` and callers branch on
  the status, never on the message. `foutmelding` words a failure: 401
  *"Sessie verlopen — herlaad de pagina"*; 429 *"Te veel verzoeken — probeer
  het over een minuut opnieuw"* (instead of the backend's own text); the
  policy's generic 403 *"Geen toegang tot dit dossier"* on a plan tab,
  *"Alleen beheerders hebben toegang tot PDCA Beheer"* in Beheer; status 0
  *"Geen verbinding met GZAC"*; otherwise the backend's `detail` or the
  register's `invalidParams`. Endpoints are in `shared/api.ts`, the
  evaluation calls in `shared/evaluationSession.ts`. Register listings in
  the browser (`listAll`) read at most 20 pages; a longer listing fails
  instead of showing part of it, like the backend's pager (§7.2).
- **Every source has its own state** (`useResource`: data, error, loading,
  reload). What a page cannot work without (the plan and its structure,
  the voortgangsstatussen, the case configuration) fails the page with a
  retry (`LaadFout`); an optional part says in place that it could not be
  loaded (`NietGeladen`) — for example no "Instrument aanvragen" menu while
  the requestable producttypen are unknown, or no type choices while the
  configuratie's types are unknown.
- **The plan's structure** is read top-down through the proxy: the plan,
  then with the subject from the plan details (§10.1) its positie
  (`positie?subject__uuid`), the hoofddoel under it (`doel?positie__uuid`)
  and the subdoelen under that (`subdoel?doel__uuid`); `usePlanData` returns
  them as `structuur`, the subdoelen in the overlay's `sortering`. The
  plan's instruments come from the backend in one call
  (`GET /instrumenten?planUuid`, §6.2), never from Open Product directly.
- **Type lists** come per plan case type: `GET /configuratie/{caseKey}`
  gives the Open Plan configuratie, then `laadPlanTypen`/`usePlanTypen`
  read its doeltypen and subdoeltypen (`configuraties__uuid`) and its
  positietypen (the full list, filtered in the browser on their
  `configuraties`).
- **Shared hooks** — `usePlanVoorDossier` behind `PlanDossierPagina` (the
  frame of the three plan tabs; 404 = no plan yet), `usePlanData` (the parts
  of a plan a tab needs, in parallel), `useEvaluatieSessie`,
  `useOpenVerzoeken`, `useDocumenten` (the plan's documents, §13.3),
  `useCaseConfig`, `usePlanTypen`, and `useSubmit` (blocks a second submit; a failure stays
  in the modal or form).
- **Dates** (`shared/dates.ts`) — a plain date is a calendar day and never
  converted; a datetime shows its local date and time.

### 13.3 Behaviour that matters for correctness

- **Instruments are products managed by their dossier** (§6.2): a row
  shows the product status (*Gepland* for gereed, *Gestart* for actief,
  *Afgerond* for verlopen — *Niet behaald* with resultaat `gefaald` —,
  *Afgebroken* for ingetrokken), its hours and the **Dossier** button (to
  `/cases/<key>/document/<id>` from the instrument's dossier), never
  Afronden or Afbreken. A gereed one offers *Starten*. The close-plan modal
  blocks while one is gereed or actief.
- **Subdoel abort and removal** follow the backend rule (§6.3): the modal
  names what still runs under the subdoel — each gereed or actief
  instrument, open aanvraag and open actie task — and says how to end it,
  and offers no confirm until nothing runs.
- **Subdoelen order** — above the list a *Sorteren op* choice: startdatum
  (the default, oldest first; the beoogde startdatum while the subdoel has
  not started), beoogde einddatum or naam, each ascending
  or descending; a subdoel without the date goes last, ties keep the order
  the subdoelen were added in (`sortering`, `plan-goals/subdoelVolgorde.ts`). The choice is the
  viewer's own and lasts while the tab is open: the sandboxed iframe has no
  storage of its own. Each subdoel card shows both dates (*Start* and
  *Beoogd*), and adding or editing a subdoel sets both (the beoogde
  einddatum strictly after the beoogde startdatum).
- **Plan lock** (§6.7) — while the plan's status is not `concept` and
  outside the user's evaluation of the plan, the tabs disable what is
  locked, with the hint *"Wijzig je tijdens een evaluatie"*: on the Doelen
  tab "Subdoel toevoegen", a subdoel's Afronden, Bewerken, Afbreken and
  Verwijderen and "Instrument aanvragen", with a *Plan vastgesteld* notice;
  on the Planoverzicht the toelichting bij het hoofddoel and the positie.
- **Plan status** is Open Plan's (*Concept*, *Vastgesteld*, *Gepauzeerd*,
  *Afgerond*, *Afgebroken*). The status menu offers the one step that
  applies — *Vaststellen* in concept, *Pauzeren* when vastgesteld,
  *Hervatten* when paused — plus *Afronden* and *Afbreken* while the plan
  is open and *Heractiveren* once it is closed; each is a backend use case
  (§6.3). The plan header shows naam, status, positie, the beoogde
  einddatum and, once closed, the einddatum and reason.
- **Acties** (§6.8) — the actie modal says the actie becomes a task in the
  dossier's task list with its title, description and deadline, which are
  fixed from then on. An actie with a task shows its status and *Taak in
  GZAC* while the task is open, never the status buttons, and once ended
  *Afgerond* or *Vervallen* with its resultaat; an older actie keeps
  Starten, Ter beoordeling and Goedkeuren/Afkeuren.
- **Instruments enter only through "Instrument aanvragen"**, which appears
  only when the subdoel has requestable producttypen; the empty list says
  which of the two applies. Choosing a product asks its startdatum (today
  by default, no past dates): the button reads *Nu aanvragen* for today on
  a vastgesteld plan and *Plannen* otherwise, and the text says when the
  instrument is requested. An instrument row shows its startdatum. A
  `formulier` product (`startSoort`: the type of its StartInstrument actie
  in the producttype listing the page already loads; the backend decides)
  reads *via formulier* in the
  menu, asks no startdatum and opens its prefilled form in a new tab (§13.2)
  while the page stays; on a plan in concept it is disabled (*"Via een
  formulier aan te vragen zodra het plan is vastgesteld"*). The page then
  says it shows as *Aangevraagd* once the form is submitted, and in an
  evaluation records `PRODUCT_FORMULIER_GEOPEND`.
- **Ingeplande instruments** show under their subdoel (earliest first) as
  *Gepland (concept)* or *Gepland* with *start <datum>*. The section
  header counts the subdoel's instruments by the status they show, only the
  statuses that occur (*"Instrumenten (1 gestart, 1 aangevraagd, 2
  gepland)"*, open verzoeken as aangevraagd). A gepland row's menu offers *Startdatum wijzigen*,
  *Nu aanvragen* (vastgesteld) and *Verwijderen*, locked like the
  requests (§6.7); a refused one shows *"Niet aangevraagd: <reden>"* with
  *Opnieuw proberen*. Aborting or removing the subdoel says they are
  dropped, closing the plan warns that they lapse. In an evaluation the
  page records `PRODUCT_INGEPLAND`, `INSTRUMENT_STARTDATUM` and
  `INGEPLAND_VERWIJDERD`.
- **Open verzoeken** show as *Aangevraagd* rows under their subdoel; after
  ten minutes the row adds *"nog geen dossier na N minuten"*, the sign that
  the notification route, the Verzoek plugin or `aanmaak-instrument` is
  stuck. After a request the page polls with growing pauses — 2, 4, 8, then
  16 s — until the verzoek is no longer open or about a minute has passed,
  and stops on unmount. After opening a form the page does the same each
  time the user returns to its tab (`visibilitychange`), also while the
  verzoek has not appeared yet, until it has been seen; so *Aangevraagd*
  appears without reloading and not before the form filed the verzoek.
  When the Objecten API cannot be read the page says so instead.
- **Lifecycle actions are use cases** (§6.3): every button that changes a
  status calls one backend endpoint; the close-plan modal shows the
  afsluitcheck first. A closed subdoel shows its register status and no
  voortgangsstatus, only its interne and externe notitie (the subdoel's
  `notitieIntern`/`notitieExtern`, written through the doeldetails). A
  subdoel completed as niet behaald is `afgebroken` in Open Plan and shows
  as *Afgebroken* with its reason.
- **Plangegevens** on the Planoverzicht edit the casemanager (one of the
  betrokkenen), the toelichting bij het hoofddoel (the hoofddoel's
  `omschrijving`, the bundles' only direct register write, recorded on
  HOOFDDOEL in an evaluation) and the positie (a positietype of the
  configuratie, `PUT /plannen/{uuid}/positie`, recorded on POSITIE);
  hoofddoel and subdoelgroep come from the intake and are read-only.
  Editing a subdoel shows its subdoeltype read-only.
- **Instrument catalog** — the producttypen offered under a subdoel are
  those with a `doelcategorie` facet value its subdoeltype lists in
  `facetten`, narrowed by the doelgroep of the plan's subject type.
- **PDCA Beheer** — each plan case type picks its Open Plan configuratie
  (`configuratieNaam`; the names come from the configuraties the type lists
  name, with free text when they cannot be read), and the subdoelmapping
  editor offers that configuratie's doeltypen and subdoeltypen.
- **Betrokkenen are picked, not typed** (§6.9): the Betrokkenen card and
  the create-plan form choose a medewerker with `MedewerkerKiezer`, a combo
  box that searches `GET /medewerkers?zoek` as the user types (debounced)
  and shows name, functie and organisatie; nothing about a medewerker can
  be entered. The card shows a betrokkene the register no longer knows as
  "Onbekende medewerker" with its uuid, still removable. In the create-plan
  form every betrokkene the intake recorded is resolved to a medewerker as
  soon as the form is filled (`zoekMedewerker`: the e-mail address, else the
  exact name, when exactly one matches); a row without a medewerker shows
  what the intake recorded, counts as missing (`ontbreekt`) and blocks the
  plan until the user picks one or removes the row.
- **Beoogde einddata** show as "Beoogd: <datum>": the plan's in the plan
  header and in the hoofddoel card (next to the subdoel dates, so it is
  clear whether they fit), a subdoel's in its card header; the subdoel modal
  and the create-plan rows set them. A date that has passed while its doel
  (or plan) is still actief is shown in red with *verlopen* — flagged, never
  blocked; during an evaluation a change is recorded as
  `BEOOGDE_EINDDATUM`.
- **Evaluation** — while the user's own session runs on the plan, the
  Planoverzicht and Doelen tabs show an "Evaluatie loopt" banner;
  the Evaluaties tab shows the running evaluation on top (owner only). The
  panel's *Deelnemers* field opens filled in by the backend (§6.5); the
  *Gespreksverslag* has no counter or limit; the box *Er is geen
  gespreksverslag* hides it and asks *Waarom is er geen gespreksverslag?*
  instead (a text typed before stays in the draft but is not recorded, and
  the panel says so). *Evaluatie afronden* is enabled with a gespreksverslag
  or with that toelichting, and the confirmation names what is recorded.
  The agenda of the planned evaluation the session carries out is shown in
  the panel. Autosave sends a partial draft 700 ms after the last edit; the
  box travels as an explicit boolean, since the backend leaves a field it
  does not receive unchanged. Completing writes a pending draft first, so
  the latest texts are the ones recorded. The Evaluaties tab shows a
  completed evaluation's gespreksverslag from the session (the full text),
  or why there is none; the klantcontact's `inhoud` is shown only for a
  contactmoment without an evaluation (*Notitie*) and for a planned one
  (*Agenda*).
- **One word for each thing** — the text the behandelaar writes is the
  *gespreksverslag*, the generated PDF the *evaluatieverslag*; "verslag" on
  its own appears in no UI text, so the two cannot be confused.
- **Evaluatieverslag** (`shared/Evaluatieverslag.tsx`) — after completing,
  the side panel shows the verslag of the evaluation (nothing when document
  generation is off); the Evaluaties tab shows it on every completed
  evaluation's card, behind "Evaluatieverslag bekijken", and "Downloaden" saves the
  PDF under its file name (a blob link clicked from the button; the PDF
  already read for the viewer is reused). While it is being made the
  component says so, a failure shows the reason with "Opnieuw maken", an
  evaluation without one offers "Evaluatieverslag maken" when documents can be
  made (`…/documenten/instellingen`) and shows nothing otherwise.
  `useDocumenten` reads the plan's documents again every 3 seconds while
  one of them is open (one read at a time; a failed read keeps the last list
  and the polling going) and stops on unmount; the PDF itself is read only
  when it is shown. The request is recorded with the completion, so when
  the Evaluaties tab sees the evaluation end (its session polling, §6.5) and
  reloads the plan data and the documents, the evaluation appears with its
  verslag being made, without reloading the tab. A failed listing is
  reported in place and never fails the tab.
- **PDF in the sandbox** (`shared/PdfViewer.tsx`, `shared/pdfjs.ts`) — the
  sandboxed iframe cannot open the browser's PDF viewer, so the PDF is drawn
  with pdf.js (legacy build, loaded as a lazy chunk on
  first use), every page on a canvas as wide as the viewer, sharp on
  high-density screens and drawn again after a resize. At an opaque origin
  a web worker cannot be started from the bundle's URL, so pdf.js runs its
  worker code on the main thread (importing the worker module sets
  `globalThis.pdfjsWorker`, which makes pdf.js skip `new Worker`) and
  fetches nothing: no wasm decoders, cMaps or standard font data, the
  generated PDFs embed their fonts.
- **Create-plan form** — the choice lists are the configuratie's doeltypen,
  subdoeltypen and positietypen; a hoofddoel needs a positie. The titel
  defaults to *"Plan – <naam> – <startdatum dd-mm-jjjj>"*; a titel another
  plan has (400 *"er bestaat al een plan met deze titel"*) shows on the
  titel field until it changes. Each instrument row has an optional startdatum
  (empty: its subdoel's), and the section says the instruments are planned
  and requested from their startdatum once the plan is vastgesteld. A
  backend refusal is shown above the button and leaves the form usable; a
  409 says the plan is still being created; after
  an interrupted creation it says that submitting again reuses what exists;
  warnings come with the success message. The task completes only on a
  complete plan.

## 14. Maintaining this document

For every change to features, endpoints, data model, integrations,
configuration or flows: update the relevant section(s) here in the **same**
commit, rewriting the section rather than appending to it, and remove what
the change made obsolete. Setup and operation go in `README.md`, GZAC
configuration details in the `gzac/` READMEs.
