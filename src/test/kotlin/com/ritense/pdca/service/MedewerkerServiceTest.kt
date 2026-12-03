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

import com.ritense.pdca.config.PdcaProperties
import com.ritense.pdca.registers.openorganisatie.FunctieRef
import com.ritense.pdca.registers.openorganisatie.Medewerker
import com.ritense.pdca.registers.openorganisatie.OpenOrganisatieGateway
import com.ritense.pdca.registers.openorganisatie.OrganisatorischeEenheid
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MedewerkerServiceTest {

    private val gateway = mock(OpenOrganisatieGateway::class.java)
    private var now: Instant = Instant.parse("2026-12-03T10:00:00Z")
    private val clock = object : Clock() {
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId) = this
        override fun instant() = now
    }
    private val service = MedewerkerService(
        gateway, PdcaProperties(registers = PdcaProperties.Registers(medewerkerDirectoryTtl = Duration.ofSeconds(60))), clock
    )

    private val regie = FunctieRef(UUID.randomUUID(), "Regiebehandelaar", LocalDate.of(2024, 1, 1))
    private val coach = FunctieRef(UUID.randomUUID(), "Arbeidscoach", LocalDate.of(2024, 1, 1))
    private val oud = FunctieRef(UUID.randomUUID(), "Stagiair", LocalDate.of(2020, 1, 1), LocalDate.of(2021, 1, 1))
    private val sanne = Medewerker(UUID.randomUUID(), "M0001", "Sanne", "Jansen", "s.jansen@denhaag.nl", "070-1", functies = listOf(regie, oud))
    private val mark = Medewerker(UUID.randomUUID(), "M0002", "Mark", "de Boer", "m.deboer@werkse.nl", functies = listOf(coach))
    private val vertrokken = Medewerker(
        UUID.randomUUID(), "M0003", "Vera", "Vertrokken", "v.vertrokken@denhaag.nl", datumUitDienst = LocalDate.of(2026, 1, 1), functies = listOf(regie)
    )

    init {
        `when`(gateway.listMedewerkers()).thenReturn(listOf(sanne, mark, vertrokken))
        `when`(gateway.listOrganisatorischeEenheden()).thenReturn(
            listOf(
                OrganisatorischeEenheid(UUID.randomUUID(), "Werk en Inkomen", listOf(regie, oud)),
                OrganisatorischeEenheid(UUID.randomUUID(), "Werkse!", listOf(coach))
            )
        )
    }

    @Test
    fun `a medewerker is shown with the functies held today and their organisatie`() {
        val info = service.lookup(sanne.uuid)!!

        assertEquals("Sanne Jansen", info.naam)
        assertEquals("s.jansen@denhaag.nl", info.email)
        assertEquals("070-1", info.telefoon)
        assertEquals("Regiebehandelaar", info.functie, "an ended functie is not shown")
        assertEquals("Werk en Inkomen", info.organisatie)
        assertEquals(true, info.actief)
    }

    @Test
    fun `the search matches name or e-mail, leaves out who has left and sorts by name`() {
        assertEquals(listOf("Mark de Boer", "Sanne Jansen"), service.zoek("").map { it.naam })
        assertEquals(listOf("Mark de Boer"), service.zoek("WERKSE").map { it.naam })
        assertEquals(listOf("Sanne Jansen"), service.zoek("jans").map { it.naam })
        assertEquals(emptyList(), service.zoek("vertrokken").map { it.naam }, "left: not offered")
        assertEquals(false, service.lookup(vertrokken.uuid)!!.actief, "left: still named on existing plans")
    }

    @Test
    fun `the directory is read once within its ttl and again after it`() {
        service.zoek("a")
        service.lookup(sanne.uuid)
        verify(gateway, times(1)).listMedewerkers()

        now = now.plusSeconds(61)
        service.zoek("a")
        verify(gateway, times(2)).listMedewerkers()
    }

    @Test
    fun `a medewerker the directory does not hold is looked up in the register once before it is unknown`() {
        val nieuw = Medewerker(UUID.randomUUID(), "M0009", "Nieuw", "Hier", "n.hier@denhaag.nl", functies = listOf(coach))
        `when`(gateway.findMedewerker(nieuw.uuid)).thenReturn(nieuw)

        assertNull(service.lookup(nieuw.uuid))
        assertEquals("Werkse!", service.find(nieuw.uuid)!!.organisatie)
        assertNull(service.find(UUID.randomUUID()))
    }
}
