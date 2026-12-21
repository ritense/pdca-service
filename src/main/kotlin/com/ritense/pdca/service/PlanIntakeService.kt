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

import com.fasterxml.jackson.databind.ObjectMapper
import com.ritense.pdca.domain.ContactmomentDetails
import com.ritense.pdca.domain.DoelDetails
import com.ritense.pdca.domain.InvolvedParty
import com.ritense.pdca.domain.PdcaUrn
import com.ritense.pdca.domain.PlanDetails
import com.ritense.pdca.domain.PlanIntake
import com.ritense.pdca.domain.PlanIntakeStatus
import com.ritense.pdca.domain.SubjectSoort
import com.ritense.pdca.registers.openplan.Doel
import com.ritense.pdca.registers.openplan.DoelStatus
import com.ritense.pdca.registers.openplan.Doeltype
import com.ritense.pdca.registers.openplan.NewDoel
import com.ritense.pdca.registers.openplan.NewPlan
import com.ritense.pdca.registers.openplan.NewPositie
import com.ritense.pdca.registers.openplan.NewSubdoel
import com.ritense.pdca.registers.openplan.NewSubject
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.PlanStatus
import com.ritense.pdca.registers.openplan.Positie
import com.ritense.pdca.registers.openplan.Positietype
import com.ritense.pdca.registers.openplan.SubjectType
import com.ritense.pdca.registers.openplan.Subdoeltype
import com.ritense.pdca.repository.ContactmomentDetailsRepository
import com.ritense.pdca.repository.DoelDetailsRepository
import com.ritense.pdca.repository.InvolvedPartyRepository
import com.ritense.pdca.repository.PlanDetailsRepository
import com.ritense.pdca.repository.PlanIntakeRepository
import com.ritense.pdca.web.rest.dto.IntakeBetrokkene
import com.ritense.pdca.web.rest.dto.PlanIntakeRequest
import com.ritense.pdca.web.rest.dto.PlanIntakeResponse
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.server.ResponseStatusException
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.util.UUID

/**
 * Creates the plan of an intake dossier (`POST /plan-intake`, ARCHITECTURE
 * §6.1): in Open Plan the plan (`concept`) with its subject, the positie
 * (the beginpositie), the hoofddoel under it and the subdoelen under that;
 * the contactmomenten as klantcontacten in Open Klant with their evaluaties
 * in Open Plan; the overlay rows and betrokkenen; the plan dossier of the
 * plan case type the intake's case configuration names; and then every
 * intake instrument as an ingepland instrument ([IngeplandInstrumentService]):
 * it is requested from its startdatum once the plan is past concept, and
 * then gets its own instrument dossier, which creates it.
 *
 * The call is safe to repeat and never reports a half-built plan as done:
 *
 *  1. **Validate first.** Everything that can be checked is checked before
 *     the first write ([valideer]): the types against the Open Plan
 *     configuratie of the plan case type, the titel (unique in Open Plan),
 *     dates, field lengths against Open Plan's and Open Klant's limits,
 *     statuses, betrokkenen, the subject and the one-active-plan rule. A
 *     refusal is a 400 listing every problem.
 *  2. **Reserve.** A [PlanIntake] row keyed by the intake dossier is
 *     reserved and claimed before any register write. A second request
 *     while one works on it gets 409 "Het plan wordt al aangemaakt". The
 *     claim is owned (a random token) and its lease is renewed between the
 *     steps; every write of the reservation is conditional on that token,
 *     so a request that lost its claim stops with the same 409 instead of
 *     overwriting the request that took over.
 *  3. **Build, resuming.** Each step looks up what an earlier attempt left
 *     before it creates anything (the plan from the reservation or by its
 *     naam, the subject from the overlay row, the positie of the subject,
 *     the hoofddoel of the positie, subdoelen per subdoeltype,
 *     contactmomenten per date/state, betrokkenen, the plan dossier through
 *     [DossierLinkService.ensurePlanDossier], ingeplande instrumenten per
 *     subdoel and product), so a retry after a failure completes the
 *     missing steps. The subject is recorded in the overlay right after it
 *     is created; Open Plan cannot list a plan's subjects, so a lost answer
 *     there leaves one unused subject behind.
 *  4. **Done.** Only then is the reservation [PlanIntakeStatus.GEREED];
 *     only a GEREED plan is reported as existing (`bestaand`).
 *
 * A temporary failure (a register or GZAC unavailable) fails the call and
 * leaves the reservation IN_AANMAAK for the retry; an instrument that
 * cannot be ingepland for a business reason becomes a warning.
 */
@Service
class PlanIntakeService(
    private val gzacClient: GzacClient,
    private val dossierLinkService: DossierLinkService,
    private val phaseConfigService: PhaseConfigService,
    private val configuratieService: ConfiguratieService,
    private val planIntakeRepository: PlanIntakeRepository,
    private val planDetailsRepository: PlanDetailsRepository,
    private val doelDetailsRepository: DoelDetailsRepository,
    private val contactmomentDetailsRepository: ContactmomentDetailsRepository,
    private val involvedPartyRepository: InvolvedPartyRepository,
    private val medewerkerService: MedewerkerService,
    private val klantcontactService: KlantcontactService,
    private val evaluatieService: EvaluatieService,
    private val instrumentAanvraagService: InstrumentAanvraagService,
    private val ingeplandInstrumentService: IngeplandInstrumentService,
    private val planOverlayService: PlanOverlayService,
    private val openPlanGateway: OpenPlanGateway,
    private val transactionTemplate: TransactionTemplate,
    private val objectMapper: ObjectMapper
) {

    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        /** The owner of the products of an object plan: an administrative contact person (a product needs a bsn). */
        const val OBJECT_CONTACT_BSN = "234567892"

        /** Sortering of the hoofddoel's overlay row: before every subdoel (0 and up). */
        const val HOOFDDOEL_SORTERING = -1

        /**
         * How long a claim on an intake lasts without renewal; renewed between
         * the steps, so a crashed request blocks a retry at most this long.
         */
        val CLAIM_LEASE: Duration = Duration.ofMinutes(10)

        const val TITEL_MAX = 255
        const val TEKST_MAX = 1000

        const val TITEL_BESTAAT = "er bestaat al een plan met deze titel"

        /** The toelichting of a subdoel that ended without being achieved. */
        const val NIET_BEHAALD = "Niet behaald"
    }

    /** A validated intake: the request with everything resolved that the steps need. */
    data class Intake(
        val request: PlanIntakeRequest,
        val planCaseDefinitionKey: String,
        val positietype: Positietype?,
        val hoofddoelType: Doeltype?,
        val subdoelTypen: List<Subdoeltype>,
        /** Per subdoel: its naam in Open Plan (the subdoeltype's, numbered when the type repeats). */
        val subdoelNamen: List<String>,
        val doelStatussen: List<IntakeStatus>,
        /** Per subdoel: its own startdatum, or null for the plan's. */
        val doelStartdata: List<LocalDate?>,
        /** Per subdoel: its beoogde einddatum, or null. */
        val doelEinddata: List<LocalDate?>,
        val startdatum: LocalDate,
        val streefEinddatum: LocalDate?,
        val contactmomentDatums: List<LocalDate>,
        val subjectSoort: SubjectSoort,
        /** The bsn of a persoon plan, the object id of an object plan. */
        val subjectSleutel: String,
        /** Per instrument row: the index of its subdoel, or null when it cannot be ingepland. */
        val instrumentDoelen: List<Int?>,
        /** Per instrument row: its own startdatum, or null for its subdoel's. */
        val instrumentStartdata: List<LocalDate?>,
        val warnings: List<String>
    )

    /** Status of an intake subdoel, as its Open Plan status. */
    enum class IntakeStatus(val registerStatus: String) {
        GEPLAND(DoelStatus.GEPLAND),
        GESTART(DoelStatus.GESTART),
        AFGEROND(DoelStatus.BEHAALD)
    }

    /** This request's claim on an intake: [token] is the condition of every write of the reservation. */
    data class Claim(val intakeDossierId: String, val token: String, val hervat: Boolean)

    fun createPlanFromIntake(request: PlanIntakeRequest): PlanIntakeResponse {
        val intakeDocumentId = request.documentId
        bestaand(intakeDocumentId)?.let { return it }

        val planCaseDefinitionKey = planCaseType(intakeDocumentId)
        val intake = valideer(request, planCaseDefinitionKey)

        val claim = reserveer(intakeDocumentId) ?: return bestaand(intakeDocumentId)
            ?: throw inAanmaak()
        try {
            val response = bouw(intake, claim)
            if (planIntakeRepository.complete(intakeDocumentId, claim.token, LocalDateTime.now()) != 1) throw claimLost(claim)
            return response
        } finally {
            planIntakeRepository.release(intakeDocumentId, claim.token)
        }
    }

    // ---------------------------------------------------------- reservation

    /**
     * The plan of a GEREED intake whose plan still exists, as the response
     * the task form completes on; null otherwise. A GEREED plan that is gone
     * from Open Plan (demo reset) frees the intake for a new plan.
     */
    private fun bestaand(intakeDocumentId: String): PlanIntakeResponse? {
        val reservering = planIntakeRepository.findById(intakeDocumentId).orElse(null) ?: return null
        if (reservering.status != PlanIntakeStatus.GEREED) return null
        val planUuid = reservering.planUuid
        val details = planUuid?.let { planDetailsRepository.findById(it).orElse(null) }
        val planDossierId = details?.dossierId
        if (planUuid == null || planDossierId == null || openPlanGateway.findPlan(planUuid) == null) {
            log.info("Plan {} of intake {} no longer exists; the intake can create a new plan", planUuid, intakeDocumentId)
            planUuid?.let { planOverlayService.deletePlanDetails(it) }
            // Only the GEREED row this request read: one another request
            // reopened (and maybe rebuilt) meanwhile stays as it is.
            if (planUuid == null) planIntakeRepository.reopenWithoutPlan(intakeDocumentId, LocalDateTime.now())
            else planIntakeRepository.reopen(intakeDocumentId, planUuid, LocalDateTime.now())
            return null
        }
        log.info("Intake {} already has plan {} (plan dossier {})", intakeDocumentId, planUuid, planDossierId)
        return PlanIntakeResponse(
            planUuid = planUuid.toString(),
            documentId = intakeDocumentId,
            planDossierId = planDossierId,
            doelen = 0,
            instrumentenIngepland = 0,
            contactmomenten = 0,
            betrokkenen = 0,
            warnings = emptyList(),
            bestaand = true
        )
    }

    /**
     * Reserves and claims the intake. Returns the claim (whether it resumes
     * an earlier attempt included), null when the intake turned out to be
     * GEREED meanwhile; a claim held by another request is a 409.
     */
    private fun reserveer(intakeDocumentId: String): Claim? {
        val nu = LocalDateTime.now()
        val nieuw = planIntakeRepository.reserve(intakeDocumentId, nu) == 1
        val token = UUID.randomUUID().toString()
        if (planIntakeRepository.claim(intakeDocumentId, token, nu, nu.plus(CLAIM_LEASE)) == 1) {
            return Claim(intakeDocumentId, token, hervat = !nieuw)
        }
        val reservering = planIntakeRepository.findById(intakeDocumentId).orElse(null)
        if (reservering?.status == PlanIntakeStatus.GEREED) return null
        throw inAanmaak()
    }

    /** Renews the lease of [claim] before the next step; 409 when another request took the intake over. */
    private fun renewClaim(claim: Claim) {
        val nu = LocalDateTime.now()
        if (planIntakeRepository.renew(claim.intakeDossierId, claim.token, nu, nu.plus(CLAIM_LEASE)) != 1) throw claimLost(claim)
    }

    private fun claimLost(claim: Claim): ResponseStatusException {
        log.warn("Intake {}: the claim of this request ran out and was taken over; it stops", claim.intakeDossierId)
        return inAanmaak()
    }

    private fun inAanmaak() = ResponseStatusException(
        HttpStatus.CONFLICT,
        "Het plan wordt al aangemaakt; wacht even en probeer het dan opnieuw"
    )

    // ----------------------------------------------------------- validation

    private fun planCaseType(intakeDocumentId: String): String {
        val intakeCaseDefinitionKey = (gzacClient.getDocument(intakeDocumentId)["definitionId"] as? Map<*, *>)?.get("name") as? String
        return intakeCaseDefinitionKey
            ?.let { phaseConfigService.findByCaseDefinitionKey(it) }
            ?.planCaseDefinitionKey?.takeIf { it.isNotBlank() }
            ?: throw ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Dossiertype '${intakeCaseDefinitionKey ?: "onbekend"}' is geen intake-dossiertype: " +
                    "kies in PDCA Beheer het plan-dossiertype waarvoor deze intake een plan aanmaakt"
            )
    }

    /**
     * Checks everything that can be checked before the first write (reads
     * only) and resolves what the steps need. Every problem is collected;
     * any problem refuses the request with one 400.
     */
    fun valideer(request: PlanIntakeRequest, planCaseDefinitionKey: String): Intake {
        val fouten = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val vandaag = LocalDate.now()

        val titel = request.titel.trim()
        if (titel.length > TITEL_MAX) fouten += "de titel is langer dan $TITEL_MAX tekens"
        if ((request.notitie?.length ?: 0) > TEKST_MAX) fouten += "de toelichting is langer dan $TEKST_MAX tekens"
        val startdatum = datum(request.startdatum, "startdatum", fouten) ?: vandaag
        val streefEinddatum = datum(request.streefEinddatum, "streefdatum", fouten)
        if (streefEinddatum != null && !streefEinddatum.isAfter(startdatum)) fouten += "de streefdatum ligt niet na de startdatum"

        // The types come from the Open Plan configuratie of the plan case type.
        configuratieService.configuratieUuid(planCaseDefinitionKey)
        val positietype = request.beginPositie?.takeIf { it.isNotBlank() }?.let { naam ->
            configuratieService.positietypen(planCaseDefinitionKey).firstOrNull { it.naam == naam }
                ?: null.also { fouten += "positie '$naam' komt niet voor bij de positietypen van dit plantype" }
        }
        val hoofddoelType = request.hoofddoel?.takeIf { it.isNotBlank() }?.let { naam ->
            configuratieService.doeltypen(planCaseDefinitionKey).firstOrNull { it.naam == naam }
                ?: null.also { fouten += "hoofddoel '$naam' komt niet voor bij de doeltypen van dit plantype" }
        }
        val subdoeltypen = if (request.doelen.isEmpty()) emptyList() else configuratieService.subdoeltypen(planCaseDefinitionKey)
        val subdoelTypen = request.doelen.mapNotNull { doel ->
            subdoeltypen.firstOrNull { it.naam == doel.doelType }
                ?: null.also { fouten += "subdoel '${doel.doelType}' komt niet voor bij de subdoeltypen van dit plantype" }
        }
        if (request.hoofddoel.isNullOrBlank() && request.doelen.isNotEmpty()) fouten += "subdoelen vragen om een hoofddoel"
        if (request.beginPositie.isNullOrBlank() && !request.hoofddoel.isNullOrBlank()) fouten += "een hoofddoel vraagt om een beginpositie"

        val doelStatussen = request.doelen.map { doel ->
            if ((doel.beschrijving?.length ?: 0) > TEKST_MAX) fouten += "de toelichting bij subdoel '${doel.doelType}' is langer dan $TEKST_MAX tekens"
            if ((doel.toelichting?.length ?: 0) > TEKST_MAX) fouten += "de externe notitie bij subdoel '${doel.doelType}' is langer dan $TEKST_MAX tekens"
            val resultaat = doel.resultaat?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            if (resultaat != null && resultaat !in InstrumentLifecycleService.RESULTATEN) {
                fouten += "onbekend resultaat '$resultaat' bij subdoel '${doel.doelType}' (verwacht: behaald of gefaald)"
            }
            doelStatus(doel.status) ?: IntakeStatus.GEPLAND.also {
                fouten += "onbekende status '${doel.status}' bij subdoel '${doel.doelType}' (verwacht: gepland, gestart of afgerond)"
            }
        }
        val doelEinddata = request.doelen.mapIndexed { index, doel ->
            datum(doel.streefEinddatum, "beoogde einddatum bij subdoel '${doel.doelType}'", fouten)?.also { einddatum ->
                // An afgerond subdoel is history: its target may lie in the past.
                if (doelStatussen[index] == IntakeStatus.AFGEROND) return@also
                SubdoelEinddatumValidator.violation(einddatum, streefEinddatum, vandaag)?.let {
                    fouten += "${it.replaceFirstChar { c -> c.lowercase() }} (subdoel '${doel.doelType}')"
                }
            }
        }
        val doelStartdata = request.doelen.mapIndexed { index, doel ->
            val start = datum(doel.startdatum, "startdatum bij subdoel '${doel.doelType}'", fouten)
            val begin = start ?: startdatum
            val einde = doelEinddata[index]
            if (einde != null && !einde.isAfter(begin)) {
                fouten += "de beoogde einddatum ligt niet na de startdatum (subdoel '${doel.doelType}')"
            }
            if (doelStatussen[index] == IntakeStatus.AFGEROND && begin.isAfter(vandaag)) {
                fouten += "een afgerond subdoel kan niet in de toekomst zijn gestart (subdoel '${doel.doelType}')"
            }
            start
        }

        val contactmomentDatums = request.contactmomenten.map { cm ->
            if (cm.status?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { it !in setOf("gepland", "afgerond") } == true) {
                fouten += "onbekende status '${cm.status}' bij een evaluatie (verwacht: gepland of afgerond)"
            }
            val verslag = cm.notitie?.trim().orEmpty()
            if (verslag.length > KlantcontactService.INHOUD_MAX_LENGTH) {
                fouten += "de notitie bij een evaluatie is langer dan ${KlantcontactService.INHOUD_MAX_LENGTH} tekens"
            }
            datum(cm.datum, "evaluatiedatum", fouten) ?: vandaag
        }
        // Every betrokkene is a medewerker Open Organisatie knows, once per plan.
        request.betrokkenen.map { it.medewerkerUuid }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.forEach {
            fouten += "medewerker $it staat meer dan eens bij de betrokkenen"
        }
        request.betrokkenen.map { it.medewerkerUuid }.distinct().forEach { medewerkerUuid ->
            if (medewerkerService.find(medewerkerUuid) == null) fouten += "medewerker $medewerkerUuid is niet bekend in Open Organisatie"
        }
        if (request.subjectType == "OBJECT" && request.subjectId.isBlank()) fouten += "het object-ID ontbreekt"

        // Every instrument row is matched to a subdoel up front; the row
        // names it by subdoeltype name, which is ambiguous when two
        // subdoelen share a type. A product is ingepland once per subdoel: a
        // second row for the same subdoel and product is dropped with a
        // warning.
        val requested = mutableSetOf<Pair<Int, String>>()
        val instrumentDoelen = request.instrumenten.map { instrument ->
            val code = instrument.product?.trim()?.takeIf { it.isNotEmpty() }
            val naam = instrument.doel?.trim()?.takeIf { it.isNotEmpty() }
            val kandidaten = request.doelen.indices.filter { naam == null || request.doelen[it].doelType == naam }
            when {
                code == null -> null.also { warnings += "Instrument zonder producttype niet gepland" }
                request.doelen.isEmpty() -> null.also { warnings += "Instrument '$code' niet gepland: het plan heeft geen subdoel om het aan te koppelen" }
                naam != null && kandidaten.isEmpty() ->
                    null.also { warnings += "Instrument '$code' niet gepland: subdoel '$naam' komt niet voor in het plan" }
                naam == null && request.doelen.size > 1 -> kandidaten.first().also {
                    warnings += "Instrument '$code' noemt geen subdoel; gepland onder het eerste subdoel '${request.doelen[it].doelType}'"
                }
                kandidaten.size > 1 -> kandidaten.first().also {
                    warnings += "Instrument '$code': het plan heeft ${kandidaten.size} subdoelen '$naam'; gepland onder het eerste"
                }
                else -> kandidaten.first()
            }?.takeIf { doelIndex ->
                requested.add(doelIndex to code!!).also { unique ->
                    if (!unique) {
                        warnings += "Instrument '$code' staat meer dan eens onder subdoel '${request.doelen[doelIndex].doelType}'; " +
                            "één keer gepland"
                    }
                }
            }
        }

        val instrumentStartdata = request.instrumenten.map { instrument ->
            datum(instrument.startdatum, "startdatum bij instrument '${instrument.product?.trim().orEmpty()}'", fouten)
        }

        val soort = if (request.subjectType == "PERSON") SubjectSoort.PERSON else SubjectSoort.OBJECT
        val sleutel = request.subjectId.trim()
        if (soort == SubjectSoort.PERSON) {
            heeftAlActiefPlan(sleutel, planCaseDefinitionKey, request.documentId)?.let { fouten += it }
        }
        if (titel.isNotEmpty() && titelBezet(titel, request.documentId)) fouten += TITEL_BESTAAT

        if (fouten.isNotEmpty()) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Het plan kan niet worden aangemaakt: ${fouten.joinToString("; ")}")
        }
        return Intake(
            request = request,
            planCaseDefinitionKey = planCaseDefinitionKey,
            positietype = positietype,
            hoofddoelType = hoofddoelType,
            subdoelTypen = subdoelTypen,
            subdoelNamen = subdoelNamen(subdoelTypen.map { it.naam.orEmpty() }),
            doelStatussen = doelStatussen,
            doelStartdata = doelStartdata,
            doelEinddata = doelEinddata,
            startdatum = startdatum,
            streefEinddatum = streefEinddatum,
            contactmomentDatums = contactmomentDatums,
            subjectSoort = soort,
            subjectSleutel = sleutel,
            instrumentDoelen = instrumentDoelen,
            instrumentStartdata = instrumentStartdata,
            warnings = warnings
        )
    }

    /**
     * W&P rule: an inwoner has at most one active plan per plan case type.
     * Overlay rows give the candidates (the subject index), the register
     * status decides; the plan this intake is building does not count.
     */
    private fun heeftAlActiefPlan(bsn: String, planCaseDefinitionKey: String, intakeDocumentId: String): String? {
        val actief = planDetailsRepository.findBySubjectSleutelAndCaseDefinitionKey(bsn, planCaseDefinitionKey)
            .filter { it.intakeDossierId != intakeDocumentId }
            .any { openPlanGateway.findPlan(it.planUuid)?.let { plan -> !plan.isBeeindigd } == true }
        return if (actief) {
            "deze inwoner heeft al een actief plan van het type '$planCaseDefinitionKey'; rond dat plan eerst af of breek het af"
        } else {
            null
        }
    }

    /**
     * Plan names are unique in Open Plan. A plan with this naam is no
     * obstacle when it is this intake's own (from its reservation) or an
     * orphan ([wees]: an earlier attempt whose answer got lost, which the
     * build adopts).
     */
    private fun titelBezet(titel: String, intakeDocumentId: String): Boolean {
        val plan = openPlanGateway.findPlanByNaam(titel) ?: return false
        val eigen = planIntakeRepository.findById(intakeDocumentId).orElse(null)?.planUuid
        return plan.uuid != eigen && !wees(plan.uuid, intakeDocumentId)
    }

    /**
     * A plan no one owns: no overlay row knows it and no other intake holds
     * it in its reservation (that intake may still be building it).
     */
    private fun wees(planUuid: UUID, intakeDocumentId: String): Boolean =
        !planDetailsRepository.existsById(planUuid) &&
            !planIntakeRepository.existsByPlanUuidAndIntakeDossierIdNot(planUuid, intakeDocumentId)

    /** A date from the intake: `yyyy-MM-dd`, or a form.io date value (with time and offset) read by its date part. */
    private fun datum(waarde: String?, veld: String, fouten: MutableList<String>): LocalDate? {
        val tekst = waarde?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return try {
            LocalDate.parse(tekst.take(10))
        } catch (e: DateTimeParseException) {
            fouten += "$veld '$tekst' is geen geldige datum (jjjj-mm-dd)"
            null
        }
    }

    private fun doelStatus(status: String?): IntakeStatus? {
        val value = status?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return IntakeStatus.GEPLAND
        return IntakeStatus.entries.firstOrNull { it.name.lowercase() == value }
    }

    // ---------------------------------------------------------------- steps

    /** The steps, each resuming what an earlier attempt left; the claim's lease is renewed before every step. */
    private fun bouw(intake: Intake, claim: Claim): PlanIntakeResponse {
        val request = intake.request
        val hervat = claim.hervat
        val warnings = intake.warnings.toMutableList()
        val casemanager = request.betrokkenen.firstOrNull { it.casemanager }

        val planUuid = ensurePlan(intake, casemanager?.medewerkerUuid, claim)
        renewClaim(claim)
        val details = ensurePlanDetails(intake, planUuid)
        renewClaim(claim)
        val positie = intake.positietype?.let { ensurePositie(it, details) }
        val hoofddoel = intake.hoofddoelType?.let { type -> positie?.let { ensureHoofddoel(intake, type, planUuid, it) } }
        renewClaim(claim)
        val subdoelUuids = hoofddoel?.let { ensureSubdoelen(intake, planUuid, it) }.orEmpty()
        renewClaim(claim)
        ensureContactmomenten(intake, planUuid)
        renewClaim(claim)
        ensureBetrokkenen(intake, planUuid, casemanager)
        renewClaim(claim)
        val planDossierId = dossierLinkService.ensurePlanDossier(planUuid, request.subjectNaam).first
        val ingepland = ensureIngepland(intake, planUuid, subdoelUuids, warnings) { renewClaim(claim) }

        log.info(
            "Plan {} ({}) {} from intake {} (plan dossier {}): {} subdoelen, {} instrumenten ingepland, {} contactmomenten",
            planUuid, intake.planCaseDefinitionKey, if (hervat) "completed" else "created", request.documentId,
            planDossierId, subdoelUuids.size, ingepland, request.contactmomenten.size
        )
        return PlanIntakeResponse(
            planUuid = planUuid.toString(),
            documentId = request.documentId,
            planDossierId = planDossierId,
            doelen = subdoelUuids.size,
            instrumentenIngepland = ingepland,
            contactmomenten = request.contactmomenten.size,
            betrokkenen = request.betrokkenen.size,
            warnings = warnings,
            hervat = hervat
        )
    }

    /**
     * The plan of the reservation when it still exists; otherwise an orphan
     * plan with this naam ([wees]: one whose creation answer got lost),
     * otherwise a new one in `concept`. The uuid is recorded in the
     * reservation right away, under [claim].
     */
    private fun ensurePlan(intake: Intake, casemanager: UUID?, claim: Claim): UUID {
        val request = intake.request
        val reservering = planIntakeRepository.findById(request.documentId).orElseThrow()
        reservering.planUuid?.let { bekend ->
            if (openPlanGateway.findPlan(bekend) != null) return bekend
            planOverlayService.deletePlanDetails(bekend)
        }
        val naam = request.titel.trim()
        val wees = openPlanGateway.findPlanByNaam(naam)?.takeIf { wees(it.uuid, request.documentId) }
        val planUuid = wees?.uuid?.also { log.info("Intake {} adopts plan {} from an earlier attempt", request.documentId, it) }
            ?: openPlanGateway.createPlan(
                NewPlan(
                    naam = naam,
                    omschrijving = request.notitie ?: "",
                    status = PlanStatus.CONCEPT,
                    startdatum = intake.startdatum,
                    beoogdeEinddatum = intake.streefEinddatum,
                    eigenaar = PdcaUrn.medewerker(casemanager).takeIf { it.isNotEmpty() }
                )
            ).uuid
        if (planIntakeRepository.recordPlan(request.documentId, claim.token, planUuid, LocalDateTime.now()) != 1) throw claimLost(claim)
        return planUuid
    }

    /** The plan's overlay row, created together with the plan's subject in Open Plan. */
    private fun ensurePlanDetails(intake: Intake, planUuid: UUID): PlanDetails {
        planDetailsRepository.findById(planUuid).orElse(null)?.let { return it }
        val request = intake.request
        val subject = openPlanGateway.createSubject(
            when (intake.subjectSoort) {
                SubjectSoort.PERSON -> NewSubject(
                    planUuid = planUuid,
                    subjecttype = SubjectType.PERSOON,
                    bsn = intake.subjectSleutel,
                    klant = PdcaUrn.klant(intake.subjectSleutel).toString()
                )
                SubjectSoort.OBJECT -> NewSubject(
                    planUuid = planUuid,
                    subjecttype = SubjectType.FYSIEK_OBJECT,
                    ruimtelijkObject = PdcaUrn.registerObject(intake.subjectSleutel).toString()
                )
            }
        )
        return planDetailsRepository.save(
            PlanDetails(
                planUuid = planUuid,
                subjectUuid = subject.uuid,
                subjectType = intake.subjectSoort,
                subjectSleutel = intake.subjectSleutel,
                caseDefinitionKey = intake.planCaseDefinitionKey,
                intakeDossierId = request.documentId,
                subdoelgroep = request.subdoelgroep?.takeIf { it.isNotBlank() }
            )
        )
    }

    /** The subject's positie (the beginpositie): the one an earlier attempt created, otherwise a new one. */
    private fun ensurePositie(type: Positietype, details: PlanDetails): Positie =
        openPlanGateway.findPositieOfSubject(details.subjectUuid)
            ?: openPlanGateway.createPositie(
                NewPositie(subjectUuid = details.subjectUuid, positietypeUuid = type.uuid, naam = type.naam.orEmpty())
            )

    /**
     * The hoofddoel under the positie (plan -> positie -> 1 hoofddoel ->
     * subdoelen): the doel an earlier attempt created, otherwise a new one,
     * named after its doeltype, with the plan's toelichting as omschrijving.
     * It runs from the start.
     */
    private fun ensureHoofddoel(intake: Intake, type: Doeltype, planUuid: UUID, positie: Positie): Doel {
        val doel = openPlanGateway.listDoelenOfPositie(positie.uuid).firstOrNull()
            ?: openPlanGateway.createDoel(
                NewDoel(
                    positieUuid = positie.uuid,
                    doeltypeUuid = type.uuid,
                    naam = type.naam ?: intake.request.hoofddoel.orEmpty(),
                    omschrijving = intake.request.notitie ?: "",
                    status = DoelStatus.GESTART,
                    startdatum = intake.startdatum
                )
            )
        if (!doelDetailsRepository.existsById(doel.uuid)) {
            doelDetailsRepository.save(DoelDetails(doelUuid = doel.uuid, planUuid = planUuid, sortering = HOOFDDOEL_SORTERING))
        }
        return doel
    }

    /**
     * The subdoelen in request order under the hoofddoel. A gepland subdoel
     * gets its beoogde startdatum (its own or else the plan's), a gestart one
     * its startdatum, an afgerond one is behaald (or, with resultaat
     * gefaald, afgebroken as niet behaald) with today as einddatum (left out
     * when that is its startdatum: Open Plan wants an end after the start). Subdoelen an earlier attempt created are taken per
     * subdoeltype in creation order, so two subdoelen of one type stay two.
     */
    private fun ensureSubdoelen(intake: Intake, planUuid: UUID, hoofddoel: Doel): List<UUID> {
        val beschikbaar = openPlanGateway.listSubdoelen(hoofddoel.uuid).groupBy { it.subdoeltype?.uuid }
            .mapValues { (_, lijst) -> lijst.toMutableList() }.toMutableMap()
        val vandaag = LocalDate.now()
        return intake.request.doelen.mapIndexed { index, doel ->
            val type = intake.subdoelTypen[index]
            val status = intake.doelStatussen[index]
            val start = intake.doelStartdata[index] ?: intake.startdatum
            val nietBehaald = status == IntakeStatus.AFGEROND &&
                doel.resultaat?.trim()?.lowercase() == InstrumentLifecycleService.RESULTAAT_GEFAALD
            val uuid = beschikbaar[type.uuid]?.removeFirstOrNull()?.uuid
                ?: openPlanGateway.createSubdoel(
                    NewSubdoel(
                        doelUuid = hoofddoel.uuid,
                        subdoeltypeUuid = type.uuid,
                        naam = intake.subdoelNamen[index],
                        omschrijving = doel.beschrijving ?: "",
                        status = if (nietBehaald) DoelStatus.AFGEBROKEN else status.registerStatus,
                        beoogdeStartdatum = start.takeIf { status == IntakeStatus.GEPLAND },
                        beoogdeEinddatum = intake.doelEinddata[index],
                        startdatum = start.takeIf { status != IntakeStatus.GEPLAND },
                        einddatum = vandaag.takeIf { status == IntakeStatus.AFGEROND && it.isAfter(start) },
                        notitieExtern = doel.toelichting?.takeIf { it.isNotBlank() },
                        toelichtingReden = NIET_BEHAALD.takeIf { nietBehaald }
                    )
                ).uuid
            if (!doelDetailsRepository.existsById(uuid)) {
                doelDetailsRepository.save(DoelDetails(doelUuid = uuid, planUuid = planUuid, sortering = index))
            }
            uuid
        }
    }

    /**
     * Contactmomenten (klantcontacten in Open Klant) + their overlay rows
     * and their evaluaties in Open Plan (gepland, or behaald for one that
     * took place). Those an earlier attempt created are recognised by date
     * and whether they took place, and counted per that key.
     */
    private fun ensureContactmomenten(intake: Intake, planUuid: UUID) {
        val request = intake.request
        if (request.contactmomenten.isEmpty()) return
        val bestaand = klantcontactService.ofPlan(planUuid).groupBy { kc ->
            kc.plaatsgevondenOp?.atZoneSameInstant(ZoneId.systemDefault())?.toLocalDate() to !kc.gepland
        }.mapValues { (_, lijst) -> lijst.toMutableList() }
        request.contactmomenten.forEachIndexed { index, cm ->
            val datum = intake.contactmomentDatums[index]
            val afgerond = cm.status?.trim()?.lowercase() == "afgerond"
            val uuid = bestaand[datum to afgerond]?.removeFirstOrNull()?.uuid
                ?: klantcontactService.create(
                    NewContactmoment(
                        planUuid = planUuid,
                        plaatsgevondenOp = ContactmomentService.plaatsgevondenOp(datum),
                        afgerond = afgerond,
                        inhoud = cm.notitie
                    )
                )
            if (!contactmomentDetailsRepository.existsById(uuid)) {
                contactmomentDetailsRepository.save(
                    ContactmomentDetails(
                        contactmomentUuid = uuid,
                        planUuid = planUuid,
                        geplandeDatum = datum,
                        deelnemers = cm.deelnemers,
                        actiepunten = cm.actiepunten?.takeIf { it.isNotEmpty() }?.let { objectMapper.writeValueAsString(it) }
                    )
                )
            }
            if (afgerond) evaluatieService.vastleggen(planUuid, uuid, datum) else evaluatieService.planIn(planUuid, uuid, datum)
        }
    }

    /** Betrokkenen (references to medewerkers), all in one transaction; only the first flagged one is the casemanager. */
    private fun ensureBetrokkenen(intake: Intake, planUuid: UUID, casemanager: IntakeBetrokkene?) {
        val betrokkenen = intake.request.betrokkenen
        if (betrokkenen.isEmpty()) return
        transactionTemplate.executeWithoutResult {
            if (involvedPartyRepository.findByPlanUuid(planUuid).isEmpty()) {
                involvedPartyRepository.saveAll(
                    betrokkenen.map { b ->
                        InvolvedParty(planUuid = planUuid, medewerkerUuid = b.medewerkerUuid, isPrimary = b === casemanager)
                    }
                )
            }
        }
    }

    /**
     * Every intake instrument row as an ingepland instrument, now that plan
     * and plan dossier exist, from the row's startdatum or else its
     * subdoel's (or the plan's). A row already covered — ingepland by an
     * earlier attempt, or requested since — is not planned again, so a retry never plans
     * twice. A row under an afgerond subdoel and a product the registers
     * refuse become a warning; a temporary failure fails the call, and the
     * retry plans what is missing. [renewClaim] renews the claim before each
     * row. Returns the number of rows covered.
     */
    private fun ensureIngepland(
        intake: Intake,
        planUuid: UUID,
        subdoelUuids: List<UUID>,
        warnings: MutableList<String>,
        renewClaim: () -> Unit
    ): Int {
        var gedekt = 0
        intake.request.instrumenten.forEachIndexed { i, instrument ->
            val doelIndex = intake.instrumentDoelen[i] ?: return@forEachIndexed
            val code = instrument.product!!.trim()
            if (intake.doelStatussen[doelIndex] == IntakeStatus.AFGEROND) {
                warnings += "Instrument '$code' niet gepland: subdoel '${intake.request.doelen[doelIndex].doelType}' is afgerond"
                return@forEachIndexed
            }
            val doelUuid = subdoelUuids[doelIndex]
            val urn = PdcaUrn.producttype(code).toString()
            if (ingeplandInstrumentService.isIngepland(doelUuid, urn) ||
                instrumentAanvraagService.verzoekenVoor(doelUuid).any { it.productUrn == urn }
            ) {
                gedekt++
                return@forEachIndexed
            }
            renewClaim()
            val startdatum = intake.instrumentStartdata[i] ?: intake.doelStartdata[doelIndex] ?: intake.startdatum
            try {
                ingeplandInstrumentService.planIn(planUuid, doelUuid, code, startdatum)
                gedekt++
            } catch (e: ResponseStatusException) {
                if (e.statusCode.is5xxServerError) throw e
                warnings += "Instrument '$code' niet gepland: ${e.reason ?: e.statusCode}"
            }
        }
        return gedekt
    }

    /** Names for subdoelen of these types: the type's name, numbered " (2)", " (3)" when it repeats. */
    private fun subdoelNamen(typeNamen: List<String>): List<String> {
        val gebruikt = mutableListOf<String>()
        return typeNamen.map { naam -> subdoelNaam(naam, gebruikt).also { gebruikt += it } }
    }
}
