# The producttypen catalog (themas, organisaties, the facettype doelcategorie
# and the producttypen) that the PDCA app offers as instruments. The inwoner
# (W&P) producten are the trajecten and instrumenten of the DVKM aanpak for
# inwonerpositie 4 "Ontwikkelen richting werk"; the object-domain producten
# keep their own themes. Idempotent.
#
# The facettype "doelcategorie" links the catalog to the subdoelen of Open
# Plan: its values are the doeltype categories of
# docker/openplan/reference_data.py (all but the marker "Hoofddoel"), and a
# producttype carries the categories under which the plan page offers it
# (ARCHITECTURE.md §6.2). A W&P producttype carries the names of the DVKM
# subdoelen it is linked to, so the plan page offers under a subdoel exactly
# the trajecten and instrumenten the DVKM links there; a producttype that
# carried a cluster name instead (Perspectief, Randvoorwaarden, Persoonlijke
# vermogens, Kansen) would be offered under every subdoel of that cluster.
# Themas stay the catalog's own taxonomy: the W&P portfolio theme of the
# product (its cluster, or Werkgeversdienstverlening for the werkgever
# instruments).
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
# instrument starts with in the plan (actief or gepland), the parameter
# "instrumenttype" the Open Plan instrumenttype it gets (one of the
# instrumenttypen docker/openplan/reference_data.py seeds).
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
from openproduct.producttypen.models import Actie, FacetType, FacetWaarde, Parameter, ProductType, Thema

START_ACTIE = "StartInstrument"
DOELCATEGORIE_FACET = "doelcategorie"
VERZOEK_OBJECTTYPE = os.environ.get("PDCA_INSTRUMENT_VERZOEK_OBJECTTYPE", "").strip()
PREFILL_OBJECTTYPE = os.environ.get("PDCA_INSTRUMENT_PREFILL_OBJECTTYPE", "").strip()
FORMULIER_URL = os.environ.get("PDCA_FORMULIER_URL", "").strip()
# A budget is requested with what the plan does not hold (bedrag, toelichting).
FORMULIER_PRODUCT = "MAATWERKBUDGET"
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
            omschrijving="Doelcategorie van Open Plan waaronder het producttype in een plan wordt aangeboden",
            facetteerbaar=True,
            meervoudig_toegestaan=True,
            verplicht=False,
        )
        print(f"[openproduct-reference-data] Facettype {DOELCATEGORIE_FACET} created")
    return obj


DOELCATEGORIE = facettype()


def facetwaarde(naam):
    obj, _ = FacetWaarde.objects.get_or_create(facet_type=DOELCATEGORIE, naam=naam)
    return obj


# The sixteen DVKM subdoelen of inwonerpositie 4, the doelcategorieen of the
# W&P producten (names as docker/openplan/reference_data.py seeds them).
BEROEPSBEELD = "Realistisch en uitgesproken beroepsbeeld"
LEERBAARHEID = "Leerbaarheid en haalbaar opleidingsniveau bekend"
BELASTBAARHEID = "Belastbaarheid is onderzocht en vastgelegd"
PROFIEL = "Profiel en werkwensen zijn vastgelegd en vindbaar"
VERVOER = "Vervoer naar activiteit, traject of werk geregeld"
KINDEROPVANG = "Kinderopvang is geregeld en betaalbaar"
FINANCIEN = "Financiële belemmeringen voor deelname weggenomen"
COMMUNICATIE = "Communicatie ondanks taal- of gehoorbarrière"
WERKNEMERSVAARDIGHEDEN = "Werknemersvaardigheden op niveau van de werkplek"
VAKVAARDIGHEDEN = "Vakvaardigheden voor het beoogde beroep opgebouwd"
DIPLOMA = "Diploma of certificaat behaald"
TAAL = "Taalvaardigheid vervolgstap behaald (A2 naar B1)"
SOLLICITATIE = "Sollicitatievaardigheden en presentatie op orde"
WERKERVARING = "Werkervaring opgedaan in een reële werkomgeving"
LEERWERKPLEK = "Leerwerkplek of opleidingsplaats gerealiseerd"
BEMIDDELING = "Bemiddeling naar betaald werk"

# The W&P portfolio themes (the DVKM clusters, and the werkgever side).
PERSPECTIEF = "Perspectief"
RANDVOORWAARDEN = "Randvoorwaarden"
PERSOONLIJKE_VERMOGENS = "Persoonlijke vermogens"
KANSEN = "Kansen"
WERKGEVERSDIENSTVERLENING = "Werkgeversdienstverlening"

GEMEENTE = ("GEMEENTE-DEN-HAAG", "Gemeente Den Haag", "Den Haag")
WERKSE = ("WERKSE", "Werkse!", "Delft")
ROC_MONDRIAAN = ("ROC-MONDRIAAN", "ROC Mondriaan", "Den Haag")
ALLEHANDENWERK = ("ALLEHANDENWERK", "AlleHandenWerk", "Den Haag")
DUDE_GOED = ("DUDE-GOED", "Dude Goed", "Den Haag")
BA = ("BA", "B&A", "Den Haag")
STRAAT_CONSULAAT = ("STRAAT-CONSULAAT", "Straat Consulaat", "Den Haag")
CAPABEL = ("CAPABEL", "Capabel", "Den Haag")


def wp(code, naam, samenvatting, thema, doelcategorieen, duur, instrumenttype, organisatie=GEMEENTE, keywords=()):
    """A W&P producttype: a traject or instrument of the DVKM aanpak, for burgers."""
    return {
        "code": code,
        "naam": naam,
        "samenvatting": samenvatting,
        "doelgroep": "burgers",
        "thema": thema,
        "doelcategorieen": doelcategorieen,
        "organisatie": organisatie,
        "keywords": list(keywords),
        "duur": duur,
        "instrumenttype": instrumenttype,
    }


# "doelcategorieen" are the doeltype categories of the subdoelen the
# producttype is offered under (docker/openplan/reference_data.py). The W&P
# producten follow the DVKM aanpak for inwonerpositie 4 cluster by cluster;
# a product the DVKM links to subdoelen of more than one cluster carries
# them all (its thema is the cluster it is listed under first).
PRODUCTTYPEN = [
    # Perspectief: vaststellen wat nodig is om inzetbaar te worden
    wp("DPA-DIAGNOSE", "DPA diagnose en loopbaanoriëntatie",
       "Diagnose van mogelijkheden en loopbaanoriëntatie, uitmondend in een realistisch beroepsbeeld",
       PERSPECTIEF, (BEROEPSBEELD,), "6 weken", "training", keywords=("loopbaanoriëntatie", "beroepsbeeld")),
    wp("LEERBAARHEIDSTOETS", "Leerbaarheidstoets",
       "Assessment om leervermogen en haalbaar opleidingsniveau in kaart te brengen",
       PERSPECTIEF, (LEERBAARHEID,), "2 weken", "onderzoek", ROC_MONDRIAAN, keywords=("leerbaarheid", "opleidingsniveau")),
    wp("SOCIAAL-MEDISCHE-ADVISERING", "Sociaal Medische Advisering",
       "Sociaal-medisch advies over de belastbaarheid van de inwoner",
       PERSPECTIEF, (BELASTBAARHEID,), "4 weken", "onderzoek", keywords=("belastbaarheid", "medisch advies")),
    wp("PSYCHISCHE-DIAGNOSE", "Psychische diagnose en hulpverlening",
       "Psychische diagnostiek en de hulpverlening die daaruit volgt",
       PERSPECTIEF, (BELASTBAARHEID,), "3 maanden", "onderzoek", keywords=("belastbaarheid", "psychische klachten")),
    wp("ARBEIDSDESKUNDIG-ONDERZOEK", "Arbeidsdeskundig onderzoek",
       "Arbeidsdeskundig onderzoek naar belastbaarheid en passende arbeid",
       PERSPECTIEF, (BELASTBAARHEID,), "4 weken", "onderzoek", keywords=("belastbaarheid", "arbeidsdeskundige")),
    wp("HALLOWERK-PROFIEL", "HalloWerk profiel en werktesten",
       "Profiel met werkwensen en werktesten op HalloWerk, vindbaar voor werkgevers en accountmanagers",
       PERSPECTIEF, (PROFIEL, SOLLICITATIE), "2 weken", "voorziening", keywords=("hallowerk", "profiel", "werktesten")),
    # Randvoorwaarden: belemmeringen wegnemen die een traject in de weg staan
    wp("VERVOER-FIETS", "Vervoersvoorziening fiets",
       "Een fiets om activiteit, traject of werk te kunnen bereiken",
       RANDVOORWAARDEN, (VERVOER,), "eenmalig", "voorziening", keywords=("vervoer", "fiets")),
    wp("VERVOER-OV", "Vervoersvoorziening OV",
       "Vergoeding van openbaar vervoer naar activiteit, traject of werk",
       RANDVOORWAARDEN, (VERVOER,), "duur van het traject", "voorziening", keywords=("vervoer", "openbaar vervoer")),
    wp("REISKOSTEN-CHIPBIZZ", "Reiskostenvergoeding Chipbizz",
       "Reiskostenvergoeding via Chipbizz voor de duur van het traject",
       RANDVOORWAARDEN, (VERVOER,), "duur van het traject", "financiele_ondersteuning", keywords=("vervoer", "reiskosten")),
    wp("VISUELE-VOORZIENING", "Visuele voorziening",
       "Voorziening voor inwoners met een visuele beperking om traject of werk te kunnen volgen",
       RANDVOORWAARDEN, (VERVOER,), "eenmalig", "voorziening", keywords=("visuele beperking",)),
    wp("FIETSLESSEN", "Fietslessen",
       "Leren fietsen om zelfstandig naar activiteit, traject of werk te kunnen",
       RANDVOORWAARDEN, (VERVOER,), "8 weken", "training", keywords=("vervoer", "fietsen")),
    wp("KINDEROPVANGMAKELAAR", "Kinderopvangmakelaar",
       "Bemiddeling naar passende en betaalbare kinderopvang zodat traject en werk mogelijk worden",
       RANDVOORWAARDEN, (KINDEROPVANG,), "6 weken", "voorziening", keywords=("kinderopvang", "ouders")),
    wp("MAATWERKBUDGET", "Maatwerkbudget",
       "Budget op maat voor kosten die deelname aan traject of werk in de weg staan",
       RANDVOORWAARDEN, (FINANCIEN,), "eenmalig", "financiele_ondersteuning", keywords=("maatwerk", "budget")),
    wp("TBX-WERKNEMERSCHEQUE", "TBX Werknemerscheque",
       "Cheque voor de werknemer ter dekking van kosten bij de start van werk",
       RANDVOORWAARDEN, (FINANCIEN,), "eenmalig", "financiele_ondersteuning", keywords=("werknemerscheque",)),
    wp("OMGAAN-MET-GELD", "Omgaan met geld",
       "Cursus budgetteren en omgaan met geld",
       RANDVOORWAARDEN, (FINANCIEN,), "6 weken", "training", keywords=("budgetteren", "schulden")),
    wp("AOW-VOORLICHTING", "AOW voorlichting",
       "Voorlichting over AOW, pensioen en de financiële gevolgen van werk",
       RANDVOORWAARDEN, (FINANCIEN,), "1 dag", "training", keywords=("aow", "voorlichting")),
    wp("TOLKENDIENST-DHW", "Tolkendienst DHW",
       "Tolk bij gesprekken met de gemeente en uitvoerders van het traject",
       RANDVOORWAARDEN, (COMMUNICATIE,), "per gesprek", "voorziening", keywords=("tolk", "taalbarrière")),
    wp("TOLKVOORZIENING", "Tolkvoorziening (doventolk/schrijftolk)",
       "Doventolk of schrijftolk bij gesprekken, traject en werk",
       RANDVOORWAARDEN, (COMMUNICATIE,), "per gesprek", "voorziening", keywords=("doventolk", "schrijftolk")),
    # Persoonlijke vermogens: vak- en werknemersvaardigheden naar het niveau van de functie brengen
    wp("VRIJWILLIGERSWERK", "Vrijwilligerswerk",
       "Vrijwilligerswerk om werkritme en werknemersvaardigheden op te bouwen",
       PERSOONLIJKE_VERMOGENS, (WERKNEMERSVAARDIGHEDEN,), "6 maanden", "training", keywords=("vrijwilligerswerk", "werkritme")),
    wp("MFIT-INSTAPECONOMIE", "Maatschappelijk Fit — Instapeconomie (wijkpartners)",
       "Maatschappelijk Fit-traject in de instapeconomie bij wijkpartners",
       PERSOONLIJKE_VERMOGENS, (WERKNEMERSVAARDIGHEDEN,), "6 maanden", "training", keywords=("maatschappelijk fit", "wijkpartners")),
    wp("MFIT-COACHING-BA", "Maatschappelijk Fit coaching — B&A",
       "Individuele coaching op maatschappelijke fitheid en werknemersvaardigheden",
       PERSOONLIJKE_VERMOGENS, (WERKNEMERSVAARDIGHEDEN,), "6 maanden", "coaching", BA, keywords=("maatschappelijk fit", "coaching")),
    wp("MFIT-WERKFIT-STRAAT-CONSULAAT", "Maatschappelijk Fit en Werkfit — Straat Consulaat D&T",
       "Maatschappelijk Fit- en Werkfit-traject voor inwoners met een dak- of thuislozenachtergrond",
       PERSOONLIJKE_VERMOGENS, (WERKNEMERSVAARDIGHEDEN,), "6 maanden", "training", STRAAT_CONSULAAT,
       keywords=("maatschappelijk fit", "werkfit")),
    wp("WERKFIT-WNV-ALLEHANDENWERK", "Werkfit Werknemersvaardigheden — AlleHandenWerk",
       "Werkfit-traject gericht op werknemersvaardigheden, met werkervaring in een reële werkomgeving",
       PERSOONLIJKE_VERMOGENS, (WERKNEMERSVAARDIGHEDEN, WERKERVARING), "6 maanden", "training", ALLEHANDENWERK,
       keywords=("werkfit", "werknemersvaardigheden")),
    wp("WERKFIT-WNV-DUDE-GOED", "Werkfit Werknemersvaardigheden — Dude Goed",
       "Werkfit-traject gericht op werknemersvaardigheden, met werkervaring in een reële werkomgeving",
       PERSOONLIJKE_VERMOGENS, (WERKNEMERSVAARDIGHEDEN, WERKERVARING), "6 maanden", "training", DUDE_GOED,
       keywords=("werkfit", "werknemersvaardigheden")),
    wp("WERKFIT-WNV-WIO", "Werkfit Werknemersvaardigheden — WIO",
       "Werkfit-traject gericht op werknemersvaardigheden binnen de WIO-doelgroep, met werkervaring in een reële werkomgeving",
       PERSOONLIJKE_VERMOGENS, (WERKNEMERSVAARDIGHEDEN, WERKERVARING), "6 maanden", "training", WERKSE,
       keywords=("werkfit", "werknemersvaardigheden", "wio-doelgroep")),
    wp("STIP-BAAN", "STiP-baan",
       "Gesubsidieerde STiP-baan: werken aan werknemersvaardigheden op een echte werkplek",
       PERSOONLIJKE_VERMOGENS, (WERKNEMERSVAARDIGHEDEN, WERKERVARING), "12 maanden", "training", keywords=("stip", "gesubsidieerd werk")),
    wp("JOBCOACH-INTERN", "Jobcoach (intern)",
       "Begeleiding op de werkplek door een jobcoach van de gemeente",
       PERSOONLIJKE_VERMOGENS, (WERKNEMERSVAARDIGHEDEN,), "12 maanden", "coaching", keywords=("jobcoach", "begeleiding op de werkplek")),
    wp("WERKBEGELEIDING-INTERN", "Werkbegeleiding (intern)",
       "Werkbegeleiding door de gemeente tijdens traject of werk",
       PERSOONLIJKE_VERMOGENS, (WERKNEMERSVAARDIGHEDEN,), "6 maanden", "coaching", keywords=("werkbegeleiding",)),
    wp("SCHOLING-BEHOUD-UITKERING", "Scholing met behoud van uitkering",
       "Opleiding of cursus met behoud van uitkering, gericht op een diploma of certificaat",
       PERSOONLIJKE_VERMOGENS, (VAKVAARDIGHEDEN, DIPLOMA), "12 maanden", "training", keywords=("scholing", "diploma")),
    wp("CURSUS-HACCP", "Cursus HACCP (Horeca)",
       "HACCP-certificaat voor werk in de horeca",
       PERSOONLIJKE_VERMOGENS, (VAKVAARDIGHEDEN, DIPLOMA), "1 dag", "training", keywords=("haccp", "horeca", "certificaat")),
    wp("LEERBEDRIJF-WIJK-ZORG", "Leerbedrijf in de Wijk — Zorg",
       "Leerwerkplek in de zorg in de eigen wijk, vakvaardigheden leren in de praktijk",
       PERSOONLIJKE_VERMOGENS, (VAKVAARDIGHEDEN, LEERWERKPLEK), "6 maanden", "training", keywords=("leerbedrijf", "zorg")),
    wp("WOT-VAKVAARDIGHEDEN-WIO", "Werkontwikkeltraject Vakvaardigheden — WIO",
       "Werkontwikkeltraject gericht op vakvaardigheden binnen de WIO-doelgroep, op een leerwerkplek",
       PERSOONLIJKE_VERMOGENS, (VAKVAARDIGHEDEN, LEERWERKPLEK), "6 maanden", "training", WERKSE,
       keywords=("werkontwikkeltraject", "wio-doelgroep")),
    wp("WOT-ZORG", "Werkontwikkeltraject Zorg",
       "Werkontwikkeltraject naar een functie in de zorg, op een leerwerkplek",
       PERSOONLIJKE_VERMOGENS, (VAKVAARDIGHEDEN, LEERWERKPLEK), "6 maanden", "training", keywords=("werkontwikkeltraject", "zorg")),
    wp("WOT-ACTIVITEITENBEGELEIDER", "Werkontwikkeltraject Activiteitenbegeleider",
       "Werkontwikkeltraject naar activiteitenbegeleider, op een leerwerkplek",
       PERSOONLIJKE_VERMOGENS, (VAKVAARDIGHEDEN, LEERWERKPLEK), "6 maanden", "training",
       keywords=("werkontwikkeltraject", "activiteitenbegeleider")),
    wp("WOT-HUISHOUDELIJK-THUISZORG", "Werkontwikkeltraject Huishoudelijke medewerker (thuiszorg)",
       "Werkontwikkeltraject naar huishoudelijke medewerker in de thuiszorg, op een leerwerkplek",
       PERSOONLIJKE_VERMOGENS, (VAKVAARDIGHEDEN, LEERWERKPLEK), "6 maanden", "training",
       keywords=("werkontwikkeltraject", "thuiszorg")),
    wp("WOT-VOEDINGSASSISTENTE", "Werkontwikkeltraject Voedingsassistente",
       "Werkontwikkeltraject naar voedingsassistente, op een leerwerkplek",
       PERSOONLIJKE_VERMOGENS, (VAKVAARDIGHEDEN, LEERWERKPLEK), "6 maanden", "training",
       keywords=("werkontwikkeltraject", "voedingsassistente")),
    wp("STAGESTOEL-ZORG", "Stagestoel Zorg",
       "Stageplek in de zorg om vakvaardigheden en werkervaring op te doen",
       PERSOONLIJKE_VERMOGENS, (VAKVAARDIGHEDEN, WERKERVARING), "3 maanden", "training", keywords=("stage", "zorg")),
    wp("ONTWIKKELBAAN", "Ontwikkelbaan",
       "Tijdelijke baan met begeleiding en scholing, gericht op vakvaardigheden, een certificaat en werkervaring",
       PERSOONLIJKE_VERMOGENS, (VAKVAARDIGHEDEN, DIPLOMA, WERKERVARING), "12 maanden", "training",
       keywords=("ontwikkelbaan", "gesubsidieerd werk")),
    wp("TAALACTIVITEITEN-SZW", "Taalactiviteiten SZW",
       "Taalactiviteiten van SZW om het taalniveau richting B1 te brengen",
       PERSOONLIJKE_VERMOGENS, (TAAL,), "3 maanden", "training", keywords=("taal", "nederlands")),
    wp("MONDRIAAN-TAALOPLEIDING", "Mondriaan Taalopleiding",
       "Taalopleiding Nederlands bij ROC Mondriaan",
       PERSOONLIJKE_VERMOGENS, (TAAL,), "6 maanden", "training", ROC_MONDRIAAN, keywords=("taal", "nederlands")),
    wp("TAALTRAINING-CAPABEL-A1-A2", "Taaltraining Capabel — Regulier A1-A2",
       "Reguliere taaltraining van A1 naar A2",
       PERSOONLIJKE_VERMOGENS, (TAAL,), "6 maanden", "training", CAPABEL, keywords=("taal", "a1-a2")),
    wp("TAALTRAINING-CAPABEL-A2-B1", "Taaltraining Capabel — Flankerend A2-B1",
       "Flankerende taaltraining van A2 naar B1, naast traject of werk",
       PERSOONLIJKE_VERMOGENS, (TAAL,), "6 maanden", "training", CAPABEL, keywords=("taal", "a2-b1")),
    wp("SOLLICITATIECENTRUM", "Sollicitatiecentrum",
       "Training in solliciteren en presenteren: cv, brieven en gesprekken",
       PERSOONLIJKE_VERMOGENS, (SOLLICITATIE,), "6 weken", "training", keywords=("solliciteren", "presentatie")),
    # Kansen: werkervaring en een leerwerkplek realiseren
    wp("BEMIDDELING-NAAR-WERK", "Bemiddeling naar werk",
       "Bemiddeling naar een betaalde baan door de gemeente",
       KANSEN, (BEMIDDELING,), "3 maanden", "coaching", keywords=("bemiddeling", "vacatures")),
    wp("HERBEMIDDELING-ACCOUNTMANAGER", "Herbemiddeling door accountmanager",
       "Herbemiddeling naar werk door de accountmanager na uitval of einde contract",
       KANSEN, (BEMIDDELING,), "3 maanden", "coaching", keywords=("herbemiddeling", "accountmanager")),
    wp("IPS-GGZ", "IPS — bemiddeling vanuit GGZ",
       "Individuele plaatsing en steun: bemiddeling naar werk vanuit de GGZ-behandeling",
       KANSEN, (BEMIDDELING,), "12 maanden", "coaching", keywords=("ips", "ggz")),
    wp("PROEFPLAATSING", "Proefplaatsing",
       "Proefplaatsing bij een werkgever met behoud van uitkering, met uitzicht op een contract",
       KANSEN, (BEMIDDELING,), "2 maanden", "coaching", keywords=("proefplaatsing", "werkgever")),
    wp("PROEFPLAATSINGSPREMIE", "Proefplaatsingspremie",
       "Premie voor de werkgever die na een proefplaatsing een contract aanbiedt",
       WERKGEVERSDIENSTVERLENING, (BEMIDDELING,), "eenmalig", "financiele_ondersteuning", keywords=("werkgever", "premie")),
    wp("TBX-WERKGEVERSCHEQUE", "TBX Werkgeverscheque",
       "Cheque voor de werkgever ter dekking van kosten bij het in dienst nemen van de inwoner",
       WERKGEVERSDIENSTVERLENING, (BEMIDDELING,), "eenmalig", "financiele_ondersteuning", keywords=("werkgever", "werkgeverscheque")),
    # objectdomein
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
        "instrumenttype": "coaching",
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
        "instrumenttype": "training",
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
        "instrumenttype": "coaching",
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
    ensure_parameter(pt, "instrumenttype", spec["instrumenttype"])
    print(f"[openproduct-reference-data] Producttype {spec['code']}: actie {START_ACTIE} {ensure_start_actie(pt)}")

if not VERZOEK_OBJECTTYPE:
    print(
        "[openproduct-reference-data] PDCA_INSTRUMENT_VERZOEK_OBJECTTYPE is not set: the StartInstrument acties "
        "carry no objecttype yet; set it on the acties in the Open Product admin or rerun with the variable."
    )
print(f"[openproduct-reference-data] Done. {ProductType.objects.count()} producttypen in register.")
