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

package com.ritense.pdca.registers

/**
 * The registers the app uses. Each one is reached only through GZAC's
 * contract broker ([contract], served by the external plugin [key] on a
 * plugin host); the app holds no register URL or token. [apiPath] is the
 * register API the contract covers, [resourceApiPaths] the resources it
 * serves from another API of the same register; [key] is also the prefix of
 * the register proxy (`/<key>/...`, reached through `/data`) for the
 * registers the frontend reads.
 */
enum class Register(
    val key: String,
    val displayName: String,
    val contract: String,
    val apiPath: String,
    val resourceApiPaths: Map<String, String> = emptyMap()
) {
    OPENPLAN("openplan", "Open Plan", "nl.ritense.openplan@4", "/plannen/api/v1"),

    /** Open Product: the producttypen catalog, and the producten that are the instruments of a plan (ARCHITECTURE §6.2). */
    OPENPRODUCT(
        "openproduct", "Open Product", "nl.ritense.openproduct@3", "/producttypen/api/v1",
        mapOf("producten" to "/producten/api/v1")
    ),
    OPENKLANT("openklant", "Open Klant", "nl.ritense.openklant@2", "/klantinteracties/api/v1"),

    /** Open Organisatie, the medewerkers a plan's betrokkenen refer to (ARCHITECTURE §6.9); backend only. */
    OPENORGANISATIE("openorganisatie", "Open Organisatie", "nl.ritense.openorganisatie@1", "/organisatie/api/v0"),

    /** The Objecten API that holds the verzoeken (product requests, ARCHITECTURE §6.2); backend only. */
    OBJECTEN("objecten", "Objecten API", "nl.ritense.objecten@2", "/api/v2");

    /** The API path [resource] lives under. */
    fun apiPathOf(resource: String): String = resourceApiPaths[resource] ?: apiPath

    /** Placeholder base URL of the register's RestClient; only path and query count. */
    val contractBaseUrl: String
        get() = "http://$key.contract"
}
