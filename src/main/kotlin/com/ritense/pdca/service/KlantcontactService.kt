/*
 * Copyright 2015-2024 Ritense BV, the Netherlands.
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
import com.ritense.pdca.registers.openklant.MaakKlantcontact
import com.ritense.pdca.registers.openklant.NewBetrokkene
import com.ritense.pdca.registers.openklant.NewKlantcontact
import com.ritense.pdca.registers.openklant.NewOnderwerpobject
import com.ritense.pdca.registers.openklant.NewPersoonPartij
import com.ritense.pdca.registers.openklant.OnderwerpobjectIdentificator
import com.ritense.pdca.registers.openklant.OpenKlantGateway
import com.ritense.pdca.registers.openklant.KlantcontactUpdate
import com.ritense.pdca.registers.openklant.UuidRef
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.Plan
import com.ritense.pdca.repository.PlanDetailsRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID
import com.ritense.pdca.registers.openklant.Klantcontact as OpenKlantKlantcontact

/** A contactmoment to record for a plan. */
data class NewContactmoment(
    val planUuid: UUID,
    val plaatsgevondenOp: OffsetDateTime,
    /** True for a contactmoment that took place, false for a planned one. */
    val afgerond: Boolean,
    /**
     * The klantcontact's inhoud: the agenda or notitie of a planned
     * contactmoment, or the klantbeeld entry of a gespreksverslag
     * ([KlantcontactService.klantbeeldInhoud]); at most
     * [KlantcontactService.INHOUD_MAX_LENGTH] characters.
     */
    val inhoud: String?
)

/** A klantcontact as far as PDCA needs it. */
data class Klantcontact(
    val uuid: UUID,
    /** The plan its onderwerpobject points at; null when it is not about a plan. */
    val planUuid: UUID?,
    val onderwerp: String?,
    val indicatieContactGelukt: Boolean?,
    val plaatsgevondenOp: OffsetDateTime?
) {
    /** A planned contactmoment has not taken place yet: Open Klant does not know whether it succeeded. */
    val gepland: Boolean get() = indicatieContactGelukt == null
}

/**
 * Contactmomenten are klantcontacten in Open Klant (Klantinteracties API).
 * A contactmoment of a plan is created in one call (`maak-klantcontact`):
 *
 *  - the klantcontact itself: kanaal "gesprek", onderwerp "Evaluatie: <plan
 *    naam>", its inhoud (the klantbeeld entry: an agenda or notitie, or
 *    the gespreksverslag as far as it fits, see [klantbeeldInhoud]),
 *    confidential, in Dutch;
 *    `indicatieContactGelukt` true when it took place, null while planned;
 *  - an onderwerpobject pointing at the plan in Open Plan (codeRegister
 *    `open-plan`, codeObjecttype `plan`, codeSoortObjectId `uuid`), which is
 *    also how a plan's contactmomenten are listed;
 *  - for a plan about a person, the inwoner as betrokkene (rol klant): the
 *    partij with that BSN, created with only the identificator when Open
 *    Klant does not know it yet — the name stays in the BRP.
 *
 * A planned contactmoment is rescheduled by moving its `plaatsgevondenOp`
 * ([reschedule]) and recorded as having taken place by patching that same
 * klantcontact ([completePlanned]). Contactmomenten are never deleted.
 *
 * The PDCA overlay ([com.ritense.pdca.domain.ContactmomentDetails]) is keyed
 * by the klantcontact uuid.
 */
@Service
class KlantcontactService(
    private val openKlantGateway: OpenKlantGateway,
    private val openPlanGateway: OpenPlanGateway,
    private val planDetailsRepository: PlanDetailsRepository
) {

    companion object {
        const val KANAAL = "gesprek"
        /** Open Klant's limit on a klantcontact's inhoud. */
        const val INHOUD_MAX_LENGTH = 1000
        /** Ends a shortened klantbeeld entry; the full gespreksverslag is with the evaluation of the plan. */
        const val INGEKORT_VERWIJZING = " […] Het volledige gespreksverslag staat bij de evaluatie van het plan."
        const val PLAN_CODE_REGISTER = "open-plan"
        const val PLAN_CODE_OBJECTTYPE = "plan"
        private const val ONDERWERP_MAX_LENGTH = 200
    }

    /** Creates the klantcontact for a contactmoment of a plan; returns its uuid. */
    fun create(contact: NewContactmoment): UUID {
        val inhoud = checkedInhoud(contact.inhoud)
        val plan = openPlanGateway.getPlan(contact.planUuid)
        val bsn = planDetailsRepository.findById(contact.planUuid).orElse(null)
            ?.takeIf { it.subjectType == SubjectSoort.PERSON }?.subjectSleutel

        return openKlantGateway.maakKlantcontact(
            MaakKlantcontact(
                klantcontact = NewKlantcontact(
                    kanaal = KANAAL,
                    onderwerp = onderwerp(plan),
                    inhoud = inhoud,
                    indicatieContactGelukt = if (contact.afgerond) true else null,
                    taal = "nld",
                    vertrouwelijk = true,
                    plaatsgevondenOp = format(contact.plaatsgevondenOp)
                ),
                onderwerpobject = NewOnderwerpobject(planIdentificator(contact.planUuid)),
                betrokkene = bsn?.let { NewBetrokkene(wasPartij = UuidRef(partijUuid(it)), rol = "klant") }
            )
        ).uuid
    }

    /** The klantcontact with this uuid, including the plan it is about; null when Open Klant does not know it. */
    fun get(klantcontactUuid: UUID): Klantcontact? {
        val klantcontact = openKlantGateway.findKlantcontact(klantcontactUuid) ?: return null
        val planUuid = klantcontact.expand?.gingOverOnderwerpobjecten.orEmpty()
            .firstNotNullOfOrNull { it.onderwerpobjectidentificator?.let(::planUuidOf) }
        return toKlantcontact(klantcontact, planUuid)
    }

    /** All contactmomenten of the plan, earliest first. */
    fun ofPlan(planUuid: UUID): List<Klantcontact> =
        openKlantGateway.listKlantcontactenOver(planIdentificator(planUuid))
            .map { toKlantcontact(it, planUuid) }
            .sortedBy { it.plaatsgevondenOp }

    /** The plan's planned contactmomenten (not taken place yet), earliest first. */
    fun planned(planUuid: UUID): List<Klantcontact> = ofPlan(planUuid).filter { it.gepland }

    /** Moves a planned klantcontact to another moment. */
    fun reschedule(klantcontactUuid: UUID, plaatsgevondenOp: OffsetDateTime) {
        openKlantGateway.updateKlantcontact(klantcontactUuid, KlantcontactUpdate(plaatsgevondenOp = format(plaatsgevondenOp)))
    }

    /**
     * Records a planned klantcontact of a plan as having taken place at
     * [plaatsgevondenOp], with [inhoud] (the klantbeeld entry of the
     * gespreksverslag) and the onderwerp of the plan's current naam.
     */
    fun completePlanned(
        klantcontactUuid: UUID,
        planUuid: UUID,
        plaatsgevondenOp: OffsetDateTime,
        inhoud: String?
    ) {
        val tekst = checkedInhoud(inhoud)
        openKlantGateway.updateKlantcontact(
            klantcontactUuid,
            KlantcontactUpdate(
                onderwerp = onderwerp(openPlanGateway.getPlan(planUuid)),
                inhoud = tekst,
                indicatieContactGelukt = true,
                plaatsgevondenOp = format(plaatsgevondenOp)
            )
        )
    }

    /** Checks a text against Open Klant's limit on a klantcontact's inhoud; returns it trimmed. */
    fun checkedInhoud(tekst: String?): String {
        val inhoud = tekst?.trim().orEmpty()
        if (inhoud.length > INHOUD_MAX_LENGTH) {
            throw ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "De tekst is te lang: maximaal $INHOUD_MAX_LENGTH tekens (${inhoud.length} ingevuld)"
            )
        }
        return inhoud
    }

    /**
     * The klantbeeld entry of a gespreksverslag: the text itself when a
     * klantcontact's inhoud holds it, else its beginning, cut at a word
     * boundary, followed by [INGEKORT_VERWIJZING]. The full gespreksverslag
     * stays with the evaluation in the overlay.
     */
    fun klantbeeldInhoud(tekst: String): String {
        val geheel = tekst.trim()
        if (geheel.length <= INHOUD_MAX_LENGTH) return geheel
        val ruimte = INHOUD_MAX_LENGTH - INGEKORT_VERWIJZING.length
        val kop = geheel.take(ruimte)
        val grens = kop.indexOfLast { it.isWhitespace() }.takeIf { it >= ruimte / 2 } ?: ruimte
        return kop.substring(0, grens).trimEnd() + INGEKORT_VERWIJZING
    }

    private fun planIdentificator(planUuid: UUID) = OnderwerpobjectIdentificator(
        objectId = planUuid.toString(),
        codeObjecttype = PLAN_CODE_OBJECTTYPE,
        codeRegister = PLAN_CODE_REGISTER,
        codeSoortObjectId = "uuid"
    )

    private fun onderwerp(plan: Plan): String = "Evaluatie: ${plan.naam ?: "Plan"}".take(ONDERWERP_MAX_LENGTH)

    private fun format(moment: OffsetDateTime): String =
        moment.withOffsetSameInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
            .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    private fun planUuidOf(identificator: OnderwerpobjectIdentificator): UUID? {
        if (identificator.codeRegister != PLAN_CODE_REGISTER || identificator.codeObjecttype != PLAN_CODE_OBJECTTYPE) {
            return null
        }
        return identificator.objectId?.let { runCatching { UUID.fromString(it) }.getOrNull() }
    }

    private fun toKlantcontact(klantcontact: OpenKlantKlantcontact, planUuid: UUID?) = Klantcontact(
        uuid = klantcontact.uuid,
        planUuid = planUuid,
        onderwerp = klantcontact.onderwerp,
        indicatieContactGelukt = klantcontact.indicatieContactGelukt,
        plaatsgevondenOp = klantcontact.plaatsgevondenOp?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() }
    )

    /** The partij with this BSN; created with only its identificator when Open Klant does not know it yet. */
    private fun partijUuid(bsn: String): UUID =
        openKlantGateway.findPartijByBsn(bsn)?.uuid ?: openKlantGateway.createPartij(NewPersoonPartij.withBsn(bsn)).uuid
}
