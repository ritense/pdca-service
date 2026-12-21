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
import com.ritense.pdca.domain.EvaluationChange
import com.ritense.pdca.domain.EvaluationSession
import com.ritense.pdca.domain.EvaluationSessionStatus
import com.ritense.pdca.domain.EvaluationSubjectType
import com.ritense.pdca.registers.Register
import com.ritense.pdca.registers.RegisterException
import com.ritense.pdca.registers.RegisterFailure
import com.ritense.pdca.registers.openklant.MaakKlantcontact
import com.ritense.pdca.registers.openklant.OpenKlantGateway
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.Plan
import com.ritense.pdca.registers.openplan.PlanStatus
import com.ritense.pdca.repository.ContactmomentDetailsRepository
import com.ritense.pdca.repository.EvaluationChangeRepository
import com.ritense.pdca.repository.EvaluationSessionRepository
import com.ritense.pdca.repository.PlanDetailsRepository
import org.junit.jupiter.api.Test
import org.mockito.Mockito.any
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.ritense.pdca.registers.openklant.Klantcontact as OpenKlantKlantcontact

/**
 * Completing an evaluation: the gespreksverslag (of any length) or the
 * toelichting why there is none, what the klantcontact in Open Klant gets as
 * its inhoud, and the evaluatie recorded in Open Plan.
 */
class EvaluationSessionCompleteTest {

    private val sessions = InMemoryRepository(EvaluationSession::class, "id")
    private val wijzigingen = InMemoryRepository(EvaluationChange::class, "id")
    private val contactmomenten = InMemoryRepository(ContactmomentDetails::class, "contactmomentUuid")
    private val openKlant = mock(OpenKlantGateway::class.java)
    private val openPlan = mock(OpenPlanGateway::class.java)
    private val evaluaties = mock(EvaluatieService::class.java)
    private val service = EvaluationSessionService(
        sessions.proxy(EvaluationSessionRepository::class), wijzigingen.proxy(EvaluationChangeRepository::class),
        mock(PlanDetailsRepository::class.java), contactmomenten.proxy(ContactmomentDetailsRepository::class),
        KlantcontactService(openKlant, openPlan, mock(PlanDetailsRepository::class.java)), mock(DocumentAanvraagService::class.java),
        mock(PlanNamenService::class.java), evaluaties, noOpTransactions()
    )

    private val planUuid = UUID.randomUUID()

    /** The inhoud of every klantcontact written to Open Klant. */
    private val geschreven = mutableListOf<String>()

    /** The uuid of every klantcontact created in Open Klant. */
    private val klantcontacten = mutableListOf<UUID>()

    init {
        `when`(openPlan.getPlan(planUuid)).thenReturn(Plan(uuid = planUuid, naam = "Plan Erika", status = PlanStatus.VASTGESTELD))
        `when`(openKlant.maakKlantcontact(anyValue())).thenAnswer {
            geschreven += (it.arguments[0] as MaakKlantcontact).klantcontact.inhoud
            OpenKlantKlantcontact(uuid = UUID.randomUUID()).also { k -> klantcontacten += k.uuid }
        }
    }

    private fun lopend(verslag: String? = null, geenVerslag: Boolean = false, toelichting: String? = null): EvaluationSession =
        EvaluationSession(
            dossierId = "dossier", planUuid = planUuid, userLogin = "jan", deelnemers = "Erika, Mila",
            verslag = verslag, geenVerslag = geenVerslag, geenVerslagToelichting = toelichting
        ).also { sessions.rows[it.id] = it }

    @Test
    fun `a gespreksverslag of any length stays with the evaluation, and the klantcontact gets its klantbeeld entry`() {
        val lang = (1..300).joinToString(" ") { "woord$it" }
        val sessie = lopend(verslag = lang)

        val afgerond = service.complete("jan")

        assertEquals(EvaluationSessionStatus.COMPLETED, afgerond.status)
        assertEquals(lang, afgerond.verslag)
        assertFalse(afgerond.geenVerslag)
        assertNull(afgerond.geenVerslagToelichting)
        val inhoud = geschreven.single()
        assertTrue(inhoud.length <= KlantcontactService.INHOUD_MAX_LENGTH)
        assertTrue(inhoud.endsWith(KlantcontactService.INGEKORT_VERWIJZING))
        assertTrue(lang.startsWith(inhoud.removeSuffix(KlantcontactService.INGEKORT_VERWIJZING)))
        val details = contactmomenten.rows.values.single()
        assertEquals(sessie.id, details.evaluationSessionId)
        assertEquals("Erika, Mila", details.deelnemers)
    }

    @Test
    fun `a gespreksverslag that fits is the klantcontact's inhoud as it is`() {
        lopend(verslag = "  Het gaat goed.  ")

        assertEquals("Het gaat goed.", service.complete("jan").verslag)
        assertEquals(listOf("Het gaat goed."), geschreven)
    }

    @Test
    fun `a gespreksverslag is required unless the evaluation says there is none`() {
        lopend(verslag = "  ")

        val fout = assertFailsWith<ResponseStatusException> { service.complete("jan") }

        assertEquals(HttpStatus.BAD_REQUEST, fout.statusCode)
        assertEquals("Vul het gespreksverslag in, of geef aan dat er geen gespreksverslag is", fout.reason)
        assertTrue(geschreven.isEmpty())
    }

    @Test
    fun `an evaluation without gespreksverslag needs the toelichting why`() {
        lopend(geenVerslag = true, toelichting = " ")

        val fout = assertFailsWith<ResponseStatusException> { service.complete("jan") }

        assertEquals(HttpStatus.BAD_REQUEST, fout.statusCode)
        assertEquals("Geef aan waarom er geen gespreksverslag is", fout.reason)
        assertTrue(geschreven.isEmpty())
    }

    @Test
    fun `an evaluation without gespreksverslag records why and drops a text typed before`() {
        lopend(verslag = "Half getypt", geenVerslag = true, toelichting = "Inwoner wilde geen verslag ")

        val afgerond = service.complete("jan")

        assertTrue(afgerond.geenVerslag)
        assertNull(afgerond.verslag)
        assertEquals("Inwoner wilde geen verslag", afgerond.geenVerslagToelichting)
        assertEquals(listOf("Geen gespreksverslag: Inwoner wilde geen verslag"), geschreven)
    }

    @Test
    fun `a toelichting left behind next to a gespreksverslag is dropped`() {
        lopend(verslag = "Goed gesprek.", geenVerslag = false, toelichting = "van een eerdere keuze")

        val afgerond = service.complete("jan")

        assertEquals("Goed gesprek.", afgerond.verslag)
        assertNull(afgerond.geenVerslagToelichting)
    }

    private fun wijziging(sessie: EvaluationSession, type: EvaluationSubjectType, uuid: UUID = UUID.randomUUID()) = uuid.also {
        val change = EvaluationChange(sessionId = sessie.id, subjectType = type, subjectUuid = it, soort = "WIJZIGING")
        wijzigingen.rows[change.id] = change
    }

    @Test
    fun `the conversation is recorded in Open Plan as an evaluatie with the posities, doelen and subdoelen it changed`() {
        val sessie = lopend(verslag = "Goed gesprek.")
        val positie = wijziging(sessie, EvaluationSubjectType.POSITIE)
        val hoofddoel = wijziging(sessie, EvaluationSubjectType.HOOFDDOEL)
        val subdoel = wijziging(sessie, EvaluationSubjectType.SUBDOEL)
        val anderSubdoel = wijziging(sessie, EvaluationSubjectType.SUBDOEL)
        wijziging(sessie, EvaluationSubjectType.PLAN, planUuid)
        wijziging(sessie, EvaluationSubjectType.INSTRUMENT)
        wijziging(sessie, EvaluationSubjectType.ACTIE)
        val andereSessie = EvaluationSession(dossierId = "ander", planUuid = planUuid, userLogin = "piet")
        wijziging(andereSessie, EvaluationSubjectType.SUBDOEL)

        service.complete("jan")

        verify(evaluaties).vastleggen(
            planUuid,
            klantcontacten.single(),
            sessie.startedAt.toLocalDate(),
            EvaluatieService.Onderwerpen(
                posities = listOf(positie),
                doelen = listOf(hoofddoel),
                subdoelen = listOf(subdoel, anderSubdoel)
            ),
            null
        )
    }

    @Test
    fun `an evaluatie without gespreksverslag carries the toelichting why`() {
        lopend(geenVerslag = true, toelichting = " Inwoner wilde geen verslag ")

        service.complete("jan")

        verify(evaluaties).vastleggen(
            planUuid,
            klantcontacten.single(),
            sessions.rows.values.single().startedAt.toLocalDate(),
            EvaluatieService.Onderwerpen(),
            "Geen gespreksverslag: Inwoner wilde geen verslag"
        )
    }

    @Test
    fun `an evaluatie Open Plan refuses does not undo the completion`() {
        val sessie = lopend(verslag = "Goed gesprek.")
        doThrow(RegisterException(Register.OPENPLAN, RegisterFailure.UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE, "Open Plan is niet bereikbaar"))
            .`when`(evaluaties).vastleggen(anyValue(), anyValue(), anyValue(), anyValue(), any())

        val afgerond = service.complete("jan")

        assertEquals(EvaluationSessionStatus.COMPLETED, afgerond.status)
        assertEquals(EvaluationSessionStatus.COMPLETED, sessions.rows[sessie.id]?.status)
        assertEquals(klantcontacten.single(), afgerond.contactmomentUuid)
        assertEquals(sessie.id, contactmomenten.rows.values.single().evaluationSessionId)
    }
}
