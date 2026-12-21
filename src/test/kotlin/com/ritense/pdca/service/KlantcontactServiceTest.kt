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

import com.ritense.pdca.domain.PlanDetails
import com.ritense.pdca.domain.SubjectSoort
import com.ritense.pdca.registers.openklant.MaakKlantcontact
import com.ritense.pdca.registers.openklant.OpenKlantGateway
import com.ritense.pdca.registers.openklant.Partij
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.Plan
import com.ritense.pdca.registers.openplan.PlanStatus
import com.ritense.pdca.repository.PlanDetailsRepository
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import com.ritense.pdca.registers.openklant.Klantcontact as OpenKlantKlantcontact

class KlantcontactServiceTest {

    private val openKlant = mock(OpenKlantGateway::class.java)
    private val openPlan = mock(OpenPlanGateway::class.java)
    private val planDetails = InMemoryRepository(PlanDetails::class, "planUuid")
    private val service = KlantcontactService(openKlant, openPlan, planDetails.proxy(PlanDetailsRepository::class))
    private val planUuid = UUID.randomUUID()

    /** Every klantcontact written to Open Klant. */
    private val geschreven = mutableListOf<MaakKlantcontact>()

    init {
        `when`(openPlan.getPlan(planUuid)).thenReturn(Plan(uuid = planUuid, naam = "Plan: Erika", status = PlanStatus.VASTGESTELD))
        `when`(openKlant.maakKlantcontact(anyValue())).thenAnswer {
            geschreven += it.arguments[0] as MaakKlantcontact
            OpenKlantKlantcontact(uuid = UUID.randomUUID())
        }
    }

    private fun subject(soort: SubjectSoort, sleutel: String) {
        planDetails.rows[planUuid] = PlanDetails(
            planUuid = planUuid, subjectUuid = UUID.randomUUID(), subjectType = soort, subjectSleutel = sleutel
        )
    }

    private fun maak() =
        service.create(NewContactmoment(planUuid, ContactmomentService.plaatsgevondenOp(LocalDate.now()), afgerond = false, inhoud = null))

    @Test
    fun `every contactmoment of a plan is written as an evaluation of that plan`() {
        maak()

        assertEquals(listOf("Evaluatie: Plan: Erika"), geschreven.map { it.klantcontact.onderwerp })
        val identificator = geschreven.single().onderwerpobject.onderwerpobjectidentificator
        assertEquals("$planUuid", identificator.objectId)
        assertEquals(KlantcontactService.PLAN_CODE_OBJECTTYPE, identificator.codeObjecttype)
        assertEquals(KlantcontactService.PLAN_CODE_REGISTER, identificator.codeRegister)
    }

    @Test
    fun `the inwoner of a plan is the klant of its contactmoment, by the bsn of the plan's subject`() {
        subject(SubjectSoort.PERSON, "999993653")
        val partij = UUID.randomUUID()
        `when`(openKlant.findPartijByBsn("999993653")).thenReturn(Partij(partij))

        maak()

        val betrokkene = geschreven.single().betrokkene
        assertEquals(partij, betrokkene?.wasPartij?.uuid)
        assertEquals("klant", betrokkene?.rol)
    }

    @Test
    fun `a contactmoment of an object plan, or of a plan without overlay row, has no klant`() {
        maak()
        subject(SubjectSoort.OBJECT, "object-1")
        maak()

        assertEquals(listOf(null, null), geschreven.map { it.betrokkene })
    }

    @Test
    fun `a gespreksverslag that fits is the klantbeeld entry as it is`() {
        assertEquals("Het gaat goed.", service.klantbeeldInhoud("  Het gaat goed. \n"))
    }

    @Test
    fun `a longer gespreksverslag is cut at a word boundary and points to the evaluation`() {
        val lang = (1..400).joinToString(" ") { "woord$it" }

        val inhoud = service.klantbeeldInhoud(lang)

        assertTrue(inhoud.length <= KlantcontactService.INHOUD_MAX_LENGTH, "fits a klantcontact: ${inhoud.length}")
        assertTrue(inhoud.endsWith(KlantcontactService.INGEKORT_VERWIJZING))
        val begin = inhoud.removeSuffix(KlantcontactService.INGEKORT_VERWIJZING)
        assertTrue(lang.startsWith("$begin "), "cut at a word boundary: '${begin.takeLast(12)}'")
    }

    @Test
    fun `a text without a word boundary to cut at is cut to the limit`() {
        assertEquals(KlantcontactService.INHOUD_MAX_LENGTH, service.klantbeeldInhoud("x".repeat(5000)).length)
    }

    @Test
    fun `a text whose only home is the klantcontact is refused over the limit`() {
        val fout = assertFailsWith<ResponseStatusException> { service.checkedInhoud("x".repeat(1001)) }

        assertEquals(HttpStatus.BAD_REQUEST, fout.statusCode)
        assertEquals("De tekst is te lang: maximaal 1000 tekens (1001 ingevuld)", fout.reason)
    }
}
