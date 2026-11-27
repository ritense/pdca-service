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

import com.ritense.pdca.registers.openklant.MaakKlantcontact
import com.ritense.pdca.registers.openklant.OpenKlantGateway
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.Plan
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
    private val service = KlantcontactService(openKlant, openPlan)
    private val planUuid = UUID.randomUUID()

    @Test
    fun `every contactmoment of a plan is written as an evaluation of that plan`() {
        `when`(openPlan.getPlan(planUuid)).thenReturn(Plan(uuid = planUuid, status = "actief", titel = "Plan: Erika"))
        val onderwerpen = mutableListOf<String>()
        `when`(openKlant.maakKlantcontact(anyValue())).thenAnswer {
            onderwerpen += (it.arguments[0] as MaakKlantcontact).klantcontact.onderwerp
            OpenKlantKlantcontact(uuid = UUID.randomUUID())
        }

        service.create(NewContactmoment(planUuid, ContactmomentService.plaatsgevondenOp(LocalDate.now()), afgerond = false, inhoud = null))

        assertEquals(listOf("Evaluatie: Plan: Erika"), onderwerpen)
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
