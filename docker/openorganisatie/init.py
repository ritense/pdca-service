# Idempotent dev provisioning for the local Open Organisatie container.
# Executed via `manage.py shell -c "exec(open('/init/init.py').read())"` from the
# openorganisatie-init service in docker-compose.yml, after migrate.
#
# 1. Creates the `admin`/`admin` superuser.
# 2. Creates the API token with a fixed key (the local development token the
#    openorganisatie plugin's configuration screen starts with). Open
#    Organisatie authenticates the Organisatie API with Django REST framework
#    tokens bound to a user, so the token belongs to `admin`; the header is
#    `Authorization: Token <key>`. DRF keys are 40 characters at most.
from django.contrib.auth import get_user_model

from rest_framework.authtoken.models import Token

TOKEN_KEY = "pdca-openorganisatie-dev-token-012345678"

User = get_user_model()
admin = User.objects.filter(username="admin").first()
if admin is None:
    admin = User.objects.create_superuser("admin", "admin@example.com", "admin")
    print("[openorganisatie-init] superuser 'admin' created")

if Token.objects.filter(key=TOKEN_KEY).exists():
    print("[openorganisatie-init] API token already present for 'admin'")
else:
    Token.objects.filter(user=admin).delete()
    Token.objects.create(user=admin, key=TOKEN_KEY)
    print("[openorganisatie-init] API token created for 'admin'")
