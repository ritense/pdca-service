# Registers an objecttype in the Objecten API of the local GZAC stack and lets
# the stack's API token (used by GZAC, by the objecten plugin on the plugin
# host and by Open Formulieren) read and write its objects. Idempotent. Run
# through setup-registers.sh, which fills in the uuid and name.
from objects.core.models import ObjectType
from objects.token.models import Permission, TokenAuth
from zgw_consumers.models import Service

OBJECTTYPE_UUID = "__UUID__"
NAME = "__NAME__"
TOKENS = ["182c13e2209161852c53cef53a879f7a2f923430"]

service = Service.objects.filter(api_type="orc").order_by("id").first()
if service is None:
    raise SystemExit("[objecten-api] no Objecttypen API service configured")
objecttype, created = ObjectType.objects.get_or_create(
    service=service, uuid=OBJECTTYPE_UUID, defaults={"_name": NAME}
)
print(f"[objecten-api] objecttype {NAME} {'registered' if created else 'present'} under {service.api_root}")
for token in TokenAuth.objects.filter(token__in=TOKENS):
    _, granted = Permission.objects.get_or_create(
        token_auth=token, object_type=objecttype, defaults={"mode": "read_and_write"}
    )
    print(f"[objecten-api] token of '{token.contact_person}': read_and_write {'granted' if granted else 'present'}")
