#!/bin/sh
# One-time setup of the registers of the local GZAC stack (gzac-docker-compose)
# for the verzoek and formulier routes: the objecttypes InstrumentVerzoek and
# InstrumentPrefill in the Objecttypen API and their registration plus token
# permission in the Objecten API. Every step is idempotent. Prints the
# objecttype URLs the Open Product acties need.
#
# The containers are found by their compose project and service
# (GZAC_COMPOSE_PROJECT, default gzac-docker-compose), not by container name.
set -e
cd "$(dirname "$0")"

project="${GZAC_COMPOSE_PROJECT:-gzac-docker-compose}"
container() {
  id=$(docker ps -q --filter "label=com.docker.compose.project=$project" --filter "label=com.docker.compose.service=$1" | head -n 1)
  if [ -z "$id" ]; then
    echo "No running container for service '$1' of compose project '$project'" >&2
    exit 1
  fi
  echo "$id"
}
objecttypen=$(container objecttypen-api)
objecten=$(container objecten-api)

# objecttype <uuid> <name> <plural> <description> <schema file in gzac/objecttypen>
objecttype() {
  UUID="$1" NAME="$2" NAME_PLURAL="$3" DESCRIPTION="$4" SCHEMA_FILE="$5" python3 - <<'PY' | docker exec -i "$objecttypen" python /app/src/manage.py shell
import os, pathlib
script = pathlib.Path("objecttypen-api-objecttype.py").read_text()
for key in ("UUID", "NAME_PLURAL", "NAME", "DESCRIPTION"):
    script = script.replace(f"__{key}__", os.environ[key])
print(script.replace("__SCHEMA__", pathlib.Path("../../objecttypen", os.environ["SCHEMA_FILE"]).read_text()))
PY
  sed -e "s/__UUID__/$1/" -e "s/__NAME__/$2/" objecten-api-objecttype.py | docker exec -i "$objecten" python /app/src/manage.py shell
}

objecttype 00000000-0000-4000-8000-0000dca00001 InstrumentVerzoek InstrumentVerzoeken \
  "Verzoek om een instrument voor een doel van een PDCA-plan" instrument-verzoek.schema.json
objecttype 00000000-0000-4000-8000-0000dca00007 InstrumentPrefill InstrumentPrefills \
  "Vooringevulde aanvraag van een instrument voor een Open Formulieren-formulier" instrument-prefill.schema.json

echo "Objecttype URLs for the StartInstrument acties:"
echo "  verzoek (PDCA_INSTRUMENT_VERZOEK_OBJECTTYPE):  http://host.docker.internal:8011/api/v2/objecttypes/00000000-0000-4000-8000-0000dca00001"
echo "  prefill (PDCA_INSTRUMENT_PREFILL_OBJECTTYPE):  http://host.docker.internal:8011/api/v2/objecttypes/00000000-0000-4000-8000-0000dca00007"
