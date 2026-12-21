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

import com.ritense.pdca.domain.InstrumentDetails
import com.ritense.pdca.domain.PdcaUrn
import com.ritense.pdca.registers.openplan.DoelPatch
import com.ritense.pdca.registers.openplan.DoelStatus
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.REDEN_WIJZIGEN
import com.ritense.pdca.registers.openplan.Subdoel
import com.ritense.pdca.registers.openproduct.OpenProductGateway
import com.ritense.pdca.registers.openproduct.Product
import com.ritense.pdca.registers.openproduct.ProductPatch
import com.ritense.pdca.registers.openproduct.ProductStatus
import com.ritense.pdca.repository.InstrumentDetailsRepository
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate
import java.util.UUID

/**
 * The instruments of a plan and the rule that ties them to their subdoel
 * (ARCHITECTURE §6.2, §6.3). An instrument is a product in Open Product,
 * listed by its product URN in `subdoel.producten`; its status is the
 * product status (gereed = gepland, actief = gestart, verlopen = afgerond,
 * ingetrokken = afgebroken).
 *
 *  - **A subdoel starts with its first started instrument.** Whenever an
 *    instrument is created as actief or started, its subdoel becomes
 *    gestart when it is still gepland ([startSubdoel]); the plugin actions,
 *    the plan page and the reconciliation of products Open Product started
 *    on their start_datum ([startGeactiveerde]) all come through here.
 *  - **One owner per instrument.** Every instrument is created by its
 *    instrument dossier (the product's `aanvraag_zaak_urn`) and ended only
 *    there. The plan page may start a gereed instrument early.
 */
@Service
class InstrumentLifecycleService(
    private val openPlanGateway: OpenPlanGateway,
    private val openProductGateway: OpenProductGateway,
    private val instrumentDetailsRepository: InstrumentDetailsRepository,
    private val planStructuur: PlanStructuur
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** An instrument of a plan: the product, the subdoel that lists it and the overlay row, if any. */
    data class PlanInstrument(val product: Product, val subdoelUuid: UUID, val details: InstrumentDetails?)

    /** A subdoel moved from gepland to gestart, for the evaluation record of the caller. */
    data class GestartSubdoel(val uuid: UUID, val titel: String?)

    /** Outcome of a lifecycle step on the plan page: the subdoel that started along with it. */
    data class Resultaat(val gestarteSubdoelen: List<GestartSubdoel> = emptyList())

    /** The instruments of a plan: the products its subdoelen list, with their overlay rows. */
    fun instrumenten(planUuid: UUID): List<PlanInstrument> = instrumentenVan(planUuid, planStructuur.subdoelen(planUuid))

    /** The instruments of [subdoelen] of plan [planUuid]; a product Open Product no longer knows is left out. */
    fun instrumentenVan(planUuid: UUID, subdoelen: List<Subdoel>): List<PlanInstrument> {
        val details = instrumentDetailsRepository.findByPlanUuid(planUuid).associateBy { it.instrumentUuid }
        return subdoelen.flatMap { subdoel ->
            productUuids(subdoel).mapNotNull { uuid ->
                openProductGateway.findProduct(uuid)?.let { PlanInstrument(it, subdoel.uuid, details[uuid]) }
            }
        }
    }

    /**
     * Starts a gereed instrument early: the product becomes actief from today
     * and its subdoel starts along with it. An instrument that is actief
     * already only gets its subdoel started (a retry); one that has ended is
     * refused.
     */
    fun starten(productUuid: UUID): Resultaat {
        val product = openProductGateway.findProduct(productUuid)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Instrument niet gevonden in Open Product")
        when (product.status) {
            ProductStatus.ACTIEF -> {}
            ProductStatus.GEREED -> openProductGateway.patchProduct(
                productUuid, ProductPatch(status = ProductStatus.ACTIEF, startDatum = LocalDate.now())
            )
            else -> throw ResponseStatusException(
                HttpStatus.CONFLICT, "Alleen een gepland instrument kan worden gestart (status in Open Product: ${product.status})"
            )
        }
        val subdoel = subdoelVan(productUuid)
        return Resultaat(listOfNotNull(subdoel?.let { startSubdoel(it, product.uuid) }))
    }

    /**
     * Moves [subdoel] from gepland to gestart (from today); a subdoel in any
     * other status is left alone. Returns the subdoel when it started.
     */
    fun startSubdoel(subdoel: Subdoel, productUuid: UUID? = null): GestartSubdoel? {
        if (subdoel.status != DoelStatus.GEPLAND) return null
        openPlanGateway.patchSubdoel(
            subdoel.uuid,
            DoelPatch(status = DoelStatus.GESTART, startdatum = LocalDate.now(), redenWijziging = REDEN_WIJZIGEN)
        )
        log.info("Subdoel {} started along with instrument {}", subdoel.uuid, productUuid)
        return GestartSubdoel(subdoel.uuid, subdoel.naam)
    }

    /**
     * Reconciliation of the products Open Product activated itself on their
     * start_datum: a subdoel still gepland whose product is actief starts.
     * Only plans with an instrument that has no resultaat yet are looked
     * at. Starting a subdoel is idempotent, so two instances running this
     * at once do no harm; a failing plan is retried on the next run.
     */
    @Scheduled(fixedDelayString = "PT5M", initialDelayString = "PT2M")
    fun startGeactiveerde() {
        instrumentDetailsRepository.findPlansMetOpenInstrumenten().forEach { planUuid ->
            try {
                val hoofddoel = planStructuur.hoofddoel(planUuid) ?: return@forEach
                openPlanGateway.listSubdoelen(hoofddoel.uuid, DoelStatus.GEPLAND)
                    .filter { subdoel ->
                        productUuids(subdoel).any { openProductGateway.findProduct(it)?.status == ProductStatus.ACTIEF }
                    }
                    .forEach { startSubdoel(it) }
            } catch (e: Exception) {
                log.warn("Started products of plan {} not reconciled, retried on the next run: {}", planUuid, e.message)
            }
        }
    }

    /** The subdoel that lists this product; null when none does. */
    fun subdoelVan(productUuid: UUID): Subdoel? =
        openPlanGateway.findSubdoelByProduct(PdcaUrn.product(productUuid).toString())

    /** The plan of an instrument: from its overlay row, else through the subdoel that lists it. */
    fun planVan(productUuid: UUID): UUID? =
        instrumentDetailsRepository.findById(productUuid).orElse(null)?.planUuid
            ?: subdoelVan(productUuid)?.let { planStructuur.planVanDoel(it.uuid) }

    companion object {
        const val RESULTAAT_BEHAALD = "behaald"
        const val RESULTAAT_GEFAALD = "gefaald"
        val RESULTATEN = setOf(RESULTAAT_BEHAALD, RESULTAAT_GEFAALD)

        /** The product uuids a subdoel lists (its `producten` URNs of kind product). */
        fun productUuids(subdoel: Subdoel): List<UUID> = subdoel.producten.mapNotNull { ref ->
            PdcaUrn.parse(ref.urn)?.takeIf { it.kind == PdcaUrn.Kind.PRODUCT }?.uuid()
        }
    }
}
