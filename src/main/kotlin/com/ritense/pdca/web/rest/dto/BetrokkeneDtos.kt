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

package com.ritense.pdca.web.rest.dto

import com.ritense.pdca.domain.InvolvedParty
import com.ritense.pdca.service.MedewerkerInfo
import jakarta.validation.constraints.NotNull
import java.util.UUID

/**
 * A betrokkene of a plan as the bundles see it: the overlay reference plus
 * what Open Organisatie knows about the medewerker. [bekend] is false (and
 * the register fields empty) when Open Organisatie no longer knows the
 * medewerker.
 */
data class BetrokkeneDto(
    val id: UUID,
    val planUuid: UUID,
    val medewerkerUuid: UUID,
    /** The plan's casemanager (at most one per plan). */
    val isPrimary: Boolean,
    val bekend: Boolean,
    val naam: String,
    val email: String,
    val telefoon: String,
    val functie: String,
    val organisatie: String
) {
    companion object {
        fun of(party: InvolvedParty, medewerker: MedewerkerInfo?) = BetrokkeneDto(
            id = party.id,
            planUuid = party.planUuid,
            medewerkerUuid = party.medewerkerUuid,
            isPrimary = party.isPrimary,
            bekend = medewerker != null,
            naam = medewerker?.naam.orEmpty(),
            email = medewerker?.email.orEmpty(),
            telefoon = medewerker?.telefoon.orEmpty(),
            functie = medewerker?.functie.orEmpty(),
            organisatie = medewerker?.organisatie.orEmpty()
        )
    }
}

/** Adds a medewerker of Open Organisatie to a plan; with [isPrimary] it becomes the casemanager. */
data class CreateBetrokkeneRequest(
    @field:NotNull(message = "Het plan ontbreekt")
    val planUuid: UUID?,
    @field:NotNull(message = "Kies een medewerker")
    val medewerkerUuid: UUID?,
    val isPrimary: Boolean? = null
)
