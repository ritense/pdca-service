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
import com.ritense.pdca.domain.PlanDetails
import com.ritense.pdca.domain.SubjectSoort
import com.ritense.pdca.registers.Adres
import com.ritense.pdca.registers.BrpPersoon
import com.ritense.pdca.registers.ObjectRecord
import com.ritense.pdca.registers.StubRegisterService
import com.ritense.pdca.repository.InvolvedPartyRepository
import com.ritense.pdca.repository.PlanDetailsRepository
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The names a plan's evaluations are described with: the inwoner and the
 * casemanager (named by Open Organisatie), resolved best effort for the
 * deelnemers of a new evaluation and for the evaluatieverslag. The subject
 * comes from the overlay's subject index.
 */
class PlanNamenServiceTest {

    private val stubs = mock(StubRegisterService::class.java)
    private val planDetails = InMemoryRepository(PlanDetails::class, "planUuid")
    private val betrokkenen = InMemoryRepository(InvolvedParty::class, "id")
    private val gzac = mock(GzacClient::class.java)
    private val medewerkers = mock(MedewerkerService::class.java)

    /** When set, reading the overlay fails like an unreachable database. */
    private var overlayOnbereikbaar = false

    private val service = PlanNamenService(
        planDetails.proxy(
            PlanDetailsRepository::class,
            mapOf("findById" to { args ->
                if (overlayOnbereikbaar) throw RuntimeException("database onbereikbaar")
                java.util.Optional.ofNullable(planDetails.rows[args[0]])
            })
        ),
        stubs,
        betrokkenen.proxy(InvolvedPartyRepository::class),
        medewerkers,
        gzac
    )

    private val planUuid = UUID.randomUUID()

    private fun persoonPlan() = plan(SubjectSoort.PERSON, "111222333")

    private fun objectPlan() = plan(SubjectSoort.OBJECT, "binnenhof")

    private fun plan(soort: SubjectSoort, sleutel: String) {
        planDetails.rows[planUuid] = PlanDetails(
            planUuid = planUuid,
            subjectUuid = UUID.randomUUID(),
            subjectType = soort,
            subjectSleutel = sleutel
        )
    }

    private fun erikaInBrp() {
        `when`(stubs.persoon("111222333")).thenReturn(
            BrpPersoon("111222333", "Erika de Goede", "", "", "", Adres("", "", "", ""), "", emptyList())
        )
    }

    /** A betrokkene of the plan whom Open Organisatie names [naam]; with [casemanager] the plan's casemanager. */
    private fun betrokkene(naam: String, casemanager: Boolean) {
        val medewerkerUuid = UUID.randomUUID()
        `when`(medewerkers.lookup(medewerkerUuid)).thenReturn(MedewerkerInfo(medewerkerUuid, naam, "", "", "Coach", "", true))
        InvolvedParty(planUuid = planUuid, medewerkerUuid = medewerkerUuid, isPrimary = casemanager).let { betrokkenen.rows[it.id] = it }
    }

    private fun casemanager(naam: String) = betrokkene(naam, casemanager = true)

    @Test
    fun `a new evaluation starts with the inwoner and the casemanager`() {
        persoonPlan()
        erikaInBrp()
        casemanager("Mila de Boer")
        betrokkene("Collega", casemanager = false)

        assertEquals("Erika de Goede, Mila de Boer", service.standaardDeelnemers(planUuid, "dossier"))
    }

    @Test
    fun `an inwoner the registers have no record of is named as in the plan dossier`() {
        persoonPlan()
        `when`(gzac.getDocument("dossier")).thenReturn(mapOf("content" to mapOf("naam" to "E. de Goede")))

        assertEquals("E. de Goede", service.standaardDeelnemers(planUuid, "dossier"))
    }

    @Test
    fun `an object takes part in no conversation, so an object plan names only the casemanager`() {
        objectPlan()
        `when`(stubs.registerObject("binnenhof")).thenReturn(
            ObjectRecord("binnenhof", "Binnenhof", "", "", "", Adres("", "", "", ""), "", "", "", "")
        )
        casemanager("Mila de Boer")

        assertEquals("Mila de Boer", service.standaardDeelnemers(planUuid, "dossier"))
        assertNull(service.inwonerNaam(planUuid, "dossier"))
        assertEquals("Binnenhof", service.subjectNaam(planUuid, "dossier"))
    }

    @Test
    fun `a plan without an overlay row is named as in the plan dossier`() {
        `when`(gzac.getDocument("dossier")).thenReturn(mapOf("content" to mapOf("naam" to "Binnenhof")))

        assertEquals("Binnenhof", service.subjectNaam(planUuid, "dossier"))
        assertNull(service.inwonerNaam(planUuid, "dossier"), "an unknown plan has no inwoner")
    }

    @Test
    fun `without a casemanager and without a known inwoner there are no deelnemers`() {
        persoonPlan()
        `when`(gzac.getDocument("dossier")).thenReturn(mapOf("content" to mapOf("naam" to " ")))

        assertNull(service.standaardDeelnemers(planUuid, "dossier"))
    }

    @Test
    fun `an overlay that cannot be read leaves the inwoner out instead of failing`() {
        persoonPlan()
        overlayOnbereikbaar = true
        casemanager("Mila de Boer")

        assertEquals("Mila de Boer", service.standaardDeelnemers(planUuid, "dossier"))
    }

    @Test
    fun `an Open Organisatie that cannot be read leaves the casemanager out instead of failing`() {
        persoonPlan()
        erikaInBrp()
        val medewerkerUuid = UUID.randomUUID()
        InvolvedParty(planUuid = planUuid, medewerkerUuid = medewerkerUuid, isPrimary = true).let { betrokkenen.rows[it.id] = it }
        `when`(medewerkers.lookup(medewerkerUuid)).thenThrow(RuntimeException("Open Organisatie onbereikbaar"))

        assertEquals("Erika de Goede", service.standaardDeelnemers(planUuid, "dossier"))
        assertNull(service.casemanagerNaam(planUuid))
    }

    @Test
    fun `a failing display stub falls back to the name in the plan dossier`() {
        persoonPlan()
        `when`(stubs.persoon("111222333")).thenThrow(RuntimeException("stub kapot"))
        `when`(gzac.getDocument("dossier")).thenReturn(mapOf("content" to mapOf("naam" to "Erika de Goede")))

        assertEquals("Erika de Goede", service.inwonerNaam(planUuid, "dossier"))
    }

    @Test
    fun `the same person is named once`() {
        persoonPlan()
        erikaInBrp()
        casemanager("Erika de Goede")

        assertEquals("Erika de Goede", service.standaardDeelnemers(planUuid, "dossier"))
    }
}
