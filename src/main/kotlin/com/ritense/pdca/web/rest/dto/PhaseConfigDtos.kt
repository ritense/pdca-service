/*
 * Copyright 2015-2024 Ritense BV, the Netherlands.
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

import com.ritense.pdca.domain.PhaseConfig
import java.time.LocalDateTime
import java.util.Optional
import java.util.UUID

/**
 * PDCA case configuration: the name of the Open Plan configuratie of the
 * case type's plans, the voortgangsstatussen of doelen (a JSON array of
 * {code, naam, betekenis} objects) plus two JSON objects: the subdoelmapping
 * (hoofddoeltype -> subdoeltypen that may be chosen under it) and the prefill
 * mapping (prefill-veld -> documentpad) that drives how the create-plan task
 * form is prefilled from the dossier document.
 */
data class CreatePhaseConfigRequest(
    val caseDefinitionKey: String,
    val configuratieNaam: String? = null,
    val voortgangStatussen: String? = null,
    val subdoelMapping: String? = null,
    val prefillMapping: String? = null,
    val planCaseDefinitionKey: String? = null
)

/**
 * A partial update of a case configuration, like the overlay's (see
 * [patch]): an absent field keeps its value, an explicit null clears it —
 * clearing [planCaseDefinitionKey] turns an intake case type back into a
 * plan case type.
 */
data class UpdatePhaseConfigRequest(
    val configuratieNaam: Optional<String>? = null,
    val voortgangStatussen: Optional<String>? = null,
    val subdoelMapping: Optional<String>? = null,
    val prefillMapping: Optional<String>? = null,
    val planCaseDefinitionKey: Optional<String>? = null
) {
    /** [existing] with this request's changes. */
    fun applyTo(existing: PhaseConfig): PhaseConfig = existing.copy(
        configuratieNaam = configuratieNaam.patch(existing.configuratieNaam)?.trim()?.takeIf { it.isNotBlank() },
        voortgangStatussen = voortgangStatussen.patch(existing.voortgangStatussen),
        subdoelMapping = subdoelMapping.patch(existing.subdoelMapping),
        prefillMapping = prefillMapping.patch(existing.prefillMapping),
        planCaseDefinitionKey = planCaseDefinitionKey.patch(existing.planCaseDefinitionKey)?.takeIf { it.isNotBlank() }
    )
}

data class PhaseConfigResponse(
    val id: UUID,
    val caseDefinitionKey: String,
    val configuratieNaam: String?,
    val voortgangStatussen: String?,
    val subdoelMapping: String?,
    val prefillMapping: String?,
    val planCaseDefinitionKey: String?,
    val createdAt: LocalDateTime,
    val updatedAt: LocalDateTime
) {
    constructor(config: PhaseConfig) : this(
        id = config.id,
        caseDefinitionKey = config.caseDefinitionKey,
        configuratieNaam = config.configuratieNaam,
        voortgangStatussen = config.voortgangStatussen,
        subdoelMapping = config.subdoelMapping,
        prefillMapping = config.prefillMapping,
        planCaseDefinitionKey = config.planCaseDefinitionKey,
        createdAt = config.createdAt,
        updatedAt = config.updatedAt
    )
}
