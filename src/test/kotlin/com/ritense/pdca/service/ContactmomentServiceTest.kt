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
import com.ritense.pdca.registers.Register
import com.ritense.pdca.registers.RegisterException
import com.ritense.pdca.registers.RegisterFailure
import com.ritense.pdca.repository.ContactmomentDetailsRepository
import com.ritense.pdca.web.rest.dto.ContactmomentRequest
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** Creating and rescheduling a contactmoment: Open Klant, the overlay row and its evaluatie in Open Plan. */
class ContactmomentServiceTest {

    private val klantcontacten = mock(KlantcontactService::class.java)
    private val contactmomenten = InMemoryRepository(ContactmomentDetails::class, "contactmomentUuid")
    private val evaluaties = mock(EvaluatieService::class.java)
    private val service = ContactmomentService(klantcontacten, contactmomenten.proxy(ContactmomentDetailsRepository::class), evaluaties)

    private val planUuid = UUID.randomUUID()
    private val klantcontact = UUID.randomUUID()
    private val datum = LocalDate.now().plusDays(14)
    private val geweigerd = RegisterException(Register.OPENPLAN, RegisterFailure.REJECTED, HttpStatus.BAD_REQUEST, "Open Plan weigerde de evaluatie")

    init {
        `when`(klantcontacten.create(anyValue())).thenReturn(klantcontact)
    }

    /** A klantcontact of the plan in Open Klant: planned, or taken place. */
    private fun inOpenKlant(gepland: Boolean) {
        `when`(klantcontacten.get(klantcontact)).thenReturn(
            Klantcontact(klantcontact, planUuid, "Evaluatie: Plan", if (gepland) null else true, OffsetDateTime.now())
        )
    }

    @Test
    fun `a planned contactmoment gets its overlay row and an evaluatie gepland`() {
        val details = service.create(ContactmomentRequest(planUuid, datum, afgerond = false, deelnemers = " ", actiepunten = "Cv bijwerken"))

        assertEquals(klantcontact, details.contactmomentUuid)
        assertEquals(datum, contactmomenten.rows[klantcontact]?.geplandeDatum)
        assertNull(details.deelnemers)
        assertEquals("Cv bijwerken", details.actiepunten)
        verify(evaluaties).planIn(planUuid, klantcontact, datum)
        verify(evaluaties, never()).vastleggen(anyValue(), anyValue(), anyValue(), anyValue(), anyValue())
    }

    @Test
    fun `a contactmoment that took place records its evaluatie as behaald`() {
        service.create(ContactmomentRequest(planUuid, datum, afgerond = true, verslag = "Goed gesprek", deelnemers = "Erika"))

        verify(evaluaties).vastleggen(planUuid, klantcontact, datum, EvaluatieService.Onderwerpen(), null)
        verify(evaluaties, never()).planIn(anyValue(), anyValue(), anyValue())
        assertEquals("Erika", contactmomenten.rows[klantcontact]?.deelnemers)
    }

    @Test
    fun `an evaluatie Open Plan refuses leaves the contactmoment in place`() {
        doThrow(geweigerd).`when`(evaluaties).planIn(anyValue(), anyValue(), anyValue())

        val details = service.create(ContactmomentRequest(planUuid, datum, afgerond = false))

        assertEquals(klantcontact, details.contactmomentUuid)
        assertEquals(setOf<Any>(klantcontact), contactmomenten.rows.keys)
    }

    @Test
    fun `a rescheduled contactmoment moves in Open Klant, in the overlay and in Open Plan`() {
        inOpenKlant(gepland = true)
        contactmomenten.rows[klantcontact] = ContactmomentDetails(contactmomentUuid = klantcontact, planUuid = planUuid, geplandeDatum = datum)
        val later = datum.plusDays(7)

        val details = service.reschedule(klantcontact, later)

        assertEquals(later, details.geplandeDatum)
        assertEquals(later, contactmomenten.rows[klantcontact]?.geplandeDatum)
        verify(klantcontacten).reschedule(klantcontact, ContactmomentService.plaatsgevondenOp(later))
        verify(evaluaties).verzet(planUuid, klantcontact, later)
    }

    @Test
    fun `a planned contactmoment without overlay row gets one when it is rescheduled`() {
        inOpenKlant(gepland = true)

        service.reschedule(klantcontact, datum)

        assertEquals(planUuid, contactmomenten.rows[klantcontact]?.planUuid)
        verify(evaluaties).verzet(planUuid, klantcontact, datum)
    }

    @Test
    fun `a reschedule Open Plan refuses still moves the contactmoment`() {
        inOpenKlant(gepland = true)
        doThrow(geweigerd).`when`(evaluaties).verzet(anyValue(), anyValue(), anyValue())

        assertEquals(datum, service.reschedule(klantcontact, datum).geplandeDatum)
        verify(klantcontacten).reschedule(klantcontact, ContactmomentService.plaatsgevondenOp(datum))
    }

    @Test
    fun `a contactmoment that took place cannot be moved, an unknown one is not found`() {
        inOpenKlant(gepland = false)
        assertEquals(HttpStatus.CONFLICT, assertFailsWith<ResponseStatusException> { service.reschedule(klantcontact, datum) }.statusCode)

        assertEquals(HttpStatus.NOT_FOUND, assertFailsWith<ResponseStatusException> { service.reschedule(UUID.randomUUID(), datum) }.statusCode)
        verifyNoInteractions(evaluaties)
    }
}
