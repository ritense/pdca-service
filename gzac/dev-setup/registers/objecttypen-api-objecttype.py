# Creates an objecttype (fixed uuid, published version 1) in the Objecttypen
# API of the local GZAC stack. Idempotent; a changed schema updates version 1.
# Run through setup-registers.sh, which fills in the uuid, names, description
# and the schema from gzac/objecttypen/.
import datetime
import json

from objecttypes.core.models import ObjectType, ObjectVersion

OBJECTTYPE_UUID = "__UUID__"
NAME = "__NAME__"
NAME_PLURAL = "__NAME_PLURAL__"
DESCRIPTION = "__DESCRIPTION__"
SCHEMA = json.loads(r'''__SCHEMA__''')
today = datetime.date.today()

objecttype, created = ObjectType.objects.get_or_create(
    uuid=OBJECTTYPE_UUID,
    defaults=dict(
        name=NAME,
        name_plural=NAME_PLURAL,
        description=DESCRIPTION,
        data_classification="open",
        maintainer_organization="Ritense",
        contact_person="PDCA",
        update_frequency="unknown",
        labels={},
        created_at=today,
        modified_at=today,
    ),
)
version = ObjectVersion.objects.filter(object_type=objecttype, version=1).first()
if version is None:
    ObjectVersion.objects.create(
        object_type=objecttype, version=1, created_at=today, modified_at=today,
        published_at=today, json_schema=SCHEMA, status="published",
    )
    print(f"[objecttypen-api] objecttype {NAME} {'created' if created else 'present'}, version 1 published")
elif version.json_schema != SCHEMA:
    version.json_schema = SCHEMA
    version.modified_at = today
    version.save()
    print(f"[objecttypen-api] objecttype {NAME} present, version 1 schema updated")
else:
    print(f"[objecttypen-api] objecttype {NAME} present, version 1 up to date")
