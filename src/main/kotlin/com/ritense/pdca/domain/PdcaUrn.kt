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

package com.ritense.pdca.domain

import java.util.UUID

/**
 * The URNs this app mints for cross-register references:
 * `urn:pdca:<component>:<resource>:<id>`, one [Kind] per reference. The one
 * place that formats and parses them (the frontend mirror is
 * `frontend/src/shared/urn.ts`). The formats are stored in the registers and
 * never change.
 *
 * A dossier URN's id is `uuid:<documentId>`, the form Open Product requires
 * of an `aanvraag_zaak_urn`; the case definition of the dossier is GZAC's to
 * tell.
 */
data class PdcaUrn(val kind: Kind, val id: String) {

    enum class Kind(val component: String, val resource: String) {
        /** An inwoner as plan subject (display and verzoek data): the bsn. */
        PERSOON("brp", "persoon"),

        /** `subject.ruimtelijkObject` of a plan about an object: the object id. */
        OBJECT("objecten", "object"),

        /** `subject.klant` of a plan about an inwoner: the bsn. */
        KLANT("openklant", "klant"),

        /** `plan.eigenaar`: the casemanager, a medewerker of Open Organisatie, by uuid ([medewerker]). */
        MEDEWERKER("openorganisatie", "medewerker"),

        /** A requested or planned instrument: the producttype code in Open Product. */
        PRODUCTTYPE("openproduct", "producttype"),

        /** `subdoel.producten`: an instrument, a product in Open Product, by uuid. */
        PRODUCT("openproduct", "product"),

        /** `subdoeltype.facetten`: a `doelcategorie` facet value in Open Product, by uuid. */
        FACETWAARDE("openproduct", "facetwaarde"),

        /** `plan.contactmomenten`, `evaluatie.contactmoment`: a klantcontact in Open Klant, by uuid. */
        CONTACTMOMENT("openklant", "klantcontact"),

        /** `product.aanvraag_zaak_urn`, `plan.tsaverwijzing`: a GZAC dossier, `uuid:<documentId>`. */
        DOSSIER("gzac", "dossier")
    }

    override fun toString(): String = "$PREFIX${kind.component}:${kind.resource}:$id"

    /** The documentId of a dossier URN; null for any other kind. */
    fun dossier(): String? {
        if (kind != Kind.DOSSIER || !id.startsWith(DOSSIER_ID_PREFIX)) return null
        return id.removePrefix(DOSSIER_ID_PREFIX).takeIf { it.isNotEmpty() }
    }

    /** The uuid of a product, facetwaarde or contactmoment URN; null when the id is no uuid. */
    fun uuid(): UUID? = try {
        UUID.fromString(id)
    } catch (e: IllegalArgumentException) {
        null
    }

    companion object {
        const val PREFIX = "urn:pdca:"
        private const val DOSSIER_ID_PREFIX = "uuid:"

        fun persoon(bsn: String) = PdcaUrn(Kind.PERSOON, bsn)
        fun registerObject(objectId: String) = PdcaUrn(Kind.OBJECT, objectId)
        fun klant(bsn: String) = PdcaUrn(Kind.KLANT, bsn)
        fun producttype(code: String) = PdcaUrn(Kind.PRODUCTTYPE, code)
        fun product(uuid: UUID) = PdcaUrn(Kind.PRODUCT, uuid.toString())
        fun facetwaarde(uuid: UUID) = PdcaUrn(Kind.FACETWAARDE, uuid.toString())
        fun contactmoment(uuid: UUID) = PdcaUrn(Kind.CONTACTMOMENT, uuid.toString())
        fun dossier(documentId: String) = PdcaUrn(Kind.DOSSIER, "$DOSSIER_ID_PREFIX$documentId")

        /**
         * The Open Plan eigenaar reference for a casemanager: the uuid of
         * the medewerker in Open Organisatie
         * (`urn:pdca:openorganisatie:medewerker:<uuid>`); empty when the plan
         * has none.
         */
        fun medewerker(medewerkerUuid: UUID?): String =
            medewerkerUuid?.let { PdcaUrn(Kind.MEDEWERKER, it.toString()).toString() } ?: ""

        /** Parses a URN this app minted; null for anything else (or an empty id). */
        fun parse(value: String?): PdcaUrn? {
            if (value == null || !value.startsWith(PREFIX)) return null
            val rest = value.removePrefix(PREFIX)
            val component = rest.substringBefore(':', "")
            val resource = rest.substringAfter(':', "").substringBefore(':', "")
            val id = rest.substringAfter(':', "").substringAfter(':', "")
            val kind = Kind.entries.firstOrNull { it.component == component && it.resource == resource } ?: return null
            return if (id.isEmpty()) null else PdcaUrn(kind, id)
        }
    }
}
