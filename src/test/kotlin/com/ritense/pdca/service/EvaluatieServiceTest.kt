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

import com.ritense.pdca.domain.PdcaUrn
import com.ritense.pdca.domain.PlanDetails
import com.ritense.pdca.domain.SubjectSoort
import com.ritense.pdca.registers.openplan.DoelStatus
import com.ritense.pdca.registers.openplan.Evaluatie
import com.ritense.pdca.registers.openplan.EvaluatiePatch
import com.ritense.pdca.registers.openplan.Evaluatietype
import com.ritense.pdca.registers.openplan.NewEvaluatie
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.Plan
import com.ritense.pdca.registers.openplan.PlanPatch
import com.ritense.pdca.registers.openplan.PlanStatus
import com.ritense.pdca.registers.openplan.UrnRef
import com.ritense.pdca.repository.PlanDetailsRepository
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The evaluatie of a contactmoment in Open Plan: found by its contactmoment URN, else created, and listed on the plan. */
class EvaluatieServiceTest {

    private val openPlan = mock(OpenPlanGateway::class.java)
    private val configuraties = mock(ConfiguratieService::class.java)
    private val planDetails = InMemoryRepository(PlanDetails::class, "planUuid")
    private val service = EvaluatieService(openPlan, configuraties, planDetails.proxy(PlanDetailsRepository::class))

    private val planUuid = UUID.randomUUID()
    private val contactmoment = UUID.fromString("1a2b3c4d-0000-4000-8000-000000000001")
    private val urn = PdcaUrn.contactmoment(contactmoment).toString()
    private val evaluatietype = UUID.randomUUID()
    private val datum = LocalDate.of(2027, 1, 15)

    /** The evaluaties created in Open Plan. */
    private val aangemaakt = mutableListOf<NewEvaluatie>()

    init {
        planDetails.rows[planUuid] = PlanDetails(
            planUuid = planUuid, subjectUuid = UUID.randomUUID(), subjectType = SubjectSoort.PERSON,
            subjectSleutel = "999993653", caseDefinitionKey = "inwonerplan"
        )
        `when`(configuraties.evaluatietypen("inwonerplan")).thenReturn(
            listOf(Evaluatietype(evaluatietype, "Evaluatiegesprek"), Evaluatietype(UUID.randomUUID(), "Tussentijds"))
        )
        `when`(openPlan.getPlan(planUuid)).thenReturn(Plan(uuid = planUuid, status = PlanStatus.VASTGESTELD))
        `when`(openPlan.createEvaluatie(anyValue())).thenAnswer {
            val nieuw = it.arguments[0] as NewEvaluatie
            aangemaakt += nieuw
            Evaluatie(uuid = UUID.randomUUID(), naam = nieuw.naam, status = nieuw.status, datum = nieuw.datum, contactmoment = nieuw.contactmoment)
        }
    }

    /** An evaluatie Open Plan already has for the contactmoment. */
    private fun bestaand(datum: LocalDate = this.datum, status: String = DoelStatus.GEPLAND): Evaluatie =
        Evaluatie(uuid = UUID.randomUUID(), status = status, datum = datum, contactmoment = urn).also {
            `when`(openPlan.findEvaluatieByContactmoment(urn)).thenReturn(it)
        }

    @Test
    fun `a planned contactmoment gets an evaluatie gepland of the configuratie's first evaluatietype, listed on the plan`() {
        val evaluatie = service.planIn(planUuid, contactmoment, datum)

        assertEquals(
            NewEvaluatie(
                planUuid = planUuid,
                evaluatietypeUuid = evaluatietype,
                naam = "Evaluatie 15-01-2027 1a2b3c4d",
                datum = datum,
                status = DoelStatus.GEPLAND,
                contactmoment = urn
            ),
            aangemaakt.single()
        )
        assertEquals(DoelStatus.GEPLAND, evaluatie.status)
        verify(openPlan).patchPlan(planUuid, PlanPatch(contactmomenten = listOf(UrnRef(urn))))
    }

    @Test
    fun `the contactmoment is added to the ones the plan lists, once`() {
        val ander = UrnRef(PdcaUrn.contactmoment(UUID.randomUUID()).toString())
        `when`(openPlan.getPlan(planUuid)).thenReturn(Plan(uuid = planUuid, contactmomenten = listOf(ander)))

        service.planIn(planUuid, contactmoment, datum)

        verify(openPlan).patchPlan(planUuid, PlanPatch(contactmomenten = listOf(ander, UrnRef(urn))))

        `when`(openPlan.getPlan(planUuid)).thenReturn(Plan(uuid = planUuid, contactmomenten = listOf(ander, UrnRef(urn))))
        bestaand()
        service.planIn(planUuid, contactmoment, datum)

        verify(openPlan).patchPlan(anyValue(), anyValue())
    }

    @Test
    fun `an evaluatie Open Plan has for the contactmoment already is not created again`() {
        val evaluatie = bestaand()

        assertEquals(evaluatie, service.planIn(planUuid, contactmoment, datum))

        verify(openPlan, never()).createEvaluatie(anyValue())
    }

    @Test
    fun `a rescheduled contactmoment moves its evaluatie, and gets one when it had none`() {
        val evaluatie = bestaand()
        val later = datum.plusDays(7)

        service.verzet(planUuid, contactmoment, later)
        service.verzet(planUuid, contactmoment, datum)

        verify(openPlan).patchEvaluatie(evaluatie.uuid, EvaluatiePatch(datum = later))
        verify(openPlan, never()).patchEvaluatie(evaluatie.uuid, EvaluatiePatch(datum = datum))

        `when`(openPlan.findEvaluatieByContactmoment(urn)).thenReturn(null)
        service.verzet(planUuid, contactmoment, later)

        assertEquals(later, aangemaakt.single().datum)
        assertEquals(DoelStatus.GEPLAND, aangemaakt.single().status)
        verify(openPlan).patchEvaluatie(anyValue(), anyValue())
    }

    @Test
    fun `a contactmoment that took place records its evaluatie as behaald with the changed parts of the plan`() {
        val evaluatie = bestaand()
        val positie = UUID.randomUUID()
        val doel = UUID.randomUUID()
        val subdoel = UUID.randomUUID()
        val vandaag = datum.plusDays(1)

        service.vastleggen(
            planUuid, contactmoment, vandaag,
            EvaluatieService.Onderwerpen(posities = listOf(positie), doelen = listOf(doel, doel), subdoelen = listOf(subdoel, subdoel)),
            "Geen gespreksverslag: inwoner ziek"
        )

        verify(openPlan).patchEvaluatie(
            evaluatie.uuid,
            EvaluatiePatch(
                status = DoelStatus.BEHAALD,
                datum = vandaag,
                omschrijving = "Geen gespreksverslag: inwoner ziek",
                positieUuids = listOf(positie),
                doelUuids = listOf(doel),
                subdoelUuids = listOf(subdoel)
            )
        )
        verify(openPlan, never()).createEvaluatie(anyValue())
    }

    @Test
    fun `a contactmoment that took place without a planned evaluatie gets one as behaald`() {
        service.vastleggen(planUuid, contactmoment, datum)

        assertEquals(DoelStatus.BEHAALD, aangemaakt.single().status)
        assertEquals(urn, aangemaakt.single().contactmoment)
        verify(openPlan).patchEvaluatie(
            anyValue(),
            eqValue(
                EvaluatiePatch(
                    status = DoelStatus.BEHAALD, datum = datum, positieUuids = emptyList(), doelUuids = emptyList(), subdoelUuids = emptyList()
                )
            )
        )
    }

    @Test
    fun `the omschrijving of an evaluatie is cut to what Open Plan holds`() {
        val evaluatie = bestaand()

        service.vastleggen(planUuid, contactmoment, datum, omschrijving = "x".repeat(1500))

        verify(openPlan).patchEvaluatie(
            evaluatie.uuid,
            EvaluatiePatch(
                status = DoelStatus.BEHAALD, datum = datum, omschrijving = "x".repeat(1000),
                positieUuids = emptyList(), doelUuids = emptyList(), subdoelUuids = emptyList()
            )
        )
    }

    @Test
    fun `no evaluatie is created for a plan without case type or a configuratie without evaluatietype`() {
        `when`(configuraties.evaluatietypen("inwonerplan")).thenReturn(emptyList())
        val zonderType = assertFailsWith<ResponseStatusException> { service.planIn(planUuid, contactmoment, datum) }
        assertEquals(HttpStatus.CONFLICT, zonderType.statusCode)
        assertEquals("De Open Plan-configuratie van 'inwonerplan' heeft geen evaluatietype", zonderType.reason)

        planDetails.rows[planUuid]!!.caseDefinitionKey = null
        val zonderCaseType = assertFailsWith<ResponseStatusException> { service.planIn(planUuid, contactmoment, datum) }
        assertEquals(HttpStatus.CONFLICT, zonderCaseType.statusCode)

        verify(openPlan, never()).createEvaluatie(anyValue())
    }

    @Test
    fun `the naam of an evaluatie is its date and the start of its contactmoment's uuid`() {
        assertEquals("Evaluatie 03-02-2027 1a2b3c4d", EvaluatieService.naam(LocalDate.of(2027, 2, 3), contactmoment))
    }
}
