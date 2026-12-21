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
import com.ritense.pdca.domain.EvaluationSession
import com.ritense.pdca.domain.PlanDetails
import com.ritense.pdca.domain.SubjectSoort
import com.ritense.pdca.repository.ContactmomentDetailsRepository
import com.ritense.pdca.repository.EvaluationChangeRepository
import com.ritense.pdca.repository.EvaluationSessionRepository
import com.ritense.pdca.repository.PlanDetailsRepository
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.time.OffsetDateTime
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Starting an evaluation: the deelnemers it starts with. */
class EvaluationSessionStartTest {

    private val sessions = InMemoryRepository(EvaluationSession::class, "id")
    private val planDetails = mock(PlanDetailsRepository::class.java)
    private val contactmomenten = InMemoryRepository(ContactmomentDetails::class, "contactmomentUuid")
    private val klantcontacten = mock(KlantcontactService::class.java)
    private val namen = mock(PlanNamenService::class.java)
    private val service = EvaluationSessionService(
        sessions.proxy(EvaluationSessionRepository::class), mock(EvaluationChangeRepository::class.java), planDetails,
        contactmomenten.proxy(ContactmomentDetailsRepository::class), klantcontacten, mock(DocumentAanvraagService::class.java),
        namen, mock(EvaluatieService::class.java), noOpTransactions()
    )

    private val planUuid = UUID.randomUUID()

    init {
        `when`(planDetails.findByDossierId("dossier"))
            .thenReturn(PlanDetails(
                planUuid = planUuid, subjectUuid = UUID.randomUUID(), subjectType = SubjectSoort.PERSON,
                subjectSleutel = "999993653", dossierId = "dossier"
            ))
    }

    /** A planned contactmoment of the plan, with or without deelnemers recorded on it. */
    private fun gepland(deelnemers: String?): UUID {
        val uuid = UUID.randomUUID()
        `when`(klantcontacten.get(uuid)).thenReturn(Klantcontact(uuid, planUuid, "Evaluatie: Plan", null, OffsetDateTime.now()))
        contactmomenten.rows[uuid] = ContactmomentDetails(contactmomentUuid = uuid, planUuid = planUuid, deelnemers = deelnemers)
        return uuid
    }

    @Test
    fun `a new evaluation starts with the plan's inwoner and casemanager as deelnemers`() {
        `when`(namen.standaardDeelnemers(planUuid, "dossier")).thenReturn("Erika de Goede, Mila de Boer")

        val session = service.start("jan", "dossier", "inwonerplan")

        assertEquals("Erika de Goede, Mila de Boer", session.deelnemers)
        assertEquals(session.deelnemers, sessions.rows[session.id]?.deelnemers)
    }

    @Test
    fun `an evaluation of a planned contactmoment starts with the deelnemers the intake recorded`() {
        val uuid = gepland("Erika de Goede, Jan Jansen (buurman)")

        val session = service.start("jan", "dossier", "inwonerplan", uuid)

        assertEquals("Erika de Goede, Jan Jansen (buurman)", session.deelnemers)
        assertEquals(uuid, session.geplandContactmomentUuid)
        verify(namen, never()).standaardDeelnemers(anyValue(), anyValue())
    }

    @Test
    fun `a planned contactmoment without deelnemers gets the plan's standard ones`() {
        val uuid = gepland("  ")
        `when`(namen.standaardDeelnemers(planUuid, "dossier")).thenReturn("Erika de Goede, Mila de Boer")

        assertEquals("Erika de Goede, Mila de Boer", service.start("jan", "dossier", "inwonerplan", uuid).deelnemers)
    }

    @Test
    fun `without known names the deelnemers stay empty`() {
        `when`(namen.standaardDeelnemers(planUuid, "dossier")).thenReturn(null)

        assertNull(service.start("jan", "dossier", "inwonerplan").deelnemers)
    }
}
