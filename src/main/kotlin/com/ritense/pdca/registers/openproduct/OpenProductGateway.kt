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

package com.ritense.pdca.registers.openproduct

import com.fasterxml.jackson.databind.ObjectMapper
import com.ritense.pdca.config.PdcaProperties
import com.ritense.pdca.registers.Register
import com.ritense.pdca.registers.RegisterGateway
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.util.UUID

/**
 * Open Product for the backend's services: producttypen and acties (Producttypen
 * API v1) and the instrument products (Producten API v1); see [RegisterGateway].
 */
@Component
class OpenProductGateway(
    openProductRestClient: RestClient,
    objectMapper: ObjectMapper,
    properties: PdcaProperties
) : RegisterGateway(Register.OPENPRODUCT, openProductRestClient, objectMapper, properties.registers.maxPages) {

    fun getProducttype(uuid: UUID): ProductType =
        get(uri("producttypen", uuid), ProductType::class.java, "producttype $uuid")

    /**
     * The producttype with this code. The `code` query narrows the listing
     * where Open Product supports it; the match on `code` itself decides.
     */
    fun findProducttypeByCode(code: String): ProductType? = findInList(
        uri("producttypen", query = mapOf("code" to code)), ProductType::class.java, "producttypen"
    ) { it.code == code }

    /** The acties of a producttype (server-side filter on the producttype). */
    fun listActies(producttypeUuid: UUID): List<Actie> = list(
        uri("acties", query = mapOf("producttype__uuid" to producttypeUuid)), Actie::class.java,
        "acties van producttype $producttypeUuid"
    )

    fun getProduct(uuid: UUID): Product = get(uri("producten", uuid), Product::class.java, "product $uuid")

    fun findProduct(uuid: UUID): Product? = find(uri("producten", uuid), Product::class.java, "product $uuid")

    fun createProduct(product: NewProduct): Product = post(uri("producten"), product, Product::class.java, "nieuw product")

    fun patchProduct(uuid: UUID, patch: ProductPatch) = patch(uri("producten", uuid), patch, "product $uuid")

    /** The product requested by this dossier (server-side filter on `aanvraag_zaak_urn`): what makes a retry safe. */
    fun findProductByAanvraagZaak(dossierUrn: String): Product? = list(
        uri("producten", query = mapOf("aanvraag_zaak_urn" to dossierUrn)), Product::class.java, "product van $dossierUrn"
    ).firstOrNull { it.aanvraagZaakUrn == dossierUrn }
}
