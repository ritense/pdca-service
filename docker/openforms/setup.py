# Sets up the Open Formulieren of docker-compose.yml for the form route of
# the PDCA app (ARCHITECTURE.md §6.2): the admin user, the services of the
# local GZAC stack's Objecten and Objecttypen API, an Objects API group and
# the demo form `instrument-aanvraag`. Idempotent: a rerun brings everything
# back to this definition.
#
# The form reads the InstrumentPrefill object the app created (the url's
# `initial_data_reference`) without ownership check, shows the product and
# its startdatum, asks a toelichting and on submission files an
# InstrumentVerzoek with `type`, `bsn` and the prefilled `data` plus the
# toelichting; GZAC's Verzoek plugin takes it from there.
#
# Runs in a Django shell of the Open Formulieren container (openforms-init).
import os

from django.contrib.auth import get_user_model
from zgw_consumers.constants import APITypes, AuthTypes
from zgw_consumers.models import Service

from openforms.config.models import GlobalConfiguration
from openforms.contrib.objects_api.models import ObjectsAPIGroupConfig
from openforms.forms.models import (
    Form,
    FormDefinition,
    FormRegistrationBackend,
    FormStep,
    FormVariable,
)
from openforms.variables.constants import FormVariableDataTypes, FormVariableSources

FORM_SLUG = "instrument-aanvraag"
PREFILL_OBJECTTYPE = "00000000-0000-4000-8000-0000dca00007"
VERZOEK_OBJECTTYPE = "00000000-0000-4000-8000-0000dca00001"


def log(message):
    print(f"[openforms-setup] {message}")


# --------------------------------------------------------------- admin user

User = get_user_model()
admin, created = User.objects.get_or_create(
    username="admin", defaults={"email": "admin@example.com", "is_staff": True, "is_superuser": True}
)
if created:
    admin.set_password("admin")
    admin.save()
log(f"admin user {'created' if created else 'present'}")

config = GlobalConfiguration.get_solo()
config.ask_privacy_consent = False
config.ask_statement_of_truth = False
config.save()

# ------------------------------------------------------------------ services


def service(slug, label, api_type, api_root, token=None):
    defaults = {
        "label": label,
        "api_type": api_type,
        "api_root": api_root,
        "auth_type": AuthTypes.api_key if token else AuthTypes.no_auth,
        "header_key": "Authorization" if token else "",
        "header_value": f"Token {token}" if token else "",
    }
    obj, _ = Service.objects.update_or_create(slug=slug, defaults=defaults)
    return obj


objecten = service(
    "pdca-objecten", "Objecten API (GZAC stack)", APITypes.orc,
    os.environ["PDCA_OBJECTEN_API_URL"], os.environ["PDCA_OBJECTEN_API_TOKEN"],
)
objecttypen = service(
    "pdca-objecttypen", "Objecttypen API (GZAC stack)", APITypes.orc,
    os.environ["PDCA_OBJECTTYPEN_API_URL"], os.environ["PDCA_OBJECTTYPEN_API_TOKEN"],
)
# The Objects API registration wants a Documenten and Catalogi API in its
# group; with no document type configured it never calls them.
documenten = service("pdca-documenten-unused", "Documenten API (unused)", APITypes.drc, "http://localhost/documenten/api/v1/")
catalogi = service("pdca-catalogi-unused", "Catalogi API (unused)", APITypes.ztc, "http://localhost/catalogi/api/v1/")

group, _ = ObjectsAPIGroupConfig.objects.update_or_create(
    identifier="pdca",
    defaults={
        "name": "PDCA (GZAC stack)",
        "objects_service": objecten,
        "objecttypes_service": objecttypen,
        "drc_service": documenten,
        "catalogi_service": catalogi,
    },
)
log(f"Objects API group '{group.name}' at {objecten.api_root}")

# ---------------------------------------------------------------------- form

COMPONENTS = [
    {
        "type": "content",
        "key": "uitleg",
        "label": "Uitleg",
        "html": "<p>De gegevens van het plan zijn al ingevuld. Vul aan wat nog ontbreekt en verstuur de aanvraag.</p>",
    },
    {
        "type": "textfield",
        "key": "productTitel",
        "label": "Instrument",
        "disabled": True,
    },
    {
        "type": "date",
        "key": "startdatum",
        "label": "Startdatum",
        "disabled": True,
    },
    {
        "type": "textarea",
        "key": "toelichting",
        "label": "Toelichting",
        "description": "Wat moet de uitvoerder nog weten voor deze aanvraag?",
        "validate": {"required": True},
    },
]

definition, _ = FormDefinition.objects.update_or_create(
    slug=FORM_SLUG,
    defaults={"name": "Aanvraag", "configuration": {"display": "form", "components": COMPONENTS}},
)
form, created = Form.objects.update_or_create(
    slug=FORM_SLUG,
    defaults={
        "name": "Instrument aanvragen",
        "internal_name": "PDCA instrument-aanvraag",
        "active": True,
        "send_confirmation_email": False,
        "ask_privacy_consent": "disabled",
        "ask_statement_of_truth": "disabled",
        "show_progress_indicator": False,
    },
)
FormStep.objects.update_or_create(form=form, form_definition=definition, defaults={"order": 0})
FormStep.objects.filter(form=form).exclude(form_definition=definition).delete()
FormVariable.objects.synchronize_for(definition)


def user_variable(key, name, data_type, initial_value, **prefill):
    FormVariable.objects.update_or_create(
        form=form,
        key=key,
        defaults={
            "name": name,
            "source": FormVariableSources.user_defined,
            "data_type": data_type,
            "initial_value": initial_value,
            "prefill_plugin": prefill.get("plugin", ""),
            "prefill_options": prefill.get("options", {}),
        },
    )


# One prefill configuration fills every variable from the prefill object
# (paths relative to the object's record data).
user_variable(
    "aanvraag", "Aanvraag (prefill)", FormVariableDataTypes.object, {},
    plugin="objects_api",
    options={
        "objects_api_group": group.pk,
        "objecttype_uuid": PREFILL_OBJECTTYPE,
        "objecttype_version": 1,
        "skip_ownership_check": True,
        "auth_attribute_path": [],
        "variables_mapping": [
            {"variable_key": "aanvraag", "target_path": ["data"]},
            {"variable_key": "verzoektype", "target_path": ["type"]},
            {"variable_key": "bsn", "target_path": ["bsn"]},
            {"variable_key": "productTitel", "target_path": ["data", "productTitel"]},
            {"variable_key": "startdatum", "target_path": ["data", "startdatum"]},
        ],
    },
)
user_variable("verzoektype", "Verzoektype", FormVariableDataTypes.string, "instrument")
user_variable("bsn", "Bsn", FormVariableDataTypes.string, "")

FormRegistrationBackend.objects.update_or_create(
    form=form,
    key="instrument-verzoek",
    defaults={
        "name": "InstrumentVerzoek",
        "backend": "objects_api",
        "options": {
            "version": 2,
            "objects_api_group": group.pk,
            "objecttype": VERZOEK_OBJECTTYPE,
            "objecttype_version": 1,
            "update_existing_object": False,
            "auth_attribute_path": [],
            "upload_submission_csv": False,
            "iot_submission_report": "",
            "iot_submission_csv": "",
            "iot_attachment": "",
            "transform_to_list": [],
            # The prefilled data first, then the form's own field into it.
            "variables_mapping": [
                {"variable_key": "verzoektype", "target_path": ["type"]},
                {"variable_key": "bsn", "target_path": ["bsn"]},
                {"variable_key": "aanvraag", "target_path": ["data"]},
                {"variable_key": "toelichting", "target_path": ["data", "toelichting"]},
            ],
        },
    },
)
log(f"form '{form.name}' {'created' if created else 'updated'}: {os.environ.get('BASE_URL', '')}/{FORM_SLUG}/")
