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

import com.ritense.pdca.domain.DoelDetails
import com.ritense.pdca.domain.heeftOpenTaak
import com.ritense.pdca.registers.openplan.DoelPatch
import com.ritense.pdca.registers.openplan.DoelStatus
import com.ritense.pdca.registers.openplan.NewSubdoel
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.REDEN_WIJZIGEN
import com.ritense.pdca.registers.openplan.Subdoel
import com.ritense.pdca.repository.ActionRepository
import com.ritense.pdca.repository.DoelDetailsRepository
import com.ritense.pdca.repository.InstrumentDetailsRepository
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate
import java.util.UUID

/**
 * The subdoelen of a plan (ARCHITECTURE §6.3): adding one under the plan's
 * hoofddoel, editing its omschrijving and beoogde dates, and its lifecycle
 * in Open Plan — gepland → gestart → behaald, or afgebroken (with a reason;
 * "niet behaald" is afgebroken with its toelichting) — and removing it. The
 * hoofddoel itself is neither removed nor ended here.
 *
 * Nothing leaves work behind without its subdoel: aborting and removing
 * are refused (409) while anything still runs under it — an instrument
 * that is gereed or actief, a verzoek whose instrument dossier has not
 * created its instrument yet, or an actie whose GZAC task is open. What runs
 * has to be ended (or have its dossier or task ended) first; nothing is
 * cancelled along with the subdoel. Its ingeplande instrumenten have not
 * started and go with it when it ends.
 */
@Service
class DoelLifecycleService(
    private val openPlanGateway: OpenPlanGateway,
    private val planStructuur: PlanStructuur,
    private val configuratieService: ConfiguratieService,
    private val subdoelEinddatumValidator: SubdoelEinddatumValidator,
    private val instrumentLifecycleService: InstrumentLifecycleService,
    private val instrumentAanvraagService: InstrumentAanvraagService,
    private val ingeplandInstrumentService: IngeplandInstrumentService,
    private val actionRepository: ActionRepository,
    private val doelDetailsRepository: DoelDetailsRepository,
    private val instrumentDetailsRepository: InstrumentDetailsRepository,
    private val planOverlayService: PlanOverlayService,
    private val transactionTemplate: TransactionTemplate
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** A new subdoel of a plan: its subdoeltype (of the plan's configuratie) and optional texts and dates. */
    data class NieuwSubdoel(
        val planUuid: UUID,
        val subdoeltypeUuid: UUID,
        val omschrijving: String? = null,
        val beoogdeStartdatum: LocalDate? = null,
        val beoogdeEinddatum: LocalDate? = null
    )

    /** Edits of a subdoel; an absent (null) field stays as it is. */
    data class SubdoelWijziging(
        val omschrijving: String? = null,
        val beoogdeStartdatum: LocalDate? = null,
        val beoogdeEinddatum: LocalDate? = null
    )

    /**
     * Adds a gepland subdoel under the plan's hoofddoel, named after its
     * subdoeltype (numbered when the plan has one of that name already),
     * with its overlay row last in the plan's order.
     */
    fun toevoegen(nieuw: NieuwSubdoel): Subdoel {
        val planUuid = nieuw.planUuid
        val plan = openPlanGateway.getPlan(planUuid)
        if (plan.isBeeindigd) throw ResponseStatusException(HttpStatus.CONFLICT, "Een gesloten plan krijgt geen subdoelen meer")
        val details = planStructuur.details(planUuid)
        val type = details.caseDefinitionKey?.let { configuratieService.subdoeltypen(it) }.orEmpty()
            .firstOrNull { it.uuid == nieuw.subdoeltypeUuid }
            ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Kies een subdoel uit de subdoeltypen van dit plantype")
        val omschrijving = tekst(nieuw.omschrijving)
        valideerData(planUuid, nieuw.beoogdeStartdatum, nieuw.beoogdeEinddatum, null)
        val hoofddoel = planStructuur.requireHoofddoel(planUuid)
        val bestaand = openPlanGateway.listSubdoelen(hoofddoel.uuid)
        val subdoel = openPlanGateway.createSubdoel(
            NewSubdoel(
                doelUuid = hoofddoel.uuid,
                subdoeltypeUuid = type.uuid,
                naam = subdoelNaam(type.naam.orEmpty(), bestaand.mapNotNull { it.naam }),
                omschrijving = omschrijving.orEmpty(),
                status = DoelStatus.GEPLAND,
                beoogdeStartdatum = nieuw.beoogdeStartdatum,
                beoogdeEinddatum = nieuw.beoogdeEinddatum
            )
        )
        transactionTemplate.executeWithoutResult {
            if (!doelDetailsRepository.existsById(subdoel.uuid)) {
                val volgende = (doelDetailsRepository.findByPlanUuid(planUuid).maxOfOrNull { it.sortering } ?: -1) + 1
                doelDetailsRepository.save(DoelDetails(doelUuid = subdoel.uuid, planUuid = planUuid, sortering = volgende))
            }
        }
        log.info("Plan {}: subdoel {} ({}) added", planUuid, subdoel.uuid, subdoel.naam)
        return subdoel
    }

    /** Changes a subdoel's omschrijving and beoogde dates. */
    fun wijzigen(subdoelUuid: UUID, wijziging: SubdoelWijziging): Subdoel {
        val subdoel = subdoel(subdoelUuid)
        val planUuid = planVan(subdoel)
        val omschrijving = wijziging.omschrijving?.let { tekst(it).orEmpty() }
        valideerData(
            planUuid,
            wijziging.beoogdeStartdatum ?: subdoel.beoogdeStartdatum,
            wijziging.beoogdeEinddatum ?: subdoel.beoogdeEinddatum,
            subdoel.beoogdeEinddatum
        )
        openPlanGateway.patchSubdoel(
            subdoelUuid,
            DoelPatch(
                omschrijving = omschrijving,
                beoogdeStartdatum = wijziging.beoogdeStartdatum,
                beoogdeEinddatum = wijziging.beoogdeEinddatum,
                redenWijziging = REDEN_WIJZIGEN
            )
        )
        return openPlanGateway.getSubdoel(subdoelUuid)
    }

    /** Starts a gepland subdoel from today; a gestart one is left as it is. */
    fun starten(subdoelUuid: UUID): Subdoel {
        val subdoel = subdoel(subdoelUuid)
        if (subdoel.status == DoelStatus.GESTART) return subdoel
        if (subdoel.status != DoelStatus.GEPLAND) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Alleen een gepland subdoel kan worden gestart (status: ${subdoel.status})")
        }
        instrumentLifecycleService.startSubdoel(subdoel)
        return openPlanGateway.getSubdoel(subdoelUuid)
    }

    /**
     * Completes a subdoel: behaald, or — when [behaald] is false — afgebroken
     * with [toelichting] (required) as "niet behaald". Today is its einddatum
     * (left out when it started today). Its ingeplande instrumenten are
     * dropped. A subdoel that has the requested end already is left as it is.
     */
    fun afronden(subdoelUuid: UUID, behaald: Boolean, toelichting: String?): Subdoel {
        val subdoel = subdoel(subdoelUuid)
        val doel = if (behaald) DoelStatus.BEHAALD else DoelStatus.AFGEBROKEN
        val tekst = tekst(toelichting)
        if (!behaald && tekst == null) throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Geef een toelichting op bij een niet behaald subdoel")
        if (subdoel.status != doel) {
            requireLopend(subdoel, if (behaald) "afgerond" else "afgesloten als niet behaald")
            beeindig(subdoel, doel, tekst)
        }
        ingeplandInstrumentService.verwijderVanDoel(subdoelUuid)
        return openPlanGateway.getSubdoel(subdoelUuid)
    }

    /**
     * Aborts a subdoel with its required reason: afgebroken with the reason
     * as toelichting, and its ingeplande instrumenten are dropped. Refused
     * while anything still runs under it. A subdoel that is afgebroken
     * already is left as it is (apart from dropping what is still
     * ingepland); one that ended otherwise is refused.
     */
    fun afbreken(subdoelUuid: UUID, reden: String) {
        val tekst = tekst(reden)
            ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Geef een reden op voor het afbreken")
        val subdoel = subdoel(subdoelUuid)
        if (subdoel.status != DoelStatus.AFGEBROKEN) {
            requireLopend(subdoel, "afgebroken")
            weigerBijLopendWerk(subdoel)
            beeindig(subdoel, DoelStatus.AFGEBROKEN, tekst)
            log.info("Subdoel {} aborted", subdoelUuid)
        }
        ingeplandInstrumentService.verwijderVanDoel(subdoelUuid)
    }

    /**
     * Removes a subdoel from Open Plan with its overlay row, acties,
     * ingeplande instrumenten and the overlay rows of its instruments (the
     * products themselves stay in Open Product: their dossiers ended them).
     * Refused while anything still runs under it. A subdoel that is already
     * gone only gets its overlay cleaned up.
     */
    fun verwijderen(subdoelUuid: UUID) {
        val subdoel = openPlanGateway.findSubdoel(subdoelUuid)
        if (subdoel != null) {
            weigerBijLopendWerk(subdoel)
            // The register first: when it refuses, the overlay data of the
            // products is still there for the subdoel that stays.
            openPlanGateway.deleteSubdoel(subdoelUuid)
            InstrumentLifecycleService.productUuids(subdoel).forEach { uuid ->
                transactionTemplate.executeWithoutResult { instrumentDetailsRepository.deleteById(uuid) }
            }
            log.info("Subdoel {} removed", subdoelUuid)
        }
        planOverlayService.deleteDoelDetails(subdoelUuid)
        ingeplandInstrumentService.verwijderVanDoel(subdoelUuid)
    }

    private fun beeindig(subdoel: Subdoel, status: String, toelichting: String?) {
        val vandaag = LocalDate.now()
        openPlanGateway.patchSubdoel(
            subdoel.uuid,
            DoelPatch(
                status = status,
                einddatum = vandaag.takeIf { subdoel.startdatum == null || it.isAfter(subdoel.startdatum) },
                redenWijziging = REDEN_WIJZIGEN,
                toelichtingReden = toelichting
            )
        )
    }

    /**
     * The beoogde dates of a subdoel: the einddatum strictly after the
     * startdatum (Open Plan's rule), and a new or changed einddatum not in
     * the past and not after the plan's beoogde einddatum.
     */
    private fun valideerData(planUuid: UUID, start: LocalDate?, einde: LocalDate?, huidigeEinde: LocalDate?) {
        if (einde == null) return
        if (start != null && !einde.isAfter(start)) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "De beoogde einddatum moet na de beoogde startdatum liggen")
        }
        if (einde != huidigeEinde) subdoelEinddatumValidator.validateSubdoel(planUuid, einde)
    }

    private fun requireLopend(subdoel: Subdoel, wat: String) {
        if (!subdoel.isLopend) {
            throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "Subdoel '${subdoel.naam ?: subdoel.uuid}' is ${subdoel.status} en kan niet meer worden $wat"
            )
        }
    }

    /**
     * 409 naming what still runs under the subdoel: its instruments that are
     * gereed or actief, its open verzoeken and the acties whose GZAC task is
     * open. Fails closed: when the verzoeken cannot be read, the register
     * error stands.
     */
    private fun weigerBijLopendWerk(subdoel: Subdoel) {
        val planUuid = planVan(subdoel)
        val lopend = buildList {
            instrumentLifecycleService.instrumentenVan(planUuid, listOf(subdoel)).filter { it.product.isLopend }
                .forEach { add("${it.product.naam ?: it.product.uuid} (instrumentdossier)") }
            instrumentAanvraagService.openVerzoekenVoor(subdoel.uuid).forEach { add("${it.productTitel ?: "instrument"} (aanvraag)") }
            actionRepository.findByDoelUuid(subdoel.uuid).filter { it.heeftOpenTaak }
                .forEach { add("${it.title} (taak)") }
        }
        if (lopend.isNotEmpty()) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Sluit eerst af wat nog loopt onder dit subdoel: ${lopend.joinToString()}")
        }
    }

    private fun subdoel(uuid: UUID): Subdoel = openPlanGateway.findSubdoel(uuid)
        ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Subdoel niet gevonden in Open Plan")

    private fun planVan(subdoel: Subdoel): UUID = planStructuur.planVanDoel(subdoel.uuid)
        ?: throw ResponseStatusException(HttpStatus.CONFLICT, "Subdoel ${subdoel.uuid} hoort bij geen plan")

    /** A text for Open Plan: trimmed, null when empty, at most [PlanIntakeService.TEKST_MAX] characters. */
    private fun tekst(waarde: String?): String? {
        val tekst = waarde?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (tekst.length > PlanIntakeService.TEKST_MAX) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "De tekst is langer dan ${PlanIntakeService.TEKST_MAX} tekens")
        }
        return tekst
    }
}
