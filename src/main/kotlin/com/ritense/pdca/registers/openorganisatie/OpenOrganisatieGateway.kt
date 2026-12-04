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

package com.ritense.pdca.registers.openorganisatie

import com.fasterxml.jackson.databind.ObjectMapper
import com.ritense.pdca.config.PdcaProperties
import com.ritense.pdca.registers.Register
import com.ritense.pdca.registers.RegisterGateway
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.util.UUID

/**
 * Open Organisatie (Organisatie API v0) for the backend's services; see
 * [RegisterGateway]. Read-only. The API filters medewerkers on nothing the
 * app can use (no name or e-mail filter), so the listings are read whole,
 * in the largest pages the register allows, and searched by
 * `MedewerkerService`.
 */
@Component
class OpenOrganisatieGateway(
    openOrganisatieRestClient: RestClient,
    objectMapper: ObjectMapper,
    properties: PdcaProperties
) : RegisterGateway(Register.OPENORGANISATIE, openOrganisatieRestClient, objectMapper, properties.registers.maxPages) {

    /** Every medewerker, with its functies embedded. */
    fun listMedewerkers(): List<Medewerker> =
        list(uri("medewerkers", query = mapOf("pageSize" to PAGE_SIZE)), Medewerker::class.java, "medewerkers")

    /** The medewerker, or null when Open Organisatie does not know it. */
    fun findMedewerker(uuid: UUID): Medewerker? = find(uri("medewerkers", uuid), Medewerker::class.java, "medewerker $uuid")

    /** Every organisatorische eenheid with the functies that belong to it. */
    fun listOrganisatorischeEenheden(): List<OrganisatorischeEenheid> = list(
        uri("organisatorische-eenheid", query = mapOf("pageSize" to PAGE_SIZE)),
        OrganisatorischeEenheid::class.java, "organisatorische eenheden"
    )

    private companion object {
        /** The largest page the register serves. */
        const val PAGE_SIZE = 500
    }
}
