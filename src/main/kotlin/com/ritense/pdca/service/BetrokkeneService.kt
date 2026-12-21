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

import com.ritense.pdca.domain.InvolvedParty
import com.ritense.pdca.domain.PdcaUrn
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.PlanPatch
import com.ritense.pdca.repository.InvolvedPartyRepository
import com.ritense.pdca.web.rest.dto.BetrokkeneDto
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.server.ResponseStatusException
import java.util.UUID

/**
 * Betrokkenen of a plan and its casemanager. A betrokkene refers to a
 * medewerker of Open Organisatie ([MedewerkerService]), once per plan; what
 * is shown about it is read from that register. The casemanager is the
 * betrokkene with `isPrimary`; a plan has at most one (also enforced by a
 * partial unique index). Open Plan knows the casemanager as
 * `plan.eigenaar` ([PdcaUrn.medewerker]). A change of casemanager is
 * written to Open Plan first, so a refusal there changes nothing; the
 * overlay follows in its own transaction, and when that fails Open Plan is
 * set back to the previous casemanager. No transaction spans the register
 * call.
 */
@Service
class BetrokkeneService(
    private val involvedPartyRepository: InvolvedPartyRepository,
    private val medewerkerService: MedewerkerService,
    private val openPlanGateway: OpenPlanGateway,
    private val transactionTemplate: TransactionTemplate
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** The plan's betrokkenen with what Open Organisatie knows about them, the casemanager first. */
    fun list(planUuid: UUID): List<BetrokkeneDto> = toDtos(involvedPartyRepository.findByPlanUuid(planUuid))

    /**
     * Adds a medewerker as betrokkene; with [isPrimary] it becomes the plan's
     * casemanager. 400 when Open Organisatie does not know the medewerker,
     * 409 when it is a betrokkene of the plan already.
     */
    fun create(planUuid: UUID, medewerkerUuid: UUID, isPrimary: Boolean): BetrokkeneDto {
        val medewerker = medewerkerService.find(medewerkerUuid)
            ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Deze medewerker is niet bekend in Open Organisatie")
        if (involvedPartyRepository.existsByPlanUuidAndMedewerkerUuid(planUuid, medewerkerUuid)) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Deze medewerker is al betrokkene bij dit plan")
        }
        val party = InvolvedParty(planUuid = planUuid, medewerkerUuid = medewerkerUuid, isPrimary = isPrimary)
        val saved = if (!isPrimary) {
            involvedPartyRepository.save(party)
        } else {
            withMedewerker(planUuid, medewerkerUuid) {
                unsetCasemanager(planUuid, except = party.id)
                involvedPartyRepository.saveAndFlush(party)
            }
        }
        return BetrokkeneDto.of(saved, medewerker)
    }

    /** Makes this betrokkene the plan's casemanager; returns all betrokkenen of the plan. */
    fun makeCasemanager(id: UUID): List<BetrokkeneDto> {
        val party = involvedPartyRepository.findById(id).orElseThrow {
            ResponseStatusException(HttpStatus.NOT_FOUND, "Betrokkene niet gevonden")
        }
        val parties = withMedewerker(party.planUuid, party.medewerkerUuid) {
            unsetCasemanager(party.planUuid, except = party.id)
            if (!party.isPrimary) {
                party.isPrimary = true
                involvedPartyRepository.saveAndFlush(party)
            }
            involvedPartyRepository.findByPlanUuid(party.planUuid)
        }
        return toDtos(parties)
    }

    /** Removes a betrokkene; removing the casemanager leaves the plan without one. */
    fun delete(id: UUID) {
        val party = involvedPartyRepository.findById(id).orElse(null) ?: return
        if (!party.isPrimary) {
            involvedPartyRepository.delete(party)
            return
        }
        withMedewerker(party.planUuid, null) { involvedPartyRepository.delete(party) }
    }

    private fun toDtos(parties: List<InvolvedParty>): List<BetrokkeneDto> =
        parties.sortedWith(compareByDescending<InvolvedParty> { it.isPrimary }.thenBy { it.createdAt }.thenBy { it.id })
            .map { BetrokkeneDto.of(it, medewerkerService.lookup(it.medewerkerUuid)) }

    /**
     * Sets the plan's eigenaar in Open Plan to [medewerkerUuid], then runs [overlay] in
     * a transaction; if the overlay fails, Open Plan gets the previous
     * casemanager back (best effort) and the failure is rethrown.
     */
    private fun <T> withMedewerker(planUuid: UUID, medewerkerUuid: UUID?, overlay: () -> T): T {
        val vorige = involvedPartyRepository.findByPlanUuid(planUuid).firstOrNull { it.isPrimary }?.medewerkerUuid
        openPlanGateway.patchPlan(planUuid, PlanPatch(eigenaar = PdcaUrn.medewerker(medewerkerUuid)))
        return try {
            transactionTemplate.execute { overlay() }!!
        } catch (e: Exception) {
            try {
                openPlanGateway.patchPlan(planUuid, PlanPatch(eigenaar = PdcaUrn.medewerker(vorige)))
            } catch (revert: Exception) {
                log.error("Could not set the casemanager of plan {} in Open Plan back after a failed change", planUuid, revert)
            }
            throw e
        }
    }

    /** Clears the flag on the plan's other primary betrokkenen, flushed before a new one is set. */
    private fun unsetCasemanager(planUuid: UUID, except: UUID) {
        val others = involvedPartyRepository.findByPlanUuid(planUuid).filter { it.isPrimary && it.id != except }
        if (others.isEmpty()) return
        others.forEach { it.isPrimary = false }
        involvedPartyRepository.saveAllAndFlush(others)
    }
}
