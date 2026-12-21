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

package com.ritense.pdca.service

import com.ritense.pdca.registers.openplan.Doeltype
import com.ritense.pdca.registers.openplan.Evaluatietype
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.Positietype
import com.ritense.pdca.registers.openplan.Subdoeltype
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The Open Plan configuratie of a plan case type and the types it allows
 * (ARCHITECTURE §5.1). A plan case type names its configuratie in
 * `PhaseConfig.configuratieNaam`; the name is resolved to the configuratie's
 * uuid once and kept (a configuratie is never renamed or replaced while the
 * app runs on it).
 */
@Service
class ConfiguratieService(
    private val phaseConfigService: PhaseConfigService,
    private val openPlanGateway: OpenPlanGateway
) {

    private val uuids = ConcurrentHashMap<String, UUID>()

    /** The configuratie of a plan case type: its uuid in Open Plan and its naam. */
    data class GekozenConfiguratie(val uuid: UUID, val naam: String)

    /** The configuratie uuid of a plan case type; 400 when none is configured or Open Plan does not know it. */
    fun configuratieUuid(caseDefinitionKey: String): UUID = configuratie(caseDefinitionKey).uuid

    /** The configuratie of a plan case type; 400 when none is configured or Open Plan does not know it. */
    fun configuratie(caseDefinitionKey: String): GekozenConfiguratie {
        val naam = phaseConfigService.findByCaseDefinitionKey(caseDefinitionKey)?.configuratieNaam?.takeIf { it.isNotBlank() }
            ?: throw ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Voor case type '$caseDefinitionKey' is geen Open Plan-configuratie ingesteld"
            )
        val uuid = uuids[naam] ?: (
            openPlanGateway.findConfiguratieByNaam(naam)
                ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Open Plan kent geen configuratie '$naam'")
            ).uuid.also { uuids[naam] = it }
        return GekozenConfiguratie(uuid, naam)
    }

    fun doeltypen(caseDefinitionKey: String): List<Doeltype> =
        openPlanGateway.listDoeltypen(configuratieUuid(caseDefinitionKey))

    fun subdoeltypen(caseDefinitionKey: String): List<Subdoeltype> =
        openPlanGateway.listSubdoeltypen(configuratieUuid(caseDefinitionKey))

    fun positietypen(caseDefinitionKey: String): List<Positietype> =
        openPlanGateway.listPositietypen(configuratieUuid(caseDefinitionKey))

    fun evaluatietypen(caseDefinitionKey: String): List<Evaluatietype> =
        openPlanGateway.listEvaluatietypen(configuratieUuid(caseDefinitionKey))
}
