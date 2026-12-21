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

import com.fasterxml.jackson.annotation.JsonAnyGetter
import com.fasterxml.jackson.annotation.JsonAnySetter
import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.PropertyNamingStrategies
import com.fasterxml.jackson.databind.annotation.JsonNaming
import java.time.LocalDate
import java.util.UUID

/**
 * A producttype from Open Product (Producttypen API v1). The fields the app
 * uses are typed; every other field of the register object is kept in
 * [other], so a start recipe (ARCHITECTURE §6.2) can map any producttype field.
 */
data class ProductType(
    val uuid: UUID,
    val code: String? = null,
    val naam: String? = null,
    val parameters: List<Parameter> = emptyList(),
    /** The product statuses this producttype allows; an instrument needs gereed, actief, verlopen and ingetrokken. */
    @JsonProperty("toegestane_statussen")
    val toegestaneStatussen: List<String> = emptyList()
) {
    @get:JsonAnyGetter
    @field:JsonAnySetter
    val other: MutableMap<String, Any?> = linkedMapOf()

    /** The value of the producttype parameter with this name, if any. */
    fun parameter(naam: String): String? = parameters.firstOrNull { it.naam == naam }?.waarde
}

@JsonIgnoreProperties(ignoreUnknown = true)
data class Parameter(val naam: String? = null, val waarde: String? = null)

/**
 * An actie of a producttype. Open Product types its acties: [type] is `dmn`,
 * `api` or `formulier`; [method] (`post` or `get`) belongs to an `api`
 * actie; [url] is where the actie leads (its `direct_url`: the API an `api`
 * actie calls, the form of a `formulier` actie); [mapping] is its variable
 * mapping in the shape Open Product validates for that type. The
 * StartInstrument actie is read as the start recipe (ARCHITECTURE §6.2).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class Actie(
    val uuid: UUID? = null,
    val naam: String? = null,
    val type: String? = null,
    val method: String? = null,
    val url: String? = null,
    val mapping: JsonNode? = null
)

/**
 * Product status in Open Product, as an instrument status: [GEREED] is
 * gepland, [ACTIEF] gestart, [VERLOPEN] afgerond, [INGETROKKEN] afgebroken.
 * Open Product itself moves a product to actief on its start_datum and to
 * verlopen on its eind_datum.
 */
object ProductStatus {
    const val GEREED = "gereed"
    const val ACTIEF = "actief"
    const val VERLOPEN = "verlopen"
    const val INGETROKKEN = "ingetrokken"

    /** The states in which an instrument still runs (or is about to). */
    val LOPEND = setOf(GEREED, ACTIEF)

    /** The statuses an instrument producttype must allow. */
    val INSTRUMENT = listOf(GEREED, ACTIEF, VERLOPEN, INGETROKKEN)
}

/** A product owner: a person by bsn (the only kind the app writes). */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_EMPTY)
data class Eigenaar(val bsn: String? = null, val klantnummer: String? = null)

/** A producttype as embedded in a product. */
@JsonIgnoreProperties(ignoreUnknown = true)
data class ProductTypeRef(val uuid: UUID, val code: String? = null, val naam: String? = null)

/**
 * A product of Open Product (Producten API v1, snake_case on the wire): an
 * instrument of a plan. [aanvraagZaakUrn] is the instrument dossier that
 * manages it (`PdcaUrn.dossier`); [verbruiksobject] holds the hours spent
 * (`{"uren": n}`).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
data class Product(
    val uuid: UUID,
    val url: String? = null,
    val naam: String? = null,
    val status: String? = null,
    val startDatum: LocalDate? = null,
    val eindDatum: LocalDate? = null,
    val producttype: ProductTypeRef? = null,
    val eigenaren: List<Eigenaar> = emptyList(),
    val aanvraagZaakUrn: String? = null,
    val aanvraagZaakUrl: String? = null,
    val verbruiksobject: Map<String, Any?>? = null
) {
    @get:JsonIgnore
    val isLopend: Boolean get() = status in ProductStatus.LOPEND

    @get:JsonIgnore
    val uren: Int? get() = (verbruiksobject?.get("uren") as? Number)?.toInt()
}

/** A new product; absent optional fields are left out of the request. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
data class NewProduct(
    val producttypeUuid: UUID,
    val naam: String,
    val status: String,
    val startDatum: LocalDate? = null,
    val eigenaren: List<Eigenaar>,
    val aanvraagZaakUrn: String,
    val aanvraagZaakUrl: String
)

/** A partial product update; absent fields stay as they are. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
data class ProductPatch(
    val status: String? = null,
    val startDatum: LocalDate? = null,
    val eindDatum: LocalDate? = null,
    val verbruiksobject: Map<String, Any?>? = null
)
