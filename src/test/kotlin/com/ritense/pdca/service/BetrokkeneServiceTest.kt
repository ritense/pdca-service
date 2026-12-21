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

import com.ritense.pdca.domain.InvolvedParty
import com.ritense.pdca.domain.PdcaUrn
import com.ritense.pdca.registers.Register
import com.ritense.pdca.registers.RegisterErrors
import com.ritense.pdca.registers.RegisterException
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.PlanPatch
import com.ritense.pdca.repository.InvolvedPartyRepository
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class BetrokkeneServiceTest {

    private val rows = InMemoryRepository(InvolvedParty::class, "id")
    private val repository = rows.proxy(
        InvolvedPartyRepository::class,
        mapOf(
            "existsByPlanUuidAndMedewerkerUuid" to { args -> rows.rows.values.any { it.planUuid == args[0] && it.medewerkerUuid == args[1] } },
            "saveAllAndFlush" to { args -> (args[0] as Iterable<*>).map { it!!.also { r -> rows.rows[rows.idOf(r)] = r as InvolvedParty } } }
        )
    )
    private val medewerkers = mock(MedewerkerService::class.java)
    private val openPlan = mock(OpenPlanGateway::class.java)
    private val service = BetrokkeneService(repository, medewerkers, openPlan, noOpTransactions())

    private val planUuid = UUID.randomUUID()
    private val sanne = medewerker("Sanne Jansen", "Regiebehandelaar")
    private val mark = medewerker("Mark de Boer", "Arbeidscoach")

    private fun medewerker(naam: String, functie: String): MedewerkerInfo {
        val info = MedewerkerInfo(UUID.randomUUID(), naam, "${naam.lowercase().replace(' ', '.')}@example.org", "", functie, "Werk en Inkomen", true)
        `when`(medewerkers.find(info.uuid)).thenReturn(info)
        `when`(medewerkers.lookup(info.uuid)).thenReturn(info)
        return info
    }

    @Test
    fun `a betrokkene is a medewerker Open Organisatie knows, once per plan, shown with the register's data`() {
        val betrokkene = service.create(planUuid, sanne.uuid, isPrimary = false)

        assertEquals("Sanne Jansen", betrokkene.naam)
        assertEquals("Regiebehandelaar", betrokkene.functie)
        assertTrue(betrokkene.bekend)
        val dubbel = assertFailsWith<ResponseStatusException> { service.create(planUuid, sanne.uuid, isPrimary = false) }
        assertEquals(HttpStatus.CONFLICT, dubbel.statusCode)
        val onbekend = assertFailsWith<ResponseStatusException> { service.create(planUuid, UUID.randomUUID(), isPrimary = false) }
        assertEquals(HttpStatus.BAD_REQUEST, onbekend.statusCode)
    }

    @Test
    fun `the casemanager is written to Open Plan as the plan's eigenaar first and is at most one per plan`() {
        service.create(planUuid, sanne.uuid, isPrimary = true)
        val mark = service.create(planUuid, mark.uuid, isPrimary = false)

        val na = service.makeCasemanager(mark.id)

        val order = inOrder(openPlan)
        order.verify(openPlan).patchPlan(planUuid, PlanPatch(eigenaar = PdcaUrn.medewerker(sanne.uuid)))
        order.verify(openPlan).patchPlan(planUuid, PlanPatch(eigenaar = PdcaUrn.medewerker(this.mark.uuid)))
        assertEquals(listOf("Mark de Boer" to true, "Sanne Jansen" to false), na.map { it.naam to it.isPrimary }, "casemanager first")
    }

    @Test
    fun `removing the casemanager leaves the plan without one in Open Plan too`() {
        val sanne = service.create(planUuid, sanne.uuid, isPrimary = true)

        service.delete(sanne.id)

        inOrder(openPlan).verify(openPlan).patchPlan(planUuid, PlanPatch(eigenaar = ""))
        assertTrue(rows.rows.isEmpty())
    }

    @Test
    fun `a refusal of Open Plan changes nothing`() {
        doThrow(RegisterErrors.unavailable(Register.OPENPLAN)).`when`(openPlan).patchPlan(planUuid, PlanPatch(eigenaar = PdcaUrn.medewerker(sanne.uuid)))

        assertFailsWith<RegisterException> { service.create(planUuid, sanne.uuid, isPrimary = true) }

        assertTrue(rows.rows.isEmpty())
    }

    @Test
    fun `a medewerker Open Organisatie no longer knows is still listed, as unknown`() {
        val weg = UUID.randomUUID()
        rows.rows[UUID.randomUUID()] = InvolvedParty(planUuid = planUuid, medewerkerUuid = weg)

        val betrokkene = service.list(planUuid).single()

        assertEquals(false, betrokkene.bekend)
        assertEquals("", betrokkene.naam)
        assertEquals(weg, betrokkene.medewerkerUuid)
    }
}
