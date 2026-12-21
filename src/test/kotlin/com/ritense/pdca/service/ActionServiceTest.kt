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

import com.ritense.pdca.domain.Action
import com.ritense.pdca.domain.ActionStatus
import com.ritense.pdca.domain.Priority
import com.ritense.pdca.domain.PdcaUrn
import com.ritense.pdca.registers.openplan.DoelStatus
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.Subdoel
import com.ritense.pdca.registers.openplan.UrnRef
import com.ritense.pdca.repository.ActionRepository
import com.ritense.pdca.repository.DoelDetailsRepository
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ActionServiceTest {

    private val openPlan = mock(OpenPlanGateway::class.java)
    private val acties = InMemoryRepository(Action::class, "id")
    private val taken = mock(ActieTaakService::class.java)
    private val service = ActionService(acties.proxy(ActionRepository::class), mock(DoelDetailsRepository::class.java), openPlan, taken)

    private val doelUuid = UUID.randomUUID()
    private val productUuid = UUID.randomUUID()
    private val subdoel = Subdoel(
        uuid = doelUuid,
        status = DoelStatus.GESTART,
        producten = listOf(UrnRef(PdcaUrn.product(productUuid).toString()))
    )

    init {
        `when`(openPlan.findSubdoel(doelUuid)).thenReturn(subdoel)
        `when`(taken.start(anyValue())).thenAnswer { it.arguments[0] }
    }

    @Test
    fun `a new actie is saved, then its GZAC task is started`() {
        val actie = service.create(Action(doelUuid = doelUuid, title = "Werkgever bellen"))

        verify(taken).start(acties.rows[actie.id]!!)
    }

    @Test
    fun `an actie with a GZAC task keeps its status, result and what its task shows`() {
        val actie = Action(doelUuid = doelUuid, title = "Werkgever bellen", taakProcessInstanceId = "proces-1")
        acties.rows[actie.id] = actie

        listOf(
            { service.update(actie.id, actie.copy(status = ActionStatus.IN_PROGRESS)) },
            { service.update(actie.id, actie.copy(title = "Andere titel")) },
            { service.update(actie.id, actie.copy(description = "Andere omschrijving")) },
            { service.update(actie.id, actie.copy(dueDate = LocalDate.of(2026, 12, 1))) },
            { service.update(actie.id, actie.copy(result = "Gedaan", completedDate = LocalDate.now())) },
            { service.approve(actie.id) },
            { service.reject(actie.id) }
        ).forEach { poging ->
            assertEquals(HttpStatus.CONFLICT, assertFailsWith<ResponseStatusException> { poging() }.statusCode)
        }
        assertEquals("Werkgever bellen", acties.rows[actie.id]!!.title)
        val bijgewerkt = service.update(actie.id, actie.copy(assigneeName = "Sanne", priority = Priority.HIGH))
        assertEquals("Sanne", bijgewerkt.assigneeName)
        assertEquals(Priority.HIGH, bijgewerkt.priority)
    }

    @Test
    fun `an actie may support a product its subdoel lists`() {
        val actie = service.create(Action(doelUuid = doelUuid, instrumentUuid = productUuid, title = "Intakegesprek plannen"))

        assertEquals(productUuid, acties.rows[actie.id]!!.instrumentUuid)
    }

    @Test
    fun `a product of another subdoel or one the subdoel does not list is refused`() {
        listOf(
            Action(doelUuid = UUID.randomUUID(), instrumentUuid = productUuid, title = "Andere doel"),
            Action(doelUuid = doelUuid, instrumentUuid = UUID.randomUUID(), title = "Onbekend instrument")
        ).forEach { actie ->
            val fout = assertFailsWith<ResponseStatusException> { service.create(actie) }
            assertEquals(HttpStatus.BAD_REQUEST, fout.statusCode)
        }
        assertTrue(acties.rows.isEmpty())
    }
}
