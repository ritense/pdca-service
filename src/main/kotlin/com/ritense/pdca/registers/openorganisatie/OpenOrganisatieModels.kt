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

package com.ritense.pdca.registers.openorganisatie

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import java.time.LocalDate
import java.util.UUID

/**
 * Open Organisatie (Organisatie API v0) objects in the register's own shape,
 * read-only: only the fields the app shows about a betrokkene.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class Medewerker(
    val uuid: UUID,
    val medewerkerId: String? = null,
    val voornaam: String? = null,
    val achternaam: String? = null,
    val emailadres: String? = null,
    val telefoonnummer: String? = null,
    /** Set once the medewerker has left the organisation. */
    val datumUitDienst: LocalDate? = null,
    /** The functies the medewerker holds, each with its validity. */
    val functies: List<FunctieRef> = emptyList()
) {
    val naam: String get() = listOfNotNull(voornaam, achternaam).joinToString(" ").trim()
}

/** A functie as embedded in a medewerker or an organisatorische eenheid. */
@JsonIgnoreProperties(ignoreUnknown = true)
data class FunctieRef(
    val uuid: UUID,
    val functieOmschrijving: String? = null,
    val beginDatum: LocalDate? = null,
    val eindDatum: LocalDate? = null
) {
    /** Whether the functie is held on [today]: begun and not ended. */
    fun geldigOp(today: LocalDate): Boolean =
        (beginDatum == null || !beginDatum.isAfter(today)) && (eindDatum == null || !eindDatum.isBefore(today))
}

/** An organisatorische eenheid with the functies that belong to it, which is how a medewerker's organisation is found. */
@JsonIgnoreProperties(ignoreUnknown = true)
data class OrganisatorischeEenheid(
    val uuid: UUID,
    val naam: String? = null,
    val functies: List<FunctieRef> = emptyList()
)
