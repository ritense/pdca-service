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
import com.ritense.pdca.registers.Adres
import com.ritense.pdca.registers.BrpPersoon
import com.ritense.pdca.registers.StubRegisterService
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.Plan
import com.ritense.pdca.registers.openplan.PlanPatch
import com.ritense.pdca.registers.openplan.PlanStatus
import com.ritense.pdca.repository.PlanDetailsRepository
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.util.UUID
import kotlin.test.assertEquals

class DossierLinkServiceTest {

    private val gzacClient = mock(GzacClient::class.java)
    private val openPlan = mock(OpenPlanGateway::class.java)
    private val stubs = mock(StubRegisterService::class.java)
    private val planDetails = InMemoryRepository(PlanDetails::class, "planUuid")
    private val service = DossierLinkService(planDetails.proxy(PlanDetailsRepository::class), gzacClient, openPlan, stubs)

    private val planUuid = UUID.randomUUID()

    init {
        overlay(SubjectSoort.PERSON, BSN)
        plan(tsaverwijzing = null)
    }

    private fun overlay(soort: SubjectSoort, sleutel: String) {
        planDetails.rows[planUuid] = PlanDetails(
            planUuid = planUuid,
            subjectUuid = UUID.randomUUID(),
            subjectType = soort,
            subjectSleutel = sleutel,
            caseDefinitionKey = "inwonerplan"
        )
    }

    private fun plan(tsaverwijzing: String?) {
        `when`(openPlan.getPlan(planUuid)).thenReturn(
            Plan(uuid = planUuid, status = PlanStatus.CONCEPT, naam = "Plan Erika", tsaverwijzing = tsaverwijzing)
        )
    }

    @Test
    fun `a plan dossier an earlier attempt created but did not link is linked instead of created again`() {
        `when`(gzacClient.findDossierIds("inwonerplan", "planId", planUuid.toString())).thenReturn(listOf("eerder-aangemaakt", "dubbel"))

        val (dossierId, nieuw) = service.ensurePlanDossier(planUuid)

        assertEquals("eerder-aangemaakt", dossierId)
        assertEquals(false, nieuw)
        assertEquals("eerder-aangemaakt", planDetails.rows[planUuid]!!.dossierId)
        verify(gzacClient, never()).createDossier(anyValue(), anyValue())
        verify(openPlan).patchPlan(planUuid, PlanPatch(tsaverwijzing = "urn:pdca:gzac:dossier:uuid:eerder-aangemaakt"))
    }

    @Test
    fun `without a plan dossier in GZAC a new one is created, linked and recorded as the plan's tsaverwijzing`() {
        `when`(gzacClient.findDossierIds("inwonerplan", "planId", planUuid.toString())).thenReturn(emptyList())
        `when`(gzacClient.createDossier(eqValue("inwonerplan"), anyValue())).thenReturn(GzacClient.Dossier("nieuw-dossier"))

        val (dossierId, nieuw) = service.ensurePlanDossier(planUuid)

        assertEquals("nieuw-dossier", dossierId)
        assertEquals(true, nieuw)
        assertEquals("nieuw-dossier", planDetails.rows[planUuid]!!.dossierId)
        verify(openPlan).patchPlan(planUuid, PlanPatch(tsaverwijzing = PdcaUrn.dossier("nieuw-dossier").toString()))
    }

    @Test
    fun `a linked plan dossier that still exists is used without a search, and a missing tsaverwijzing is restored`() {
        planDetails.rows[planUuid]!!.dossierId = "gekoppeld"
        `when`(gzacClient.documentExists("gekoppeld")).thenReturn(true)

        assertEquals("gekoppeld" to false, service.ensurePlanDossier(planUuid))
        verify(gzacClient, never()).findDossierIds(anyValue(), anyValue(), anyValue())
        verify(openPlan).patchPlan(planUuid, PlanPatch(tsaverwijzing = "urn:pdca:gzac:dossier:uuid:gekoppeld"))
    }

    @Test
    fun `a tsaverwijzing that already points at the dossier is not patched again`() {
        planDetails.rows[planUuid]!!.dossierId = "gekoppeld"
        plan(tsaverwijzing = "urn:pdca:gzac:dossier:uuid:gekoppeld")
        `when`(gzacClient.documentExists("gekoppeld")).thenReturn(true)

        service.ensurePlanDossier(planUuid)

        verify(openPlan, never()).patchPlan(anyValue(), anyValue())
    }

    @Test
    fun `the dossier of a persoon plan carries the bsn and the name from the register`() {
        `when`(gzacClient.findDossierIds("inwonerplan", "planId", planUuid.toString())).thenReturn(emptyList())
        `when`(gzacClient.createDossier(eqValue("inwonerplan"), anyValue())).thenReturn(GzacClient.Dossier("nieuw-dossier"))
        `when`(stubs.persoon(BSN)).thenReturn(BrpPersoon(BSN, "Erika de Goede", "", "", "", Adres("", "", "", ""), "", emptyList()))

        service.ensurePlanDossier(planUuid)

        assertEquals(
            mapOf(
                "planId" to planUuid.toString(),
                "planTitel" to "Plan Erika",
                "bsn" to BSN,
                "naam" to "Erika de Goede",
                "onderwerp" to "Erika de Goede"
            ),
            createdContent()
        )
    }

    @Test
    fun `the dossier of an object plan carries the object id and takes its onderwerp from the intake`() {
        overlay(SubjectSoort.OBJECT, "binnenhof")
        `when`(gzacClient.findDossierIds("inwonerplan", "planId", planUuid.toString())).thenReturn(emptyList())
        `when`(gzacClient.createDossier(eqValue("inwonerplan"), anyValue())).thenReturn(GzacClient.Dossier("nieuw-dossier"))

        service.ensurePlanDossier(planUuid, "Het Binnenhof")

        assertEquals(
            mapOf(
                "planId" to planUuid.toString(),
                "planTitel" to "Plan Erika",
                "objectId" to "binnenhof",
                "objectNaam" to null,
                "onderwerp" to "Het Binnenhof"
            ),
            createdContent()
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun createdContent(): Map<String, Any?> {
        val content = ArgumentCaptor.forClass(Map::class.java) as ArgumentCaptor<Map<String, Any?>>
        verify(gzacClient).createDossier(eqValue("inwonerplan"), content.capture() ?: emptyMap())
        return content.value
    }

    private companion object {
        const val BSN = "999993653"
    }
}
