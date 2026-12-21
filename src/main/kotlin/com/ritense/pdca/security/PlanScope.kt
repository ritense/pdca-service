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

package com.ritense.pdca.security

import com.ritense.pdca.repository.ActionRepository
import com.ritense.pdca.repository.ContactmomentDetailsRepository
import com.ritense.pdca.repository.DocumentAanvraagRepository
import com.ritense.pdca.repository.EvaluationSessionRepository
import com.ritense.pdca.repository.IngeplandInstrumentRepository
import com.ritense.pdca.repository.InvolvedPartyRepository
import com.ritense.pdca.repository.PlanDetailsRepository
import com.ritense.pdca.service.InstrumentLifecycleService
import com.ritense.pdca.service.PlanStructuur
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.server.ResponseStatusException
import java.util.UUID

/** What a `/data` call needs from the user (see [DataAccessPolicy]). */
sealed interface Requirement {
    /** Reference data, or the user's own data (the handler filters by the verified user). */
    data object AnyUser : Requirement

    /** GZAC administrators only (`ROLE_ADMIN`). */
    data object Admin : Requirement

    /** The user must be able to read every one of these GZAC dossiers. */
    data class Dossiers(val documentIds: Set<String>) : Requirement
}

/**
 * Resolves the plan data a call addresses to the GZAC dossier(s) that guard
 * it: plan → its plan dossier (`plan_details.dossier_id`); subject, positie,
 * (sub)doel, instrument, contactmoment, actie, betrokkene, evaluation and
 * document request → their plan(s) through the overlay, falling back to the
 * registers for a positie, (sub)doel or instrument without overlay row
 * ([PlanStructuur]). A target that does not resolve to a
 * dossier is refused (403): no dossier, no access.
 */
@Component
class PlanScope(
    private val planDetailsRepository: PlanDetailsRepository,
    private val contactmomentDetailsRepository: ContactmomentDetailsRepository,
    private val actionRepository: ActionRepository,
    private val involvedPartyRepository: InvolvedPartyRepository,
    private val evaluationSessionRepository: EvaluationSessionRepository,
    private val documentAanvraagRepository: DocumentAanvraagRepository,
    private val ingeplandInstrumentRepository: IngeplandInstrumentRepository,
    private val planStructuur: PlanStructuur,
    private val instrumentLifecycleService: InstrumentLifecycleService
) {

    fun dossier(documentId: String?): Requirement.Dossiers =
        Requirement.Dossiers(setOf(documentId?.takeIf { it.isNotBlank() } ?: throw denied()))

    fun plans(planUuids: Collection<UUID>): Requirement.Dossiers {
        if (planUuids.isEmpty()) throw denied()
        return Requirement.Dossiers(
            planUuids.toSet().map { planDetailsRepository.findById(it).orElse(null)?.dossierId ?: throw denied() }.toSet()
        )
    }

    /** The plans of these doelen or subdoelen. */
    fun plansOfDoelen(doelUuids: Collection<UUID>): Set<UUID> {
        if (doelUuids.isEmpty()) throw denied()
        return doelUuids.toSet().map { planStructuur.planVanDoel(it) ?: throw denied() }.toSet()
    }

    /** The plan of an instrument (a product uuid). */
    fun plansOfInstrument(productUuid: UUID): Set<UUID> =
        setOf(instrumentLifecycleService.planVan(productUuid) ?: throw denied())

    /** The plan of a subject, from the overlay's subject index. */
    fun planOfSubject(subjectUuid: UUID): UUID = planStructuur.planVanSubject(subjectUuid) ?: throw denied()

    /** The plan of a positie, through its subject. */
    fun planOfPositie(positieUuid: UUID): UUID = planStructuur.planVanPositie(positieUuid) ?: throw denied()

    /** The contactmoment's plan from its overlay row; null when it has none yet. */
    fun planOfContactmoment(contactmomentUuid: UUID): UUID? =
        contactmomentDetailsRepository.findById(contactmomentUuid).orElse(null)?.planUuid

    fun plansOfActie(actieId: UUID): Set<UUID> =
        plansOfDoelen(listOf(actionRepository.findById(actieId).orElse(null)?.doelUuid ?: throw denied()))

    fun planOfBetrokkene(betrokkeneId: UUID): UUID =
        involvedPartyRepository.findById(betrokkeneId).orElse(null)?.planUuid ?: throw denied()

    fun planOfEvaluatie(sessionId: UUID): UUID =
        evaluationSessionRepository.findById(sessionId).orElse(null)?.planUuid ?: throw denied()

    fun planOfDocumentAanvraag(aanvraagId: UUID): UUID =
        documentAanvraagRepository.findPlanUuidById(aanvraagId) ?: throw denied()

    fun planOfIngeplandInstrument(id: UUID): UUID =
        ingeplandInstrumentRepository.findPlanUuidById(id) ?: throw denied()

    companion object {
        fun denied() = ResponseStatusException(HttpStatus.FORBIDDEN, GEEN_TOEGANG)

        const val GEEN_TOEGANG = "Geen toegang"
    }
}
