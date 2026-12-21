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

package com.ritense.pdca.security

import com.ritense.pdca.domain.EvaluationSession
import com.ritense.pdca.domain.EvaluationSessionStatus
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.Plan
import com.ritense.pdca.registers.openplan.PlanStatus
import com.ritense.pdca.repository.EvaluationSessionRepository
import com.ritense.pdca.service.PlanConcept
import com.ritense.pdca.service.anyValue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import java.util.Optional
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class PlanSlotTest {

    private val planUuid = UUID.randomUUID()
    private val openPlan = mock(OpenPlanGateway::class.java)
    private val sessions = mock(EvaluationSessionRepository::class.java)
    private val slot = PlanSlot(PlanConcept(openPlan), sessions)
    private val wijziging = listOf(SlotWijziging(planUuid))

    private fun plan(status: String, uuid: UUID = planUuid) {
        `when`(openPlan.findPlan(uuid)).thenReturn(Plan(uuid = uuid, status = status))
    }

    /** [login] runs an evaluation of [plan], which records the locked changes it lets through. */
    private fun evalueert(login: String, plan: UUID): EvaluationSession =
        EvaluationSession(dossierId = "d", planUuid = plan, userLogin = login, status = EvaluationSessionStatus.RUNNING).also {
            `when`(sessions.findByUserLoginAndStatus(login, EvaluationSessionStatus.RUNNING)).thenReturn(it)
            `when`(sessions.markVastgesteldGewijzigd(it.id)).thenReturn(1)
        }

    private fun geweigerd(login: String, wijzigingen: List<SlotWijziging>) {
        val fout = assertFailsWith<ResponseStatusException> { slot.controleer(login, wijzigingen) }
        assertEquals(HttpStatus.CONFLICT, fout.statusCode)
        assertEquals(PlanSlot.VERGRENDELD, fout.reason)
    }

    @Test
    fun `a plan in concept changes freely`() {
        plan(PlanStatus.CONCEPT)

        assertNull(slot.controleer("jan", wijziging))
    }

    @Test
    fun `every status past concept locks the plan`() {
        listOf(PlanStatus.VASTGESTELD, PlanStatus.PAUZE, PlanStatus.AFGEROND, PlanStatus.AFGEBROKEN).forEach {
            plan(it)
            geweigerd("jan", wijziging)
        }
    }

    @Test
    fun `a plan past concept changes only in the user's own evaluation of it`() {
        plan(PlanStatus.VASTGESTELD)
        geweigerd("jan", wijziging)

        evalueert("jan", UUID.randomUUID())
        geweigerd("jan", wijziging)

        evalueert("piet", planUuid)
        geweigerd("jan", wijziging)

        evalueert("jan", planUuid)
        slot.controleer("jan", wijziging)
    }

    @Test
    fun `a call that changes several plans needs every locked one unlocked`() {
        val ander = UUID.randomUUID()
        plan(PlanStatus.VASTGESTELD)
        plan(PlanStatus.CONCEPT, ander)
        evalueert("jan", planUuid)

        slot.controleer("jan", listOf(SlotWijziging(planUuid), SlotWijziging(ander)))

        plan(PlanStatus.VASTGESTELD, ander)
        geweigerd("jan", listOf(SlotWijziging(planUuid), SlotWijziging(ander)))
    }

    @Test
    fun `a locked change the evaluation lets through is recorded on it and returned for its release`() {
        plan(PlanStatus.VASTGESTELD)
        val sessie = evalueert("jan", planUuid)

        assertEquals(sessie.id, slot.controleer("jan", wijziging))
        verify(sessions).markVastgesteldGewijzigd(sessie.id)

        slot.release(sessie.id)
        verify(sessions).unmarkVastgesteldGewijzigd(sessie.id)
    }

    @Test
    fun `a locked change in an evaluation that recorded one already passes without its own record`() {
        plan(PlanStatus.VASTGESTELD)
        val sessie = evalueert("jan", planUuid)
        `when`(sessions.markVastgesteldGewijzigd(sessie.id)).thenReturn(0)
        `when`(sessions.findById(sessie.id)).thenReturn(
            Optional.of(sessie.copy(vastgesteldGewijzigd = true))
        )

        assertNull(slot.controleer("jan", wijziging))
    }

    @Test
    fun `a change in concept is not recorded on the evaluation`() {
        plan(PlanStatus.CONCEPT)
        evalueert("jan", planUuid)

        slot.controleer("jan", wijziging)

        verify(sessions, never()).markVastgesteldGewijzigd(anyValue())
    }

    @Test
    fun `a locked change is refused when its evaluation ended just before`() {
        plan(PlanStatus.VASTGESTELD)
        val sessie = evalueert("jan", planUuid)
        `when`(sessions.markVastgesteldGewijzigd(sessie.id)).thenReturn(0)

        geweigerd("jan", wijziging)
    }

    @Test
    fun `nothing to check without changes or for a plan Open Plan does not know`() {
        assertNull(slot.controleer("jan", emptyList()))
        `when`(openPlan.findPlan(planUuid)).thenReturn(null)

        assertNull(slot.controleer("jan", wijziging))
    }
}
