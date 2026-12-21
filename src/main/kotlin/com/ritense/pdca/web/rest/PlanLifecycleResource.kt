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

package com.ritense.pdca.web.rest

import com.ritense.pdca.registers.openplan.Plan
import com.ritense.pdca.registers.openplan.PlanStatus
import com.ritense.pdca.registers.openplan.Subdoel
import com.ritense.pdca.service.DoelLifecycleService
import com.ritense.pdca.service.InstrumentLifecycleService
import com.ritense.pdca.service.PlanLifecycleService
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate
import java.util.UUID

/**
 * The lifecycle use cases of the plan tabs, one endpoint per user intent
 * (ARCHITECTURE §6.3): adding, editing, starting, completing, aborting and
 * removing a subdoel; starting an instrument; changing the plan's positie
 * and beoogde einddatum; and moving the plan through its statuses. The
 * rules live in the services; every endpoint is safe to repeat after a
 * failure.
 */
@RestController
@RequestMapping("/api/v1/pdca", produces = [MediaType.APPLICATION_JSON_VALUE])
class PlanLifecycleResource(
    private val instrumentLifecycleService: InstrumentLifecycleService,
    private val doelLifecycleService: DoelLifecycleService,
    private val planLifecycleService: PlanLifecycleService
) {

    data class RedenRequest(@field:NotBlank(message = "Geef een reden op") val reden: String = "")
    data class OptioneleRedenRequest(val reden: String? = null)
    data class NieuwSubdoelRequest(
        @field:NotNull(message = "Kies een plan") val planUuid: UUID? = null,
        @field:NotNull(message = "Kies een subdoel") val subdoeltypeUuid: UUID? = null,
        val omschrijving: String? = null,
        val beoogdeStartdatum: LocalDate? = null,
        val beoogdeEinddatum: LocalDate? = null
    )
    data class SubdoelWijzigingRequest(
        val omschrijving: String? = null,
        val beoogdeStartdatum: LocalDate? = null,
        val beoogdeEinddatum: LocalDate? = null
    )
    data class SubdoelAfrondenRequest(val behaald: Boolean = true, val toelichting: String? = null)
    data class PlanWijzigingRequest(@field:NotNull(message = "Kies een beoogde einddatum") val beoogdeEinddatum: LocalDate? = null)
    data class PositieRequest(@field:NotNull(message = "Kies een positie") val positietypeUuid: UUID? = null)

    // ---------------------------------------------------------- instrumenten

    /** A gereed instrument starts (Open Product: actief); a gepland subdoel of it starts along with it. */
    @PostMapping("/instrumenten/{uuid}/starten")
    fun startInstrument(@PathVariable(name = "uuid") uuid: UUID): InstrumentLifecycleService.Resultaat =
        instrumentLifecycleService.starten(uuid)

    // -------------------------------------------------------------- subdoelen

    /** Adds a gepland subdoel under the plan's hoofddoel. */
    @PostMapping("/doelen")
    @ResponseStatus(HttpStatus.CREATED)
    fun addSubdoel(@Valid @RequestBody request: NieuwSubdoelRequest): Subdoel =
        doelLifecycleService.toevoegen(
            DoelLifecycleService.NieuwSubdoel(
                planUuid = request.planUuid!!,
                subdoeltypeUuid = request.subdoeltypeUuid!!,
                omschrijving = request.omschrijving,
                beoogdeStartdatum = request.beoogdeStartdatum,
                beoogdeEinddatum = request.beoogdeEinddatum
            )
        )

    /** Changes a subdoel's omschrijving and beoogde dates. */
    @PatchMapping("/doelen/{uuid}")
    fun editSubdoel(
        @PathVariable(name = "uuid") uuid: UUID,
        @RequestBody request: SubdoelWijzigingRequest
    ): Subdoel = doelLifecycleService.wijzigen(
        uuid,
        DoelLifecycleService.SubdoelWijziging(request.omschrijving, request.beoogdeStartdatum, request.beoogdeEinddatum)
    )

    @PostMapping("/doelen/{uuid}/starten")
    fun startSubdoel(@PathVariable(name = "uuid") uuid: UUID): Subdoel = doelLifecycleService.starten(uuid)

    /** Completes a subdoel as behaald, or as niet behaald with a required toelichting. */
    @PostMapping("/doelen/{uuid}/afronden")
    fun completeSubdoel(
        @PathVariable(name = "uuid") uuid: UUID,
        @RequestBody(required = false) request: SubdoelAfrondenRequest?
    ): Subdoel = doelLifecycleService.afronden(uuid, request?.behaald ?: true, request?.toelichting)

    /** Removes a subdoel with its overlay rows and acties; 409 while an instrument, a verzoek or an actie task of it is open. */
    @DeleteMapping("/doelen/{uuid}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deleteSubdoel(@PathVariable(name = "uuid") uuid: UUID) = doelLifecycleService.verwijderen(uuid)

    /** Aborts a subdoel with a reason; 409 while an instrument, a verzoek or an actie task of it still runs. */
    @PostMapping("/doelen/{uuid}/afbreken")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun abortSubdoel(
        @PathVariable(name = "uuid") uuid: UUID,
        @Valid @RequestBody request: RedenRequest
    ) = doelLifecycleService.afbreken(uuid, request.reden)

    // --------------------------------------------------------------- plannen

    /** Sets the plan's beoogde einddatum. */
    @PatchMapping("/plannen/{uuid}")
    fun editPlan(
        @PathVariable(name = "uuid") uuid: UUID,
        @Valid @RequestBody request: PlanWijzigingRequest
    ): Plan = planLifecycleService.wijzigBeoogdeEinddatum(uuid, request.beoogdeEinddatum!!)

    /** Moves the plan's positie to another positietype of its configuratie. */
    @PutMapping("/plannen/{uuid}/positie")
    fun switchPositie(
        @PathVariable(name = "uuid") uuid: UUID,
        @Valid @RequestBody request: PositieRequest
    ): PlanLifecycleService.PositieWissel = planLifecycleService.wijzigPositie(uuid, request.positietypeUuid!!)

    @PostMapping("/plannen/{uuid}/vaststellen")
    fun establishPlan(@PathVariable(name = "uuid") uuid: UUID): Plan = planLifecycleService.vaststellen(uuid)

    @PostMapping("/plannen/{uuid}/pauzeren")
    fun pausePlan(@PathVariable(name = "uuid") uuid: UUID): Plan = planLifecycleService.pauzeren(uuid)

    @PostMapping("/plannen/{uuid}/hervatten")
    fun resumePlan(@PathVariable(name = "uuid") uuid: UUID): Plan = planLifecycleService.hervatten(uuid)

    /** What is still open in the plan, to warn before closing it. */
    @GetMapping("/plannen/{uuid}/afsluitcheck")
    fun closeCheck(@PathVariable(name = "uuid") uuid: UUID): PlanLifecycleService.AfsluitCheck =
        planLifecycleService.afsluitCheck(uuid)

    @PostMapping("/plannen/{uuid}/afronden")
    fun completePlan(
        @PathVariable(name = "uuid") uuid: UUID,
        @RequestBody(required = false) request: OptioneleRedenRequest?
    ): Plan = planLifecycleService.afsluiten(uuid, PlanStatus.AFGEROND, request?.reden)

    @PostMapping("/plannen/{uuid}/afbreken")
    fun abortPlan(
        @PathVariable(name = "uuid") uuid: UUID,
        @Valid @RequestBody request: RedenRequest
    ): Plan = planLifecycleService.afsluiten(uuid, PlanStatus.AFGEBROKEN, request.reden)

    /** Reopens a closed plan; 409 when the inwoner has another active plan of this type. */
    @PostMapping("/plannen/{uuid}/heractiveren")
    fun reopenPlan(@PathVariable(name = "uuid") uuid: UUID): Plan = planLifecycleService.heractiveren(uuid)
}
