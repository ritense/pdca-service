/*
 * Copyright 2015-2026 Ritense BV, the Netherlands.
 *
 * Licensed under EUPL, Version 1.2 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://joinup.ec.europa.eu/collection/eupl/eupl-text-eupl-12
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" basis,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.ritense.pdca.registers.openplan

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonInclude
import java.time.LocalDate
import java.util.UUID

/*
 * Open Plan objects (Plannen API v1) as the app reads and writes them, in the
 * register's native camelCase. Dates are `yyyy-MM-dd`. A plan holds one
 * subject, the subject one positie, the positie one doel (the hoofddoel) and
 * that doel its subdoelen; evaluaties hang under the plan.
 */

/** Plan status in Open Plan. A plan is editable without an evaluation only while [CONCEPT]. */
object PlanStatus {
    const val CONCEPT = "concept"
    const val VASTGESTELD = "vastgesteld"
    const val PAUZE = "pauze"
    const val AFGEROND = "afgerond"
    const val AFGEBROKEN = "afgebroken"

    /** The end states: a plan in one of these is closed. */
    val BEEINDIGD = setOf(AFGEROND, AFGEBROKEN)
}

/** Status of a doel, subdoel and evaluatie in Open Plan. "Niet behaald" is [AFGEBROKEN] with a toelichting. */
object DoelStatus {
    const val GEPLAND = "gepland"
    const val GESTART = "gestart"
    const val BEHAALD = "behaald"
    const val AFGEBROKEN = "afgebroken"

    /** The states in which a (sub)doel still runs. */
    val LOPEND = setOf(GEPLAND, GESTART)
}

/** `redenWijziging` of a doel or subdoel changed after its registration. */
const val REDEN_WIJZIGEN = "wijzigen"

/** An element of a URN list (`zaken`, `contactmomenten`, `producten`, `facetten`). */
@JsonIgnoreProperties(ignoreUnknown = true)
data class UrnRef(val urn: String)

@JsonIgnoreProperties(ignoreUnknown = true)
data class Plan(
    val uuid: UUID,
    val naam: String? = null,
    val omschrijving: String? = null,
    val status: String? = null,
    val startdatum: LocalDate? = null,
    val einddatum: LocalDate? = null,
    val beoogdeStartdatum: LocalDate? = null,
    val beoogdeEinddatum: LocalDate? = null,
    /** The plan dossier as a dossier URN (`PdcaUrn.dossier`). */
    val tsaverwijzing: String? = null,
    val zaken: List<UrnRef> = emptyList(),
    /** The planned contactmomenten as contactmoment URNs. */
    val contactmomenten: List<UrnRef> = emptyList(),
    /** The casemanager as a medewerker URN (`PdcaUrn.medewerker`); empty when there is none. */
    val eigenaar: String? = null,
    val redenWijziging: String? = null,
    val toelichtingReden: String? = null
) {
    @get:JsonIgnore
    val isConcept: Boolean get() = status == PlanStatus.CONCEPT

    @get:JsonIgnore
    val isBeeindigd: Boolean get() = status in PlanStatus.BEEINDIGD
}

/** A new plan; absent optional fields are left out of the request. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class NewPlan(
    val naam: String,
    val omschrijving: String,
    val status: String,
    val startdatum: LocalDate,
    val beoogdeEinddatum: LocalDate? = null,
    val eigenaar: String? = null,
    val tsaverwijzing: String? = null
)

/** A partial plan update; absent fields stay as they are. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class PlanPatch(
    val status: String? = null,
    val einddatum: LocalDate? = null,
    val beoogdeEinddatum: LocalDate? = null,
    val omschrijving: String? = null,
    val eigenaar: String? = null,
    val tsaverwijzing: String? = null,
    val contactmomenten: List<UrnRef>? = null,
    val redenWijziging: String? = null,
    val toelichtingReden: String? = null
)

/** Reopening a plan: back to [PlanStatus.VASTGESTELD] with the end cleared (an explicit null clears the einddatum). */
@JsonInclude(JsonInclude.Include.ALWAYS)
data class PlanHeropening(
    val status: String = PlanStatus.VASTGESTELD,
    val einddatum: LocalDate? = null,
    val redenWijziging: String = "",
    val toelichtingReden: String = ""
)

/** Subject types of Open Plan. */
object SubjectType {
    const val PERSOON = "persoon"
    const val FYSIEK_OBJECT = "fysiek_object"
}

@JsonIgnoreProperties(ignoreUnknown = true)
data class Subject(
    val uuid: UUID,
    val plan: Plan? = null,
    val subjecttype: String? = null,
    val bsn: String? = null,
    val klant: String? = null,
    val ruimtelijkObject: String? = null
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class NewSubject(
    val planUuid: UUID,
    val subjecttype: String,
    val bsn: String? = null,
    val klant: String? = null,
    val ruimtelijkObject: String? = null
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class Positietype(
    val uuid: UUID,
    val naam: String? = null,
    val status: String? = null,
    val configuraties: List<ConfiguratieRef> = emptyList()
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class ConfiguratieRef(val uuid: UUID, val naam: String? = null)

@JsonIgnoreProperties(ignoreUnknown = true)
data class Configuratie(val uuid: UUID, val naam: String? = null, val status: String? = null)

/** A subject as embedded in a positie (without its plan). */
@JsonIgnoreProperties(ignoreUnknown = true)
data class SubjectRef(val uuid: UUID, val bsn: String? = null, val klant: String? = null, val ruimtelijkObject: String? = null)

@JsonIgnoreProperties(ignoreUnknown = true)
data class Positie(
    val uuid: UUID,
    val subject: SubjectRef? = null,
    val positietype: Positietype? = null,
    val naam: String? = null
)

data class NewPositie(val subjectUuid: UUID, val positietypeUuid: UUID, val naam: String)

data class PositiePatch(val positietypeUuid: UUID, val naam: String, val redenWijziging: String = REDEN_WIJZIGEN)

@JsonIgnoreProperties(ignoreUnknown = true)
data class Doeltype(val uuid: UUID, val naam: String? = null, val status: String? = null)

/**
 * A subdoeltype. Its [facetten] are the `doelcategorie` facet values of Open
 * Product as facetwaarde URNs: they scope the producttypen offered under a
 * subdoel of this type (ARCHITECTURE §6.2).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class Subdoeltype(
    val uuid: UUID,
    val naam: String? = null,
    val status: String? = null,
    val facetten: List<UrnRef> = emptyList()
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class Evaluatietype(val uuid: UUID, val naam: String? = null, val status: String? = null)

/** A positie as embedded in a doel (without its subject). */
@JsonIgnoreProperties(ignoreUnknown = true)
data class PositieRef(val uuid: UUID, val naam: String? = null)

/** The hoofddoel of a plan: the one doel under its positie. */
@JsonIgnoreProperties(ignoreUnknown = true)
data class Doel(
    val uuid: UUID,
    val positie: PositieRef? = null,
    val doeltype: Doeltype? = null,
    val naam: String? = null,
    val omschrijving: String? = null,
    val status: String? = null,
    val notitieIntern: String? = null,
    val notitieExtern: String? = null,
    val startdatum: LocalDate? = null,
    val einddatum: LocalDate? = null,
    val beoogdeStartdatum: LocalDate? = null,
    val beoogdeEinddatum: LocalDate? = null,
    val toelichtingReden: String? = null
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class NewDoel(
    val positieUuid: UUID,
    val doeltypeUuid: UUID,
    val naam: String,
    val omschrijving: String,
    val status: String,
    val startdatum: LocalDate? = null
)

/** A doel as embedded in a subdoel. */
@JsonIgnoreProperties(ignoreUnknown = true)
data class DoelRef(val uuid: UUID, val naam: String? = null, val status: String? = null)

@JsonIgnoreProperties(ignoreUnknown = true)
data class Subdoel(
    val uuid: UUID,
    val doel: DoelRef? = null,
    val subdoeltype: Subdoeltype? = null,
    /** The instruments under this subdoel as product URNs (`PdcaUrn.product`). */
    val producten: List<UrnRef> = emptyList(),
    val naam: String? = null,
    val omschrijving: String? = null,
    val status: String? = null,
    val notitieIntern: String? = null,
    val notitieExtern: String? = null,
    val startdatum: LocalDate? = null,
    val einddatum: LocalDate? = null,
    val beoogdeStartdatum: LocalDate? = null,
    val beoogdeEinddatum: LocalDate? = null,
    val toelichtingReden: String? = null
) {
    @get:JsonIgnore
    val isLopend: Boolean get() = status in DoelStatus.LOPEND
}

@JsonInclude(JsonInclude.Include.NON_NULL)
data class NewSubdoel(
    val doelUuid: UUID,
    val subdoeltypeUuid: UUID,
    val naam: String,
    val omschrijving: String,
    val status: String,
    val beoogdeStartdatum: LocalDate? = null,
    val beoogdeEinddatum: LocalDate? = null,
    val startdatum: LocalDate? = null,
    val einddatum: LocalDate? = null,
    val notitieExtern: String? = null,
    val toelichtingReden: String? = null
)

/**
 * A partial doel or subdoel update; absent fields stay as they are. A status
 * change after registration carries [REDEN_WIJZIGEN] and, for an abort or a
 * subdoel that was not achieved, the explanation in [toelichtingReden].
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class DoelPatch(
    val status: String? = null,
    val startdatum: LocalDate? = null,
    val einddatum: LocalDate? = null,
    val omschrijving: String? = null,
    val beoogdeStartdatum: LocalDate? = null,
    val beoogdeEinddatum: LocalDate? = null,
    val notitieIntern: String? = null,
    val notitieExtern: String? = null,
    val producten: List<UrnRef>? = null,
    val redenWijziging: String? = null,
    val toelichtingReden: String? = null
)

/** A uuid reference in an evaluatie's posities/doelen/subdoelen. */
@JsonIgnoreProperties(ignoreUnknown = true)
data class UuidRef(val uuid: UUID)

@JsonIgnoreProperties(ignoreUnknown = true)
data class Evaluatie(
    val uuid: UUID,
    val naam: String? = null,
    val omschrijving: String? = null,
    val status: String? = null,
    val datum: LocalDate? = null,
    /** The contactmoment as a contactmoment URN (`PdcaUrn.contactmoment`). */
    val contactmoment: String? = null,
    val posities: List<UuidRef> = emptyList(),
    val doelen: List<UuidRef> = emptyList(),
    val subdoelen: List<UuidRef> = emptyList()
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class NewEvaluatie(
    val planUuid: UUID,
    val evaluatietypeUuid: UUID,
    val naam: String,
    val datum: LocalDate,
    val status: String,
    val contactmoment: String? = null,
    val omschrijving: String? = null,
    val positieUuids: List<UUID> = emptyList(),
    val doelUuids: List<UUID> = emptyList(),
    val subdoelUuids: List<UUID> = emptyList()
)

/** A partial evaluatie update; absent fields stay as they are. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class EvaluatiePatch(
    val status: String? = null,
    val datum: LocalDate? = null,
    val omschrijving: String? = null,
    val positieUuids: List<UUID>? = null,
    val doelUuids: List<UUID>? = null,
    val subdoelUuids: List<UUID>? = null
)
