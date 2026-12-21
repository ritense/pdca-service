# Reference data the PDCA app uses directly through the Open Plan API: the
# domeinen, one configuratie per plan case type, and per configuratie its
# positietypen, hoofddoeltypen (doeltypen), subdoeltypen and the
# evaluatietype. FIXED uuids so environments stay comparable. Idempotent: a
# rerun updates names and links of existing rows.
#
# Runs in a Django shell of the Open Plan container. Locally init.py executes
# it after provisioning the dev token; on any other environment run it on its
# own, so the existing API tokens stay untouched:
#
#   python src/manage.py shell < reference_data.py
from uuid import UUID

from openplan.plannen.models import (
    Configuratie,
    DoelType,
    Domein,
    Evaluatietype,
    PositieType,
    SubdoelType,
)

# Values of the Open Product facettype "doelcategorie". A subdoeltype carries
# the categories under which the plan page offers producttypen as URNs in its
# facetten. Must match docker/openproduct/reference_data.py.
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


def facet_urn(naam):
    return {"urn": f"urn:pdca:openproduct:facetwaarde:{FACETWAARDEN[naam]}"}


def upsert(model, uid, **velden):
    """Creates the row with this fixed uuid, or brings an existing one in line."""
    obj = model.objects.filter(uuid=UUID(uid)).first()
    if obj is None:
        return model.objects.create(uuid=UUID(uid), **velden)
    gewijzigd = False
    for veld, waarde in velden.items():
        if getattr(obj, veld) != waarde:
            setattr(obj, veld, waarde)
            gewijzigd = True
    if gewijzigd:
        obj.save()
    return obj


INWONERDOMEIN = upsert(Domein, "66666666-6666-6666-6666-666666666601", naam="Inwonerdomein")
OBJECTDOMEIN = upsert(Domein, "66666666-6666-6666-6666-666666666602", naam="Objectdomein")

# One configuratie per plan case type; the PDCA case configuration refers to
# it by name (configuratieNaam).
WERK_EN_PARTICIPATIE = upsert(
    Configuratie,
    "66666666-6666-6666-6666-666666666611",
    naam="Werk en participatie",
    domein=INWONERDOMEIN,
    omschrijving="Plannen van het case type inwonerplan",
)
RENOVATIE_OBJECT = upsert(
    Configuratie,
    "66666666-6666-6666-6666-666666666612",
    naam="Renovatie object",
    domein=OBJECTDOMEIN,
    omschrijving="Plannen van het case type binnenhof-renovatie",
)

# Positietypen: the six DVKM inwonerposities (the intake DMN advises exactly
# these names) and the object positions.
POSITIETYPEN = [
    ("66666666-6666-6666-6666-666666666621", "1. Nog niet beschikbaar voor meedoen of werk", WERK_EN_PARTICIPATIE),
    ("66666666-6666-6666-6666-666666666622", "2. Meedoen voor stabiliteit", WERK_EN_PARTICIPATIE),
    ("66666666-6666-6666-6666-666666666623", "3. Meedoen als eerste stap naar werk", WERK_EN_PARTICIPATIE),
    ("66666666-6666-6666-6666-666666666624", "4. Ontwikkelen richting werk", WERK_EN_PARTICIPATIE),
    ("66666666-6666-6666-6666-666666666625", "5. Snel aan het werk", WERK_EN_PARTICIPATIE),
    ("66666666-6666-6666-6666-666666666626", "6. Aan het werk blijven", WERK_EN_PARTICIPATIE),
    ("66666666-6666-6666-6666-666666666631", "Achterstallig onderhoud", RENOVATIE_OBJECT),
    ("66666666-6666-6666-6666-666666666632", "In renovatie", RENOVATIE_OBJECT),
    ("66666666-6666-6666-6666-666666666633", "Opgeleverd na renovatie", RENOVATIE_OBJECT),
    ("66666666-6666-6666-6666-666666666634", "Structureel geborgd in beheer", RENOVATIE_OBJECT),
]

# Hoofddoeltypen: a plan has exactly one hoofddoel, chosen from these by NAME
# (intake forms, DMN output and prefill all refer to doeltypen by name).
DOELTYPEN = [
    ("88888888-8888-8888-8888-888888888801", "Duurzaam aan het werk", WERK_EN_PARTICIPATIE),
    ("88888888-8888-8888-8888-888888888802", "Financieel zelfredzaam", WERK_EN_PARTICIPATIE),
    ("88888888-8888-8888-8888-888888888803", "Zelfstandig meedoen in de samenleving", WERK_EN_PARTICIPATIE),
    ("88888888-8888-8888-8888-888888888811", "Object structureel veilig in gebruik", RENOVATIE_OBJECT),
]

# (uuid, naam, configuratie, doelcategorieen): the categories scope the
# producttypen offered under the subdoel. The inwonerdomein uses the five W&P
# portfolio themes, the objectdomein its own.
SUBDOELTYPEN = [
    ("88888888-8888-8888-8888-888888889901", "Financiele situatie in kaart brengen", WERK_EN_PARTICIPATIE, ("Randvoorwaarden",)),
    ("88888888-8888-8888-8888-888888889902", "Competenties en werkervaring beoordelen", WERK_EN_PARTICIPATIE, ("Perspectief",)),
    ("88888888-8888-8888-8888-888888889903", "Werkfit vaardigheden ontwikkelen", WERK_EN_PARTICIPATIE, ("Persoonlijke vermogens",)),
    ("88888888-8888-8888-8888-888888889904", "Kinderopvang regelen", WERK_EN_PARTICIPATIE, ("Randvoorwaarden",)),
    ("88888888-8888-8888-8888-888888889905", "Orientatie op passende functies", WERK_EN_PARTICIPATIE, ("Perspectief",)),
    ("88888888-8888-8888-8888-888888889906", "Duurzame plaatsing realiseren", WERK_EN_PARTICIPATIE, ("Kansen",)),
    ("88888888-8888-8888-8888-888888889907", "Nazorg en borging", WERK_EN_PARTICIPATIE, ("Werkgeversdienstverlening",)),
    ("88888888-8888-8888-8888-888888889908", "Taalniveau verbeteren", WERK_EN_PARTICIPATIE, ("Persoonlijke vermogens",)),
    ("88888888-8888-8888-8888-888888889909", "Schulden stabiliseren", WERK_EN_PARTICIPATIE, ("Randvoorwaarden",)),
    ("88888888-8888-8888-8888-888888889911", "Brandveiligheidsrisico's inventariseren", RENOVATIE_OBJECT, ("Analyse & Advies",)),
    ("88888888-8888-8888-8888-888888889912", "Geconstateerde gebreken verhelpen", RENOVATIE_OBJECT, ("Training & Educatie",)),
    ("88888888-8888-8888-8888-888888889913", "Herinspectie uitvoeren", RENOVATIE_OBJECT, ("Inspectie & Controle",)),
    ("88888888-8888-8888-8888-888888889914", "Borging in beheerorganisatie", RENOVATIE_OBJECT, ("Training & Educatie", "Inspectie & Controle")),
]

for uid, naam, configuratie in POSITIETYPEN:
    upsert(PositieType, uid, naam=naam).configuraties.add(configuratie)
for uid, naam, configuratie in DOELTYPEN:
    upsert(DoelType, uid, naam=naam).configuraties.add(configuratie)
for uid, naam, configuratie, categorieen in SUBDOELTYPEN:
    upsert(SubdoelType, uid, naam=naam, facetten=[facet_urn(c) for c in categorieen]).configuraties.add(configuratie)

upsert(Evaluatietype, "66666666-6666-6666-6666-666666666641", naam="Evaluatiegesprek").configuraties.add(
    WERK_EN_PARTICIPATIE, RENOVATIE_OBJECT
)

print(
    f"[openplan-reference-data] Reference data present ({Domein.objects.count()} domeinen, "
    f"{Configuratie.objects.count()} configuraties, {PositieType.objects.count()} positietypen, "
    f"{DoelType.objects.count()} doeltypen, {SubdoelType.objects.count()} subdoeltypen, "
    f"{Evaluatietype.objects.count()} evaluatietypen)"
)
