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

import com.ritense.pdca.domain.PdcaUrn
import com.ritense.pdca.registers.openplan.DoelStatus
import com.ritense.pdca.registers.openplan.Evaluatie
import com.ritense.pdca.registers.openplan.EvaluatiePatch
import com.ritense.pdca.registers.openplan.NewEvaluatie
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.PlanPatch
import com.ritense.pdca.registers.openplan.UrnRef
import com.ritense.pdca.repository.PlanDetailsRepository
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * The evaluaties of a plan in Open Plan (ARCHITECTURE §6.5): one per
 * contactmoment, found by its contactmoment URN. A planned contactmoment
 * gets its evaluatie `gepland`; a completed evaluation session sets it to
 * `behaald` with the posities, doelen and subdoelen the session changed.
 * The contactmoment URN is also listed in the plan's `contactmomenten`.
 * Every step finds what an earlier attempt wrote, so a retry completes it.
 * The evaluation session itself (changes, deelnemers, gespreksverslag)
 * stays in the overlay.
 */
@Service
class EvaluatieService(
    private val openPlanGateway: OpenPlanGateway,
    private val configuratieService: ConfiguratieService,
    private val planDetailsRepository: PlanDetailsRepository
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** The touched parts of a plan an evaluatie records. */
    data class Onderwerpen(
        val posities: Collection<UUID> = emptyList(),
        val doelen: Collection<UUID> = emptyList(),
        val subdoelen: Collection<UUID> = emptyList()
    )

    /** Ensures the evaluatie `gepland` of a planned contactmoment on [datum]. */
    fun planIn(planUuid: UUID, contactmomentUuid: UUID, datum: LocalDate): Evaluatie =
        ensure(planUuid, contactmomentUuid, datum, DoelStatus.GEPLAND)

    /** Moves the evaluatie of a planned contactmoment to [datum]; a contactmoment without one gets it now. */
    fun verzet(planUuid: UUID, contactmomentUuid: UUID, datum: LocalDate) {
        val evaluatie = ensure(planUuid, contactmomentUuid, datum, DoelStatus.GEPLAND)
        if (evaluatie.datum != datum) openPlanGateway.patchEvaluatie(evaluatie.uuid, EvaluatiePatch(datum = datum))
    }

    /**
     * Records the evaluation of a contactmoment that took place on [datum]:
     * its evaluatie (the planned one, else a new one) becomes `behaald` with
     * [onderwerpen] and, when given, [omschrijving].
     */
    fun vastleggen(
        planUuid: UUID,
        contactmomentUuid: UUID,
        datum: LocalDate,
        onderwerpen: Onderwerpen = Onderwerpen(),
        omschrijving: String? = null
    ) {
        val evaluatie = ensure(planUuid, contactmomentUuid, datum, DoelStatus.BEHAALD)
        openPlanGateway.patchEvaluatie(
            evaluatie.uuid,
            EvaluatiePatch(
                status = DoelStatus.BEHAALD,
                datum = datum,
                omschrijving = omschrijving?.take(OMSCHRIJVING_MAX),
                positieUuids = onderwerpen.posities.distinct(),
                doelUuids = onderwerpen.doelen.distinct(),
                subdoelUuids = onderwerpen.subdoelen.distinct()
            )
        )
        log.info("Evaluatie {} of contactmoment {} recorded as behaald", evaluatie.uuid, contactmomentUuid)
    }

    private fun ensure(planUuid: UUID, contactmomentUuid: UUID, datum: LocalDate, status: String): Evaluatie {
        val urn = PdcaUrn.contactmoment(contactmomentUuid).toString()
        val evaluatie = openPlanGateway.findEvaluatieByContactmoment(urn)
            ?: openPlanGateway.createEvaluatie(
                NewEvaluatie(
                    planUuid = planUuid,
                    evaluatietypeUuid = evaluatietype(planUuid),
                    naam = naam(datum, contactmomentUuid),
                    datum = datum,
                    status = status,
                    contactmoment = urn
                )
            ).also { log.info("Evaluatie {} ({}) created for contactmoment {}", it.uuid, status, contactmomentUuid) }
        koppel(planUuid, urn)
        return evaluatie
    }

    /** Lists the contactmoment URN in the plan's `contactmomenten`, once. */
    private fun koppel(planUuid: UUID, urn: String) {
        val plan = openPlanGateway.getPlan(planUuid)
        if (plan.contactmomenten.none { it.urn == urn }) {
            openPlanGateway.patchPlan(planUuid, PlanPatch(contactmomenten = plan.contactmomenten + UrnRef(urn)))
        }
    }

    /** The evaluatietype of the plan's configuratie (the first, when it has more). */
    private fun evaluatietype(planUuid: UUID): UUID {
        val caseDefinitionKey = planDetailsRepository.findById(planUuid).orElse(null)?.caseDefinitionKey
            ?: throw ResponseStatusException(HttpStatus.CONFLICT, "Plan $planUuid heeft geen case type")
        return configuratieService.evaluatietypen(caseDefinitionKey).firstOrNull()?.uuid
            ?: throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "De Open Plan-configuratie van '$caseDefinitionKey' heeft geen evaluatietype"
            )
    }

    companion object {
        private val DATUM = DateTimeFormatter.ofPattern("dd-MM-yyyy")
        private const val OMSCHRIJVING_MAX = 1000

        /** "Evaluatie 15-01-2027 1a2b3c4d": unique in Open Plan through the contactmoment uuid. */
        fun naam(datum: LocalDate, contactmomentUuid: UUID): String =
            "Evaluatie ${DATUM.format(datum)} ${contactmomentUuid.toString().take(8)}"
    }
}
