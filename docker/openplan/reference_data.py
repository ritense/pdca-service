# Reference data the PDCA app uses directly through the Open Plan API:
# plantypen (= dienstverleningen), named hoofd-/subdoel types (the doeltype
# register; FIXED uuids so environments stay comparable), instrumenttypen,
# relatietypen and the overkoepelend plan. Idempotent.
#
# Runs in a Django shell of the Open Plan container. Locally init.py executes
# it after provisioning the dev token; on any other environment run it on its
# own, so the existing API tokens stay untouched:
#
#   python src/manage.py shell < reference_data.py
from uuid import UUID

from openplan.plannen.models.doelcategorie import DoelCategorie
from openplan.plannen.models.doeltype import DoelType
from openplan.plannen.models.instrumenttype import InstrumentType
from openplan.plannen.models.overkoepelendplan import OverkoepelendPlan
from openplan.plannen.models.plantype import PlanType

for t in ("werk", "pip", "inkomen"):
    PlanType.objects.get_or_create(type=t)

# Doeltype categories carry two things. The marker "Hoofddoel" separates
# hoofddoel types (a plan has exactly one) from subdoel types. Every other
# category is a DOELCATEGORIE and scopes the product catalog: under a subdoel
# the plan page only offers producttypen from Open Product that carry one of
# those categories as a value of the facettype "doelcategorie". A subdoel of
# the inwonerdomein carries two: its DVKM cluster (Perspectief,
# Randvoorwaarden, Persoonlijke vermogens, Kansen), under which a producttype
# for the whole cluster is offered, and its own name, under which the
# producttypen the DVKM links to that subdoel are offered. The objectdomein
# uses its own themes. The names match the facet values
# docker/openproduct/reference_data.py seeds.
HOOFDDOEL_CATEGORIE = "Hoofddoel"


def categorie(naam):
    obj, _ = DoelCategorie.objects.get_or_create(naam=naam)
    return obj


def doeltype(uid, naam, categorieen):
    obj, dt_created = DoelType.objects.get_or_create(uuid=UUID(uid), defaults={"doel_type": naam})
    if not dt_created and obj.doel_type != naam:
        obj.doel_type = naam
        obj.save()
    obj = DoelType.objects.get(uuid=UUID(uid))
    for naam_categorie in categorieen:
        if not obj.categorieen.filter(naam=naam_categorie).exists():
            obj.categorieen.add(categorie(naam_categorie))


# Fixed, defined hoofd- and subdoelen: doelen are chosen
# from this register, no free-text doelen. DoelType.doel_type carries the
# doel's name, in at most 50 characters, so a few DVKM wordings are
# shortened. The intake forms of the bundled case types reference these
# doelen by NAME.
HOOFDDOELTYPEN = [
    # inwonerdomein; the DVKM couples one hoofddoel to each subdoelgroep
    # (the DMN of the intake case type), the fourth is the hoofddoel of
    # inwonerpositie 4 "Ontwikkelen richting werk"
    ("88888888-8888-8888-8888-888888888801", "Duurzaam aan het werk"),
    ("88888888-8888-8888-8888-888888888802", "Financieel zelfredzaam"),
    ("88888888-8888-8888-8888-888888888803", "Zelfstandig meedoen in de samenleving"),
    ("88888888-8888-8888-8888-888888888804", "Inzetbaarheid en perspectief op duurzaam werk"),
    # objectdomein
    ("88888888-8888-8888-8888-888888888811", "Object structureel veilig in gebruik"),
]

# The four clusters of the DVKM aanpak for inwonerpositie 4. Each cluster
# has a doel of its own in the DVKM (in the comments below); the register
# holds only the cluster name, as a category of its subdoelen.
PERSPECTIEF = "Perspectief"  # Vaststellen wat nodig is om inzetbaar te worden
RANDVOORWAARDEN = "Randvoorwaarden"  # Belemmeringen wegnemen die een traject in de weg staan
PERSOONLIJKE_VERMOGENS = "Persoonlijke vermogens"  # Vak- en werknemersvaardigheden naar het niveau van de functie brengen
KANSEN = "Kansen"  # Werkervaring en een leerwerkplek realiseren


def dvkm_subdoel(uid, naam, cluster):
    """A DVKM subdoel: categorised by its cluster and by its own name."""
    return (uid, naam, (cluster, naam))


# (uuid, naam, doelcategorieen) — the categories scope the producttypen offered under the subdoel.
SUBDOELTYPEN = [
    # inwonerdomein: the sixteen subdoelen of the DVKM aanpak for
    # inwonerpositie 4 "Ontwikkelen richting werk", per cluster
    dvkm_subdoel("88888888-8888-8888-8888-888888889921", "Realistisch en uitgesproken beroepsbeeld", PERSPECTIEF),
    dvkm_subdoel("88888888-8888-8888-8888-888888889922", "Leerbaarheid en haalbaar opleidingsniveau bekend", PERSPECTIEF),
    dvkm_subdoel("88888888-8888-8888-8888-888888889923", "Belastbaarheid is onderzocht en vastgelegd", PERSPECTIEF),
    dvkm_subdoel("88888888-8888-8888-8888-888888889924", "Profiel en werkwensen zijn vastgelegd en vindbaar", PERSPECTIEF),
    dvkm_subdoel("88888888-8888-8888-8888-888888889925", "Vervoer naar activiteit, traject of werk geregeld", RANDVOORWAARDEN),
    dvkm_subdoel("88888888-8888-8888-8888-888888889926", "Kinderopvang is geregeld en betaalbaar", RANDVOORWAARDEN),
    dvkm_subdoel("88888888-8888-8888-8888-888888889927", "Financiële belemmeringen voor deelname weggenomen", RANDVOORWAARDEN),
    dvkm_subdoel("88888888-8888-8888-8888-888888889928", "Communicatie ondanks taal- of gehoorbarrière", RANDVOORWAARDEN),
    dvkm_subdoel("88888888-8888-8888-8888-888888889929", "Werknemersvaardigheden op niveau van de werkplek", PERSOONLIJKE_VERMOGENS),
    dvkm_subdoel("88888888-8888-8888-8888-888888889930", "Vakvaardigheden voor het beoogde beroep opgebouwd", PERSOONLIJKE_VERMOGENS),
    dvkm_subdoel("88888888-8888-8888-8888-888888889931", "Diploma of certificaat behaald", PERSOONLIJKE_VERMOGENS),
    dvkm_subdoel("88888888-8888-8888-8888-888888889932", "Taalvaardigheid vervolgstap behaald (A2 naar B1)", PERSOONLIJKE_VERMOGENS),
    dvkm_subdoel("88888888-8888-8888-8888-888888889933", "Sollicitatievaardigheden en presentatie op orde", PERSOONLIJKE_VERMOGENS),
    dvkm_subdoel("88888888-8888-8888-8888-888888889934", "Werkervaring opgedaan in een reële werkomgeving", KANSEN),
    dvkm_subdoel("88888888-8888-8888-8888-888888889935", "Leerwerkplek of opleidingsplaats gerealiseerd", KANSEN),
    dvkm_subdoel("88888888-8888-8888-8888-888888889936", "Bemiddeling naar betaald werk", KANSEN),
    # objectdomein
    ("88888888-8888-8888-8888-888888889911", "Brandveiligheidsrisico's inventariseren", ("Analyse & Advies",)),
    ("88888888-8888-8888-8888-888888889912", "Geconstateerde gebreken verhelpen", ("Training & Educatie",)),
    ("88888888-8888-8888-8888-888888889913", "Herinspectie uitvoeren", ("Inspectie & Controle",)),
    ("88888888-8888-8888-8888-888888889914", "Borging in beheerorganisatie", ("Training & Educatie", "Inspectie & Controle")),
]
for uid, naam in HOOFDDOELTYPEN:
    doeltype(uid, naam, (HOOFDDOEL_CATEGORIE,))
for uid, naam, categorieen in SUBDOELTYPEN:
    doeltype(uid, naam, categorieen)

# The kind of instrument a producttype becomes (its "instrumenttype"
# parameter in Open Product): trajecten are training or coaching, practical
# voorzieningen (vervoer, kinderopvang, tolk) voorziening, diagnostics
# onderzoek, budgets and cheques financiele_ondersteuning.
for t in ("training", "coaching", "voorziening", "onderzoek", "financiele_ondersteuning"):
    InstrumentType.objects.get_or_create(instrument_type=t)

OverkoepelendPlan.objects.get_or_create(
    uuid=UUID("10000000-0000-0000-0000-000000000001"),
    defaults={"titel": "PDCA Prototype", "status": "actief"},
)

print(f"[openplan-reference-data] Reference data present ({DoelType.objects.count()} doeltypen, "
      f"{InstrumentType.objects.count()} instrumenttypen, {PlanType.objects.count()} plantypen)")
