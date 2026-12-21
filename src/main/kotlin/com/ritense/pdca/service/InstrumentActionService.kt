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
import com.ritense.pdca.domain.SubjectSoort
import com.ritense.pdca.registers.RegisterException
import com.ritense.pdca.registers.RegisterFailure
import com.ritense.pdca.registers.openplan.DoelPatch
import com.ritense.pdca.registers.openplan.DoelStatus
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.PlanStatus
import com.ritense.pdca.registers.openplan.Subdoel
import com.ritense.pdca.registers.openplan.UrnRef
import com.ritense.pdca.registers.openproduct.Eigenaar
import com.ritense.pdca.registers.openproduct.NewProduct
import com.ritense.pdca.registers.openproduct.OpenProductGateway
import com.ritense.pdca.registers.openproduct.ProductPatch
import com.ritense.pdca.registers.openproduct.ProductStatus
import com.ritense.pdca.repository.InstrumentDetailsRepository
import com.ritense.pdca.repository.PlanDetailsRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

/**
 * The instrumenten side of the plugin actions: this is how the instrument
 * dossier (`instrument-verzoek`, ARCHITECTURE §6.2) manages its instrument,
 * a product in Open Product. The app creates nothing when a product is
 * requested — the dossier decides when the instrument comes into existence
 * and how it ends.
 *
 *  - aanmaak-instrument: creates the product for the plan's subject, with
 *    the calling dossier as its `aanvraag_zaak` (URN and address), lists its
 *    product URN in the subdoel's `producten` and returns the product uuid as
 *    `instrumentUuid` (the declared output, the result channel of the action
 *    response), so the dossier can use it later on. Retry-safe: the product
 *    whose aanvraag zaak is this dossier is used instead of creating a
 *    second one, and the subdoel lists it once.
 *  - update-instrument: ends the product as verlopen (afgerond, the
 *    resultaat in the overlay) or ingetrokken (geannuleerd) and stores an
 *    optional toelichting in the PDCA overlay. Retry-safe: a product already
 *    in the requested end state is a success without a second write.
 *
 * Both start the subdoel along with the instrument
 * ([InstrumentLifecycleService.startSubdoel]). A refusal is a
 * [PluginActionException] (422); a register or GZAC that is temporarily
 * unavailable is a retryable one (503), so the job executor's retry, or an
 * incident retry, can complete the step. The registers are written first
 * and the overlay row afterwards, outside any transaction around the HTTP
 * calls.
 */
@Service
class InstrumentActionService(
    private val instrumentDetailsRepository: InstrumentDetailsRepository,
    private val planDetailsRepository: PlanDetailsRepository,
    private val openPlanGateway: OpenPlanGateway,
    private val openProductGateway: OpenProductGateway,
    private val planStructuur: PlanStructuur,
    private val gzacClient: GzacClient,
    private val instrumentLifecycleService: InstrumentLifecycleService,
    private val transactionTemplate: TransactionTemplate
) {

    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        /** Start status of an instrument that starts right away (product actief). */
        const val STATUS_ACTIEF = "actief"

        /** Start status of an instrument that starts later (product gereed). */
        const val STATUS_GEPLAND = "gepland"

        /** End statuses of update-instrument. */
        const val STATUS_AFGEROND = "afgerond"
        const val STATUS_GEANNULEERD = "geannuleerd"
    }

    /**
     * Plugin action aanmaak-instrument. Properties: doelUuid (required: the
     * subdoel), titel (required: the product naam), product (required:
     * producttype URN), status (optional: `actief`, the default, or
     * `gepland`), startdatum (optional ISO date, the planned start from the
     * verzoek; today when absent), planUuid (optional; otherwise the
     * subdoel's plan). The calling dossier ([documentId] of the action call)
     * becomes the product's aanvraag zaak. A gepland instrument is gereed,
     * with its startdatum when that lies ahead (Open Product starts it on
     * that day). Refused when the subdoel no longer runs or the plan is not
     * vastgesteld. Returns {"instrumentUuid": "<product uuid>"} as declared
     * output (result channel).
     */
    fun handleAanmaakInstrument(properties: Map<String, Any?>, documentId: String?): Map<String, Any?> {
        val subdoelUuid = requiredUuid(properties, "doelUuid")
        val titel = (properties["titel"] as? String)?.trim()?.takeIf { it.isNotBlank() }
            ?: throw PluginActionException("TITEL_ONTBREEKT", "Property 'titel' ontbreekt of is leeg")
        val productUrn = PdcaUrn.parse(properties["product"] as? String)?.takeIf { it.kind == PdcaUrn.Kind.PRODUCTTYPE }
            ?: throw PluginActionException("PRODUCT_ONTBREEKT", "Property 'product' ontbreekt of is geen producttype-URN")
        val gewensteStatus = (properties["status"] as? String)?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: STATUS_ACTIEF
        if (gewensteStatus != STATUS_ACTIEF && gewensteStatus != STATUS_GEPLAND) {
            throw PluginActionException("STATUS_ONGELDIG", "Onbekende startstatus '$gewensteStatus' (verwacht: actief of gepland)")
        }
        val vandaag = LocalDate.now()
        val startdatum = (properties["startdatum"] as? String)?.trim()?.takeIf { it.isNotBlank() }?.let { tekst ->
            runCatching { LocalDate.parse(tekst.take(10)) }.getOrNull()
                ?: throw PluginActionException("STARTDATUM_ONGELDIG", "Startdatum '$tekst' is geen geldige datum (jjjj-mm-dd)")
        } ?: vandaag
        val dossierId = documentId?.takeIf { it.isNotBlank() }
            ?: throw PluginActionException("DOSSIER_ONTBREEKT", "De actie heeft geen aanroepend dossier")
        val dossierUrn = PdcaUrn.dossier(dossierId).toString()

        val subdoel = registerCall { openPlanGateway.findSubdoel(subdoelUuid) }
            ?: throw PluginActionException("DOEL_ONBEKEND", "Subdoel $subdoelUuid bestaat niet (meer) in Open Plan")
        val planUuid = optionalUuid(properties, "planUuid") ?: registerCall { planStructuur.planVanDoel(subdoelUuid) }
            ?: throw PluginActionException("PLAN_ONBEKEND", "Subdoel $subdoelUuid hoort bij geen plan")

        // Retry-safe: the job executor retries this step, and a lost answer
        // must not lead to a second product for the same dossier.
        val bestaand = registerCall { openProductGateway.findProductByAanvraagZaak(dossierUrn) }
        val product = if (bestaand != null) {
            log.info("aanmaak-instrument: {} already has product {}; continued with it", dossierUrn, bestaand.uuid)
            bestaand
        } else {
            requireLopend(subdoel, planUuid)
            val producttype = registerCall { openProductGateway.findProducttypeByCode(productUrn.id) }
                ?: throw PluginActionException("PRODUCTTYPE_ONBEKEND", "Open Product kent producttype '${productUrn.id}' niet")
            val gepland = gewensteStatus == STATUS_GEPLAND
            registerCall {
                openProductGateway.createProduct(
                    NewProduct(
                        producttypeUuid = producttype.uuid,
                        naam = titel,
                        status = if (gepland) ProductStatus.GEREED else ProductStatus.ACTIEF,
                        startDatum = if (gepland) startdatum.takeIf { it.isAfter(vandaag) } else minOf(startdatum, vandaag),
                        eigenaren = listOf(Eigenaar(bsn = eigenaarBsn(planUuid))),
                        aanvraagZaakUrn = dossierUrn,
                        aanvraagZaakUrl = dossierUrl(dossierId)
                    )
                )
            }.also { log.info("aanmaak-instrument: created product '{}' ({}) for subdoel {} from {}", titel, it.uuid, subdoelUuid, dossierUrn) }
        }

        val bijgewerkt = koppel(subdoel, product.uuid)
        registreer(product.uuid, planUuid)
        if (product.status == ProductStatus.ACTIEF) {
            registerCall { instrumentLifecycleService.startSubdoel(bijgewerkt, product.uuid) }
        }
        return mapOf("instrumentUuid" to product.uuid.toString())
    }

    /**
     * Plugin action update-instrument. Properties: instrumentUuid (required:
     * the product), status (required: afgerond or geannuleerd), resultaat
     * (optional; behaald/gefaald, defaults to behaald for afgerond),
     * toelichting (optional — stored in the PDCA overlay:
     * effectiviteitToelichting for afgerond, afbreekReden for geannuleerd),
     * planUuid (optional; otherwise the instrument's plan). An afgerond
     * product is verlopen from today (the date left out when the product
     * started today: Open Product wants an end after the start), a
     * geannuleerd one ingetrokken. A product already in the requested end
     * state is left as it is (a retry); one that ended otherwise is refused.
     */
    fun handleUpdateInstrument(properties: Map<String, Any?>) {
        val productUuid = requiredUuid(properties, "instrumentUuid")
        val status = (properties["status"] as? String)?.trim()?.lowercase()
            ?: throw PluginActionException("STATUS_ONTBREEKT", "Property 'status' ontbreekt")
        if (status !in setOf(STATUS_AFGEROND, STATUS_GEANNULEERD)) {
            throw PluginActionException(
                "STATUS_ONGELDIG",
                "Onbekende status '$status' (verwacht: afgerond of geannuleerd)"
            )
        }
        val resultaat = (properties["resultaat"] as? String)?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
        if (status == STATUS_AFGEROND && resultaat != null && resultaat !in InstrumentLifecycleService.RESULTATEN) {
            throw PluginActionException("RESULTAAT_ONGELDIG", "Onbekend resultaat '$resultaat' (verwacht: behaald of gefaald)")
        }
        val toelichting = (properties["toelichting"] as? String)?.takeIf { it.isNotBlank() }

        val product = registerCall { openProductGateway.findProduct(productUuid) }
            ?: throw PluginActionException("INSTRUMENT_ONBEKEND", "Instrument $productUuid bestaat niet (meer) in Open Product")
        val planUuid = optionalUuid(properties, "planUuid") ?: registerCall { instrumentLifecycleService.planVan(productUuid) }
            ?: throw PluginActionException("PLAN_ONBEKEND", "Instrument $productUuid hoort bij geen plan")
        val doel = if (status == STATUS_AFGEROND) ProductStatus.VERLOPEN else ProductStatus.INGETROKKEN

        if (product.status == doel) {
            log.info("update-instrument: {} is already {}; nothing to change", productUuid, doel)
        } else {
            if (!product.isLopend) {
                throw PluginActionException(
                    "INSTRUMENT_NIET_ACTIEF",
                    "Instrument '${product.naam ?: productUuid}' is al ${product.status ?: "beëindigd"} " +
                        "en kan niet meer worden ${if (status == STATUS_AFGEROND) "afgerond" else "geannuleerd"}"
                )
            }
            val vandaag = LocalDate.now()
            registerCall {
                openProductGateway.patchProduct(
                    productUuid,
                    ProductPatch(
                        status = doel,
                        eindDatum = vandaag.takeIf { doel == ProductStatus.VERLOPEN && (product.startDatum == null || it.isAfter(product.startDatum)) }
                    )
                )
            }
            log.info("update-instrument: $productUuid -> $doel${resultaat?.let { " ($it)" } ?: ""}")
        }
        if (status == STATUS_AFGEROND) {
            registerCall { instrumentLifecycleService.subdoelVan(productUuid) }?.let { subdoel ->
                registerCall { instrumentLifecycleService.startSubdoel(subdoel, productUuid) }
            }
        }
        transactionTemplate.executeWithoutResult {
            val details = instrumentDetailsRepository.findById(productUuid).orElse(null)
                ?: InstrumentDetails(instrumentUuid = productUuid, planUuid = planUuid)
            if (status == STATUS_AFGEROND) {
                details.resultaat = resultaat ?: InstrumentLifecycleService.RESULTAAT_BEHAALD
                toelichting?.let { details.effectiviteitToelichting = it }
            } else {
                toelichting?.let { details.afbreekReden = it }
            }
            details.updatedAt = LocalDateTime.now()
            instrumentDetailsRepository.save(details)
        }
    }

    /** The subdoel and its plan must still run before an instrument is added under it. */
    private fun requireLopend(subdoel: Subdoel, planUuid: UUID) {
        if (subdoel.status != null && subdoel.status !in DoelStatus.LOPEND) {
            throw PluginActionException(
                "DOEL_NIET_ACTIEF",
                "Subdoel '${subdoel.naam ?: subdoel.uuid}' is ${subdoel.status}; er wordt geen instrument meer onder aangemaakt"
            )
        }
        val plan = registerCall { openPlanGateway.getPlan(planUuid) }
        if (plan.status != PlanStatus.VASTGESTELD) {
            throw PluginActionException(
                "PLAN_NIET_ACTIEF",
                "Plan '${plan.naam ?: plan.uuid}' is ${plan.status}; er wordt alleen in een vastgesteld plan een instrument aangemaakt"
            )
        }
    }

    /** Lists the product URN in the subdoel's `producten`, once (read-modify-write on a fresh read); returns the subdoel. */
    private fun koppel(subdoel: Subdoel, productUuid: UUID): Subdoel {
        val urn = PdcaUrn.product(productUuid).toString()
        val actueel = registerCall { openPlanGateway.getSubdoel(subdoel.uuid) }
        if (actueel.producten.none { it.urn == urn }) {
            registerCall { openPlanGateway.patchSubdoel(subdoel.uuid, DoelPatch(producten = actueel.producten + UrnRef(urn))) }
            log.info("Product {} listed under subdoel {}", productUuid, subdoel.uuid)
        }
        return actueel
    }

    /** The overlay row of a new instrument, so its plan is known without a register walk. */
    private fun registreer(productUuid: UUID, planUuid: UUID) {
        transactionTemplate.executeWithoutResult {
            if (instrumentDetailsRepository.findById(productUuid).isEmpty) {
                instrumentDetailsRepository.save(InstrumentDetails(instrumentUuid = productUuid, planUuid = planUuid))
            }
        }
    }

    /** The product owner: the inwoner of a persoon plan, the administrative contact person of an object plan. */
    private fun eigenaarBsn(planUuid: UUID): String {
        val details = planDetailsRepository.findById(planUuid).orElse(null)
            ?: throw PluginActionException("PLAN_ONBEKEND", "Plan $planUuid heeft geen PDCA-gegevens")
        return if (details.subjectType == SubjectSoort.PERSON) details.subjectSleutel else PlanIntakeService.OBJECT_CONTACT_BSN
    }

    /** The calling dossier's address in GZAC, from its case definition and id. */
    private fun dossierUrl(documentId: String): String = try {
        gzacClient.dossierUrl(gzacClient.documentDefinitionName(documentId), documentId)
    } catch (e: ResponseStatusException) {
        throw PluginActionException(
            "DOSSIER_ONBEREIKBAAR",
            "Het aanroepende dossier $documentId is niet op te halen in GZAC: ${e.reason}",
            retryable = true
        )
    }

    /** Register failures: a refusal is final (422), an outage or unexpected answer may pass (503, retried). */
    private fun <T> registerCall(call: () -> T): T = try {
        call()
    } catch (e: RegisterException) {
        val melding = e.reason ?: "${e.register.displayName}-aanroep mislukt"
        when (e.failure) {
            RegisterFailure.NOT_FOUND, RegisterFailure.REJECTED -> throw PluginActionException("REGISTER_WEIGERT", melding)
            RegisterFailure.UNAVAILABLE, RegisterFailure.FAILED ->
                throw PluginActionException("REGISTER_ONBEREIKBAAR", melding, retryable = true)
        }
    }

    private fun requiredUuid(properties: Map<String, Any?>, key: String): UUID {
        val raw = properties[key] as? String
            ?: throw PluginActionException(
                "${key.uppercase()}_ONTBREEKT", "Property '$key' ontbreekt of is geen tekst"
            )
        return try {
            UUID.fromString(raw.trim())
        } catch (e: IllegalArgumentException) {
            throw PluginActionException("${key.uppercase()}_ONGELDIG", "Property '$key' is geen uuid: '$raw'")
        }
    }

    /** An optional uuid property; an unparseable value counts as absent. */
    private fun optionalUuid(properties: Map<String, Any?>, key: String): UUID? =
        (properties[key] as? String)?.let {
            try { UUID.fromString(it.trim()) } catch (e: IllegalArgumentException) { null }
        }
}
