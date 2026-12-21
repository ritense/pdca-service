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

import com.ritense.pdca.domain.PlanDetails
import com.ritense.pdca.registers.openplan.Doel
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.Positie
import com.ritense.pdca.registers.openplan.Subdoel
import com.ritense.pdca.repository.DoelDetailsRepository
import com.ritense.pdca.repository.PlanDetailsRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The structure of a plan in Open Plan (ARCHITECTURE §5.1): plan → subject →
 * positie → hoofddoel → subdoelen, and the way back from a (sub)doel or
 * positie to its plan. Down the tree goes through the overlay's subject
 * index and the register's filters; up the tree goes through the overlay
 * (`doel_details.plan_uuid`, `plan_details.subject_uuid`) and, for an object
 * without overlay row, through the register (subdoel → doel → positie →
 * subject). These relations never change once created, so a resolved plan
 * is remembered.
 */
@Service
class PlanStructuur(
    private val openPlanGateway: OpenPlanGateway,
    private val planDetailsRepository: PlanDetailsRepository,
    private val doelDetailsRepository: DoelDetailsRepository
) {

    private val planVanObject = ConcurrentHashMap<UUID, UUID>()

    fun details(planUuid: UUID): PlanDetails = planDetailsRepository.findById(planUuid).orElseThrow {
        ResponseStatusException(HttpStatus.NOT_FOUND, "Geen plandetails voor plan $planUuid")
    }

    /** The plan's positie; null when it has none (yet). */
    fun positie(planUuid: UUID): Positie? = openPlanGateway.findPositieOfSubject(details(planUuid).subjectUuid)

    /** The plan's hoofddoel: the one doel under its positie; null when it has none (yet). */
    fun hoofddoel(planUuid: UUID): Doel? =
        positie(planUuid)?.let { openPlanGateway.listDoelenOfPositie(it.uuid).firstOrNull() }

    /** The plan's hoofddoel; 409 when the plan has none. */
    fun requireHoofddoel(planUuid: UUID): Doel = hoofddoel(planUuid)
        ?: throw ResponseStatusException(HttpStatus.CONFLICT, "Plan $planUuid heeft geen hoofddoel in Open Plan")

    /** The subdoelen under the plan's hoofddoel. */
    fun subdoelen(planUuid: UUID): List<Subdoel> =
        hoofddoel(planUuid)?.let { openPlanGateway.listSubdoelen(it.uuid) }.orEmpty()

    /** The plan of a doel or subdoel; null when neither the overlay nor the register knows it. */
    fun planVanDoel(uuid: UUID): UUID? {
        doelDetailsRepository.findById(uuid).orElse(null)?.let { return it.planUuid }
        planVanObject[uuid]?.let { return it }
        val plan = openPlanGateway.findSubdoel(uuid)?.let { subdoel -> subdoel.doel?.uuid?.let { planVanHoofddoel(it) } }
            ?: planVanHoofddoel(uuid)
        return plan?.also { onthoud(uuid, it) }
    }

    /** The plan of a positie, through its subject; null when unknown. */
    fun planVanPositie(positieUuid: UUID): UUID? {
        planVanObject[positieUuid]?.let { return it }
        val subject = openPlanGateway.findPositie(positieUuid)?.subject?.uuid ?: return null
        return planVanSubject(subject)?.also { onthoud(positieUuid, it) }
    }

    /** The plan of a subject, from the overlay's subject index. */
    fun planVanSubject(subjectUuid: UUID): UUID? = planDetailsRepository.findBySubjectUuid(subjectUuid)?.planUuid

    private fun planVanHoofddoel(doelUuid: UUID): UUID? {
        doelDetailsRepository.findById(doelUuid).orElse(null)?.let { return it.planUuid }
        planVanObject[doelUuid]?.let { return it }
        val positie = openPlanGateway.findDoel(doelUuid)?.positie?.uuid ?: return null
        return planVanPositie(positie)?.also { onthoud(doelUuid, it) }
    }

    private fun onthoud(objectUuid: UUID, planUuid: UUID) {
        if (planVanObject.size >= MAX_ONTHOUDEN) planVanObject.clear()
        planVanObject[objectUuid] = planUuid
    }

    companion object {
        private const val MAX_ONTHOUDEN = 10_000
    }
}

/**
 * The naam of a new subdoel of a type named [typeNaam] next to subdoelen
 * named [bestaand]: the type's name, or " (2)", " (3)", ... after it when
 * that is taken (a subdoel naam is unique under its doel in Open Plan).
 */
fun subdoelNaam(typeNaam: String, bestaand: Collection<String>): String =
    generateSequence(1) { it + 1 }
        .map { if (it == 1) typeNaam else "$typeNaam ($it)" }
        .first { it !in bestaand }
