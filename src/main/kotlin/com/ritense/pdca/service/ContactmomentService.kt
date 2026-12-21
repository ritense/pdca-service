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
import com.ritense.pdca.repository.ContactmomentDetailsRepository
import com.ritense.pdca.web.rest.dto.ContactmomentRequest
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.UUID

/**
 * Creating and rescheduling a contactmoment of a plan from the plan tabs:
 * the klantcontact in Open Klant ([KlantcontactService]), its overlay row
 * and its evaluatie in Open Plan ([EvaluatieService]: `gepland` for a
 * planned contactmoment, `behaald` for one that took place). Open Klant is
 * written first and the overlay row afterwards, so no transaction spans a
 * register call. An evaluatie that Open Plan refuses, or that cannot be
 * made (no configuratie or evaluatietype for the case type), is logged and
 * left to the next step of that contactmoment (a reschedule or the evaluation session),
 * which creates it when it is missing.
 */
@Service
class ContactmomentService(
    private val klantcontactService: KlantcontactService,
    private val contactmomentDetailsRepository: ContactmomentDetailsRepository,
    private val evaluatieService: EvaluatieService
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** A new contactmoment (took place or planned) of a plan. */
    fun create(request: ContactmomentRequest): ContactmomentDetails {
        val klantcontactUuid = klantcontactService.create(
            NewContactmoment(
                planUuid = request.planUuid,
                plaatsgevondenOp = plaatsgevondenOp(request.datum),
                afgerond = request.afgerond,
                inhoud = request.verslag
            )
        )
        val details = contactmomentDetailsRepository.save(
            ContactmomentDetails(
                contactmomentUuid = klantcontactUuid,
                planUuid = request.planUuid,
                geplandeDatum = request.datum,
                deelnemers = request.deelnemers?.takeIf { it.isNotBlank() },
                actiepunten = request.actiepunten
            )
        )
        evaluatie(klantcontactUuid) {
            if (request.afgerond) {
                evaluatieService.vastleggen(request.planUuid, klantcontactUuid, request.datum)
            } else {
                evaluatieService.planIn(request.planUuid, klantcontactUuid, request.datum)
            }
        }
        return details
    }

    /**
     * Reschedules a planned contactmoment: moves the klantcontact's
     * plaatsgevondenOp in Open Klant and the overlay's geplandeDatum. A
     * contactmoment that already took place cannot be moved (409).
     */
    fun reschedule(contactmomentUuid: UUID, datum: LocalDate): ContactmomentDetails {
        val klantcontact = klantcontactService.get(contactmomentUuid)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Contactmoment niet gevonden")
        if (!klantcontact.gepland) {
            throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "Dit contactmoment heeft al plaatsgevonden en kan niet meer worden verplaatst"
            )
        }
        val details = contactmomentDetailsRepository.findById(contactmomentUuid).orElse(null)?.apply {
            geplandeDatum = datum
            updatedAt = LocalDateTime.now()
        } ?: ContactmomentDetails(
            contactmomentUuid = contactmomentUuid,
            planUuid = klantcontact.planUuid
                ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Dit contactmoment hoort niet bij een plan"),
            geplandeDatum = datum
        )
        klantcontactService.reschedule(contactmomentUuid, plaatsgevondenOp(datum))
        val opgeslagen = contactmomentDetailsRepository.save(details)
        evaluatie(contactmomentUuid) { evaluatieService.verzet(opgeslagen.planUuid, contactmomentUuid, datum) }
        return opgeslagen
    }

    private fun evaluatie(contactmomentUuid: UUID, stap: () -> Unit) {
        try {
            stap()
        } catch (e: ResponseStatusException) {
            log.warn("Evaluatie of contactmoment {} not written to Open Plan: {}", contactmomentUuid, e.reason)
        }
    }

    companion object {
        /**
         * The one rule for the moment of a contactmoment on a date (planned
         * or taken place, from every route): noon, local time.
         */
        fun plaatsgevondenOp(datum: LocalDate): OffsetDateTime =
            datum.atTime(12, 0).atZone(ZoneId.systemDefault()).toOffsetDateTime()
    }
}
