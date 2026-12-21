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

import com.ritense.pdca.domain.DoelDetails
import com.ritense.pdca.domain.PlanDetails
import com.ritense.pdca.domain.SubjectSoort
import com.ritense.pdca.registers.openplan.Doel
import com.ritense.pdca.registers.openplan.DoelRef
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.Positie
import com.ritense.pdca.registers.openplan.PositieRef
import com.ritense.pdca.registers.openplan.Subdoel
import com.ritense.pdca.registers.openplan.SubjectRef
import com.ritense.pdca.repository.DoelDetailsRepository
import com.ritense.pdca.repository.PlanDetailsRepository
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The way up the plan tree: from a (sub)doel or positie to its plan, and the naming of new subdoelen. */
class PlanStructuurTest {

    private val openPlan = mock(OpenPlanGateway::class.java)
    private val planDetails = InMemoryRepository(PlanDetails::class, "planUuid")
    private val doelDetails = InMemoryRepository(DoelDetails::class, "doelUuid")
    private val structuur = PlanStructuur(
        openPlan, planDetails.proxy(PlanDetailsRepository::class), doelDetails.proxy(DoelDetailsRepository::class)
    )

    private val planUuid = UUID.randomUUID()
    private val subjectUuid = UUID.randomUUID()
    private val positieUuid = UUID.randomUUID()
    private val hoofddoelUuid = UUID.randomUUID()
    private val subdoelUuid = UUID.randomUUID()

    /** The plan's subject in the overlay's subject index and its tree in Open Plan, without doel_details rows. */
    private fun registerBoom() {
        planDetails.rows[planUuid] = PlanDetails(
            planUuid = planUuid, subjectUuid = subjectUuid, subjectType = SubjectSoort.PERSON, subjectSleutel = "999993653"
        )
        `when`(openPlan.findSubdoel(subdoelUuid)).thenReturn(Subdoel(uuid = subdoelUuid, doel = DoelRef(hoofddoelUuid)))
        `when`(openPlan.findDoel(hoofddoelUuid)).thenReturn(Doel(uuid = hoofddoelUuid, positie = PositieRef(positieUuid)))
        `when`(openPlan.findPositie(positieUuid)).thenReturn(Positie(uuid = positieUuid, subject = SubjectRef(subjectUuid)))
    }

    @Nested
    inner class PlanVanDoel {

        @Test
        fun `a doel_details row answers without asking the register`() {
            doelDetails.rows[subdoelUuid] = DoelDetails(doelUuid = subdoelUuid, planUuid = planUuid)

            assertEquals(planUuid, structuur.planVanDoel(subdoelUuid))
            verify(openPlan, never()).findSubdoel(subdoelUuid)
        }

        @Test
        fun `a subdoel without overlay row is walked up through doel, positie and subject to the overlay`() {
            registerBoom()

            assertEquals(planUuid, structuur.planVanDoel(subdoelUuid))
        }

        @Test
        fun `a resolved plan is remembered`() {
            registerBoom()

            structuur.planVanDoel(subdoelUuid)
            structuur.planVanDoel(subdoelUuid)

            verify(openPlan, times(1)).findSubdoel(subdoelUuid)
            verify(openPlan, times(1)).findPositie(positieUuid)
        }

        @Test
        fun `the walk stops at the hoofddoel when that has a doel_details row`() {
            `when`(openPlan.findSubdoel(subdoelUuid)).thenReturn(Subdoel(uuid = subdoelUuid, doel = DoelRef(hoofddoelUuid)))
            doelDetails.rows[hoofddoelUuid] = DoelDetails(doelUuid = hoofddoelUuid, planUuid = planUuid)

            assertEquals(planUuid, structuur.planVanDoel(subdoelUuid))
            verify(openPlan, never()).findDoel(hoofddoelUuid)
        }

        @Test
        fun `a hoofddoel is walked up through its positie`() {
            registerBoom()

            assertEquals(planUuid, structuur.planVanDoel(hoofddoelUuid))
        }

        @Test
        fun `an uuid neither the overlay nor the register knows has no plan`() {
            assertNull(structuur.planVanDoel(UUID.randomUUID()))
        }

        @Test
        fun `a subject without overlay row has no plan`() {
            registerBoom()
            planDetails.rows.clear()

            assertNull(structuur.planVanDoel(subdoelUuid))
        }
    }

    @Nested
    inner class PlanVanPositie {

        @Test
        fun `a positie leads to its plan through its subject`() {
            registerBoom()

            assertEquals(planUuid, structuur.planVanPositie(positieUuid))
            assertEquals(planUuid, structuur.planVanPositie(positieUuid))
            verify(openPlan, times(1)).findPositie(positieUuid)
        }

        @Test
        fun `an unknown positie or one without subject has no plan`() {
            val zonderSubject = UUID.randomUUID()
            `when`(openPlan.findPositie(zonderSubject)).thenReturn(Positie(uuid = zonderSubject))

            assertNull(structuur.planVanPositie(UUID.randomUUID()))
            assertNull(structuur.planVanPositie(zonderSubject))
        }
    }

    @Nested
    inner class SubdoelNaam {

        @Test
        fun `a first subdoel of a type is named after the type`() {
            assertEquals("Werk", subdoelNaam("Werk", listOf("Taal")))
        }

        @Test
        fun `a repeated subdoeltype is numbered from 2`() {
            assertEquals("Werk (2)", subdoelNaam("Werk", listOf("Werk", "Taal")))
            assertEquals("Werk (3)", subdoelNaam("Werk", listOf("Werk", "Werk (2)")))
        }

        @Test
        fun `a name that came free is used again`() {
            assertEquals("Werk", subdoelNaam("Werk", listOf("Werk (2)")))
            assertEquals("Werk (2)", subdoelNaam("Werk", listOf("Werk", "Werk (3)")))
        }
    }
}
