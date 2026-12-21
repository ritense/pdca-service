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

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.ritense.pdca.domain.PhaseConfig
import com.ritense.pdca.registers.openplan.Configuratie
import com.ritense.pdca.registers.openplan.Doeltype
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.repository.PhaseConfigRepository
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ConfiguratieServiceTest {

    private val configs = InMemoryRepository(PhaseConfig::class, "id")
    private val openPlan = mock(OpenPlanGateway::class.java)
    private val service = ConfiguratieService(PhaseConfigService(configs.proxy(PhaseConfigRepository::class), jacksonObjectMapper()), openPlan)

    private val werk = Configuratie(UUID.randomUUID(), "Werk en participatie", "actief")

    private fun caseType(key: String, configuratieNaam: String?) =
        PhaseConfig(caseDefinitionKey = key, configuratieNaam = configuratieNaam).also { configs.rows[it.id] = it }

    @Test
    fun `the configuratieNaam of a case type resolves to its uuid in Open Plan`() {
        caseType("inwonerplan", "Werk en participatie")
        `when`(openPlan.findConfiguratieByNaam("Werk en participatie")).thenReturn(werk)

        assertEquals(ConfiguratieService.GekozenConfiguratie(werk.uuid, "Werk en participatie"), service.configuratie("inwonerplan"))
        assertEquals(werk.uuid, service.configuratieUuid("inwonerplan"))
    }

    @Test
    fun `a resolved naam is kept, also for another case type with the same configuratie`() {
        caseType("inwonerplan", "Werk en participatie")
        caseType("jongerenplan", "Werk en participatie")
        `when`(openPlan.findConfiguratieByNaam("Werk en participatie")).thenReturn(werk)

        repeat(3) { service.configuratieUuid("inwonerplan") }
        service.configuratieUuid("jongerenplan")

        verify(openPlan, times(1)).findConfiguratieByNaam("Werk en participatie")
    }

    @Test
    fun `the types are listed for the configuratie of the case type`() {
        caseType("inwonerplan", "Werk en participatie")
        `when`(openPlan.findConfiguratieByNaam("Werk en participatie")).thenReturn(werk)
        val doeltypen = listOf(Doeltype(UUID.randomUUID(), "Werk"))
        `when`(openPlan.listDoeltypen(werk.uuid)).thenReturn(doeltypen)

        assertEquals(doeltypen, service.doeltypen("inwonerplan"))
    }

    @Test
    fun `a case type without a configuratieNaam is a bad request`() {
        caseType("leeg", null)
        caseType("blanco", "  ")

        listOf("leeg", "blanco", "onbekend").forEach { key ->
            val fout = assertFailsWith<ResponseStatusException> { service.configuratie(key) }
            assertEquals(HttpStatus.BAD_REQUEST, fout.statusCode)
            assertEquals("Voor case type '$key' is geen Open Plan-configuratie ingesteld", fout.reason)
        }
        verify(openPlan, never()).findConfiguratieByNaam(anyValue())
    }

    @Test
    fun `a configuratieNaam Open Plan does not know is a bad request and is not kept`() {
        caseType("inwonerplan", "Zorg")

        val fout = assertFailsWith<ResponseStatusException> { service.configuratieUuid("inwonerplan") }
        assertEquals(HttpStatus.BAD_REQUEST, fout.statusCode)
        assertEquals("Open Plan kent geen configuratie 'Zorg'", fout.reason)

        val zorg = Configuratie(UUID.randomUUID(), "Zorg")
        `when`(openPlan.findConfiguratieByNaam("Zorg")).thenReturn(zorg)
        assertEquals(zorg.uuid, service.configuratieUuid("inwonerplan"))
    }
}
