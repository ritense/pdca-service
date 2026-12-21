# Open Product plugin (`openproduct`)

Serves the contract **`nl.ritense.openproduct@3`** on an
[Open Product](https://github.com/maykinmedia/open-product) instance (Producttypen API v1 and
Producten API v1). The PDCA app reads the requestable products, their start recipes and the
facettype that scopes the catalog to the subdoelen through it, and keeps the instruments of a plan
as producten. Build, results, error codes and installation are shared by the register plugins: see
[`../README.md`](../README.md).

## Contract surface

| Resource | API | Operations |
|---|---|---|
| `producttypen` | `/producttypen/api/v1` | `list`, `get` |
| `acties` | `/producttypen/api/v1` | `list` |
| `facettypen` | `/producttypen/api/v1` | `list` |
| `producten` | `/producten/api/v1` | `list`, `get`, `create`, `update` |

The catalog is read-only and nothing is deleted.

## Configuration

| Property | |
|---|---|
| `openProductUrl` | Base URL without an API path, as the plugin host reaches it (egress target) |
| `openProductToken` | Token of an Open Product API user, sent as `Authorization: Token <token>` (secret) |

A new configuration starts with the local development values: `http://host.docker.internal:7502`
and the dev token the PDCA compose stack provisions. The token's user needs read permissions on
the catalog and write permission (`read_and_write`) on every producttype whose producten the app
creates. The unreachable code is `OPENPRODUCT_UNREACHABLE`.
