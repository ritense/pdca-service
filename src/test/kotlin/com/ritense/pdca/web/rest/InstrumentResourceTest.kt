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

package com.ritense.pdca.web.rest

import com.ritense.pdca.domain.InstrumentDetails
import com.ritense.pdca.registers.openproduct.Product
import com.ritense.pdca.registers.openproduct.ProductStatus
import com.ritense.pdca.registers.openproduct.ProductTypeRef
import com.ritense.pdca.service.InstrumentLifecycleService
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.time.LocalDate
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull

class InstrumentResourceTest {

    private val documentId = "6d3f6a52-3c1e-4b8e-9a51-0f1c2a7b9e10"
    private val urn = "urn:pdca:gzac:dossier:uuid:$documentId"

    @Test
    fun `the dossier has the documentId of its URN and the case definition key of its GZAC url`() {
        val url = "https://gzac.example.nl/cases/instrument-verzoek/document/$documentId"

        assertEquals(InstrumentDossierDto(documentId, "instrument-verzoek", url), InstrumentResource.dossierVan(urn, url))
    }

    @Test
    fun `a GZAC url under a context path still gives the case definition key`() {
        val url = "https://example.nl/gzac/cases/instrument-verzoek/document/$documentId?tab=summary"

        assertEquals("instrument-verzoek", InstrumentResource.dossierVan(urn, url)?.caseDefinitionKey)
    }

    @Test
    fun `without a url the dossier has only its documentId`() {
        assertEquals(InstrumentDossierDto(documentId, null, null), InstrumentResource.dossierVan(urn, null))
    }

    @Test
    fun `a url of another shape keeps the url but gives no case definition key`() {
        listOf(
            "https://gzac.example.nl/dossiers/$documentId",
            "https://gzac.example.nl/cases/instrument-verzoek",
            "https://gzac.example.nl/cases/instrument-verzoek/tasks/$documentId",
            "https://gzac.example.nl/document/$documentId",
            "geen url met spaties"
        ).forEach { url ->
            assertEquals(InstrumentDossierDto(documentId, null, url), InstrumentResource.dossierVan(urn, url), url)
        }
    }

    @Test
    fun `an aanvraag zaak that is no dossier URN gives no dossier`() {
        val url = "https://gzac.example.nl/cases/instrument-verzoek/document/$documentId"

        listOf(
            null,
            "",
            "https://open-zaak.example.nl/zaken/api/v1/zaken/$documentId",
            "urn:pdca:openproduct:product:${UUID.randomUUID()}",
            "urn:pdca:gzac:dossier:$documentId",
            "urn:pdca:gzac:dossier:uuid:"
        ).forEach { aanvraagZaak ->
            assertNull(InstrumentResource.dossierVan(aanvraagZaak, url), aanvraagZaak.toString())
        }
    }

    @Test
    fun `the instruments of a plan carry their product, subdoel, dossier and overlay row`() {
        val planUuid = UUID.randomUUID()
        val subdoelUuid = UUID.randomUUID()
        val producttype = ProductTypeRef(UUID.randomUUID(), "JOBCOACHING", "Jobcoaching")
        val product = Product(
            uuid = UUID.randomUUID(),
            naam = "Jobcoaching bij Werkbedrijf",
            status = ProductStatus.ACTIEF,
            startDatum = LocalDate.of(2026, 11, 2),
            eindDatum = LocalDate.of(2027, 2, 1),
            producttype = producttype,
            aanvraagZaakUrn = urn,
            aanvraagZaakUrl = "https://gzac.example.nl/cases/instrument-verzoek/document/$documentId",
            verbruiksobject = mapOf("uren" to 12)
        )
        val details = InstrumentDetails(instrumentUuid = product.uuid, planUuid = planUuid, interneNotitie = "Loopt goed")
        val kaal = Product(uuid = UUID.randomUUID())
        val lifecycle = mock(InstrumentLifecycleService::class.java)
        `when`(lifecycle.instrumenten(planUuid)).thenReturn(
            listOf(
                InstrumentLifecycleService.PlanInstrument(product, subdoelUuid, details),
                InstrumentLifecycleService.PlanInstrument(kaal, subdoelUuid, null)
            )
        )

        val (volledig, leeg) = InstrumentResource(lifecycle).list(planUuid)

        assertEquals(
            PlanInstrumentDto(
                uuid = product.uuid,
                naam = "Jobcoaching bij Werkbedrijf",
                status = ProductStatus.ACTIEF,
                startDatum = LocalDate.of(2026, 11, 2),
                eindDatum = LocalDate.of(2027, 2, 1),
                producttypeUuid = producttype.uuid,
                producttypeCode = "JOBCOACHING",
                producttypeNaam = "Jobcoaching",
                subdoelUuid = subdoelUuid,
                uren = 12,
                dossier = InstrumentDossierDto(documentId, "instrument-verzoek", product.aanvraagZaakUrl),
                details = details
            ),
            volledig
        )
        assertEquals(
            PlanInstrumentDto(
                uuid = kaal.uuid,
                naam = null,
                status = null,
                startDatum = null,
                eindDatum = null,
                producttypeUuid = null,
                producttypeCode = null,
                producttypeNaam = null,
                subdoelUuid = subdoelUuid,
                uren = null,
                dossier = null,
                details = null
            ),
            leeg
        )
    }
}
