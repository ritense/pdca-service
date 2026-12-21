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

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.ritense.pdca.domain.PdcaUrn
import com.ritense.pdca.domain.PlanDetails
import com.ritense.pdca.domain.SubjectSoort
import com.ritense.pdca.registers.objecten.NewObject
import com.ritense.pdca.registers.objecten.ObjectRecord
import com.ritense.pdca.registers.objecten.ObjectRef
import com.ritense.pdca.registers.objecten.ObjectenGateway
import com.ritense.pdca.registers.objecten.RegisterObject
import com.ritense.pdca.registers.openplan.DoelStatus
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.Plan
import com.ritense.pdca.registers.openplan.PlanStatus
import com.ritense.pdca.registers.openplan.Subdoel
import com.ritense.pdca.registers.openplan.UrnRef
import com.ritense.pdca.registers.openproduct.Actie
import com.ritense.pdca.registers.openproduct.OpenProductGateway
import com.ritense.pdca.registers.openproduct.Product
import com.ritense.pdca.registers.openproduct.ProductType
import com.ritense.pdca.registers.openproduct.ProductTypeRef
import com.ritense.pdca.repository.PlanDetailsRepository
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InstrumentAanvraagServiceTest {

    private val objectMapper = jacksonObjectMapper()
    private val openPlan = mock(OpenPlanGateway::class.java)
    private val openProduct = mock(OpenProductGateway::class.java)
    private val objecten = mock(ObjectenGateway::class.java)
    private val planStructuur = mock(PlanStructuur::class.java)
    private val planDetails = InMemoryRepository(PlanDetails::class, "planUuid")
    private val service = InstrumentAanvraagService(
        openPlanGateway = openPlan,
        openProductGateway = openProduct,
        objectenGateway = objecten,
        planStructuur = planStructuur,
        planDetailsRepository = planDetails.proxy(PlanDetailsRepository::class),
        objectMapper = objectMapper
    )

    private val planUuid = UUID.randomUUID()

    /** The subdoel instruments are requested under (`doelUuid` in a verzoek). */
    private val doelUuid = UUID.randomUUID()
    private val jobcoach = "urn:pdca:openproduct:producttype:JOBCOACHING"
    private val nu = OffsetDateTime.parse("2026-11-02T12:00:00Z")

    /** The subdoel [doelUuid] with status [subdoelStatus] under plan [planUuid] with status [planStatus]. */
    private fun lopend(subdoelStatus: String = DoelStatus.GESTART, planStatus: String = PlanStatus.VASTGESTELD) {
        `when`(openPlan.getSubdoel(doelUuid)).thenReturn(Subdoel(uuid = doelUuid, status = subdoelStatus))
        `when`(planStructuur.planVanDoel(doelUuid)).thenReturn(planUuid)
        `when`(openPlan.getPlan(planUuid)).thenReturn(Plan(uuid = planUuid, naam = "Plan Erika", status = planStatus))
    }

    /** A producttype requested through a verzoek (an `api` actie). */
    private fun verzoekProduct(producttypeUuid: UUID, code: String = "JOBCOACHING", naam: String = "Jobcoaching") {
        `when`(openProduct.getProducttype(producttypeUuid)).thenReturn(ProductType(producttypeUuid, code, naam))
        `when`(openProduct.listActies(producttypeUuid)).thenReturn(
            listOf(
                Actie(
                    naam = InstrumentAanvraagService.START_ACTIE, type = "api", method = "post",
                    mapping = tree(mapOf("static" to mapOf("objecttype" to "http://objecttypen/api/v2/objecttypes/verzoek")))
                )
            )
        )
    }

    /** Records every object created in the Objecten API. */
    private fun registreer(): MutableList<NewObject> {
        val filed = CopyOnWriteArrayList<NewObject>()
        `when`(objecten.createObject(anyValue())).thenAnswer {
            filed += it.arguments[0] as NewObject
            ObjectRef(url = "http://objecten/${filed.size}")
        }
        return filed
    }

    /** A verzoek in the Objecten API for [subdoel] and [productUrn]. */
    private fun verzoekObject(productUrn: String, aangevraagdOp: String? = null, subdoel: UUID = doelUuid) = RegisterObject(
        url = "http://objecten/${UUID.randomUUID()}",
        record = ObjectRecord(
            data = tree(
                mapOf(
                    "type" to "instrument",
                    "data" to listOfNotNull(
                        "planUuid" to planUuid.toString(), "doelUuid" to subdoel.toString(), "productUrn" to productUrn,
                        aangevraagdOp?.let { "aangevraagdOp" to it }
                    ).toMap()
                )
            )
        )
    )

    @Test
    fun `verzoeken are open until a product of the same producttype is listed under the subdoel, oldest matched first`() {
        val oud = verzoek(jobcoach, nu.minusMinutes(30))
        val nieuw = verzoek(jobcoach, nu.minusMinutes(5))
        val ander = verzoek("urn:pdca:openproduct:producttype:TAALCOACH", nu.minusMinutes(1))
        val elders = InstrumentAanvraagService.Gekoppeld(UUID.randomUUID(), jobcoach)

        val open = service.open(listOf(nieuw, ander, oud), listOf(InstrumentAanvraagService.Gekoppeld(doelUuid, jobcoach), elders), nu)

        assertEquals(listOf(nieuw.aangevraagdOp.toString(), ander.aangevraagdOp.toString()), open.map { it.aangevraagdOp })
        assertEquals(listOf(5L, 1L), open.map { it.minutenOpen })
    }

    @Test
    fun `a product the subdoel lists fulfils the verzoek for its producttype`() {
        val product = UUID.randomUUID()
        `when`(openPlan.findSubdoel(doelUuid)).thenReturn(
            Subdoel(uuid = doelUuid, producten = listOf(UrnRef(PdcaUrn.product(product).toString()), UrnRef("urn:pdca:openklant:klantcontact:x")))
        )
        `when`(openProduct.findProduct(product)).thenReturn(
            Product(uuid = product, producttype = ProductTypeRef(UUID.randomUUID(), code = "JOBCOACHING"))
        )
        `when`(objecten.listObjects(mapOf("type" to "instrument", "data__doelUuid" to doelUuid.toString()))).thenReturn(
            listOf(verzoekObject(jobcoach, "2026-11-02T10:15:00Z"), verzoekObject(jobcoach, "2026-11-02T11:15:00Z"))
        )

        val open = service.openVerzoekenVoor(doelUuid)

        assertEquals(listOf("2026-11-02T11:15Z"), open.map { it.aangevraagdOp })
        assertEquals(jobcoach, service.openVerzoekVoor(doelUuid, jobcoach)?.productUrn)
        assertNull(service.openVerzoekVoor(doelUuid, "urn:pdca:openproduct:producttype:TAALCOACH"))
    }

    @Test
    fun `the open verzoeken of a plan are those of the subdoelen it still has`() {
        `when`(planStructuur.subdoelen(planUuid)).thenReturn(listOf(Subdoel(uuid = doelUuid)))
        val vanVerwijderdSubdoel = verzoekObject(jobcoach, "2026-11-02T09:15:00Z", subdoel = UUID.randomUUID())
        `when`(objecten.listObjects(mapOf("type" to "instrument", "data__planUuid" to planUuid.toString())))
            .thenReturn(listOf(verzoekObject(jobcoach, "2026-11-02T10:15:00Z"), vanVerwijderdSubdoel))

        val open = service.openVerzoeken(planUuid)

        assertEquals(listOf(doelUuid), open.map { it.doelUuid })
        assertEquals(planUuid, open.single().planUuid)
    }

    @Test
    fun `a second request for a doel and product with an open verzoek is refused`() {
        val producttypeUuid = UUID.randomUUID()
        lopend()
        `when`(openProduct.getProducttype(producttypeUuid)).thenReturn(ProductType(producttypeUuid, "JOBCOACHING", "Jobcoaching"))
        `when`(objecten.listObjects(mapOf("type" to "instrument", "data__doelUuid" to doelUuid.toString())))
            .thenReturn(listOf(verzoekObject(jobcoach, "2026-11-02T10:15:00Z")))

        val fout = assertFailsWith<ResponseStatusException> { service.start(doelUuid, producttypeUuid) }

        assertEquals(HttpStatus.CONFLICT, fout.statusCode)
        assertTrue(fout.reason!!.startsWith("'Jobcoaching' is voor dit doel al aangevraagd"), fout.reason)
        verify(objecten, never()).createObject(anyValue())
    }

    @Test
    fun `no instrument can be requested under a subdoel that no longer runs`() {
        listOf(DoelStatus.BEHAALD, DoelStatus.AFGEBROKEN).forEach { status ->
            lopend(subdoelStatus = status)

            val fout = assertFailsWith<ResponseStatusException> { service.start(doelUuid, UUID.randomUUID()) }

            assertEquals(HttpStatus.CONFLICT, fout.statusCode)
            assertEquals("Het subdoel is $status; er kan geen instrument meer onder worden aangevraagd", fout.reason)
        }
        verify(objecten, never()).createObject(anyValue())
    }

    @Test
    fun `no instrument can be requested in a plan that is paused or has ended`() {
        listOf(PlanStatus.PAUZE, PlanStatus.AFGEROND, PlanStatus.AFGEBROKEN).forEach { status ->
            lopend(planStatus = status)

            val fout = assertFailsWith<ResponseStatusException> { service.start(doelUuid, UUID.randomUUID()) }

            assertEquals(HttpStatus.CONFLICT, fout.statusCode)
            assertEquals("Het plan is $status; er kan geen instrument worden aangevraagd", fout.reason)
        }
        verify(objecten, never()).createObject(anyValue())
    }

    @Test
    fun `a subdoel that hangs under no plan cannot get an instrument`() {
        `when`(openPlan.getSubdoel(doelUuid)).thenReturn(Subdoel(uuid = doelUuid, status = DoelStatus.GESTART))

        val fout = assertFailsWith<ResponseStatusException> { service.start(doelUuid, UUID.randomUUID()) }

        assertEquals(HttpStatus.BAD_REQUEST, fout.statusCode)
        verify(objecten, never()).createObject(anyValue())
    }

    @Test
    fun `of two concurrent requests for the same doel and product only one is filed`() {
        val producttypeUuid = UUID.randomUUID()
        lopend()
        verzoekProduct(producttypeUuid)
        val registered = CopyOnWriteArrayList<RegisterObject>()
        `when`(objecten.listObjects(mapOf("type" to "instrument", "data__doelUuid" to doelUuid.toString()))).thenAnswer { registered.toList() }
        `when`(objecten.createObject(anyValue())).thenAnswer {
            Thread.sleep(50)
            val nieuw = it.arguments[0] as NewObject
            registered += RegisterObject(url = "http://objecten/${registered.size + 1}", record = ObjectRecord(data = tree(nieuw.record.data)))
            ObjectRef(url = registered.last().url)
        }

        val barrier = CyclicBarrier(2)
        val executor = Executors.newFixedThreadPool(2)
        val outcomes = try {
            List(2) {
                executor.submit<Int> {
                    barrier.await(10, TimeUnit.SECONDS)
                    try {
                        service.start(doelUuid, producttypeUuid)
                        200
                    } catch (e: ResponseStatusException) {
                        e.statusCode.value()
                    }
                }
            }.map { it.get(30, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }

        assertEquals(listOf(200, 409), outcomes.sorted())
        assertEquals(1, registered.size)
    }

    @Test
    fun `no verzoek is filed while the plan is in concept`() {
        lopend(subdoelStatus = DoelStatus.GEPLAND, planStatus = PlanStatus.CONCEPT)

        val fout = assertFailsWith<ResponseStatusException> { service.start(doelUuid, UUID.randomUUID()) }

        assertEquals(HttpStatus.CONFLICT, fout.statusCode)
        assertTrue(fout.reason!!.startsWith("Het plan is nog een concept"), fout.reason)
        verify(objecten, never()).createObject(anyValue())
    }

    @Test
    fun `the verzoek carries the planned startdatum, never one before today, and the ingepland instrument it comes from`() {
        val producttypeUuid = UUID.randomUUID()
        lopend()
        verzoekProduct(producttypeUuid)
        val filed = registreer()
        val ingeplandId = UUID.randomUUID()
        val volgendeWeek = LocalDate.now().plusDays(7)

        service.startIngepland(doelUuid, producttypeUuid, volgendeWeek, ingeplandId)
        service.start(doelUuid, producttypeUuid, LocalDate.now().minusDays(3))

        val data = filed.map { tree(it.record.data).path("data") }
        assertEquals(volgendeWeek.toString(), data[0].path("startdatum").asText())
        assertEquals(ingeplandId.toString(), data[0].path("ingeplandInstrumentId").asText())
        assertEquals(LocalDate.now().toString(), data[1].path("startdatum").asText())
        assertTrue(data[1].path("ingeplandInstrumentId").isMissingNode)
    }

    @Test
    fun `the verzoek names the plan, the subdoel and the subject, with an inwoner's bsn as its initiator`() {
        val producttypeUuid = UUID.randomUUID()
        lopend()
        verzoekProduct(producttypeUuid)
        val filed = registreer()
        planDetails.rows[planUuid] = PlanDetails(
            planUuid = planUuid, subjectUuid = UUID.randomUUID(), subjectType = SubjectSoort.PERSON, subjectSleutel = "999993653"
        )

        val verzoek = service.start(doelUuid, producttypeUuid) as InstrumentAanvraagService.Verzoek

        assertEquals("http://objecten/1", verzoek.objectUrl)
        assertEquals("Jobcoaching", verzoek.productTitel)
        val nieuw = filed.single()
        assertEquals("http://objecttypen/api/v2/objecttypes/verzoek", nieuw.type)
        val record = tree(nieuw.record.data)
        assertEquals("instrument", record.path("type").asText())
        assertEquals("999993653", record.path("bsn").asText())
        val data = record.path("data")
        assertEquals(planUuid.toString(), data.path("planUuid").asText())
        assertEquals(doelUuid.toString(), data.path("doelUuid").asText())
        assertEquals("999993653", data.path("subjectId").asText())
        assertEquals(producttypeUuid.toString(), data.path("productTypeUuid").asText())
        assertEquals(jobcoach, data.path("productUrn").asText())
    }

    @Test
    fun `a verzoek for an object plan names the object and has no bsn`() {
        val producttypeUuid = UUID.randomUUID()
        lopend()
        verzoekProduct(producttypeUuid)
        val filed = registreer()
        planDetails.rows[planUuid] = PlanDetails(
            planUuid = planUuid, subjectUuid = UUID.randomUUID(), subjectType = SubjectSoort.OBJECT, subjectSleutel = "pand-0363"
        )

        service.start(doelUuid, producttypeUuid)

        val record = tree(filed.single().record.data)
        assertTrue(record.path("bsn").isMissingNode)
        assertEquals("pand-0363", record.path("data").path("subjectId").asText())
    }

    @Test
    fun `a recipe maps from the plan, the subdoel and the producttype of Open Plan v1`() {
        val producttypeUuid = UUID.randomUUID()
        lopend()
        `when`(openPlan.getSubdoel(doelUuid)).thenReturn(Subdoel(uuid = doelUuid, naam = "Werkfit", status = DoelStatus.GESTART))
        `when`(openProduct.getProducttype(producttypeUuid)).thenReturn(ProductType(producttypeUuid, "JOBCOACHING", "Jobcoaching"))
        `when`(openProduct.listActies(producttypeUuid)).thenReturn(
            listOf(
                Actie(
                    naam = InstrumentAanvraagService.START_ACTIE, type = "api", method = "post",
                    mapping = tree(
                        mapOf(
                            "static" to mapOf("objecttype" to "http://objecttypen/api/v2/objecttypes/verzoek"),
                            "variabelen" to mapOf(
                                "plan" to mapOf("planNaam" to "$.naam"),
                                "doel" to mapOf("subdoelNaam" to "$.naam"),
                                "productType" to mapOf("code" to "$.code")
                            )
                        )
                    )
                )
            )
        )
        val filed = registreer()

        service.start(doelUuid, producttypeUuid)

        val data = tree(filed.single().record.data).path("data")
        assertEquals("Plan Erika", data.path("planNaam").asText())
        assertEquals("Werkfit", data.path("subdoelNaam").asText())
        assertEquals("JOBCOACHING", data.path("code").asText())
    }

    private fun formulierProduct(producttypeUuid: UUID, url: String? = "http://formulieren/instrument-aanvraag/", prefillObjecttype: String? = PREFILL_TYPE) {
        lopend()
        `when`(openProduct.getProducttype(producttypeUuid)).thenReturn(ProductType(producttypeUuid, "FINANCIELE-INTAKE", "Financiele Intake"))
        val statics = listOfNotNull(
            prefillObjecttype?.let { "prefillObjecttype" to it },
            "prefillObjecttypeVersion" to "2",
            "kanaal" to "plan"
        ).toMap()
        `when`(openProduct.listActies(producttypeUuid)).thenReturn(
            listOf(Actie(naam = InstrumentAanvraagService.START_ACTIE, type = "formulier", url = url, mapping = tree(mapOf("static" to statics))))
        )
    }

    @Test
    fun `a form product gets a prefill object with the verzoek's data and who opened it, and no verzoek`() {
        val producttypeUuid = UUID.randomUUID()
        formulierProduct(producttypeUuid)
        val created = CopyOnWriteArrayList<NewObject>()
        `when`(objecten.createObject(anyValue())).thenAnswer {
            created += it.arguments[0] as NewObject
            ObjectRef(url = "http://objecten/api/v2/objects/$PREFILL_UUID", uuid = UUID.fromString(PREFILL_UUID))
        }

        val uitkomst = service.start(doelUuid, producttypeUuid, aangevraagdDoor = "casemanager")

        val formulier = uitkomst as InstrumentAanvraagService.Formulier
        assertEquals("http://formulieren/instrument-aanvraag/?initial_data_reference=$PREFILL_UUID", formulier.url)
        assertEquals("Financiele Intake", formulier.productTitel)
        val prefill = created.single()
        assertEquals(PREFILL_TYPE, prefill.type)
        assertEquals(2, prefill.record.typeVersion)
        val record = tree(prefill.record.data)
        assertEquals("instrument", record.path("type").asText())
        assertEquals("casemanager", record.path("aangevraagdDoor").asText())
        val data = record.path("data")
        assertEquals(doelUuid.toString(), data.path("doelUuid").asText())
        assertEquals("urn:pdca:openproduct:producttype:FINANCIELE-INTAKE", data.path("productUrn").asText())
        assertEquals(LocalDate.now().toString(), data.path("startdatum").asText())
        assertEquals("plan", data.path("kanaal").asText())
        assertTrue(data.path("prefillObjecttype").isMissingNode && data.path("prefillObjecttypeVersion").isMissingNode)
    }

    @Test
    fun `the prefill reference joins a form url that has a query already`() {
        val producttypeUuid = UUID.randomUUID()
        formulierProduct(producttypeUuid, url = "http://formulieren/aanvraag/?taal=nl")
        `when`(objecten.createObject(anyValue())).thenReturn(ObjectRef(url = "http://objecten/api/v2/objects/$PREFILL_UUID"))

        val formulier = service.start(doelUuid, producttypeUuid) as InstrumentAanvraagService.Formulier

        assertEquals("http://formulieren/aanvraag/?taal=nl&initial_data_reference=$PREFILL_UUID", formulier.url)
    }

    @Test
    fun `a form product is refused without url or prefill objecttype, for an ingepland instrument and with an open verzoek`() {
        val zonderUrl = UUID.randomUUID().also { formulierProduct(it, url = null) }
        assertTrue(assertFailsWith<ResponseStatusException> { service.start(doelUuid, zonderUrl) }.reason!!.contains("geen formulier-url"))

        val zonderPrefill = UUID.randomUUID().also { formulierProduct(it, prefillObjecttype = null) }
        assertTrue(assertFailsWith<ResponseStatusException> { service.start(doelUuid, zonderPrefill) }.reason!!.contains("'prefillObjecttype'"))

        val ingepland = UUID.randomUUID().also { formulierProduct(it) }
        val fout = assertFailsWith<ResponseStatusException> { service.startIngepland(doelUuid, ingepland, LocalDate.now(), UUID.randomUUID()) }
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, fout.statusCode)
        assertTrue(fout.reason!!.contains("kan niet worden ingepland"), fout.reason)

        `when`(objecten.listObjects(mapOf("type" to "instrument", "data__doelUuid" to doelUuid.toString())))
            .thenReturn(listOf(verzoekObject("urn:pdca:openproduct:producttype:FINANCIELE-INTAKE")))
        assertEquals(HttpStatus.CONFLICT, assertFailsWith<ResponseStatusException> { service.start(doelUuid, ingepland) }.statusCode)
        verify(objecten, never()).createObject(anyValue())
    }

    @Test
    fun `a form product cannot be ingepland, a verzoek product can`() {
        val producttypeUuid = UUID.randomUUID().also { formulierProduct(it) }
        val producttype = openProduct.getProducttype(producttypeUuid)

        assertEquals("formulier", service.aanvraagbaar(producttypeUuid, producttype).type)
        val fout = assertFailsWith<ResponseStatusException> { service.aanvraagbaar(producttypeUuid, producttype, voorInplannen = true) }
        assertEquals(
            "'Financiele Intake' wordt via een formulier aangevraagd en kan niet worden ingepland; " +
                "open het formulier op de dag dat het instrument start, als het plan is vastgesteld",
            fout.reason
        )
    }

    private fun verzoek(productUrn: String, op: OffsetDateTime) =
        InstrumentAanvraagService.VerzoekRecord(null, planUuid, doelUuid, productUrn, null, op)

    @Test
    fun `the start recipe comes out of the actie's type, method and mapping`() {
        val mapping = mapOf(
            "static" to mapOf(
                "objecttype" to "http://objecttypen/api/v2/objecttypes/abc",
                "objecttypeVersion" to "2",
                "kanaal" to "plan"
            ),
            "variabelen" to mapOf(
                "plan" to mapOf("data.planid" to "$.uuid"),
                "productType" to mapOf("code" to "$.code")
            )
        )

        val actie = service.parseStartActie(Actie(naam = "StartInstrument", type = "API", method = "Post", mapping = tree(mapping)))

        assertEquals("api", actie.type)
        assertEquals("post", actie.method)
        assertEquals("http://objecttypen/api/v2/objecttypes/abc", actie.objecttype)
        assertEquals(2, actie.objecttypeVersion)
        assertEquals(mapOf("kanaal" to "plan"), actie.statics)

        val data = service.resolveMappings(
            actie, mapOf("plan" to tree(mapOf("uuid" to "plan-1")), "producttype" to tree(mapOf("code" to "CV")))
        )
        assertEquals(mapOf<String, Any?>("planid" to "plan-1", "code" to "CV"), data)
    }

    @Test
    fun `without a mapping the recipe names no objecttype`() {
        val actie = service.parseStartActie(Actie(naam = "StartInstrument", type = "api", method = "post"))

        assertEquals("api", actie.type)
        assertNull(actie.objecttype)
        assertEquals(1, actie.objecttypeVersion)
        assertTrue(actie.statics.isEmpty())
        assertTrue(actie.mappings.isEmpty())
    }

    @Test
    fun `an unknown source and a missing value are skipped`() {
        val actie = service.parseStartActie(
            Actie(
                naam = "StartInstrument", type = "api", method = "post",
                mapping = tree(mapOf(
                    "variabelen" to mapOf(
                        "inwonersprofiel" to mapOf("belastbaarheid" to "$.situatie.belastbaarheid"),
                        "doel" to mapOf("doeltype" to "$.doeltype.naam", "ontbreekt" to "$.nergens.te.vinden")
                    )
                ))
            )
        )

        val data = service.resolveMappings(actie, mapOf("doel" to tree(mapOf("doeltype" to mapOf("naam" to "Werk")))))

        assertEquals(mapOf<String, Any?>("doeltype" to "Werk"), data)
    }

    @Test
    fun `a recipe can map any producttype field, also one the app does not read itself`() {
        val producttype = objectMapper.readValue(
            """{"uuid":"${UUID.randomUUID()}","code":"CV","naam":"Cv","doelgroep":"burgers","parameters":[]}""",
            ProductType::class.java
        )
        val actie = service.parseStartActie(
            Actie(
                naam = "StartInstrument", type = "api", method = "post",
                mapping = tree(mapOf("variabelen" to mapOf("productType" to mapOf("doelgroep" to "$.doelgroep"))))
            )
        )

        val data = service.resolveMappings(actie, mapOf("producttype" to objectMapper.valueToTree(producttype)))

        assertEquals(mapOf<String, Any?>("doelgroep" to "burgers"), data)
    }

    @Test
    fun `only an api actie with method post or a formulier actie can be requested`() {
        fun product(code: String, actie: Actie): Pair<UUID, ProductType> {
            val uuid = UUID.randomUUID()
            val producttype = ProductType(uuid, code, code)
            `when`(openProduct.getProducttype(uuid)).thenReturn(producttype)
            `when`(openProduct.listActies(uuid)).thenReturn(listOf(actie))
            return uuid to producttype
        }
        val (dmnUuid, dmn) = product("DMN", Actie(naam = "StartInstrument", type = "dmn", url = "http://dmn/tabel"))
        val (getUuid, get) = product(
            "GET", Actie(naam = "StartInstrument", type = "api", method = "get", mapping = tree(mapOf("static" to mapOf("objecttype" to "http://objecttypen/x"))))
        )
        val (zonderTypeUuid, zonderType) = product("OUD", Actie(naam = "StartInstrument", mapping = tree(mapOf("static" to mapOf("objecttype" to "http://objecttypen/x")))))

        val dmnFout = assertFailsWith<ResponseStatusException> { service.aanvraagbaar(dmnUuid, dmn) }
        val getFout = assertFailsWith<ResponseStatusException> { service.aanvraagbaar(getUuid, get) }
        val zonderTypeFout = assertFailsWith<ResponseStatusException> { service.aanvraagbaar(zonderTypeUuid, zonderType) }

        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, dmnFout.statusCode)
        assertEquals("De actie StartInstrument van 'DMN' heeft type 'dmn'; alleen 'api' (een verzoek) en 'formulier' worden ondersteund", dmnFout.reason)
        assertEquals("De actie StartInstrument van 'GET' heeft method 'get'; een api-actie die een verzoek indient heeft method 'post'", getFout.reason)
        assertEquals("De actie StartInstrument van 'OUD' heeft geen type; alleen 'api' (een verzoek) en 'formulier' worden ondersteund", zonderTypeFout.reason)
    }

    @Test
    fun `an actie with the mapping shape from before Open Product 1_10 names no objecttype and is refused, not broken on`() {
        val producttypeUuid = UUID.randomUUID()
        val producttype = ProductType(producttypeUuid, "VERZOEK", "Verzoekproduct")
        `when`(openProduct.getProducttype(producttypeUuid)).thenReturn(producttype)
        // Open Product's migration types an actie with a url as formulier; the static list stays as it was.
        `when`(openProduct.listActies(producttypeUuid)).thenReturn(
            listOf(
                Actie(
                    naam = "StartInstrument", type = "formulier", url = "http://objecten/api/v2/objects",
                    mapping = tree(mapOf("static" to listOf(mapOf("name" to "type", "value" to "http://objecttypen/api/v2/objecttypes/verzoek"))))
                )
            )
        )

        val fout = assertFailsWith<ResponseStatusException> { service.aanvraagbaar(producttypeUuid, producttype) }

        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, fout.statusCode)
        assertTrue(fout.reason!!.contains("(static 'prefillObjecttype' in de mapping)"), fout.reason)
    }

    private companion object {
        const val PREFILL_TYPE = "http://objecttypen/api/v2/objecttypes/prefill"
        const val PREFILL_UUID = "44444444-4444-4444-4444-444444444444"
    }

    private fun tree(value: Any) = objectMapper.valueToTree<com.fasterxml.jackson.databind.JsonNode>(value)
}
