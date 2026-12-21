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

import com.ritense.pdca.domain.SubjectSoort
import com.ritense.pdca.domain.heeftOpenTaak
import com.ritense.pdca.registers.RegisterException
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.Plan
import com.ritense.pdca.registers.openplan.PlanPatch
import com.ritense.pdca.registers.openplan.PlanStatus
import com.ritense.pdca.registers.openplan.PositiePatch
import com.ritense.pdca.registers.openplan.REDEN_WIJZIGEN
import com.ritense.pdca.repository.ActionRepository
import com.ritense.pdca.repository.PlanDetailsRepository
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate
import java.util.UUID

/**
 * The plan-level use cases of the plan tabs (ARCHITECTURE §6.3): the plan
 * status in Open Plan (`concept` → `vastgesteld` ⇄ `pauze` → `afgerond` or
 * `afgebroken`, and reopening), closing with the check that tells the user
 * what is still open, the plan's beoogde einddatum and its positie. The
 * register is the one store for each of them; there is no overlay copy of
 * the plan status or the positie.
 */
@Service
class PlanLifecycleService(
    private val openPlanGateway: OpenPlanGateway,
    private val planDetailsRepository: PlanDetailsRepository,
    private val planStructuur: PlanStructuur,
    private val configuratieService: ConfiguratieService,
    private val subdoelEinddatumValidator: SubdoelEinddatumValidator,
    private val instrumentLifecycleService: InstrumentLifecycleService,
    private val instrumentAanvraagService: InstrumentAanvraagService,
    private val ingeplandInstrumentService: IngeplandInstrumentService,
    private val actionRepository: ActionRepository
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** What is still open in a plan, so the user can be warned before closing it. */
    data class AfsluitCheck(
        /** Subdoelen still gepland or gestart in Open Plan. */
        val openSubdoelen: Int,
        /** Names of instruments still gereed or actief; closing waits for their instrument dossiers. */
        val openInstrumentdossiers: List<String>,
        /** Verzoeken whose instrument has not appeared yet; null when the Objecten API could not be read. */
        val openVerzoeken: Int?,
        /** Acties whose GZAC task is still open; closing leaves the task in the plan dossier's task list. */
        val openTaken: Int = 0,
        /** Ingeplande instrumenten, not requested yet; closing drops them. */
        val ingeplandeInstrumenten: Int = 0
    )

    /** A positie change, for the evaluation record of the caller. */
    data class PositieWissel(val gewijzigd: Boolean, val positieUuid: UUID, val van: String?, val naar: String?)

    /** Establishes a concept plan: `concept` → `vastgesteld`. From then on the plan lock applies (§6.7). */
    fun vaststellen(planUuid: UUID): Plan = wissel(planUuid, PlanStatus.CONCEPT, PlanStatus.VASTGESTELD, "vastgesteld")

    /** Pauses a vastgesteld plan. */
    fun pauzeren(planUuid: UUID): Plan = wissel(planUuid, PlanStatus.VASTGESTELD, PlanStatus.PAUZE, "gepauzeerd")

    /** Resumes a paused plan. */
    fun hervatten(planUuid: UUID): Plan = wissel(planUuid, PlanStatus.PAUZE, PlanStatus.VASTGESTELD, "hervat")

    /** [van] → [naar]; a plan that is [naar] already is left as it is (a retry). */
    private fun wissel(planUuid: UUID, van: String, naar: String, wat: String): Plan {
        val plan = openPlanGateway.getPlan(planUuid)
        if (plan.status == naar) return plan
        if (plan.status != van) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Alleen een plan met status $van kan worden $wat (status: ${plan.status})")
        }
        openPlanGateway.patchPlan(planUuid, PlanPatch(status = naar))
        log.info("Plan {}: {} -> {}", planUuid, van, naar)
        return openPlanGateway.getPlan(planUuid)
    }

    /**
     * Sets the plan's beoogde einddatum. It may not come before the beoogde
     * einddatum of a subdoel that still runs.
     */
    fun wijzigBeoogdeEinddatum(planUuid: UUID, beoogdeEinddatum: LocalDate): Plan {
        val plan = openPlanGateway.getPlan(planUuid)
        if (plan.isBeeindigd) throw ResponseStatusException(HttpStatus.CONFLICT, "Een gesloten plan verandert niet meer")
        if (plan.beoogdeEinddatum == beoogdeEinddatum) return plan
        subdoelEinddatumValidator.validatePlan(planUuid, beoogdeEinddatum)
        openPlanGateway.patchPlan(planUuid, PlanPatch(beoogdeEinddatum = beoogdeEinddatum))
        return openPlanGateway.getPlan(planUuid)
    }

    /**
     * Moves the plan's positie to positietype [positietypeUuid] of its
     * configuratie (the positie keeps its uuid; its naam follows the type).
     */
    fun wijzigPositie(planUuid: UUID, positietypeUuid: UUID): PositieWissel {
        val details = planStructuur.details(planUuid)
        val type = details.caseDefinitionKey?.let { configuratieService.positietypen(it) }.orEmpty()
            .firstOrNull { it.uuid == positietypeUuid }
            ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Kies een positie uit de positietypen van dit plantype")
        val positie = openPlanGateway.findPositieOfSubject(details.subjectUuid)
            ?: throw ResponseStatusException(HttpStatus.CONFLICT, "Plan $planUuid heeft geen positie in Open Plan")
        if (positie.positietype?.uuid == positietypeUuid) return PositieWissel(false, positie.uuid, positie.naam, positie.naam)
        openPlanGateway.patchPositie(positie.uuid, PositiePatch(type.uuid, type.naam.orEmpty()))
        log.info("Plan {}: positie {} -> {}", planUuid, positie.naam, type.naam)
        return PositieWissel(true, positie.uuid, positie.naam, type.naam)
    }

    /** What is still open in the plan (read only). */
    fun afsluitCheck(planUuid: UUID): AfsluitCheck {
        val hoofddoel = planStructuur.hoofddoel(planUuid)
        val subdoelen = hoofddoel?.let { openPlanGateway.listSubdoelen(it.uuid) }.orEmpty()
        val instrumenten = instrumentLifecycleService.instrumentenVan(planUuid, subdoelen).filter { it.product.isLopend }
        val verzoeken = try {
            instrumentAanvraagService.openVerzoeken(planUuid).size
        } catch (e: RegisterException) {
            log.warn("Open verzoeken of plan {} could not be read: {}", planUuid, e.reason)
            null
        }
        val doelUuids = subdoelen.map { it.uuid } + listOfNotNull(hoofddoel?.uuid)
        return AfsluitCheck(
            openSubdoelen = subdoelen.count { it.isLopend },
            openInstrumentdossiers = instrumenten.map { it.product.naam ?: it.product.uuid.toString() },
            openVerzoeken = verzoeken,
            openTaken = actionRepository.findByDoelUuidIn(doelUuids).count { it.heeftOpenTaak },
            ingeplandeInstrumenten = ingeplandInstrumentService.vanPlan(planUuid).size
        )
    }

    /**
     * Closes the plan as afgerond (optional explanation) or afgebroken
     * (reason required), with today as einddatum (left out when the plan
     * started today: Open Plan wants an end after the start). Open subdoelen
     * and verzoeken do not stop it — the plan page warns about them
     * ([afsluitCheck]) — but an instrument that still runs does: its
     * instrument dossier has to be closed first (409). Its ingeplande
     * instrumenten are dropped. A plan that has the requested status
     * already is left as it is.
     */
    fun afsluiten(planUuid: UUID, status: String, reden: String?): Plan {
        val plan = openPlanGateway.getPlan(planUuid)
        if (plan.status == status) {
            ingeplandInstrumentService.verwijderVanPlan(planUuid)
            return plan
        }
        if (plan.isBeeindigd) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Dit plan is al gesloten (status: ${plan.status})")
        }
        val tekst = reden?.trim().orEmpty()
        if (status == PlanStatus.AFGEBROKEN && tekst.isEmpty()) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Geef een reden op voor het afbreken")
        }
        if (tekst.length > PlanIntakeService.TEKST_MAX) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "De toelichting is langer dan ${PlanIntakeService.TEKST_MAX} tekens")
        }
        val check = afsluitCheck(planUuid)
        if (check.openInstrumentdossiers.isNotEmpty()) {
            throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "Sluit eerst de instrumentdossiers af: ${check.openInstrumentdossiers.joinToString()}"
            )
        }
        val vandaag = LocalDate.now()
        openPlanGateway.patchPlan(
            planUuid,
            PlanPatch(
                status = status,
                einddatum = vandaag.takeIf { plan.startdatum == null || it.isAfter(plan.startdatum) },
                redenWijziging = REDEN_WIJZIGEN,
                toelichtingReden = tekst
            )
        )
        val vervallen = ingeplandInstrumentService.verwijderVanPlan(planUuid)
        log.info("Plan {} closed as {}{}", planUuid, status, if (vervallen > 0) ", $vervallen ingepland instrument(en) dropped" else "")
        return openPlanGateway.getPlan(planUuid)
    }

    /**
     * Reopens a closed plan as vastgesteld, clearing its einddatum and
     * reason. For a plan about an inwoner the W&P rule holds: at most one
     * active plan per plan case type, so another active plan of that inwoner
     * and type refuses it (409).
     */
    fun heractiveren(planUuid: UUID): Plan {
        val plan = openPlanGateway.getPlan(planUuid)
        if (!plan.isBeeindigd) return plan
        val details = planDetailsRepository.findById(planUuid).orElse(null)
        val caseDefinitionKey = details?.caseDefinitionKey
        if (details != null && caseDefinitionKey != null && details.subjectType == SubjectSoort.PERSON) {
            val anderActief = planDetailsRepository.findBySubjectSleutelAndCaseDefinitionKey(details.subjectSleutel, caseDefinitionKey)
                .filter { it.planUuid != planUuid }
                .firstNotNullOfOrNull { ander -> openPlanGateway.findPlan(ander.planUuid)?.takeIf { !it.isBeeindigd } }
            if (anderActief != null) {
                throw ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Deze inwoner heeft al een actief plan van dit type ('${anderActief.naam ?: anderActief.uuid}'); " +
                        "rond dat plan eerst af of breek het af"
                )
            }
        }
        openPlanGateway.reopenPlan(planUuid)
        log.info("Plan {} reopened", planUuid)
        return openPlanGateway.getPlan(planUuid)
    }
}
