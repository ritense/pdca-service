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

import com.ritense.pdca.domain.Action
import com.ritense.pdca.domain.ActionStatus
import com.ritense.pdca.domain.DoelDetails
import com.ritense.pdca.domain.InstrumentDetails
import com.ritense.pdca.domain.PdcaUrn
import com.ritense.pdca.domain.PlanDetails
import com.ritense.pdca.domain.SubjectSoort
import com.ritense.pdca.registers.Register
import com.ritense.pdca.registers.RegisterException
import com.ritense.pdca.registers.RegisterFailure
import com.ritense.pdca.registers.openplan.Doel
import com.ritense.pdca.registers.openplan.DoelPatch
import com.ritense.pdca.registers.openplan.DoelRef
import com.ritense.pdca.registers.openplan.DoelStatus
import com.ritense.pdca.registers.openplan.NewSubdoel
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.Plan
import com.ritense.pdca.registers.openplan.PlanPatch
import com.ritense.pdca.registers.openplan.PlanStatus
import com.ritense.pdca.registers.openplan.Positie
import com.ritense.pdca.registers.openplan.PositiePatch
import com.ritense.pdca.registers.openplan.PositieRef
import com.ritense.pdca.registers.openplan.Positietype
import com.ritense.pdca.registers.openplan.REDEN_WIJZIGEN
import com.ritense.pdca.registers.openplan.Subdoel
import com.ritense.pdca.registers.openplan.Subdoeltype
import com.ritense.pdca.registers.openplan.SubjectRef
import com.ritense.pdca.registers.openplan.UrnRef
import com.ritense.pdca.registers.openproduct.OpenProductGateway
import com.ritense.pdca.registers.openproduct.Product
import com.ritense.pdca.registers.openproduct.ProductPatch
import com.ritense.pdca.registers.openproduct.ProductStatus
import com.ritense.pdca.repository.ActionRepository
import com.ritense.pdca.repository.DoelDetailsRepository
import com.ritense.pdca.repository.InstrumentDetailsRepository
import com.ritense.pdca.repository.PlanDetailsRepository
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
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

/**
 * The lifecycle use cases of the plan tabs: the plan status, its beoogde
 * einddatum and positie, closing and reopening; the subdoelen under the
 * hoofddoel; and the instruments (products in Open Product) that start their
 * subdoel.
 */
class LifecycleServicesTest {

    private val openPlan = mock(OpenPlanGateway::class.java)
    private val openProduct = mock(OpenProductGateway::class.java)
    private val configuratie = mock(ConfiguratieService::class.java)
    private val validator = mock(SubdoelEinddatumValidator::class.java)
    private val aanvragen = mock(InstrumentAanvraagService::class.java)
    private val ingepland = mock(IngeplandInstrumentService::class.java)
    private val planOverlay = mock(PlanOverlayService::class.java)

    private val planDetails = InMemoryRepository(PlanDetails::class, "planUuid")
    private val doelDetails = InMemoryRepository(DoelDetails::class, "doelUuid")
    private val instrumentDetails = InMemoryRepository(InstrumentDetails::class, "instrumentUuid")
    private val acties = InMemoryRepository(Action::class, "id")

    private val planDetailsRepository = planDetails.proxy(PlanDetailsRepository::class)
    private val doelDetailsRepository = doelDetails.proxy(DoelDetailsRepository::class)
    private val instrumentDetailsRepository = instrumentDetails.proxy(
        InstrumentDetailsRepository::class,
        mapOf("findPlansMetOpenInstrumenten" to { _ ->
            instrumentDetails.rows.values.filter { it.resultaat == null }.map { it.planUuid }.distinct()
        })
    )
    private val actionRepository = acties.proxy(ActionRepository::class)

    private val planStructuur = PlanStructuur(openPlan, planDetailsRepository, doelDetailsRepository)
    private val instrumentLifecycle = InstrumentLifecycleService(openPlan, openProduct, instrumentDetailsRepository, planStructuur)

    private val vandaag = LocalDate.now()
    private val planUuid = UUID.randomUUID()
    private val subjectUuid = UUID.randomUUID()
    private val positieUuid = UUID.randomUUID()
    private val hoofddoelUuid = UUID.randomUUID()
    private val huidigePositie = Positietype(UUID.randomUUID(), "Positie 1")
    private val hoofddoel = Doel(uuid = hoofddoelUuid, positie = PositieRef(positieUuid), naam = "Werken", status = DoelStatus.GESTART)

    init {
        planDetails.rows[planUuid] = PlanDetails(
            planUuid = planUuid, subjectUuid = subjectUuid, subjectType = SubjectSoort.PERSON, subjectSleutel = BSN,
            caseDefinitionKey = CASE
        )
        doelDetails.rows[hoofddoelUuid] = DoelDetails(doelUuid = hoofddoelUuid, planUuid = planUuid)
        `when`(openPlan.findPositieOfSubject(subjectUuid)).thenReturn(
            Positie(uuid = positieUuid, subject = SubjectRef(subjectUuid), positietype = huidigePositie, naam = huidigePositie.naam)
        )
        `when`(openPlan.listDoelenOfPositie(positieUuid)).thenReturn(listOf(hoofddoel))
    }

    private fun plan(status: String, startdatum: LocalDate? = vandaag.minusDays(30), beoogdeEinddatum: LocalDate? = null) =
        Plan(uuid = planUuid, naam = "Plan", status = status, startdatum = startdatum, beoogdeEinddatum = beoogdeEinddatum)

    /** A product Open Product knows; create it before stubbing anything that returns it. */
    private fun product(status: String, naam: String = "Jobcoaching"): Product =
        Product(uuid = UUID.randomUUID(), naam = naam, status = status).also {
            `when`(openProduct.findProduct(it.uuid)).thenReturn(it)
        }

    /** A subdoel under the hoofddoel with its doel_details row; create it before stubbing anything that returns it. */
    private fun subdoel(
        status: String = DoelStatus.GEPLAND,
        naam: String = "Werk",
        producten: List<Product> = emptyList(),
        startdatum: LocalDate? = null,
        beoogdeStartdatum: LocalDate? = null,
        beoogdeEinddatum: LocalDate? = null
    ): Subdoel = Subdoel(
        uuid = UUID.randomUUID(), doel = DoelRef(hoofddoelUuid), naam = naam, status = status,
        producten = producten.map { UrnRef(PdcaUrn.product(it.uuid).toString()) },
        startdatum = startdatum, beoogdeStartdatum = beoogdeStartdatum, beoogdeEinddatum = beoogdeEinddatum
    ).also {
        `when`(openPlan.findSubdoel(it.uuid)).thenReturn(it)
        `when`(openPlan.getSubdoel(it.uuid)).thenReturn(it)
        doelDetails.rows[it.uuid] = DoelDetails(doelUuid = it.uuid, planUuid = planUuid)
    }

    private fun subdoelen(vararg subdoelen: Subdoel) {
        `when`(openPlan.listSubdoelen(hoofddoelUuid)).thenReturn(subdoelen.toList())
    }

    private fun openVerzoek(subdoelUuid: UUID, titel: String) = InstrumentAanvraagService.OpenVerzoek(
        objectUrl = null, planUuid = planUuid, doelUuid = subdoelUuid, productUrn = "urn:pdca:openproduct:producttype:WF",
        productTitel = titel, aangevraagdOp = null, minutenOpen = null
    )

    private fun actie(subdoelUuid: UUID, titel: String, taak: String? = "p-$titel", status: ActionStatus = ActionStatus.PLANNED) =
        Action(doelUuid = subdoelUuid, title = titel, taakProcessInstanceId = taak, status = status).also { acties.rows[it.id] = it }

    private fun instrumentRow(productUuid: UUID, planUuid: UUID, resultaat: String? = null) {
        instrumentDetails.rows[productUuid] = InstrumentDetails(instrumentUuid = productUuid, planUuid = planUuid, resultaat = resultaat)
    }

    private fun ingeplandInstrument(subdoelUuid: UUID) = IngeplandInstrumentService.Ingepland(
        UUID.randomUUID(), planUuid, subdoelUuid, UUID.randomUUID(), "urn:pdca:openproduct:producttype:CV", "2027-01-04", null
    )

    @Nested
    inner class Plannen {
        private val service = PlanLifecycleService(
            openPlan, planDetailsRepository, planStructuur, configuratie, validator, instrumentLifecycle, aanvragen, ingepland,
            actionRepository
        )

        @Test
        fun `vaststellen moves a concept plan to vastgesteld`() {
            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.CONCEPT), plan(PlanStatus.VASTGESTELD))

            val plan = service.vaststellen(planUuid)

            verify(openPlan).patchPlan(planUuid, PlanPatch(status = PlanStatus.VASTGESTELD))
            assertEquals(PlanStatus.VASTGESTELD, plan.status)
        }

        @Test
        fun `vaststellen a plan that is vastgesteld already changes nothing`() {
            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.VASTGESTELD))

            service.vaststellen(planUuid)

            verify(openPlan, never()).patchPlan(anyValue(), anyValue())
        }

        @Test
        fun `only a concept plan can be vastgesteld`() {
            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.PAUZE))

            val fout = assertFailsWith<ResponseStatusException> { service.vaststellen(planUuid) }

            assertEquals(HttpStatus.CONFLICT, fout.statusCode)
            assertEquals("Alleen een plan met status concept kan worden vastgesteld (status: pauze)", fout.reason)
            verify(openPlan, never()).patchPlan(anyValue(), anyValue())
        }

        @Test
        fun `pauzeren moves a vastgesteld plan to pauze and hervatten moves it back`() {
            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.VASTGESTELD), plan(PlanStatus.PAUZE))
            service.pauzeren(planUuid)
            verify(openPlan).patchPlan(planUuid, PlanPatch(status = PlanStatus.PAUZE))

            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.PAUZE), plan(PlanStatus.VASTGESTELD))
            service.hervatten(planUuid)
            verify(openPlan).patchPlan(planUuid, PlanPatch(status = PlanStatus.VASTGESTELD))
        }

        @Test
        fun `a concept or closed plan cannot be paused or resumed`() {
            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.CONCEPT))
            val pauzeren = assertFailsWith<ResponseStatusException> { service.pauzeren(planUuid) }

            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.AFGEROND))
            val hervatten = assertFailsWith<ResponseStatusException> { service.hervatten(planUuid) }

            assertEquals(HttpStatus.CONFLICT, pauzeren.statusCode)
            assertEquals(HttpStatus.CONFLICT, hervatten.statusCode)
            verify(openPlan, never()).patchPlan(anyValue(), anyValue())
        }

        @Test
        fun `the beoogde einddatum is validated against the subdoelen before it is written`() {
            val datum = vandaag.plusMonths(6)
            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.VASTGESTELD, beoogdeEinddatum = vandaag.plusMonths(3)))

            service.wijzigBeoogdeEinddatum(planUuid, datum)

            val volgorde = inOrder(validator, openPlan)
            volgorde.verify(validator).validatePlan(planUuid, datum)
            volgorde.verify(openPlan).patchPlan(planUuid, PlanPatch(beoogdeEinddatum = datum))
        }

        @Test
        fun `a beoogde einddatum the validator refuses is not written`() {
            val datum = vandaag.plusDays(1)
            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.VASTGESTELD))
            doThrow(ResponseStatusException(HttpStatus.BAD_REQUEST, "te vroeg")).`when`(validator).validatePlan(planUuid, datum)

            assertFailsWith<ResponseStatusException> { service.wijzigBeoogdeEinddatum(planUuid, datum) }

            verify(openPlan, never()).patchPlan(anyValue(), anyValue())
        }

        @Test
        fun `an unchanged beoogde einddatum is not written and that of a closed plan is refused`() {
            val datum = vandaag.plusMonths(3)
            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.VASTGESTELD, beoogdeEinddatum = datum))
            service.wijzigBeoogdeEinddatum(planUuid, datum)

            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.AFGEBROKEN))
            val fout = assertFailsWith<ResponseStatusException> { service.wijzigBeoogdeEinddatum(planUuid, vandaag.plusMonths(6)) }

            assertEquals(HttpStatus.CONFLICT, fout.statusCode)
            verify(validator, never()).validatePlan(anyValue(), anyValue())
            verify(openPlan, never()).patchPlan(anyValue(), anyValue())
        }

        @Test
        fun `changing the positie moves it to a positietype of the configuratie, named after the type`() {
            val nieuw = Positietype(UUID.randomUUID(), "Positie 2")
            `when`(configuratie.positietypen(CASE)).thenReturn(listOf(huidigePositie, nieuw))

            val wissel = service.wijzigPositie(planUuid, nieuw.uuid)

            assertEquals(PlanLifecycleService.PositieWissel(true, positieUuid, "Positie 1", "Positie 2"), wissel)
            verify(openPlan).patchPositie(positieUuid, PositiePatch(nieuw.uuid, "Positie 2", REDEN_WIJZIGEN))
        }

        @Test
        fun `changing the positie to its current type changes nothing`() {
            `when`(configuratie.positietypen(CASE)).thenReturn(listOf(huidigePositie))

            val wissel = service.wijzigPositie(planUuid, huidigePositie.uuid)

            assertFalse(wissel.gewijzigd)
            verify(openPlan, never()).patchPositie(anyValue(), anyValue())
        }

        @Test
        fun `a positietype outside the configuratie is refused`() {
            `when`(configuratie.positietypen(CASE)).thenReturn(listOf(huidigePositie))

            val fout = assertFailsWith<ResponseStatusException> { service.wijzigPositie(planUuid, UUID.randomUUID()) }

            assertEquals(HttpStatus.BAD_REQUEST, fout.statusCode)
            verify(openPlan, never()).patchPositie(anyValue(), anyValue())
        }

        @Test
        fun `the afsluitcheck counts what still runs in the plan`() {
            val actief = product(ProductStatus.ACTIEF, "Jobcoaching")
            val verlopen = product(ProductStatus.VERLOPEN, "Klaar")
            val gereed = product(ProductStatus.GEREED, "Taalcursus")
            val ingetrokken = product(ProductStatus.INGETROKKEN, "Gestopt")
            val gepland = subdoel(DoelStatus.GEPLAND, producten = listOf(actief, verlopen))
            val gestart = subdoel(DoelStatus.GESTART, "Taal", producten = listOf(gereed))
            val behaald = subdoel(DoelStatus.BEHAALD, "Zorg")
            val afgebroken = subdoel(DoelStatus.AFGEBROKEN, "Schulden", producten = listOf(ingetrokken))
            subdoelen(gepland, gestart, behaald, afgebroken)
            `when`(aanvragen.openVerzoeken(planUuid)).thenReturn(listOf(openVerzoek(gepland.uuid, "Werkfit")))
            actie(gepland.uuid, "Werkgever bellen")
            actie(hoofddoelUuid, "Intake plannen")
            actie(gestart.uuid, "Klaar", status = ActionStatus.COMPLETED)
            actie(gestart.uuid, "Zonder taak", taak = null)
            `when`(ingepland.vanPlan(planUuid)).thenReturn(listOf(ingeplandInstrument(gepland.uuid)))

            val check = service.afsluitCheck(planUuid)

            assertEquals(
                PlanLifecycleService.AfsluitCheck(
                    openSubdoelen = 2,
                    openInstrumentdossiers = listOf("Jobcoaching", "Taalcursus"),
                    openVerzoeken = 1,
                    openTaken = 2,
                    ingeplandeInstrumenten = 1
                ),
                check
            )
        }

        @Test
        fun `the afsluitcheck leaves the verzoeken unknown when they cannot be read`() {
            subdoelen()
            `when`(aanvragen.openVerzoeken(planUuid)).thenThrow(
                RegisterException(Register.OPENPRODUCT, RegisterFailure.UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE, "weg")
            )

            assertNull(service.afsluitCheck(planUuid).openVerzoeken)
        }

        @Test
        fun `closing as afgerond ends the plan today and drops its ingeplande instrumenten`() {
            val gepland = subdoel(DoelStatus.GEPLAND)
            subdoelen(gepland)
            `when`(aanvragen.openVerzoeken(planUuid)).thenReturn(listOf(openVerzoek(gepland.uuid, "Werkfit")))
            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.VASTGESTELD), plan(PlanStatus.AFGEROND))

            val plan = service.afsluiten(planUuid, PlanStatus.AFGEROND, null)

            assertEquals(PlanStatus.AFGEROND, plan.status)
            val volgorde = inOrder(openPlan, ingepland)
            volgorde.verify(openPlan).patchPlan(
                planUuid,
                PlanPatch(status = PlanStatus.AFGEROND, einddatum = vandaag, redenWijziging = REDEN_WIJZIGEN, toelichtingReden = "")
            )
            volgorde.verify(ingepland).verwijderVanPlan(planUuid)
        }

        @Test
        fun `closing as afgebroken records the reason and leaves the einddatum out when the plan started today`() {
            subdoelen()
            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.PAUZE, startdatum = vandaag))

            service.afsluiten(planUuid, PlanStatus.AFGEBROKEN, "  Verhuisd ")

            verify(openPlan).patchPlan(
                planUuid,
                PlanPatch(status = PlanStatus.AFGEBROKEN, einddatum = null, redenWijziging = REDEN_WIJZIGEN, toelichtingReden = "Verhuisd")
            )
        }

        @Test
        fun `closing as afgebroken without a reason is refused`() {
            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.VASTGESTELD))

            val fout = assertFailsWith<ResponseStatusException> { service.afsluiten(planUuid, PlanStatus.AFGEBROKEN, " ") }

            assertEquals(HttpStatus.BAD_REQUEST, fout.statusCode)
            assertEquals("Geef een reden op voor het afbreken", fout.reason)
            verify(openPlan, never()).patchPlan(anyValue(), anyValue())
        }

        @Test
        fun `closing is refused while a product still runs`() {
            val actief = product(ProductStatus.ACTIEF, "Jobcoaching")
            val verlopen = product(ProductStatus.VERLOPEN, "Klaar")
            subdoelen(subdoel(DoelStatus.GESTART, producten = listOf(actief, verlopen)))
            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.VASTGESTELD))

            val fout = assertFailsWith<ResponseStatusException> { service.afsluiten(planUuid, PlanStatus.AFGEROND, null) }

            assertEquals(HttpStatus.CONFLICT, fout.statusCode)
            assertEquals("Sluit eerst de instrumentdossiers af: Jobcoaching", fout.reason)
            verify(openPlan, never()).patchPlan(anyValue(), anyValue())
            verify(ingepland, never()).verwijderVanPlan(anyValue())
        }

        @Test
        fun `closing a plan that has the requested end already only drops its ingeplande instrumenten`() {
            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.AFGEROND))

            service.afsluiten(planUuid, PlanStatus.AFGEROND, null)
            val fout = assertFailsWith<ResponseStatusException> { service.afsluiten(planUuid, PlanStatus.AFGEBROKEN, "Verhuisd") }

            assertEquals(HttpStatus.CONFLICT, fout.statusCode)
            verify(ingepland).verwijderVanPlan(planUuid)
            verify(openPlan, never()).patchPlan(anyValue(), anyValue())
        }

        @Test
        fun `reopening is refused while the inwoner has another active plan of the type`() {
            val ander = andersPlan(BSN, CASE)
            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.AFGEROND))
            `when`(openPlan.findPlan(ander)).thenReturn(Plan(uuid = ander, naam = "Nieuw plan", status = PlanStatus.CONCEPT))

            val fout = assertFailsWith<ResponseStatusException> { service.heractiveren(planUuid) }

            assertEquals(HttpStatus.CONFLICT, fout.statusCode)
            assertTrue(fout.reason!!.contains("'Nieuw plan'"))
            verify(openPlan, never()).reopenPlan(anyValue())
        }

        @Test
        fun `reopening ignores closed plans of the inwoner and plans of another type or inwoner`() {
            val gesloten = andersPlan(BSN, CASE)
            val anderType = andersPlan(BSN, "ander-plantype")
            val andereInwoner = andersPlan("999990019", CASE)
            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.AFGEBROKEN), plan(PlanStatus.VASTGESTELD))
            `when`(openPlan.findPlan(gesloten)).thenReturn(Plan(uuid = gesloten, status = PlanStatus.AFGEROND))

            val plan = service.heractiveren(planUuid)

            assertEquals(PlanStatus.VASTGESTELD, plan.status)
            verify(openPlan).reopenPlan(planUuid)
            verify(openPlan, never()).findPlan(anderType)
            verify(openPlan, never()).findPlan(andereInwoner)
        }

        @Test
        fun `reopening a plan about an object is not bound to one active plan`() {
            planDetails.rows[planUuid] = planDetails.rows[planUuid]!!.copy(subjectType = SubjectSoort.OBJECT)
            val ander = andersPlan(BSN, CASE, SubjectSoort.OBJECT)
            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.AFGEROND))
            `when`(openPlan.findPlan(ander)).thenReturn(Plan(uuid = ander, status = PlanStatus.VASTGESTELD))

            service.heractiveren(planUuid)

            verify(openPlan).reopenPlan(planUuid)
        }

        @Test
        fun `reopening a plan that is not closed changes nothing`() {
            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.VASTGESTELD))

            service.heractiveren(planUuid)

            verify(openPlan, never()).reopenPlan(anyValue())
        }

        private fun andersPlan(sleutel: String, caseDefinitionKey: String, soort: SubjectSoort = SubjectSoort.PERSON): UUID {
            val uuid = UUID.randomUUID()
            planDetails.rows[uuid] = PlanDetails(
                planUuid = uuid, subjectUuid = UUID.randomUUID(), subjectType = soort, subjectSleutel = sleutel,
                caseDefinitionKey = caseDefinitionKey
            )
            return uuid
        }
    }

    @Nested
    inner class Subdoelen {
        private val service = DoelLifecycleService(
            openPlan, planStructuur, configuratie, validator, instrumentLifecycle, aanvragen, ingepland, actionRepository,
            doelDetailsRepository, instrumentDetailsRepository, planOverlay, noOpTransactions()
        )
        private val werk = Subdoeltype(UUID.randomUUID(), "Werk")
        private val taal = Subdoeltype(UUID.randomUUID(), "Taal")

        init {
            `when`(configuratie.subdoeltypen(CASE)).thenReturn(listOf(werk, taal))
        }

        private fun nieuwSubdoel(): () -> NewSubdoel {
            var aangemaakt: NewSubdoel? = null
            `when`(openPlan.createSubdoel(anyValue())).thenAnswer {
                val nieuw = it.arguments[0] as NewSubdoel
                aangemaakt = nieuw
                Subdoel(uuid = NIEUW, naam = nieuw.naam, status = nieuw.status)
            }
            return { aangemaakt!! }
        }

        @Test
        fun `adding a subdoel of a type the plan has already numbers it and puts it last`() {
            val bestaand = subdoel(naam = "Werk")
            doelDetails.rows[bestaand.uuid] = DoelDetails(doelUuid = bestaand.uuid, planUuid = planUuid, sortering = 3)
            subdoelen(bestaand, subdoel(naam = "Taal"))
            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.VASTGESTELD))
            val aangemaakt = nieuwSubdoel()
            val start = vandaag.plusDays(7)
            val einde = vandaag.plusMonths(3)

            val subdoel = service.toevoegen(DoelLifecycleService.NieuwSubdoel(planUuid, werk.uuid, " Meer uren ", start, einde))

            assertEquals("Werk (2)", subdoel.naam)
            assertEquals(
                NewSubdoel(
                    doelUuid = hoofddoelUuid, subdoeltypeUuid = werk.uuid, naam = "Werk (2)", omschrijving = "Meer uren",
                    status = DoelStatus.GEPLAND, beoogdeStartdatum = start, beoogdeEinddatum = einde
                ),
                aangemaakt()
            )
            assertEquals(4, doelDetails.rows[NIEUW]!!.sortering)
            assertEquals(planUuid, doelDetails.rows[NIEUW]!!.planUuid)
            verify(validator).validateSubdoel(planUuid, einde)
        }

        @Test
        fun `a subdoeltype outside the configuratie is refused`() {
            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.VASTGESTELD))

            val fout = assertFailsWith<ResponseStatusException> {
                service.toevoegen(DoelLifecycleService.NieuwSubdoel(planUuid, UUID.randomUUID()))
            }

            assertEquals(HttpStatus.BAD_REQUEST, fout.statusCode)
            assertEquals("Kies een subdoel uit de subdoeltypen van dit plantype", fout.reason)
            verify(openPlan, never()).createSubdoel(anyValue())
        }

        @Test
        fun `a closed plan gets no subdoelen and the beoogde einddatum must lie after the startdatum`() {
            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.AFGEROND))
            val gesloten = assertFailsWith<ResponseStatusException> {
                service.toevoegen(DoelLifecycleService.NieuwSubdoel(planUuid, werk.uuid))
            }

            `when`(openPlan.getPlan(planUuid)).thenReturn(plan(PlanStatus.VASTGESTELD))
            val datum = vandaag.plusDays(10)
            val data = assertFailsWith<ResponseStatusException> {
                service.toevoegen(DoelLifecycleService.NieuwSubdoel(planUuid, werk.uuid, beoogdeStartdatum = datum, beoogdeEinddatum = datum))
            }

            assertEquals(HttpStatus.CONFLICT, gesloten.statusCode)
            assertEquals(HttpStatus.BAD_REQUEST, data.statusCode)
            verify(openPlan, never()).createSubdoel(anyValue())
        }

        @Test
        fun `editing a subdoel validates a changed beoogde einddatum and writes the change`() {
            val subdoel = subdoel(beoogdeStartdatum = vandaag, beoogdeEinddatum = vandaag.plusMonths(1))
            val einde = vandaag.plusMonths(2)

            service.wijzigen(subdoel.uuid, DoelLifecycleService.SubdoelWijziging(omschrijving = " Nieuw ", beoogdeEinddatum = einde))

            verify(validator).validateSubdoel(planUuid, einde)
            verify(openPlan).patchSubdoel(
                subdoel.uuid, DoelPatch(omschrijving = "Nieuw", beoogdeEinddatum = einde, redenWijziging = REDEN_WIJZIGEN)
            )
        }

        @Test
        fun `editing a subdoel does not validate an unchanged beoogde einddatum`() {
            val einde = vandaag.plusMonths(1)
            val subdoel = subdoel(beoogdeEinddatum = einde)

            service.wijzigen(subdoel.uuid, DoelLifecycleService.SubdoelWijziging(beoogdeEinddatum = einde))

            verify(validator, never()).validateSubdoel(anyValue(), anyValue())
        }

        @Test
        fun `editing only the beoogde startdatum is refused when it would pass the current beoogde einddatum`() {
            val subdoel = subdoel(beoogdeStartdatum = vandaag, beoogdeEinddatum = vandaag.plusMonths(1))

            val fout = assertFailsWith<ResponseStatusException> {
                service.wijzigen(subdoel.uuid, DoelLifecycleService.SubdoelWijziging(beoogdeStartdatum = vandaag.plusMonths(2)))
            }

            assertEquals(HttpStatus.BAD_REQUEST, fout.statusCode)
            verify(openPlan, never()).patchSubdoel(anyValue(), anyValue())
        }

        @Test
        fun `starting a gepland subdoel starts it today`() {
            val subdoel = subdoel(DoelStatus.GEPLAND)

            service.starten(subdoel.uuid)

            verify(openPlan).patchSubdoel(
                subdoel.uuid, DoelPatch(status = DoelStatus.GESTART, startdatum = vandaag, redenWijziging = REDEN_WIJZIGEN)
            )
        }

        @Test
        fun `starting a gestart subdoel changes nothing and an ended one is refused`() {
            val gestart = subdoel(DoelStatus.GESTART)
            val behaald = subdoel(DoelStatus.BEHAALD)

            service.starten(gestart.uuid)
            val fout = assertFailsWith<ResponseStatusException> { service.starten(behaald.uuid) }

            assertEquals(HttpStatus.CONFLICT, fout.statusCode)
            verify(openPlan, never()).patchSubdoel(anyValue(), anyValue())
        }

        @Test
        fun `completing a subdoel as behaald ends it today and drops its ingeplande instrumenten`() {
            val subdoel = subdoel(DoelStatus.GESTART, startdatum = vandaag.minusDays(10))

            service.afronden(subdoel.uuid, true, null)

            val volgorde = inOrder(openPlan, ingepland)
            volgorde.verify(openPlan).patchSubdoel(
                subdoel.uuid, DoelPatch(status = DoelStatus.BEHAALD, einddatum = vandaag, redenWijziging = REDEN_WIJZIGEN)
            )
            volgorde.verify(ingepland).verwijderVanDoel(subdoel.uuid)
        }

        @Test
        fun `completing a subdoel as niet behaald aborts it with the toelichting`() {
            val subdoel = subdoel(DoelStatus.GESTART, startdatum = vandaag)

            service.afronden(subdoel.uuid, false, " Geen werk gevonden ")

            verify(openPlan).patchSubdoel(
                subdoel.uuid,
                DoelPatch(
                    status = DoelStatus.AFGEBROKEN, einddatum = null, redenWijziging = REDEN_WIJZIGEN,
                    toelichtingReden = "Geen werk gevonden"
                )
            )
        }

        @Test
        fun `niet behaald needs a toelichting and an aborted subdoel cannot become behaald`() {
            val gestart = subdoel(DoelStatus.GESTART)
            val afgebroken = subdoel(DoelStatus.AFGEBROKEN)

            val zonderToelichting = assertFailsWith<ResponseStatusException> { service.afronden(gestart.uuid, false, "") }
            val beeindigd = assertFailsWith<ResponseStatusException> { service.afronden(afgebroken.uuid, true, null) }

            assertEquals(HttpStatus.BAD_REQUEST, zonderToelichting.statusCode)
            assertEquals(HttpStatus.CONFLICT, beeindigd.statusCode)
            verify(openPlan, never()).patchSubdoel(anyValue(), anyValue())
        }

        @Test
        fun `aborting a subdoel is refused while a product, verzoek or task under it still runs`() {
            val subdoel = subdoel(
                DoelStatus.GESTART,
                producten = listOf(
                    product(ProductStatus.ACTIEF, "Jobcoaching"), product(ProductStatus.GEREED, "Taalcursus"),
                    product(ProductStatus.VERLOPEN, "Klaar")
                )
            )
            `when`(aanvragen.openVerzoekenVoor(subdoel.uuid)).thenReturn(listOf(openVerzoek(subdoel.uuid, "Werkfit")))
            actie(subdoel.uuid, "Werkgever bellen")
            actie(subdoel.uuid, "Afgerond", status = ActionStatus.COMPLETED)

            val fout = assertFailsWith<ResponseStatusException> { service.afbreken(subdoel.uuid, "Niet meer nodig") }

            assertEquals(HttpStatus.CONFLICT, fout.statusCode)
            assertEquals(
                "Sluit eerst af wat nog loopt onder dit subdoel: Jobcoaching (instrumentdossier), Taalcursus (instrumentdossier), " +
                    "Werkfit (aanvraag), Werkgever bellen (taak)",
                fout.reason
            )
            verify(openPlan, never()).patchSubdoel(anyValue(), anyValue())
            verify(ingepland, never()).verwijderVanDoel(anyValue())
        }

        @Test
        fun `aborting a subdoel without running work ends it with the reason`() {
            val subdoel = subdoel(DoelStatus.GEPLAND, producten = listOf(product(ProductStatus.INGETROKKEN)))

            service.afbreken(subdoel.uuid, " Niet meer nodig ")

            val volgorde = inOrder(openPlan, ingepland)
            volgorde.verify(openPlan).patchSubdoel(
                subdoel.uuid,
                DoelPatch(status = DoelStatus.AFGEBROKEN, einddatum = vandaag, redenWijziging = REDEN_WIJZIGEN, toelichtingReden = "Niet meer nodig")
            )
            volgorde.verify(ingepland).verwijderVanDoel(subdoel.uuid)
        }

        @Test
        fun `aborting needs a reason, and a subdoel that is afgebroken already is not written again`() {
            val afgebroken = subdoel(DoelStatus.AFGEBROKEN)

            val zonderReden = assertFailsWith<ResponseStatusException> { service.afbreken(afgebroken.uuid, "  ") }
            service.afbreken(afgebroken.uuid, "Niet meer nodig")

            assertEquals(HttpStatus.BAD_REQUEST, zonderReden.statusCode)
            verify(openPlan, never()).patchSubdoel(anyValue(), anyValue())
            verify(ingepland).verwijderVanDoel(afgebroken.uuid)
        }

        @Test
        fun `removing a subdoel keeps its products and removes their instrument_details rows`() {
            val verlopen = product(ProductStatus.VERLOPEN)
            val ingetrokken = product(ProductStatus.INGETROKKEN)
            val subdoel = subdoel(DoelStatus.BEHAALD, producten = listOf(verlopen, ingetrokken))
            val elders = UUID.randomUUID()
            listOf(verlopen.uuid, ingetrokken.uuid, elders).forEach { instrumentRow(it, planUuid, "behaald") }

            service.verwijderen(subdoel.uuid)

            assertEquals(setOf<Any>(elders), instrumentDetails.rows.keys)
            verify(openPlan).deleteSubdoel(subdoel.uuid)
            verify(openProduct, never()).patchProduct(anyValue(), anyValue())
            verify(planOverlay).deleteDoelDetails(subdoel.uuid)
            verify(ingepland).verwijderVanDoel(subdoel.uuid)
        }

        @Test
        fun `removing a subdoel is refused while a product under it still runs`() {
            val actief = product(ProductStatus.ACTIEF)
            val subdoel = subdoel(DoelStatus.GESTART, producten = listOf(actief))
            instrumentRow(actief.uuid, planUuid)

            val fout = assertFailsWith<ResponseStatusException> { service.verwijderen(subdoel.uuid) }

            assertEquals("Sluit eerst af wat nog loopt onder dit subdoel: Jobcoaching (instrumentdossier)", fout.reason)
            assertTrue(instrumentDetails.rows.containsKey(actief.uuid))
            verify(openPlan, never()).deleteSubdoel(anyValue())
            verify(planOverlay, never()).deleteDoelDetails(anyValue())
        }

        @Test
        fun `removing a subdoel that is gone already only cleans up the overlay`() {
            val weg = UUID.randomUUID()

            service.verwijderen(weg)

            verify(openPlan, never()).deleteSubdoel(anyValue())
            verify(planOverlay).deleteDoelDetails(weg)
            verify(ingepland).verwijderVanDoel(weg)
        }
    }

    @Nested
    inner class Instrumenten {

        private fun gelinkt(product: Product, subdoel: Subdoel?) {
            `when`(openPlan.findSubdoelByProduct(PdcaUrn.product(product.uuid).toString())).thenReturn(subdoel)
        }

        @Test
        fun `starting a gereed instrument makes the product actief today and starts its gepland subdoel`() {
            val gereed = product(ProductStatus.GEREED)
            val subdoel = subdoel(DoelStatus.GEPLAND, producten = listOf(gereed))
            gelinkt(gereed, subdoel)

            val resultaat = instrumentLifecycle.starten(gereed.uuid)

            assertEquals(listOf(InstrumentLifecycleService.GestartSubdoel(subdoel.uuid, "Werk")), resultaat.gestarteSubdoelen)
            verify(openProduct).patchProduct(gereed.uuid, ProductPatch(status = ProductStatus.ACTIEF, startDatum = vandaag))
            verify(openPlan).patchSubdoel(
                subdoel.uuid, DoelPatch(status = DoelStatus.GESTART, startdatum = vandaag, redenWijziging = REDEN_WIJZIGEN)
            )
        }

        @Test
        fun `starting an actief instrument only starts its subdoel when that is still gepland`() {
            val actief = product(ProductStatus.ACTIEF)
            val gestart = subdoel(DoelStatus.GESTART, producten = listOf(actief))
            gelinkt(actief, gestart)

            val resultaat = instrumentLifecycle.starten(actief.uuid)

            assertTrue(resultaat.gestarteSubdoelen.isEmpty())
            verify(openProduct, never()).patchProduct(anyValue(), anyValue())
            verify(openPlan, never()).patchSubdoel(anyValue(), anyValue())
        }

        @Test
        fun `an ended or unknown instrument cannot be started`() {
            val verlopen = product(ProductStatus.VERLOPEN)

            val beeindigd = assertFailsWith<ResponseStatusException> { instrumentLifecycle.starten(verlopen.uuid) }
            val onbekend = assertFailsWith<ResponseStatusException> { instrumentLifecycle.starten(UUID.randomUUID()) }

            assertEquals(HttpStatus.CONFLICT, beeindigd.statusCode)
            assertEquals(HttpStatus.NOT_FOUND, onbekend.statusCode)
            verify(openProduct, never()).patchProduct(anyValue(), anyValue())
        }

        @Test
        fun `the reconciliation starts gepland subdoelen whose product Open Product activated`() {
            val actief = product(ProductStatus.ACTIEF)
            val gereed = product(ProductStatus.GEREED)
            val metActief = subdoel(DoelStatus.GEPLAND, producten = listOf(gereed, actief))
            val metGereed = subdoel(DoelStatus.GEPLAND, "Taal", producten = listOf(gereed))
            `when`(openPlan.listSubdoelen(hoofddoelUuid, DoelStatus.GEPLAND)).thenReturn(listOf(metActief, metGereed))

            // A plan without overlay row fails, and does not stop the others.
            instrumentRow(UUID.randomUUID(), planUuid = UUID.randomUUID())
            instrumentRow(actief.uuid, planUuid)
            instrumentRow(gereed.uuid, planUuid)
            // A plan whose instruments all have a resultaat is not looked at.
            val klaarSubject = UUID.randomUUID()
            val klaar = UUID.randomUUID()
            planDetails.rows[klaar] = PlanDetails(
                planUuid = klaar, subjectUuid = klaarSubject, subjectType = SubjectSoort.PERSON, subjectSleutel = BSN
            )
            instrumentRow(UUID.randomUUID(), klaar, InstrumentLifecycleService.RESULTAAT_BEHAALD)

            instrumentLifecycle.startGeactiveerde()

            verify(openPlan).patchSubdoel(
                metActief.uuid, DoelPatch(status = DoelStatus.GESTART, startdatum = vandaag, redenWijziging = REDEN_WIJZIGEN)
            )
            verify(openPlan, never()).patchSubdoel(eqValue(metGereed.uuid), anyValue())
            verify(openPlan, never()).findPositieOfSubject(klaarSubject)
        }
    }

    companion object {
        private const val CASE = "inwonerplan"
        private const val BSN = "999993653"
        private val NIEUW: UUID = UUID.randomUUID()
    }
}
