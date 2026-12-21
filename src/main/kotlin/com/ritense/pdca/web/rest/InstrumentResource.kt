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
import com.ritense.pdca.domain.PdcaUrn
import com.ritense.pdca.service.InstrumentLifecycleService
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.net.URI
import java.time.LocalDate
import java.util.UUID

/** The instrument dossier that manages an instrument, parsed from its product's aanvraag zaak. */
data class InstrumentDossierDto(val documentId: String, val caseDefinitionKey: String?, val url: String?)

/** One instrument of a plan for the plan tabs: its product, the subdoel that lists it and its overlay row. */
data class PlanInstrumentDto(
    val uuid: UUID,
    val naam: String?,
    val status: String?,
    val startDatum: LocalDate?,
    val eindDatum: LocalDate?,
    val producttypeUuid: UUID?,
    val producttypeCode: String?,
    val producttypeNaam: String?,
    val subdoelUuid: UUID,
    val uren: Int?,
    val dossier: InstrumentDossierDto?,
    val details: InstrumentDetails?
)

/**
 * The instruments of a plan in one call (ARCHITECTURE §6.2): the products
 * its subdoelen list in Open Product, joined with their overlay rows, so
 * the bundles need no product reads of their own.
 */
@RestController
@RequestMapping("/api/v1/pdca", produces = [MediaType.APPLICATION_JSON_VALUE])
class InstrumentResource(private val instrumentLifecycleService: InstrumentLifecycleService) {

    @GetMapping("/instrumenten")
    fun list(@RequestParam(name = "planUuid") planUuid: UUID): List<PlanInstrumentDto> =
        instrumentLifecycleService.instrumenten(planUuid).map { it.toDto() }

    companion object {
        fun InstrumentLifecycleService.PlanInstrument.toDto() = PlanInstrumentDto(
            uuid = product.uuid,
            naam = product.naam,
            status = product.status,
            startDatum = product.startDatum,
            eindDatum = product.eindDatum,
            producttypeUuid = product.producttype?.uuid,
            producttypeCode = product.producttype?.code,
            producttypeNaam = product.producttype?.naam,
            subdoelUuid = subdoelUuid,
            uren = product.uren,
            dossier = dossierVan(product.aanvraagZaakUrn, product.aanvraagZaakUrl),
            details = details
        )

        /**
         * The dossier of an aanvraag zaak: the documentId from its URN and the
         * case definition key from its GZAC url (`…/cases/<key>/document/<id>`).
         */
        fun dossierVan(urn: String?, url: String?): InstrumentDossierDto? {
            val documentId = PdcaUrn.parse(urn)?.dossier() ?: return null
            val segmenten = url?.let { runCatching { URI(it).path }.getOrNull() }?.split('/').orEmpty()
            val index = segmenten.indexOf("cases")
            val caseDefinitionKey = segmenten.getOrNull(index + 1)?.takeIf { index >= 0 && segmenten.getOrNull(index + 2) == "document" }
            return InstrumentDossierDto(documentId, caseDefinitionKey, url)
        }
    }
}
