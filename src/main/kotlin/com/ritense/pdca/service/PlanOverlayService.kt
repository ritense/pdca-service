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

import com.ritense.pdca.domain.ContactmomentDetails
import com.ritense.pdca.domain.DoelDetails
import com.ritense.pdca.domain.InstrumentDetails
import com.ritense.pdca.domain.PlanDetails
import com.ritense.pdca.domain.VoortgangStatusOptie
import com.ritense.pdca.registers.openplan.DoelPatch
import com.ritense.pdca.registers.openplan.DoelStatus
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openproduct.OpenProductGateway
import com.ritense.pdca.registers.openproduct.ProductPatch
import com.ritense.pdca.repository.ActionRepository
import com.ritense.pdca.repository.ContactmomentDetailsRepository
import com.ritense.pdca.repository.DocumentAanvraagRepository
import com.ritense.pdca.repository.DoelDetailsRepository
import com.ritense.pdca.repository.EvaluationChangeRepository
import com.ritense.pdca.repository.EvaluationSessionRepository
import com.ritense.pdca.repository.InstrumentDetailsRepository
import com.ritense.pdca.repository.InvolvedPartyRepository
import com.ritense.pdca.repository.PlanDetailsRepository
import com.ritense.pdca.web.rest.dto.DoelDetailsRequest
import com.ritense.pdca.web.rest.dto.InstrumentDetailsRequest
import com.ritense.pdca.web.rest.dto.PlanDetailsRequest
import com.ritense.pdca.web.rest.dto.patch
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDateTime
import java.util.UUID

/**
 * The PDCA overlay rows per register object (plan, (sub)doel, instrument,
 * contactmoment): partial updates (absent fields keep their value, an
 * explicit null clears it), the checks against the plan's case
 * configuration, and the cleanup after a register object is deleted.
 *
 * A new doel or instrument row names its plan; that plan is checked against
 * the register object itself (the (sub)doel's plan through [PlanStructuur],
 * the instrument's through the subdoel that lists it), so a row can never
 * be filed under another plan. Those reads, and the check that a (sub)doel
 * still runs before it gets a voortgangsstatus, happen before — not inside
 * — the transaction that writes the row. The notes of a (sub)doel and the
 * hours of an instrument are written to the registers (`notitieIntern` /
 * `notitieExtern` in Open Plan, the product's `verbruiksobject` in Open
 * Product). Plan rows are only created by the intake (ARCHITECTURE §6.1);
 * here they are edited.
 */
@Service
class PlanOverlayService(
    private val planDetailsRepository: PlanDetailsRepository,
    private val doelDetailsRepository: DoelDetailsRepository,
    private val contactmomentDetailsRepository: ContactmomentDetailsRepository,
    private val instrumentDetailsRepository: InstrumentDetailsRepository,
    private val actionRepository: ActionRepository,
    private val involvedPartyRepository: InvolvedPartyRepository,
    private val evaluationSessionRepository: EvaluationSessionRepository,
    private val evaluationChangeRepository: EvaluationChangeRepository,
    private val documentAanvraagRepository: DocumentAanvraagRepository,
    private val phaseConfigService: PhaseConfigService,
    private val planStructuur: PlanStructuur,
    private val instrumentLifecycleService: InstrumentLifecycleService,
    private val openPlanGateway: OpenPlanGateway,
    private val openProductGateway: OpenProductGateway,
    private val transactionTemplate: TransactionTemplate
) {

    // --------------------------------------------------------- plandetails

    fun getPlanDetails(planUuid: UUID): PlanDetails =
        planDetailsRepository.findById(planUuid).orElseThrow {
            ResponseStatusException(HttpStatus.NOT_FOUND, "Geen plandetails voor plan $planUuid")
        }

    @Transactional
    fun updatePlanDetails(planUuid: UUID, request: PlanDetailsRequest): PlanDetails {
        val details = getPlanDetails(planUuid)
        details.subdoelgroep = request.subdoelgroep.patch(details.subdoelgroep)?.takeIf { it.isNotBlank() }
        details.updatedAt = LocalDateTime.now()
        return planDetailsRepository.save(details)
    }

    /**
     * Removes all local overlay data of a plan (called when the plan is gone
     * from Open Plan): the rows per (sub)doel, instrument and contactmoment,
     * acties, betrokkenen, the evaluations run on the plan with their
     * recorded changes, and its documents.
     */
    @Transactional
    fun deletePlanDetails(planUuid: UUID) {
        val doelUuids = doelDetailsRepository.findByPlanUuid(planUuid).map { it.doelUuid }
        actionRepository.deleteAll(actionRepository.findByDoelUuidIn(doelUuids))
        doelDetailsRepository.deleteByPlanUuid(planUuid)
        contactmomentDetailsRepository.deleteByPlanUuid(planUuid)
        instrumentDetailsRepository.deleteByPlanUuid(planUuid)
        involvedPartyRepository.deleteByPlanUuid(planUuid)
        val sessies = evaluationSessionRepository.findByPlanUuid(planUuid)
        if (sessies.isNotEmpty()) {
            evaluationChangeRepository.deleteBySessionIdIn(sessies.map { it.id })
            evaluationSessionRepository.deleteAll(sessies)
        }
        documentAanvraagRepository.deleteAllOfPlan(planUuid)
        planDetailsRepository.deleteById(planUuid)
    }

    // --------------------------------------------------------- doeldetails

    /** The voortgangsstatussen a doel of this plan can get (its case type's list, or the standard list). */
    fun voortgangStatussen(planUuid: UUID?): List<VoortgangStatusOptie> =
        phaseConfigService.getVoortgangStatussen(planUuid?.let { caseDefinitionKeyVan(it) })

    fun listDoelDetails(planUuid: UUID): List<DoelDetails> =
        doelDetailsRepository.findByPlanUuid(planUuid).sortedBy { it.sortering }

    /**
     * Updates a (sub)doel's voortgang and sortering in the overlay and its
     * interne and externe notitie in Open Plan.
     */
    fun upsertDoelDetails(doelUuid: UUID, request: DoelDetailsRequest): DoelDetails {
        val existing = doelDetailsRepository.findById(doelUuid).orElse(null)
        val planUuid = existing?.planUuid ?: request.planUuid
            ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "planUuid is verplicht bij nieuwe doeldetails")
        if (existing == null) requireSamePlan(planUuid, planStructuur.planVanDoel(doelUuid), "dit doel")

        val wijzigtVoortgang = request.voortgangStatus?.orElse(null)?.takeIf { it != existing?.voortgangStatus }
        val wijzigtNotitie = request.interneNotitie != null || request.externeNotitie != null
        if (wijzigtVoortgang != null || wijzigtNotitie) {
            val doel = registerDoel(doelUuid)
            wijzigtVoortgang?.let { validateVoortgangStatus(planUuid, doel.status, it) }
            if (wijzigtNotitie) {
                val patch = DoelPatch(
                    notitieIntern = request.interneNotitie?.let { notitie(it.orElse(null)) },
                    notitieExtern = request.externeNotitie?.let { notitie(it.orElse(null)) }
                )
                if (doel.subdoel) openPlanGateway.patchSubdoel(doelUuid, patch) else openPlanGateway.patchDoel(doelUuid, patch)
            }
        }

        return transactionTemplate.execute {
            val current = doelDetailsRepository.findById(doelUuid).orElse(null)
                ?: DoelDetails(
                    doelUuid = doelUuid,
                    planUuid = planUuid,
                    sortering = request.sortering
                        ?: ((doelDetailsRepository.findByPlanUuid(planUuid).maxOfOrNull { it.sortering } ?: -1) + 1)
                )
            current.apply {
                voortgangStatus = request.voortgangStatus.patch(voortgangStatus)
                sortering = request.sortering ?: sortering
                updatedAt = LocalDateTime.now()
            }
            doelDetailsRepository.save(current)
        }!!
    }

    /** Removes local overlay data of a (sub)doel (called after it is deleted in Open Plan). */
    @Transactional
    fun deleteDoelDetails(doelUuid: UUID) {
        actionRepository.deleteAll(actionRepository.findByDoelUuid(doelUuid))
        doelDetailsRepository.deleteById(doelUuid)
    }

    // --------------------------------------------------- instrumentdetails

    fun listInstrumentDetails(planUuid: UUID): List<InstrumentDetails> = instrumentDetailsRepository.findByPlanUuid(planUuid)

    /** Updates an instrument's registration: hours spent in Open Product, the rest in the overlay. */
    fun upsertInstrumentDetails(productUuid: UUID, request: InstrumentDetailsRequest): InstrumentDetails {
        request.effectiviteitScore?.orElse(null)?.let {
            if (it !in 1..5) throw ResponseStatusException(HttpStatus.BAD_REQUEST, "De effectiviteit is een score van 1 tot en met 5")
        }
        request.urenBesteed?.orElse(null)?.let {
            if (it < 0) throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Het aantal bestede uren kan niet negatief zijn")
        }
        val existing = instrumentDetailsRepository.findById(productUuid).orElse(null)
        val planUuid = existing?.planUuid ?: request.planUuid
            ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "planUuid is verplicht bij nieuwe instrumentdetails")
        if (existing == null) requireSamePlan(planUuid, instrumentLifecycleService.planVan(productUuid), "dit instrument")
        request.urenBesteed?.let { uren ->
            val verbruik = uren.orElse(null)?.let { mapOf(UREN to it) } ?: emptyMap()
            openProductGateway.patchProduct(productUuid, ProductPatch(verbruiksobject = verbruik))
        }

        return transactionTemplate.execute {
            val current = instrumentDetailsRepository.findById(productUuid).orElse(null)
                ?: InstrumentDetails(instrumentUuid = productUuid, planUuid = planUuid)
            current.apply {
                effectiviteitScore = request.effectiviteitScore.patch(effectiviteitScore)
                effectiviteitToelichting = request.effectiviteitToelichting.patch(effectiviteitToelichting)
                interneNotitie = request.interneNotitie.patch(interneNotitie)
                externeNotitie = request.externeNotitie.patch(externeNotitie)
                updatedAt = LocalDateTime.now()
            }
            instrumentDetailsRepository.save(current)
        }!!
    }

    // ------------------------------------------------ contactmomentdetails

    fun listContactmomentDetails(planUuid: UUID): List<ContactmomentDetails> =
        contactmomentDetailsRepository.findByPlanUuid(planUuid)

    // ------------------------------------------------------------- checks

    /** The plan a client names for a new row must be the plan of the register object. */
    private fun requireSamePlan(planUuid: UUID, registerPlan: UUID?, wat: String) {
        if (registerPlan == null) throw ResponseStatusException(HttpStatus.NOT_FOUND, "${wat.replaceFirstChar { it.uppercase() }} is niet gevonden")
        if (planUuid != registerPlan) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Plan $planUuid is niet het plan van $wat")
        }
    }

    fun caseDefinitionKeyVan(planUuid: UUID): String? =
        planDetailsRepository.findById(planUuid).orElse(null)?.caseDefinitionKey

    /** A (sub)doel as far as the overlay needs it: its status and whether it is a subdoel. */
    private data class RegisterDoel(val status: String?, val subdoel: Boolean)

    private fun registerDoel(uuid: UUID): RegisterDoel =
        openPlanGateway.findSubdoel(uuid)?.let { RegisterDoel(it.status, true) }
            ?: openPlanGateway.findDoel(uuid)?.let { RegisterDoel(it.status, false) }
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Doel niet gevonden in Open Plan")

    /**
     * A voortgangsstatus comes from the plan's list and only applies while the
     * (sub)doel runs: once Open Plan has it behaald or afgebroken, the
     * register status says how it ended.
     */
    private fun validateVoortgangStatus(planUuid: UUID, registerStatus: String?, code: String) {
        val opties = phaseConfigService.getVoortgangStatussen(caseDefinitionKeyVan(planUuid))
        if (opties.none { it.code == code }) {
            throw ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Onbekende voortgangsstatus '$code'. Kies uit: ${opties.joinToString { it.naam }}"
            )
        }
        if (registerStatus !in DoelStatus.LOPEND) {
            throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "Voortgang kan alleen worden vastgelegd bij een lopend doel (status in Open Plan: ${registerStatus ?: "onbekend"})"
            )
        }
    }

    /** A note for Open Plan: at most [NOTITIE_MAX] characters; cleared as an empty text. */
    private fun notitie(tekst: String?): String {
        val waarde = tekst?.trim().orEmpty()
        if (waarde.length > NOTITIE_MAX) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "De notitie is langer dan $NOTITIE_MAX tekens")
        }
        return waarde
    }

    companion object {
        /** Open Plan's limit on `notitieIntern` and `notitieExtern`. */
        const val NOTITIE_MAX = 1000

        /** The key of the hours spent in a product's `verbruiksobject`. */
        const val UREN = "uren"
    }
}
