# The producttypen catalog (themas, organisaties, the facettype doelcategorie
# and the producttypen) that the PDCA app offers as instruments. The inwoner
# (W&P) producten carry the five W&P portfolio themes (Perspectief,
# Randvoorwaarden, Persoonlijke vermogens, Kansen, Werkgeversdienstverlening);
# the object-domain producten keep their own themes. Idempotent.
#
# The facettype "doelcategorie" scopes the catalog to subdoeltypen via their
# facetten: its values have FIXED uuids, an Open Plan subdoeltype carries the
# URNs of the values it offers (docker/openplan/reference_data.py), and a
# producttype carries the values under which the plan page offers it
# (ARCHITECTURE.md §6.2). Themas stay the catalog's own taxonomy.
#
# Instrument producttypen allow the product statuses the plan uses (gereed,
# actief, verlopen, ingetrokken) and validate the verbruiksobject that holds
# the hours spent ({"uren": n}).
#
# Every producttype also gets the actie "StartInstrument": that is what makes
# it requestable from a plan. The actie is the start recipe the PDCA app
# reads. An actie of type "api" (method post) files a verzoek: its url is the
# Objecten API the verzoek lands in (informational; the app reaches that API
# through its GZAC contract) and the static "objecttype" of its mapping is
# the objecttype of the verzoek. That objecttype URL is environment-specific
# (the Objecttypen API of the GZAC stack), so it comes from the environment
# variable PDCA_INSTRUMENT_VERZOEK_OBJECTTYPE; without it the actie is
# created without objecttype and the app refuses the request with a message
# that says so — set the objecttype on the actie in the Open Product admin,
# or run this script again with the variable set. A rerun without it keeps
# the objecttype the actie has, also one from before Open Product 1.10; the
# rest of the actie is reset. The parameter "startStatus" is the status the
# instrument starts with in the plan (actief or gepland).
#
# With PDCA_FORMULIER_URL set (an Open Formulieren form that turns an
# InstrumentPrefill object into an InstrumentVerzoek; locally the compose
# stack's docker/openforms form), the producttype FORMULIER_PRODUCT is
# requested through that form instead: its actie gets type "formulier", the
# form as url and the static "prefillObjecttype"
# (PDCA_INSTRUMENT_PREFILL_OBJECTTYPE). Without it every producttype is a
# verzoek product, and a rerun turns that producttype back into one.
#
# Runs in a Django shell of the Open Product container (1.10 or later: typed
# acties and facetten). Locally init.py executes it after provisioning the
# dev token; on any other environment run it on its own, so the existing API
# tokens stay untouched:
#
#   PDCA_INSTRUMENT_VERZOEK_OBJECTTYPE=https://.../api/v2/objecttypes/<uuid> \
#   PDCA_INSTRUMENT_PREFILL_OBJECTTYPE=https://.../api/v2/objecttypes/<uuid> \
#   PDCA_FORMULIER_URL=https://.../instrument-aanvraag/ \
#   PDCA_OBJECTEN_URL=https://.../objecten \
#     python src/manage.py shell < reference_data.py
import os
from datetime import date

from openproduct.locaties.models import Organisatie
from uuid import UUID

from openproduct.producttypen.models import Actie, FacetType, FacetWaarde, JsonSchema, Parameter, ProductType, Thema

START_ACTIE = "StartInstrument"
DOELCATEGORIE_FACET = "doelcategorie"
# Must match docker/openplan/reference_data.py.
FACETWAARDEN = {
    "Randvoorwaarden": "77777777-7777-7777-7777-777777777701",
    "Perspectief": "77777777-7777-7777-7777-777777777702",
    "Persoonlijke vermogens": "77777777-7777-7777-7777-777777777703",
    "Kansen": "77777777-7777-7777-7777-777777777704",
    "Werkgeversdienstverlening": "77777777-7777-7777-7777-777777777705",
    "Analyse & Advies": "77777777-7777-7777-7777-777777777711",
    "Training & Educatie": "77777777-7777-7777-7777-777777777712",
    "Inspectie & Controle": "77777777-7777-7777-7777-777777777713",
}
TOEGESTANE_STATUSSEN = ["gereed", "actief", "verlopen", "ingetrokken"]
VERBRUIKSOBJECT_SCHEMA = "pdca-instrument-verbruik"
VERZOEK_OBJECTTYPE = os.environ.get("PDCA_INSTRUMENT_VERZOEK_OBJECTTYPE", "").strip()
PREFILL_OBJECTTYPE = os.environ.get("PDCA_INSTRUMENT_PREFILL_OBJECTTYPE", "").strip()
FORMULIER_URL = os.environ.get("PDCA_FORMULIER_URL", "").strip()
FORMULIER_PRODUCT = "FINANCIELE-INTAKE"
# Where the verzoek lands: the url of an api actie (Open Product requires one;
# the app reaches the Objecten API through its GZAC contract).
OBJECTEN_URL = os.environ.get("PDCA_OBJECTEN_URL", "http://host.docker.internal:8010").rstrip("/")


def mapping(static):
    """A mapping in the shape Open Product validates for api and formulier acties."""
    result = {"variabelen": {"producttype": {"productTitel": "$.naam"}}}
    if static:
        result["static"] = static
    return result


def start_actie(code):
    """The type, method, url and mapping of a producttype's StartInstrument actie."""
    if FORMULIER_URL and code == FORMULIER_PRODUCT:
        static = {"prefillObjecttype": PREFILL_OBJECTTYPE, "prefillObjecttypeVersion": "1"} if PREFILL_OBJECTTYPE else {}
        return "formulier", "", FORMULIER_URL, mapping(static)
    static = {"objecttype": VERZOEK_OBJECTTYPE, "objecttypeVersion": "1"} if VERZOEK_OBJECTTYPE else {}
    return "api", "post", f"{OBJECTEN_URL}/api/v2/objects", mapping(static)


def huidige_statics(actie):
    """The static entries of an actie's mapping; a list is the shape from before Open Product 1.10."""
    static = actie.mapping.get("static") if isinstance(actie.mapping, dict) else None
    if isinstance(static, list):
        oud = {item.get("name"): item.get("value") for item in static if isinstance(item, dict)}
        return {
            "objecttype": oud.get("type"),
            "objecttypeVersion": oud.get("typeVersion"),
            "prefillObjecttype": oud.get("prefillType"),
            "prefillObjecttypeVersion": oud.get("prefillTypeVersion"),
        }
    return static if isinstance(static, dict) else {}


def ensure_start_actie(pt):
    soort, method, url, gewenst = start_actie(pt.code)
    actie = Actie.objects.filter(producttype=pt, naam=START_ACTIE).first()
    if actie is None:
        Actie.objects.create(producttype=pt, naam=START_ACTIE, type=soort, method=method, direct_url=url, mapping=gewenst)
        return "created"
    # Without the variable, the objecttype the actie has survives the rerun.
    sleutel = "prefillObjecttype" if soort == "formulier" else "objecttype"
    huidig = huidige_statics(actie)
    if sleutel not in gewenst.get("static", {}) and huidig.get(sleutel):
        gewenst["static"] = {sleutel: str(huidig[sleutel]), f"{sleutel}Version": str(huidig.get(f"{sleutel}Version") or "1")}
    if (actie.type, actie.method, actie.direct_url, actie.mapping) != (soort, method, url, gewenst):
        actie.type, actie.method, actie.direct_url, actie.mapping = soort, method, url, gewenst
        actie.save()
        return f"updated ({soort})"
    return "present"


def ensure_parameter(pt, naam, waarde):
    Parameter.objects.get_or_create(producttype=pt, naam=naam, defaults={"waarde": waarde})


def thema(naam):
    obj = Thema.objects.filter(naam=naam, hoofd_thema=None).first()
    if obj is None:
        obj = Thema.objects.create(naam=naam, hoofd_thema=None, gepubliceerd=True)
    return obj


def organisatie(code, naam, stad=""):
    obj, _ = Organisatie.objects.get_or_create(code=code, defaults={"naam": naam, "stad": stad})
    return obj


def facettype():
    obj = FacetType.objects.filter(naam__iexact=DOELCATEGORIE_FACET).first()
    if obj is None:
        obj = FacetType.objects.create(
            naam=DOELCATEGORIE_FACET,
            omschrijving="Doelcategorie waaronder het producttype in een plan wordt aangeboden; Open Plan subdoeltypen verwijzen ernaar in hun facetten",
            facetteerbaar=True,
            meervoudig_toegestaan=True,
            verplicht=False,
        )
        print(f"[openproduct-reference-data] Facettype {DOELCATEGORIE_FACET} created")
    return obj


DOELCATEGORIE = facettype()


def facetwaarde(naam):
    obj, _ = FacetWaarde.objects.get_or_create(
        uuid=UUID(FACETWAARDEN[naam]), defaults={"facet_type": DOELCATEGORIE, "naam": naam}
    )
    return obj


def verbruiksobject_schema():
    obj, _ = JsonSchema.objects.update_or_create(
        naam=VERBRUIKSOBJECT_SCHEMA,
        defaults={
            "schema": {
                "type": "object",
                "properties": {"uren": {"type": "integer", "minimum": 0}},
            }
        },
    )
    return obj


VERBRUIKSOBJECT = verbruiksobject_schema()


# "doelcategorieen" are the doelcategorie facet values of the subdoeltypen
# the producttype is offered under (docker/openplan/reference_data.py).
PRODUCTTYPEN = [
    {
        "code": "WERKFIT-TRAJECT",
        "naam": "Werkfit Traject WIO",
        "samenvatting": "Traject gericht op het vergroten van werkfit-vaardigheden binnen de WIO-doelgroep",
        "doelgroep": "burgers",
        "thema": "Persoonlijke vermogens",
        "doelcategorieen": ("Persoonlijke vermogens",),
        "organisatie": ("WERKSE", "Werkse!", "Delft"),
        "keywords": ["werkzoekenden", "wio-doelgroep"],
        "duur": "6 maanden",
    },
    {
        "code": "JOBCOACHING",
        "naam": "Jobcoaching",
        "samenvatting": "Individuele begeleiding op de werkplek door een gecertificeerde jobcoach",
        "doelgroep": "burgers",
        "thema": "Kansen",
        "doelcategorieen": ("Kansen",),
        "organisatie": ("RANDSTAD", "Randstad", "Diemen"),
        "keywords": ["arbeidsbeperking", "werkenden met ondersteuningsbehoefte"],
        "duur": "12 maanden",
    },
    {
        "code": "LEERBAARHEIDSTOETS",
        "naam": "Leerbaarheidstoets",
        "samenvatting": "Assessment om leervermogen en ontwikkelmogelijkheden in kaart te brengen",
        "doelgroep": "burgers",
        "thema": "Perspectief",
        "doelcategorieen": ("Perspectief",),
        "organisatie": ("ROC-MONDRIAAN", "ROC Mondriaan", "Den Haag"),
        "keywords": ["jongeren", "herintreders"],
        "duur": "2 weken",
    },
    {
        "code": "ORIENTEREND-AANBOD",
        "naam": "Orienterend Aanbod",
        "samenvatting": "Korte orientatieperiode om werkinteresses en mogelijkheden te verkennen",
        "doelgroep": "burgers",
        "thema": "Perspectief",
        "doelcategorieen": ("Perspectief",),
        "organisatie": ("GEMEENTE-DEN-HAAG", "Gemeente Den Haag", "Den Haag"),
        "keywords": ["werkzoekenden", "statushouders"],
        "duur": "3 maanden",
    },
    {
        "code": "NAZORGTRAJECT",
        "naam": "Nazorgtraject",
        "samenvatting": "Nazorg en monitoring na succesvolle plaatsing op een werkplek",
        "doelgroep": "burgers",
        "thema": "Werkgeversdienstverlening",
        "doelcategorieen": ("Werkgeversdienstverlening",),
        "organisatie": ("GEMEENTE-DEN-HAAG", "Gemeente Den Haag", "Den Haag"),
        "keywords": ["nazorg", "recent geplaatste werknemers"],
        "duur": "6 maanden",
    },
    {
        "code": "BRANDVEILIGHEIDSONDERZOEK",
        "naam": "Brandveiligheidsonderzoek",
        "samenvatting": "Onderzoek naar brandveiligheid van gebouwen en objecten",
        "doelgroep": "bedrijven_en_instellingen",
        "thema": "Analyse & Advies",
        "doelcategorieen": ("Analyse & Advies",),
        "organisatie": ("BRANDWEER-NL", "Brandweer NL", "Arnhem"),
        "keywords": ["gebouweigenaren", "monumentenbeheerders"],
        "duur": "4 weken",
    },
    {
        "code": "BHV-TRAINING",
        "naam": "BHV-training",
        "samenvatting": "Bedrijfshulpverleningstraining conform wettelijke eisen",
        "doelgroep": "bedrijven_en_instellingen",
        "thema": "Training & Educatie",
        "doelcategorieen": ("Training & Educatie",),
        "organisatie": ("VEILIGHEIDSREGIO", "Veiligheidsregio", "Den Haag"),
        "keywords": ["bhv-ers", "medewerkers"],
        "duur": "2 dagen",
    },
    {
        "code": "INSPECTIEDIENST",
        "naam": "Inspectiedienst",
        "samenvatting": "Technische inspectie en controle van installaties en constructies",
        "doelgroep": "bedrijven_en_instellingen",
        "thema": "Inspectie & Controle",
        "doelcategorieen": ("Inspectie & Controle",),
        "organisatie": ("TUV-NEDERLAND", "TUV Nederland", "Best"),
        "keywords": ["gebouweigenaren", "installatiebeheerders"],
        "duur": "1 week",
    },
    {
        "code": "FINANCIELE-INTAKE",
        "naam": "Financiele Intake",
        "samenvatting": "Inventarisatie van de financiele situatie en mogelijkheden voor ondersteuning",
        "doelgroep": "burgers",
        "thema": "Randvoorwaarden",
        "doelcategorieen": ("Randvoorwaarden",),
        "organisatie": ("GEMEENTE-DEN-HAAG", "Gemeente Den Haag", "Den Haag"),
        "keywords": ["bijstandsgerechtigden", "minima"],
        "duur": "2 weken",
    },
]

for spec in PRODUCTTYPEN:
    pt = ProductType.objects.filter(code=spec["code"]).first()
    if pt is None:
        # ProductType.gepubliceerd is derived from the publication window.
        pt = ProductType(
            code=spec["code"],
            doelgroep=spec["doelgroep"],
            publicatie_start_datum=date.today(),
            keywords=spec["keywords"],
        )
        pt.set_current_language("nl")
        pt.naam = spec["naam"]
        pt.samenvatting = spec["samenvatting"]
        pt.save()
        pt.themas.add(thema(spec["thema"]))
        pt.organisaties.add(organisatie(*spec["organisatie"]), through_defaults={"rol": "leverancier"})
        Parameter.objects.create(producttype=pt, naam="duur", waarde=spec["duur"])
        print(f"[openproduct-reference-data] Producttype {spec['code']} created")
    else:
        print(f"[openproduct-reference-data] Producttype {spec['code']} already present")
    # Also for a producttype from before the facet existed.
    pt.facetwaarden.add(*[facetwaarde(naam) for naam in spec["doelcategorieen"]])
    ensure_parameter(pt, "startStatus", "actief")
    if pt.toegestane_statussen != TOEGESTANE_STATUSSEN or pt.verbruiksobject_schema_id != VERBRUIKSOBJECT.id:
        pt.toegestane_statussen = TOEGESTANE_STATUSSEN
        pt.verbruiksobject_schema = VERBRUIKSOBJECT
        pt.save()
    print(f"[openproduct-reference-data] Producttype {spec['code']}: actie {START_ACTIE} {ensure_start_actie(pt)}")

if not VERZOEK_OBJECTTYPE:
    print(
        "[openproduct-reference-data] PDCA_INSTRUMENT_VERZOEK_OBJECTTYPE is not set: the StartInstrument acties "
        "carry no objecttype yet; set it on the acties in the Open Product admin or rerun with the variable."
    )
print(f"[openproduct-reference-data] Done. {ProductType.objects.count()} producttypen in register.")
