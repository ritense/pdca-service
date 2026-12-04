# Open Organisatie plugin (`openorganisatie`)

Serves the contract **`nl.ritense.openorganisatie@1`** on an
[Open Organisatie](https://github.com/maykinmedia/open-organisatie) instance (Organisatie API v0).
The PDCA app reads the medewerkers (with their functies) and the organisatorische eenheden from it. Build, results, error codes and
installation are shared by the register plugins: see [`../README.md`](../README.md).

## Contract surface

| Resource | Operations | Query |
|---|---|---|
| `medewerkers` | `list`, `get` | `page`, `pageSize` |
| `organisatorische-eenheid` | `list` | `page`, `pageSize` |

A medewerker embeds its functies; the organisatorische eenheden list the functies that belong to
them, which is how the app names a medewerker's organisation. Everything is read-only: nothing is
created, changed or deleted, and a listing takes no other filters than the page parameters.

## Configuration

| Property | |
|---|---|
| `openOrganisatieUrl` | Base URL without `/organisatie/api/v0`, as the plugin host reaches it (egress target) |
| `openOrganisatieToken` | Token of an Open Organisatie API user, sent as `Authorization: Token <token>` (secret) |

A new configuration starts with the local development values: `http://host.docker.internal:7506`
and the dev token the PDCA compose stack provisions. The unreachable code is
`OPENORGANISATIE_UNREACHABLE`.
