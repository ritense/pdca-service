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

import com.ritense.pdca.domain.DoelDetails
import com.ritense.pdca.domain.InstrumentDetails
import com.ritense.pdca.domain.PdcaUrn
import com.ritense.pdca.domain.PlanDetails
import com.ritense.pdca.domain.SubjectSoort
import com.ritense.pdca.registers.Register
import com.ritense.pdca.registers.RegisterErrors
import com.ritense.pdca.registers.openplan.DoelPatch
import com.ritense.pdca.registers.openplan.DoelStatus
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.Plan
import com.ritense.pdca.registers.openplan.PlanStatus
import com.ritense.pdca.registers.openplan.Subdoel
import com.ritense.pdca.registers.openplan.UrnRef
import com.ritense.pdca.registers.openproduct.Eigenaar
import com.ritense.pdca.registers.openproduct.NewProduct
import com.ritense.pdca.registers.openproduct.OpenProductGateway
import com.ritense.pdca.registers.openproduct.Product
import com.ritense.pdca.registers.openproduct.ProductPatch
import com.ritense.pdca.registers.openproduct.ProductStatus
import com.ritense.pdca.registers.openproduct.ProductType
import com.ritense.pdca.repository.DoelDetailsRepository
import com.ritense.pdca.repository.InstrumentDetailsRepository
import com.ritense.pdca.repository.PlanDetailsRepository
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InstrumentActionServiceTest {

    private val openPlan = mock(OpenPlanGateway::class.java)
    private val openProduct = mock(OpenProductGateway::class.java)
    private val gzacClient = mock(GzacClient::class.java)
    private val instrumentDetails = InMemoryRepository(InstrumentDetails::class, "instrumentUuid")
    private val planDetails = InMemoryRepository(PlanDetails::class, "planUuid")
    private val doelDetails = InMemoryRepository(DoelDetails::class, "doelUuid")
    private lateinit var service: InstrumentActionService

    private val planUuid = UUID.randomUUID()
    private val subdoelUuid = UUID.randomUUID()
    private val documentId = "6d3f6a52-3c1e-4b8e-9a51-0f1c2a7b9e10"
    private val dossierUrn = "urn:pdca:gzac:dossier:uuid:$documentId"
    private val dossierUrl = "http://gzac/cases/instrument-verzoek/document/$documentId"
    private val bsn = "999993653"
    private val jobcoaching = ProductType(UUID.randomUUID(), "JOBCOACHING", "Jobcoaching")
    private val vandaag = LocalDate.now()

    /** The subdoel as Open Plan holds it; a patch of its producten is applied, so a fresh read sees it. */
    private var subdoel = Subdoel(uuid = subdoelUuid, naam = "Werk vinden", status = DoelStatus.GEPLAND)

    @BeforeEach
    fun setUp() {
        val transactions = noOpTransactions()
        val instrumentRepo = instrumentDetails.proxy(InstrumentDetailsRepository::class)
        val planRepo = planDetails.proxy(PlanDetailsRepository::class)
        val planStructuur = PlanStructuur(openPlan, planRepo, doelDetails.proxy(DoelDetailsRepository::class))
        service = InstrumentActionService(
            instrumentDetailsRepository = instrumentRepo,
            planDetailsRepository = planRepo,
            openPlanGateway = openPlan,
            openProductGateway = openProduct,
            planStructuur = planStructuur,
            gzacClient = gzacClient,
            instrumentLifecycleService = InstrumentLifecycleService(openPlan, openProduct, instrumentRepo, planStructuur),
            transactionTemplate = transactions
        )
        planDetails.rows[planUuid] = PlanDetails(planUuid, UUID.randomUUID(), SubjectSoort.PERSON, bsn)
        doelDetails.rows[subdoelUuid] = DoelDetails(doelUuid = subdoelUuid, planUuid = planUuid)

        `when`(gzacClient.documentDefinitionName(documentId)).thenReturn("instrument-verzoek")
        `when`(gzacClient.dossierUrl("instrument-verzoek", documentId)).thenReturn(dossierUrl)
        `when`(openPlan.findSubdoel(subdoelUuid)).thenAnswer { subdoel }
        `when`(openPlan.getSubdoel(subdoelUuid)).thenAnswer { subdoel }
        doAnswer {
            (it.arguments[1] as DoelPatch).producten?.let { producten -> subdoel = subdoel.copy(producten = producten) }
            null
        }.`when`(openPlan).patchSubdoel(anyValue(), anyValue())
        `when`(openPlan.getPlan(planUuid)).thenReturn(Plan(uuid = planUuid, naam = "Plan", status = PlanStatus.VASTGESTELD))
        `when`(openProduct.findProducttypeByCode("JOBCOACHING")).thenReturn(jobcoaching)
        `when`(openProduct.createProduct(anyValue())).thenAnswer {
            val nieuw = it.arguments[0] as NewProduct
            Product(
                uuid = UUID.randomUUID(),
                naam = nieuw.naam,
                status = nieuw.status,
                startDatum = nieuw.startDatum,
                aanvraagZaakUrn = nieuw.aanvraagZaakUrn,
                aanvraagZaakUrl = nieuw.aanvraagZaakUrl
            )
        }
    }

    // ------------------------------------------------------------ aanmaak-instrument

    @Test
    fun `aanmaak-instrument creates the product with the calling dossier as aanvraag zaak`() {
        val result = service.handleAanmaakInstrument(properties(), documentId)

        val nieuw = aangemaakt().single()
        assertEquals(jobcoaching.uuid, nieuw.producttypeUuid)
        assertEquals("Jobcoaching bij Werkbedrijf", nieuw.naam)
        assertEquals(ProductStatus.ACTIEF, nieuw.status)
        assertEquals(vandaag, nieuw.startDatum)
        assertEquals(listOf(Eigenaar(bsn = bsn)), nieuw.eigenaren)
        assertEquals(dossierUrn, nieuw.aanvraagZaakUrn)
        assertEquals(dossierUrl, nieuw.aanvraagZaakUrl)
        val productUuid = UUID.fromString(result["instrumentUuid"] as String)
        assertEquals(planUuid, instrumentDetails.rows[productUuid]!!.planUuid)
    }

    @Test
    fun `aanmaak-instrument lists the product in the subdoel and starts the gepland subdoel along with an actief product`() {
        val result = service.handleAanmaakInstrument(properties(), documentId)

        val productUrn = PdcaUrn.product(UUID.fromString(result["instrumentUuid"] as String)).toString()
        val patches = subdoelPatches()
        assertEquals(listOf(UrnRef(productUrn)), patches[0].producten)
        assertEquals(DoelStatus.GESTART, patches[1].status)
        assertEquals(vandaag, patches[1].startdatum)
        assertEquals(2, patches.size)
        assertEquals(listOf(UrnRef(productUrn)), subdoel.producten)
    }

    @Test
    fun `aanmaak-instrument adds the product to what the subdoel lists already`() {
        val ander = UrnRef(PdcaUrn.product(UUID.randomUUID()).toString())
        subdoel = subdoel.copy(producten = listOf(ander), status = DoelStatus.GESTART)

        val result = service.handleAanmaakInstrument(properties(), documentId)

        val productUrn = PdcaUrn.product(UUID.fromString(result["instrumentUuid"] as String)).toString()
        assertEquals(listOf(ander, UrnRef(productUrn)), subdoelPatches().single().producten)
    }

    @Test
    fun `a retry continues with the product of the dossier instead of creating a second`() {
        val bestaand = Product(uuid = UUID.randomUUID(), status = ProductStatus.ACTIEF, aanvraagZaakUrn = dossierUrn)
        `when`(openProduct.findProductByAanvraagZaak(dossierUrn)).thenReturn(bestaand)
        subdoel = subdoel.copy(producten = listOf(UrnRef(PdcaUrn.product(bestaand.uuid).toString())), status = DoelStatus.GESTART)

        val result = service.handleAanmaakInstrument(properties(), documentId)

        assertEquals(bestaand.uuid.toString(), result["instrumentUuid"])
        verify(openProduct, never()).createProduct(anyValue())
        verify(openPlan, never()).patchSubdoel(anyValue(), anyValue())
        assertEquals(planUuid, instrumentDetails.rows[bestaand.uuid]!!.planUuid)
    }

    @Test
    fun `a retry lists the product of the dossier when the earlier attempt did not get that far`() {
        val bestaand = Product(uuid = UUID.randomUUID(), status = ProductStatus.ACTIEF, aanvraagZaakUrn = dossierUrn)
        `when`(openProduct.findProductByAanvraagZaak(dossierUrn)).thenReturn(bestaand)

        service.handleAanmaakInstrument(properties(), documentId)

        verify(openProduct, never()).createProduct(anyValue())
        assertEquals(listOf(UrnRef(PdcaUrn.product(bestaand.uuid).toString())), subdoel.producten)
        assertEquals(DoelStatus.GESTART, subdoelPatches().last().status)
    }

    @Test
    fun `a gepland instrument is a gereed product that leaves its subdoel gepland`() {
        val start = vandaag.plusDays(14)

        service.handleAanmaakInstrument(properties() + ("status" to "gepland") + ("startdatum" to start.toString()), documentId)

        val nieuw = aangemaakt().single()
        assertEquals(ProductStatus.GEREED, nieuw.status)
        assertEquals(start, nieuw.startDatum)
        assertTrue(subdoelPatches().none { it.status != null })
        assertEquals(1, subdoel.producten.size)
    }

    @Test
    fun `a gepland instrument without a startdatum ahead gets no start_datum`() {
        service.handleAanmaakInstrument(properties() + ("status" to "gepland"), documentId)
        service.handleAanmaakInstrument(properties() + ("status" to "gepland") + ("startdatum" to vandaag.minusDays(3).toString()), documentId)

        assertEquals(listOf<LocalDate?>(null, null), aangemaakt().map { it.startDatum })
    }

    @Test
    fun `an actief instrument starts on the startdatum of the verzoek, never later than today`() {
        val eerder = vandaag.minusDays(5)
        service.handleAanmaakInstrument(properties() + ("startdatum" to "${eerder}T00:00:00Z"), documentId)
        service.handleAanmaakInstrument(properties() + ("startdatum" to vandaag.plusDays(5).toString()), documentId)

        assertEquals(listOf<LocalDate?>(eerder, vandaag), aangemaakt().map { it.startDatum })
    }

    @Test
    fun `the product of an object plan is owned by the administrative contact person`() {
        planDetails.rows[planUuid] = PlanDetails(planUuid, UUID.randomUUID(), SubjectSoort.OBJECT, "object-1")

        service.handleAanmaakInstrument(properties(), documentId)

        assertEquals(listOf(Eigenaar(bsn = PlanIntakeService.OBJECT_CONTACT_BSN)), aangemaakt().single().eigenaren)
    }

    @Test
    fun `without planUuid the plan of the subdoel is used`() {
        val result = service.handleAanmaakInstrument(properties() - "planUuid", documentId)

        assertEquals(planUuid, instrumentDetails.rows[UUID.fromString(result["instrumentUuid"] as String)]!!.planUuid)
    }

    @Test
    fun `aanmaak-instrument refuses incomplete or invalid properties`() {
        val gevallen = mapOf(
            properties() - "titel" to "TITEL_ONTBREEKT",
            properties() + ("titel" to "  ") to "TITEL_ONTBREEKT",
            properties() - "product" to "PRODUCT_ONTBREEKT",
            properties() + ("product" to "urn:pdca:openproduct:product:${UUID.randomUUID()}") to "PRODUCT_ONTBREEKT",
            properties() + ("product" to "JOBCOACHING") to "PRODUCT_ONTBREEKT",
            properties() + ("status" to "afgerond") to "STATUS_ONGELDIG",
            properties() + ("startdatum" to "volgende week") to "STARTDATUM_ONGELDIG",
            properties() - "doelUuid" to "DOELUUID_ONTBREEKT",
            properties() + ("doelUuid" to "geen-uuid") to "DOELUUID_ONGELDIG"
        )

        gevallen.forEach { (properties, code) ->
            val fout = assertFailsWith<PluginActionException> { service.handleAanmaakInstrument(properties, documentId) }
            assertEquals(code, fout.errorCode, "for $properties")
            assertFalse(fout.retryable)
        }
        verify(openProduct, never()).createProduct(anyValue())
    }

    @Test
    fun `aanmaak-instrument needs the calling dossier`() {
        listOf(null, "", " ").forEach { id ->
            val fout = assertFailsWith<PluginActionException> { service.handleAanmaakInstrument(properties(), id) }
            assertEquals("DOSSIER_ONTBREEKT", fout.errorCode)
        }
        verify(openProduct, never()).createProduct(anyValue())
    }

    @Test
    fun `aanmaak-instrument refuses a producttype Open Product does not know`() {
        val fout = assertFailsWith<PluginActionException> {
            service.handleAanmaakInstrument(properties() + ("product" to "urn:pdca:openproduct:producttype:ONBEKEND"), documentId)
        }

        assertEquals("PRODUCTTYPE_ONBEKEND", fout.errorCode)
        verify(openProduct, never()).createProduct(anyValue())
    }

    @Test
    fun `aanmaak-instrument refuses a subdoel that does not exist or no longer runs, or a plan that is not vastgesteld`() {
        val onbekend = UUID.randomUUID()
        val geenSubdoel = assertFailsWith<PluginActionException> {
            service.handleAanmaakInstrument(properties() + ("doelUuid" to onbekend.toString()), documentId)
        }
        assertEquals("DOEL_ONBEKEND", geenSubdoel.errorCode)

        listOf(DoelStatus.BEHAALD, DoelStatus.AFGEBROKEN).forEach { status ->
            subdoel = subdoel.copy(status = status)
            val dicht = assertFailsWith<PluginActionException> { service.handleAanmaakInstrument(properties(), documentId) }
            assertEquals("DOEL_NIET_ACTIEF", dicht.errorCode)
            assertFalse(dicht.retryable)
        }

        subdoel = subdoel.copy(status = DoelStatus.GESTART)
        listOf(PlanStatus.CONCEPT, PlanStatus.PAUZE, PlanStatus.AFGEROND).forEach { status ->
            `when`(openPlan.getPlan(planUuid)).thenReturn(Plan(uuid = planUuid, status = status))
            val planDicht = assertFailsWith<PluginActionException> { service.handleAanmaakInstrument(properties(), documentId) }
            assertEquals("PLAN_NIET_ACTIEF", planDicht.errorCode)
        }
        verify(openProduct, never()).createProduct(anyValue())
        verify(openPlan, never()).patchSubdoel(anyValue(), anyValue())
    }

    @Test
    fun `an unavailable register is a retryable failure, a refusal is final`() {
        `when`(openPlan.findSubdoel(subdoelUuid)).thenThrow(RegisterErrors.unavailable(Register.OPENPLAN))
        val onbereikbaar = assertFailsWith<PluginActionException> { service.handleAanmaakInstrument(properties(), documentId) }
        assertEquals("REGISTER_ONBEREIKBAAR", onbereikbaar.errorCode)
        assertTrue(onbereikbaar.retryable)

        doAnswer { subdoel }.`when`(openPlan).findSubdoel(subdoelUuid)
        doThrow(RegisterErrors.notFound(Register.OPENPRODUCT, "producttype")).`when`(openProduct).createProduct(anyValue())
        val geweigerd = assertFailsWith<PluginActionException> { service.handleAanmaakInstrument(properties(), documentId) }
        assertEquals("REGISTER_WEIGERT", geweigerd.errorCode)
        assertFalse(geweigerd.retryable)
    }

    @Test
    fun `a calling dossier GZAC cannot read is a retryable failure`() {
        `when`(gzacClient.documentDefinitionName(documentId))
            .thenThrow(ResponseStatusException(HttpStatus.BAD_GATEWAY, "GZAC dossier ophalen mislukt"))

        val fout = assertFailsWith<PluginActionException> { service.handleAanmaakInstrument(properties(), documentId) }

        assertEquals("DOSSIER_ONBEREIKBAAR", fout.errorCode)
        assertTrue(fout.retryable)
        verify(openProduct, never()).createProduct(anyValue())
    }

    // ------------------------------------------------------------ update-instrument

    @Test
    fun `afgerond ends an actief product as verlopen from today and stores the resultaat`() {
        val product = product(ProductStatus.ACTIEF, startDatum = vandaag.minusDays(30))

        service.handleUpdateInstrument(
            mapOf("instrumentUuid" to product.uuid.toString(), "status" to "afgerond", "resultaat" to "Gefaald", "toelichting" to "Niet aangeslagen")
        )

        assertEquals(ProductPatch(status = ProductStatus.VERLOPEN, eindDatum = vandaag), productPatches().single())
        val details = instrumentDetails.rows[product.uuid]!!
        assertEquals(InstrumentLifecycleService.RESULTAAT_GEFAALD, details.resultaat)
        assertEquals("Niet aangeslagen", details.effectiviteitToelichting)
        assertNull(details.afbreekReden)
        assertEquals(planUuid, details.planUuid)
    }

    @Test
    fun `afgerond without a resultaat is behaald`() {
        val product = product(ProductStatus.ACTIEF, startDatum = vandaag.minusDays(1))

        service.handleUpdateInstrument(mapOf("instrumentUuid" to product.uuid.toString(), "status" to "afgerond"))

        assertEquals(InstrumentLifecycleService.RESULTAAT_BEHAALD, instrumentDetails.rows[product.uuid]!!.resultaat)
    }

    @Test
    fun `a product that started today ends without an eind_datum, one without a start_datum ends today`() {
        val vandaagGestart = product(ProductStatus.ACTIEF, startDatum = vandaag)
        val zonderStart = product(ProductStatus.GEREED, startDatum = null)

        service.handleUpdateInstrument(mapOf("instrumentUuid" to vandaagGestart.uuid.toString(), "status" to "afgerond"))
        service.handleUpdateInstrument(mapOf("instrumentUuid" to zonderStart.uuid.toString(), "status" to "afgerond"))

        assertEquals(
            listOf(ProductPatch(status = ProductStatus.VERLOPEN), ProductPatch(status = ProductStatus.VERLOPEN, eindDatum = vandaag)),
            productPatches()
        )
    }

    @Test
    fun `afgerond starts a subdoel that is still gepland`() {
        val product = product(ProductStatus.ACTIEF, startDatum = vandaag.minusDays(1))
        `when`(openPlan.findSubdoelByProduct(PdcaUrn.product(product.uuid).toString())).thenReturn(subdoel)

        service.handleUpdateInstrument(mapOf("instrumentUuid" to product.uuid.toString(), "status" to "afgerond"))

        assertEquals(DoelStatus.GESTART, subdoelPatches().single().status)
    }

    @Test
    fun `geannuleerd withdraws the product and stores the toelichting as afbreekreden`() {
        val product = product(ProductStatus.GEREED, startDatum = vandaag.plusDays(3))

        service.handleUpdateInstrument(
            mapOf("instrumentUuid" to product.uuid.toString(), "status" to "geannuleerd", "toelichting" to "Inwoner verhuisd")
        )

        assertEquals(ProductPatch(status = ProductStatus.INGETROKKEN), productPatches().single())
        val details = instrumentDetails.rows[product.uuid]!!
        assertEquals("Inwoner verhuisd", details.afbreekReden)
        assertNull(details.resultaat)
        verify(openPlan, never()).patchSubdoel(anyValue(), anyValue())
    }

    @Test
    fun `update-instrument in the requested end state already is a success without a write`() {
        val product = product(ProductStatus.INGETROKKEN)

        service.handleUpdateInstrument(
            mapOf("instrumentUuid" to product.uuid.toString(), "status" to "geannuleerd", "toelichting" to "Inwoner verhuisd")
        )

        verify(openProduct, never()).patchProduct(anyValue(), anyValue())
        assertEquals("Inwoner verhuisd", instrumentDetails.rows[product.uuid]!!.afbreekReden)
    }

    @Test
    fun `update-instrument refuses a product that ended otherwise`() {
        val ingetrokken = product(ProductStatus.INGETROKKEN)
        val verlopen = product(ProductStatus.VERLOPEN)

        val nietAfronden = assertFailsWith<PluginActionException> {
            service.handleUpdateInstrument(mapOf("instrumentUuid" to ingetrokken.uuid.toString(), "status" to "afgerond"))
        }
        val nietAnnuleren = assertFailsWith<PluginActionException> {
            service.handleUpdateInstrument(mapOf("instrumentUuid" to verlopen.uuid.toString(), "status" to "geannuleerd"))
        }

        assertEquals("INSTRUMENT_NIET_ACTIEF", nietAfronden.errorCode)
        assertEquals("INSTRUMENT_NIET_ACTIEF", nietAnnuleren.errorCode)
        verify(openProduct, never()).patchProduct(anyValue(), anyValue())
        assertNull(instrumentDetails.rows[ingetrokken.uuid]!!.resultaat)
    }

    @Test
    fun `update-instrument refuses invalid properties and an unknown product`() {
        val product = product(ProductStatus.ACTIEF)
        val uuid = product.uuid.toString()
        val gevallen = mapOf(
            mapOf("status" to "afgerond") to "INSTRUMENTUUID_ONTBREEKT",
            mapOf("instrumentUuid" to "x", "status" to "afgerond") to "INSTRUMENTUUID_ONGELDIG",
            mapOf("instrumentUuid" to uuid) to "STATUS_ONTBREEKT",
            mapOf("instrumentUuid" to uuid, "status" to "verlopen") to "STATUS_ONGELDIG",
            mapOf("instrumentUuid" to uuid, "status" to "afgerond", "resultaat" to "half") to "RESULTAAT_ONGELDIG",
            mapOf("instrumentUuid" to UUID.randomUUID().toString(), "status" to "afgerond") to "INSTRUMENT_ONBEKEND"
        )

        gevallen.forEach { (properties, code) ->
            val fout = assertFailsWith<PluginActionException> { service.handleUpdateInstrument(properties) }
            assertEquals(code, fout.errorCode, "for $properties")
        }
        verify(openProduct, never()).patchProduct(anyValue(), anyValue())
    }

    @Test
    fun `without planUuid the plan comes from the overlay or the subdoel that lists the product`() {
        val bekend = product(ProductStatus.ACTIEF, metPlan = false)
        val anderPlan = UUID.randomUUID()
        instrumentDetails.rows[bekend.uuid] = InstrumentDetails(instrumentUuid = bekend.uuid, planUuid = anderPlan)
        val nieuw = product(ProductStatus.ACTIEF, metPlan = false)
        `when`(openPlan.findSubdoelByProduct(PdcaUrn.product(nieuw.uuid).toString())).thenReturn(subdoel)
        val zwerver = product(ProductStatus.ACTIEF, metPlan = false)

        service.handleUpdateInstrument(mapOf("instrumentUuid" to bekend.uuid.toString(), "status" to "geannuleerd"))
        service.handleUpdateInstrument(mapOf("instrumentUuid" to nieuw.uuid.toString(), "status" to "geannuleerd"))
        val fout = assertFailsWith<PluginActionException> {
            service.handleUpdateInstrument(mapOf("instrumentUuid" to zwerver.uuid.toString(), "status" to "geannuleerd"))
        }

        assertEquals(anderPlan, instrumentDetails.rows[bekend.uuid]!!.planUuid)
        assertEquals(planUuid, instrumentDetails.rows[nieuw.uuid]!!.planUuid)
        assertEquals("PLAN_ONBEKEND", fout.errorCode)
    }

    @Test
    fun `an unavailable Open Product is a retryable failure for update-instrument`() {
        val uuid = UUID.randomUUID()
        `when`(openProduct.findProduct(uuid)).thenThrow(RegisterErrors.unavailable(Register.OPENPRODUCT))

        val fout = assertFailsWith<PluginActionException> {
            service.handleUpdateInstrument(mapOf("instrumentUuid" to uuid.toString(), "status" to "afgerond"))
        }

        assertEquals("REGISTER_ONBEREIKBAAR", fout.errorCode)
        assertTrue(fout.retryable)
    }

    // ------------------------------------------------------------ helpers

    private fun properties() = mapOf<String, Any?>(
        "doelUuid" to subdoelUuid.toString(),
        "titel" to " Jobcoaching bij Werkbedrijf ",
        "product" to "urn:pdca:openproduct:producttype:JOBCOACHING",
        "status" to "actief",
        "planUuid" to planUuid.toString()
    )

    /** A product Open Product knows; [metPlan] gives it an overlay row of the test plan. */
    private fun product(status: String, startDatum: LocalDate? = vandaag.minusDays(7), metPlan: Boolean = true): Product {
        val product = Product(uuid = UUID.randomUUID(), naam = "Jobcoaching", status = status, startDatum = startDatum)
        `when`(openProduct.findProduct(product.uuid)).thenReturn(product)
        if (metPlan) instrumentDetails.rows[product.uuid] = InstrumentDetails(instrumentUuid = product.uuid, planUuid = planUuid)
        return product
    }

    private fun aangemaakt(): List<NewProduct> = argumenten(openProduct, "createProduct", 0)

    private fun subdoelPatches(): List<DoelPatch> = argumenten(openPlan, "patchSubdoel", 1)

    private fun productPatches(): List<ProductPatch> = argumenten(openProduct, "patchProduct", 1)

    /** The [index]th argument of every call of [methode] on [mock], in call order. */
    @Suppress("UNCHECKED_CAST")
    private fun <T> argumenten(mock: Any, methode: String, index: Int): List<T> =
        mockingDetails(mock).invocations.filter { it.method.name == methode }.map { it.arguments[index] as T }
}
