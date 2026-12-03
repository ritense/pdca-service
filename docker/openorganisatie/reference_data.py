# Reference data the PDCA app reads through the Open Organisatie API: the
# organisatorische eenheden of the gemeente and of the external partners, the
# medewerkers that act as behandelaar or partner in the demo plans, and one
# functie per medewerker (FIXED uuids so environments stay comparable).
# Idempotent.
#
# Runs in a Django shell of the Open Organisatie container. Locally the
# openorganisatie-init service executes it after init.py; on any other
# environment run it on its own, so the existing API tokens stay untouched:
#
#   python src/manage.py shell < reference_data.py
from datetime import date
from uuid import UUID

from openorganisatie.organisatie.models.functie import Functie
from openorganisatie.organisatie.models.functietype import FunctieType
from openorganisatie.organisatie.models.medewerker import Medewerker
from openorganisatie.organisatie.models.organisatorische_eenheid import (
    OrganisatorischeEenheid,
)

FUNCTIE_BEGIN_DATUM = date(2024, 1, 1)


def upsert(model, uid, **fields):
    """Create the row with this uuid or bring an existing one in line with `fields`."""
    obj, created = model.objects.get_or_create(uuid=UUID(uid), defaults=fields)
    if not created:
        changed = [name for name, value in fields.items() if getattr(obj, name) != value]
        if changed:
            for name in changed:
                setattr(obj, name, fields[name])
            obj.save(update_fields=changed)
    return obj


# (uuid, naam, slug)
FUNCTIETYPEN = [
    ("30000000-0000-0000-0000-000000000001", "Medewerker", "medewerker"),
    ("30000000-0000-0000-0000-000000000002", "Adviseur", "adviseur"),
    ("30000000-0000-0000-0000-000000000003", "Leidinggevende", "leidinggevende"),
]
functietypen = {
    slug: upsert(FunctieType, uid, naam=naam, slug=slug) for uid, naam, slug in FUNCTIETYPEN
}

# (uuid, identificatie, naam, soort_organisatie, verkorte_naam)
EENHEDEN = [
    ("30000000-0000-0000-0000-000000000011", "WI", "Werk en Inkomen", "afdeling", "W&I"),
    ("30000000-0000-0000-0000-000000000012", "VB", "Vastgoed en Beheer", "afdeling", "V&B"),
    ("30000000-0000-0000-0000-000000000013", "WERKSE", "Werkse!", "extern", "Werkse!"),
    ("30000000-0000-0000-0000-000000000014", "BRANDWEER", "Brandweer NL", "extern", "Brandweer"),
    ("30000000-0000-0000-0000-000000000015", "RVB", "Rijksvastgoedbedrijf", "extern", "RVB"),
]
eenheden = {
    naam: upsert(
        OrganisatorischeEenheid,
        uid,
        identificatie=identificatie,
        naam=naam,
        soort_organisatie=soort,
        verkorte_naam=verkort,
    )
    for uid, identificatie, naam, soort, verkort in EENHEDEN
}

# (uuid, medewerker_id, voornaam, achternaam, emailadres, functie_omschrijving,
#  functietype slug, eenheid naam). The functie of a medewerker gets the uuid
# of the medewerker with the fifth group's first digit set to 1.
MEDEWERKERS = [
    ("30000000-0000-0000-0000-000000000021", "M0001", "Sanne", "Jansen", "s.jansen@denhaag.nl", "Regiebehandelaar", "medewerker", "Werk en Inkomen"),
    ("30000000-0000-0000-0000-000000000022", "M0002", "Mark", "de Boer", "m.deboer@werkse.nl", "Arbeidscoach", "medewerker", "Werkse!"),
    ("30000000-0000-0000-0000-000000000023", "M0003", "Peter", "Bakker", "p.bakker@rijksvastgoedbedrijf.nl", "Projectleider", "leidinggevende", "Rijksvastgoedbedrijf"),
    ("30000000-0000-0000-0000-000000000024", "M0004", "Karin", "Visser", "k.visser@brandweer.nl", "Brandveiligheidsadviseur", "adviseur", "Brandweer NL"),
    ("30000000-0000-0000-0000-000000000025", "M0005", "Ruben", "van der Berg", "r.vanderberg@rijksvastgoedbedrijf.nl", "Gebouwbeheerder", "medewerker", "Rijksvastgoedbedrijf"),
    ("30000000-0000-0000-0000-000000000026", "M0006", "Fatima", "Yilmaz", "f.yilmaz@denhaag.nl", "Schuldhulpverlener", "medewerker", "Werk en Inkomen"),
    ("30000000-0000-0000-0000-000000000027", "M0007", "Tom", "Hendriks", "t.hendriks@denhaag.nl", "Coach", "medewerker", "Werk en Inkomen"),
    ("30000000-0000-0000-0000-000000000028", "M0008", "Lisa", "de Groot", "l.degroot@denhaag.nl", "Inspecteur", "adviseur", "Vastgoed en Beheer"),
    ("30000000-0000-0000-0000-000000000029", "M0009", "Daan", "Smit", "d.smit@denhaag.nl", "Regiebehandelaar", "medewerker", "Werk en Inkomen"),
]
for uid, medewerker_id, voornaam, achternaam, email, omschrijving, functietype_slug, eenheid_naam in MEDEWERKERS:
    medewerker = upsert(
        Medewerker,
        uid,
        medewerker_id=medewerker_id,
        voornaam=voornaam,
        achternaam=achternaam,
        emailadres=email,
    )
    functie = upsert(
        Functie,
        uid.replace("-0000000000", "-1000000000"),
        functie_omschrijving=omschrijving,
        begin_datum=FUNCTIE_BEGIN_DATUM,
        eind_datum=None,
        functie_type=functietypen[functietype_slug],
    )
    # Every medewerker has exactly this one functie, placed in one eenheid.
    medewerker.functies.set([functie])
    eenheid = eenheden[eenheid_naam]
    if not eenheid.functies.filter(pk=functie.pk).exists():
        eenheid.functies.add(functie)

print(
    f"[openorganisatie-init] reference data in place: {len(FUNCTIETYPEN)} functietypen, "
    f"{len(EENHEDEN)} organisatorische eenheden, {len(MEDEWERKERS)} medewerkers with a functie"
)
