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
import com.ritense.pdca.registers.StubRegisterService
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.Plan
import com.ritense.pdca.repository.InvolvedPartyRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * The names of the people around a plan, as far as the app can resolve
 * them: the plan's subject (the inwoner, or an object) and its
 * casemanager (the primary betrokkene, named by Open Organisatie). The evaluatieverslag
 * ([DocumentGegevensService]) and the deelnemers a new evaluation starts
 * with ([EvaluationSessionService]) both take their names from here, so they
 * name the same people the same way.
 *
 * Every lookup is best effort: a register or GZAC that cannot be read
 * leaves the name unknown (null, logged at WARN) and never fails the caller.
 */
@Service
class PlanNamenService(
    private val openPlanGateway: OpenPlanGateway,
    private val stubRegisterService: StubRegisterService,
    private val involvedPartyRepository: InvolvedPartyRepository,
    private val medewerkerService: MedewerkerService,
    private val gzacClient: GzacClient
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Name of the plan's subject, persoon or object, behind its
     * domeinregister URN: the display stub's name (with
     * `pdca.display-stubs.enabled`), else the `naam` the plan dossier
     * carries from the intake.
     */
    fun subjectNaam(plan: Plan?, dossierId: String): String? =
        plan?.domeinregister?.let { stubNaam(it) } ?: dossierNaam(dossierId)

    /**
     * Name of the inwoner: the subject of a persoon plan, resolved like
     * [subjectNaam]. Null for an object plan (a building takes part in no
     * conversation) and when the plan itself is unknown.
     */
    fun inwonerNaam(plan: Plan?, dossierId: String): String? {
        val domeinregister = plan?.domeinregister ?: return null
        if (PdcaUrn.parse(domeinregister)?.kind != PdcaUrn.Kind.PERSOON) return null
        return stubNaam(domeinregister) ?: dossierNaam(dossierId)
    }

    /** Name of the plan's casemanager (the primary betrokkene) as Open Organisatie knows it; null when the plan has none. */
    fun casemanagerNaam(planUuid: UUID): String? = bestEffort("the casemanager of plan $planUuid") {
        involvedPartyRepository.findByPlanUuid(planUuid).firstOrNull { it.isPrimary }
            ?.let { medewerkerService.lookup(it.medewerkerUuid) }?.naam?.takeIf { it.isNotBlank() }
    }

    /**
     * The deelnemers a new evaluation of the plan starts with: the inwoner
     * and the casemanager, comma-separated, each once; null when
     * neither is known.
     */
    fun standaardDeelnemers(planUuid: UUID, dossierId: String): String? {
        val plan = bestEffort("plan $planUuid") { openPlanGateway.findPlan(planUuid) }
        return listOfNotNull(inwonerNaam(plan, dossierId), casemanagerNaam(planUuid))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(", ")
            .ifEmpty { null }
    }

    private fun stubNaam(domeinregister: String): String? {
        val urn = PdcaUrn.parse(domeinregister) ?: return null
        return bestEffort("plan subject $domeinregister") {
            when (urn.kind) {
                PdcaUrn.Kind.PERSOON -> stubRegisterService.persoon(urn.id)?.naam
                PdcaUrn.Kind.OBJECT -> stubRegisterService.registerObject(urn.id)?.naam
                else -> null
            }
        }?.takeIf { it.isNotBlank() }
    }

    /**
     * The subject's name as the plan dossier holds it (`naam`, set from the
     * intake when the plan was created), for a subject the registers have no
     * display record of.
     */
    private fun dossierNaam(dossierId: String): String? = bestEffort("the name in plan dossier $dossierId") {
        (gzacClient.getDocument(dossierId)["content"] as? Map<*, *>)?.get("naam") as? String
    }?.takeIf { it.isNotBlank() }

    private fun <T> bestEffort(what: String, lookup: () -> T?): T? = try {
        lookup()
    } catch (e: Exception) {
        log.warn("Could not look up {}; the name stays unknown", what, e)
        null
    }
}
