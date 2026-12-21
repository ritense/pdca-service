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
import com.ritense.pdca.domain.Bsn
import com.ritense.pdca.domain.ContactmomentDetails
import com.ritense.pdca.domain.DoelDetails
import com.ritense.pdca.domain.InvolvedParty
import com.ritense.pdca.domain.PdcaUrn
import com.ritense.pdca.domain.PhaseConfig
import com.ritense.pdca.domain.PlanDetails
import com.ritense.pdca.domain.PlanIntake
import com.ritense.pdca.domain.PlanIntakeStatus
import com.ritense.pdca.domain.SubjectSoort
import com.ritense.pdca.registers.Register
import com.ritense.pdca.registers.RegisterErrors
import com.ritense.pdca.registers.openplan.Configuratie
import com.ritense.pdca.registers.openplan.Doel
import com.ritense.pdca.registers.openplan.DoelRef
import com.ritense.pdca.registers.openplan.DoelStatus
import com.ritense.pdca.registers.openplan.Doeltype
import com.ritense.pdca.registers.openplan.NewDoel
import com.ritense.pdca.registers.openplan.NewPlan
import com.ritense.pdca.registers.openplan.NewPositie
import com.ritense.pdca.registers.openplan.NewSubdoel
import com.ritense.pdca.registers.openplan.NewSubject
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.Plan
import com.ritense.pdca.registers.openplan.PlanStatus
import com.ritense.pdca.registers.openplan.Positie
import com.ritense.pdca.registers.openplan.PositieRef
import com.ritense.pdca.registers.openplan.Positietype
import com.ritense.pdca.registers.openplan.Subdoel
import com.ritense.pdca.registers.openplan.Subdoeltype
import com.ritense.pdca.registers.openplan.Subject
import com.ritense.pdca.registers.openplan.SubjectRef
import com.ritense.pdca.registers.openplan.SubjectType
import com.ritense.pdca.repository.ContactmomentDetailsRepository
import com.ritense.pdca.repository.DoelDetailsRepository
import com.ritense.pdca.repository.InvolvedPartyRepository
import com.ritense.pdca.repository.PlanDetailsRepository
import com.ritense.pdca.repository.PlanIntakeRepository
import com.ritense.pdca.web.rest.dto.IntakeBetrokkene
import com.ritense.pdca.web.rest.dto.IntakeContactmoment
import com.ritense.pdca.web.rest.dto.IntakeDoel
import com.ritense.pdca.web.rest.dto.IntakeInstrument
import com.ritense.pdca.web.rest.dto.PlanIntakeRequest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The intake (`POST /plan-intake`) against a fake Open Plan: the plan in
 * `concept` with its subject, positie, hoofddoel and subdoelen, the overlay
 * rows, contactmomenten with their evaluaties, betrokkenen and ingeplande
 * instrumenten; validation before the first write; and a retry that resumes
 * what an earlier attempt left instead of creating it twice.
 */
class PlanIntakeServiceTest {

    private val gzacClient = mock(GzacClient::class.java)
    private val phaseConfigService = mock(PhaseConfigService::class.java)
    private val dossierLinkService = mock(DossierLinkService::class.java)
    private val instrumentAanvraagService = mock(InstrumentAanvraagService::class.java)
    private val ingeplandInstrumentService = mock(IngeplandInstrumentService::class.java)
    private val planOverlayService = mock(PlanOverlayService::class.java)
    private val evaluatieService = mock(EvaluatieService::class.java)
    private val klantcontactService = mock(KlantcontactService::class.java)
    private val medewerkerService = mock(MedewerkerService::class.java)
    private val openPlan = mock(OpenPlanGateway::class.java)

    private val intakes = InMemoryRepository(PlanIntake::class, "intakeDossierId")
    private val planDetails = InMemoryRepository(PlanDetails::class, "planUuid")
    private val doelDetails = InMemoryRepository(DoelDetails::class, "doelUuid")
    private val involvedParties = InMemoryRepository(InvolvedParty::class, "id")
    private val contactmomentDetails = InMemoryRepository(ContactmomentDetails::class, "contactmomentUuid")

    /** Open Klant's klantcontacten as the fake register keeps them. */
    private val klantcontacten = mutableListOf<Klantcontact>()
    private val nieuweContactmomenten = mutableListOf<NewContactmoment>()

    /** Open Plan's state as the fake register keeps it, and every create request it got. */
    private val plannen = linkedMapOf<UUID, Plan>()
    private val subjecten = mutableListOf<Subject>()
    private val posities = mutableListOf<Positie>()
    private val doelen = mutableListOf<Doel>()
    private val subdoelen = mutableListOf<Subdoel>()
    private val nieuwePlannen = mutableListOf<NewPlan>()
    private val nieuweSubjecten = mutableListOf<NewSubject>()
    private val nieuwePosities = mutableListOf<NewPositie>()
    private val nieuweDoelen = mutableListOf<NewDoel>()
    private val nieuweSubdoelen = mutableListOf<NewSubdoel>()

    private val verzoeken = mutableListOf<InstrumentAanvraagService.VerzoekRecord>()
    private val ingeplande = mutableListOf<IngeplandInstrumentService.Ingepland>()

    /** Step names that fail (once) with an unavailable register. */
    private val falen = mutableSetOf<String>()

    private val configuratie = Configuratie(UUID.randomUUID(), CONFIGURATIE)
    private val werkfit = Positietype(UUID.randomUUID(), "Werkfit")
    private val werken = Doeltype(UUID.randomUUID(), "Werken")
    private val werk = Subdoeltype(UUID.randomUUID(), "Werk")
    private val taal = Subdoeltype(UUID.randomUUID(), "Taal")

    private val vandaag: LocalDate = LocalDate.now()

    private lateinit var service: PlanIntakeService

    @BeforeEach
    fun setUp() {
        service = PlanIntakeService(
            gzacClient = gzacClient,
            dossierLinkService = dossierLinkService,
            phaseConfigService = phaseConfigService,
            configuratieService = ConfiguratieService(phaseConfigService, openPlan),
            planIntakeRepository = intakes.proxy(
                PlanIntakeRepository::class,
                // Each statement answers the row after it, or null when its WHERE does not match.
                mapOf<String, (Array<Any?>) -> PlanIntake?>(
                    "reserve" to { args ->
                        val id = args[0] as String
                        if (intakes.rows.containsKey(id)) null else PlanIntake(intakeDossierId = id)
                    },
                    "claim" to { args ->
                        val nu = args[2] as LocalDateTime
                        matching(args[0]) { it.status == PlanIntakeStatus.IN_AANMAAK && (it.claimedUntil?.isBefore(nu) ?: true) }
                            ?.let { it.copy(claimToken = args[1] as String, claimedUntil = args[3] as LocalDateTime) }
                    },
                    "renew" to { args ->
                        matching(args[0]) { it.claimToken == args[1] && it.status == PlanIntakeStatus.IN_AANMAAK }
                            ?.let { it.copy(claimedUntil = args[3] as LocalDateTime) }
                    },
                    "recordPlan" to { args ->
                        matching(args[0]) { it.claimToken == args[1] && it.status == PlanIntakeStatus.IN_AANMAAK }
                            ?.let { it.copy(planUuid = args[2] as UUID) }
                    },
                    "complete" to { args ->
                        matching(args[0]) { it.claimToken == args[1] && it.status == PlanIntakeStatus.IN_AANMAAK }
                            ?.let { it.copy(status = PlanIntakeStatus.GEREED, claimToken = null, claimedUntil = null) }
                    },
                    "release" to { args ->
                        matching(args[0]) { it.claimToken == args[1] }?.let { it.copy(claimToken = null, claimedUntil = null) }
                    },
                    "reopen" to { args ->
                        matching(args[0]) { it.status == PlanIntakeStatus.GEREED && it.planUuid == args[1] }
                            ?.let { it.copy(status = PlanIntakeStatus.IN_AANMAAK, planUuid = null) }
                    },
                    "reopenWithoutPlan" to { args ->
                        matching(args[0]) { it.status == PlanIntakeStatus.GEREED && it.planUuid == null }
                            ?.let { it.copy(status = PlanIntakeStatus.IN_AANMAAK) }
                    }
                ).mapValues { (_, update) -> { args: Array<Any?> -> update(args)?.let { intakes.rows[it.intakeDossierId] = it; 1 } ?: 0 } }
            ),
            planDetailsRepository = planDetails.proxy(PlanDetailsRepository::class),
            doelDetailsRepository = doelDetails.proxy(DoelDetailsRepository::class),
            contactmomentDetailsRepository = contactmomentDetails.proxy(ContactmomentDetailsRepository::class),
            involvedPartyRepository = involvedParties.proxy(InvolvedPartyRepository::class),
            medewerkerService = medewerkerService,
            klantcontactService = klantcontactService,
            evaluatieService = evaluatieService,
            instrumentAanvraagService = instrumentAanvraagService,
            ingeplandInstrumentService = ingeplandInstrumentService,
            planOverlayService = planOverlayService,
            openPlanGateway = openPlan,
            transactionTemplate = noOpTransactions(),
            objectMapper = jacksonObjectMapper()
        )

        `when`(gzacClient.getDocument(INTAKE)).thenReturn(mapOf("definitionId" to mapOf("name" to "intake-werk-participatie")))
        `when`(phaseConfigService.findByCaseDefinitionKey("intake-werk-participatie")).thenReturn(
            PhaseConfig(caseDefinitionKey = "intake-werk-participatie", planCaseDefinitionKey = PLAN_CASE)
        )
        `when`(phaseConfigService.findByCaseDefinitionKey(PLAN_CASE)).thenReturn(
            PhaseConfig(caseDefinitionKey = PLAN_CASE, configuratieNaam = CONFIGURATIE)
        )
        `when`(medewerkerService.find(MILA)).thenReturn(MedewerkerInfo(MILA, "Mila de Boer", "m.deboer@werkse.nl", "", "Arbeidscoach", "Werkse!", true))
        `when`(medewerkerService.find(JAN)).thenReturn(MedewerkerInfo(JAN, "Jan Smit", "j.smit@werkse.nl", "", "Klantmanager", "Werkse!", true))

        // The configuratie of the plan case type and its types.
        `when`(openPlan.findConfiguratieByNaam(CONFIGURATIE)).thenReturn(configuratie)
        `when`(openPlan.listPositietypen(configuratie.uuid)).thenReturn(listOf(werkfit))
        `when`(openPlan.listDoeltypen(configuratie.uuid)).thenReturn(listOf(werken))
        `when`(openPlan.listSubdoeltypen(configuratie.uuid)).thenReturn(listOf(werk, taal))

        // Plans: found by uuid and by their (unique) naam.
        `when`(openPlan.findPlan(anyValue())).thenAnswer { plannen[it.arguments[0]] }
        `when`(openPlan.findPlanByNaam(anyValue())).thenAnswer { inv -> plannen.values.firstOrNull { it.naam == inv.arguments[0] } }
        `when`(openPlan.createPlan(anyValue())).thenAnswer {
            val nieuw = (it.arguments[0] as NewPlan).also { n -> nieuwePlannen += n }
            val plan = Plan(
                uuid = UUID.randomUUID(), naam = nieuw.naam, omschrijving = nieuw.omschrijving, status = nieuw.status,
                startdatum = nieuw.startdatum, beoogdeEinddatum = nieuw.beoogdeEinddatum, eigenaar = nieuw.eigenaar
            )
            plannen[plan.uuid] = plan
            faal("plan-antwoord")
            plan
        }
        `when`(openPlan.createSubject(anyValue())).thenAnswer {
            val nieuw = (it.arguments[0] as NewSubject).also { n -> nieuweSubjecten += n }
            faal("subject")
            Subject(UUID.randomUUID(), plannen[nieuw.planUuid], nieuw.subjecttype, nieuw.bsn, nieuw.klant, nieuw.ruimtelijkObject)
                .also { s -> subjecten += s }
        }
        `when`(openPlan.findPositieOfSubject(anyValue())).thenAnswer { inv -> posities.firstOrNull { it.subject?.uuid == inv.arguments[0] } }
        `when`(openPlan.createPositie(anyValue())).thenAnswer {
            val nieuw = (it.arguments[0] as NewPositie).also { n -> nieuwePosities += n }
            Positie(UUID.randomUUID(), SubjectRef(nieuw.subjectUuid), Positietype(nieuw.positietypeUuid), nieuw.naam)
                .also { p -> posities += p }
                .also { faal("positie-antwoord") }
        }
        `when`(openPlan.listDoelenOfPositie(anyValue())).thenAnswer { inv -> doelen.filter { it.positie?.uuid == inv.arguments[0] } }
        `when`(openPlan.createDoel(anyValue())).thenAnswer {
            val nieuw = (it.arguments[0] as NewDoel).also { n -> nieuweDoelen += n }
            Doel(
                uuid = UUID.randomUUID(), positie = PositieRef(nieuw.positieUuid), doeltype = Doeltype(nieuw.doeltypeUuid),
                naam = nieuw.naam, omschrijving = nieuw.omschrijving, status = nieuw.status, startdatum = nieuw.startdatum
            ).also { d -> doelen += d }.also { faal("doel-antwoord") }
        }
        `when`(openPlan.listSubdoelen(anyValue<UUID>())).thenAnswer { inv -> subdoelen.filter { it.doel?.uuid == inv.arguments[0] } }
        `when`(openPlan.createSubdoel(anyValue())).thenAnswer {
            val nieuw = it.arguments[0] as NewSubdoel
            faal("subdoel-${nieuw.naam}")
            nieuweSubdoelen += nieuw
            Subdoel(
                uuid = UUID.randomUUID(), doel = DoelRef(nieuw.doelUuid), subdoeltype = Subdoeltype(nieuw.subdoeltypeUuid),
                naam = nieuw.naam, omschrijving = nieuw.omschrijving, status = nieuw.status
            ).also { s -> subdoelen += s }
        }

        `when`(dossierLinkService.ensurePlanDossier(anyValue(), anyValue())).thenAnswer {
            faal("dossier")
            val planUuid = it.arguments[0] as UUID
            planDetails.rows[planUuid]!!.dossierId = "plan-dossier"
            "plan-dossier" to true
        }
        doAnswer { planDetails.rows.remove(it.arguments[0]); null }.`when`(planOverlayService).deletePlanDetails(anyValue())
        `when`(klantcontactService.ofPlan(anyValue())).thenAnswer { inv -> klantcontacten.filter { it.planUuid == inv.arguments[0] } }
        `when`(klantcontactService.create(anyValue())).thenAnswer {
            val nieuw = (it.arguments[0] as NewContactmoment).also { n -> nieuweContactmomenten += n }
            klantcontacten += Klantcontact(
                uuid = UUID.randomUUID(),
                planUuid = nieuw.planUuid,
                onderwerp = "Evaluatie: Plan",
                indicatieContactGelukt = if (nieuw.afgerond) true else null,
                plaatsgevondenOp = nieuw.plaatsgevondenOp
            )
            faal("klantcontact-antwoord")
            klantcontacten.last().uuid
        }
        `when`(evaluatieService.planIn(anyValue(), anyValue(), anyValue())).thenAnswer {
            faal("evaluatie")
            null
        }
        `when`(instrumentAanvraagService.verzoekenVoor(anyValue())).thenAnswer { inv -> verzoeken.filter { it.doelUuid == inv.arguments[0] } }
        `when`(ingeplandInstrumentService.isIngepland(anyValue(), anyValue())).thenAnswer { inv ->
            ingeplande.any { it.doelUuid == inv.arguments[0] && it.productUrn == inv.arguments[1] }
        }
        `when`(ingeplandInstrumentService.planIn(anyValue(), anyValue(), anyValue(), anyValue())).thenAnswer {
            val code = it.arguments[2] as String
            faal("ingepland-$code")
            IngeplandInstrumentService.Ingepland(
                UUID.randomUUID(), it.arguments[0] as UUID, it.arguments[1] as UUID, UUID.randomUUID(),
                PdcaUrn.producttype(code).toString(), (it.arguments[3] as LocalDate).toString(), null
            ).also { rij -> ingeplande += rij }
        }
    }

    // ------------------------------------------------------------ the build

    @Test
    fun `the whole plan is built and the intake is GEREED`() {
        val response = service.createPlanFromIntake(request(IntakeInstrument("TAALCOACH", "Taal"), IntakeInstrument("JOBCOACH", "Werk")))

        val plan = plannen.values.single()
        assertEquals(plan.uuid.toString(), response.planUuid)
        assertEquals(INTAKE, response.documentId)
        assertEquals("plan-dossier", response.planDossierId)
        assertEquals(2, response.doelen)
        assertEquals(2, response.instrumentenIngepland)
        assertEquals(1, response.betrokkenen)
        assertFalse(response.bestaand)
        assertFalse(response.hervat)
        assertTrue(response.warnings.isEmpty())
        assertEquals(1, subjecten.size)
        assertEquals(1, posities.size)
        assertEquals(1, doelen.size)
        assertEquals(2, subdoelen.size)
        assertTrue(subdoelen.all { it.doel?.uuid == doelen.single().uuid }, "the subdoelen hang under the hoofddoel")
        verify(dossierLinkService).ensurePlanDossier(plan.uuid, "Erika de Goede")
        val reservering = intakes.rows[INTAKE]!!
        assertEquals(PlanIntakeStatus.GEREED, reservering.status)
        assertEquals(plan.uuid, reservering.planUuid)
        assertNull(reservering.claimedUntil)
        assertNull(reservering.claimToken)
    }

    @Test
    fun `the plan is created as concept, named after the titel, with the casemanager as eigenaar`() {
        service.createPlanFromIntake(
            request().copy(
                titel = "  Plan Erika  ",
                startdatum = "2030-01-07T00:00:00+01:00",
                streefEinddatum = "2030-12-31",
                betrokkenen = listOf(IntakeBetrokkene(medewerkerUuid = JAN), IntakeBetrokkene(medewerkerUuid = MILA, casemanager = true))
            )
        )

        assertEquals(
            NewPlan(
                naam = "Plan Erika",
                omschrijving = NOTITIE,
                status = PlanStatus.CONCEPT,
                startdatum = LocalDate.of(2030, 1, 7),
                beoogdeEinddatum = LocalDate.of(2030, 12, 31),
                eigenaar = "urn:pdca:openorganisatie:medewerker:$MILA"
            ),
            nieuwePlannen.single()
        )
        assertTrue(plannen.values.single().isConcept)
    }

    @Test
    fun `a plan without casemanager, toelichting or startdatum starts today without eigenaar`() {
        service.createPlanFromIntake(
            request().copy(notitie = null, startdatum = null, betrokkenen = listOf(IntakeBetrokkene(medewerkerUuid = JAN)))
        )

        assertEquals(NewPlan(naam = TITEL, omschrijving = "", status = PlanStatus.CONCEPT, startdatum = vandaag), nieuwePlannen.single())
        assertEquals(listOf(JAN to false), involvedParties.rows.values.map { it.medewerkerUuid to it.isPrimary })
    }

    @Test
    fun `the inwoner becomes the plan's persoon subject and is indexed in the overlay`() {
        service.createPlanFromIntake(request().copy(subjectId = " $BSN "))

        val plan = plannen.values.single()
        assertEquals(
            NewSubject(planUuid = plan.uuid, subjecttype = SubjectType.PERSOON, bsn = BSN, klant = "urn:pdca:openklant:klant:$BSN"),
            nieuweSubjecten.single()
        )
        val details = planDetails.rows.values.single()
        assertEquals(plan.uuid, details.planUuid)
        assertEquals(subjecten.single().uuid, details.subjectUuid)
        assertEquals(SubjectSoort.PERSON, details.subjectType)
        assertEquals(BSN, details.subjectSleutel)
        assertEquals(PLAN_CASE, details.caseDefinitionKey)
        assertEquals(INTAKE, details.intakeDossierId)
        assertEquals("Jongeren", details.subdoelgroep)
        assertEquals("plan-dossier", details.dossierId)
    }

    @Test
    fun `the beginpositie becomes the subject's positie, named after its positietype`() {
        service.createPlanFromIntake(request())

        assertEquals(
            NewPositie(subjectUuid = subjecten.single().uuid, positietypeUuid = werkfit.uuid, naam = "Werkfit"),
            nieuwePosities.single()
        )
    }

    @Test
    fun `the hoofddoel hangs under the positie, named after its doeltype with the toelichting as omschrijving`() {
        service.createPlanFromIntake(request().copy(startdatum = "2030-01-07"))

        assertEquals(
            NewDoel(
                positieUuid = posities.single().uuid,
                doeltypeUuid = werken.uuid,
                naam = "Werken",
                omschrijving = NOTITIE,
                status = DoelStatus.GESTART,
                startdatum = LocalDate.of(2030, 1, 7)
            ),
            nieuweDoelen.single()
        )
        val hoofddoel = doelDetails.rows[doelen.single().uuid]!!
        assertEquals(PlanIntakeService.HOOFDDOEL_SORTERING, hoofddoel.sortering)
        assertEquals(plannen.keys.single(), hoofddoel.planUuid)
    }

    @Test
    fun `a plan without beginpositie and hoofddoel has only its subject`() {
        val response = service.createPlanFromIntake(request().copy(beginPositie = null, hoofddoel = null, doelen = emptyList()))

        assertEquals(1, subjecten.size)
        assertTrue(posities.isEmpty())
        assertTrue(doelen.isEmpty())
        assertEquals(0, response.doelen)
        assertEquals(PlanIntakeStatus.GEREED, intakes.rows[INTAKE]!!.status)
    }

    @Test
    fun `subdoelen get their status and dates in Open Plan and are numbered when their type repeats`() {
        val vorigeMaand = vandaag.minusMonths(1)
        val response = service.createPlanFromIntake(
            request().copy(
                startdatum = "2030-01-07",
                streefEinddatum = "2030-12-31",
                doelen = listOf(
                    IntakeDoel(doelType = "Werk", beschrijving = "Betaald werk", toelichting = "Wil in de zorg werken", streefEinddatum = "2030-06-30"),
                    IntakeDoel(doelType = "Taal", status = "gestart", startdatum = "2030-02-01T00:00:00+01:00"),
                    IntakeDoel(doelType = "Werk", status = "afgerond", resultaat = "behaald", startdatum = vorigeMaand.toString()),
                    IntakeDoel(doelType = "Taal", status = "Afgerond", resultaat = " Gefaald ", startdatum = vorigeMaand.toString()),
                    IntakeDoel(doelType = "Werk", status = "afgerond", startdatum = vandaag.toString())
                )
            )
        )

        val hoofddoel = doelen.single().uuid
        assertEquals(
            listOf(
                NewSubdoel(
                    doelUuid = hoofddoel, subdoeltypeUuid = werk.uuid, naam = "Werk", omschrijving = "Betaald werk",
                    status = DoelStatus.GEPLAND, beoogdeStartdatum = LocalDate.of(2030, 1, 7),
                    beoogdeEinddatum = LocalDate.of(2030, 6, 30), notitieExtern = "Wil in de zorg werken"
                ),
                NewSubdoel(
                    doelUuid = hoofddoel, subdoeltypeUuid = taal.uuid, naam = "Taal", omschrijving = "",
                    status = DoelStatus.GESTART, startdatum = LocalDate.of(2030, 2, 1)
                ),
                NewSubdoel(
                    doelUuid = hoofddoel, subdoeltypeUuid = werk.uuid, naam = "Werk (2)", omschrijving = "",
                    status = DoelStatus.BEHAALD, startdatum = vorigeMaand, einddatum = vandaag
                ),
                NewSubdoel(
                    doelUuid = hoofddoel, subdoeltypeUuid = taal.uuid, naam = "Taal (2)", omschrijving = "",
                    status = DoelStatus.AFGEBROKEN, startdatum = vorigeMaand, einddatum = vandaag,
                    toelichtingReden = PlanIntakeService.NIET_BEHAALD
                ),
                // Ended the day it started: Open Plan wants an einddatum after the startdatum, so it is left out.
                NewSubdoel(
                    doelUuid = hoofddoel, subdoeltypeUuid = werk.uuid, naam = "Werk (3)", omschrijving = "",
                    status = DoelStatus.BEHAALD, startdatum = vandaag
                )
            ),
            nieuweSubdoelen
        )
        assertEquals("Niet behaald", PlanIntakeService.NIET_BEHAALD)
        assertEquals(5, response.doelen)
        assertEquals(listOf(0, 1, 2, 3, 4), subdoelen.map { doelDetails.rows[it.uuid]!!.sortering })
    }

    @Test
    fun `betrokkenen are saved with the first flagged one as the only casemanager`() {
        service.createPlanFromIntake(
            request().copy(
                betrokkenen = listOf(
                    IntakeBetrokkene(medewerkerUuid = JAN),
                    IntakeBetrokkene(medewerkerUuid = MILA, casemanager = true),
                    IntakeBetrokkene(medewerkerUuid = PIET, casemanager = true)
                )
            ).also { `when`(medewerkerService.find(PIET)).thenReturn(MedewerkerInfo(PIET, "Piet", "", "", "", "", true)) }
        )

        assertEquals(
            listOf(JAN to false, MILA to true, PIET to false),
            involvedParties.rows.values.map { it.medewerkerUuid to it.isPrimary }
        )
        assertEquals(PdcaUrn.medewerker(MILA), plannen.values.single().eigenaar)
    }

    // ------------------------------------------------------------ object plans

    @Test
    fun `an object plan gets a fysiek_object subject and is indexed by its object id`() {
        service.createPlanFromIntake(request().copy(subjectType = "OBJECT", subjectId = " binnenhof ", subjectNaam = "Binnenhof"))

        val plan = plannen.values.single()
        assertEquals(
            NewSubject(planUuid = plan.uuid, subjecttype = SubjectType.FYSIEK_OBJECT, ruimtelijkObject = "urn:pdca:objecten:object:binnenhof"),
            nieuweSubjecten.single()
        )
        val details = planDetails.rows.values.single()
        assertEquals(SubjectSoort.OBJECT, details.subjectType)
        assertEquals("binnenhof", details.subjectSleutel)
        verify(dossierLinkService).ensurePlanDossier(plan.uuid, "Binnenhof")
    }

    @Test
    fun `an object plan without object id is refused`() {
        val fout = assertFailsWith<ResponseStatusException> {
            service.createPlanFromIntake(request().copy(subjectType = "OBJECT", subjectId = " "))
        }

        assertEquals(HttpStatus.BAD_REQUEST, fout.statusCode)
        assertTrue(fout.reason!!.contains("het object-ID ontbreekt"), fout.reason)
        verify(openPlan, never()).createPlan(anyValue())
    }

    @Test
    fun `the one-active-plan rule is for inwoners, so an object may have several plans`() {
        bestaandPlan(PlanStatus.VASTGESTELD, sleutel = "binnenhof", soort = SubjectSoort.OBJECT)

        service.createPlanFromIntake(request().copy(subjectType = "OBJECT", subjectId = "binnenhof"))

        assertEquals(2, plannen.size)
    }

    @Test
    fun `the products of an object plan are owned by a contact person with a valid bsn`() {
        assertTrue(Bsn.isValid(PlanIntakeService.OBJECT_CONTACT_BSN))
    }

    // ---------------------------------------------------------- validation

    @Test
    fun `everything is validated before the first write`() {
        val fout = assertFailsWith<ResponseStatusException> {
            service.createPlanFromIntake(
                request().copy(
                    titel = "x".repeat(PlanIntakeService.TITEL_MAX + 1),
                    startdatum = "1-2-2026",
                    doelen = listOf(
                        IntakeDoel(doelType = "Onbekend"),
                        IntakeDoel(doelType = "Werk", status = "bezig"),
                        IntakeDoel(doelType = "Taal", resultaat = "half"),
                        IntakeDoel(doelType = "Werk", startdatum = "2030-03-01", streefEinddatum = "2030-03-01"),
                        IntakeDoel(doelType = "Taal", status = "afgerond", startdatum = "2099-01-01"),
                        IntakeDoel(doelType = "Werk", streefEinddatum = vandaag.minusDays(1).toString())
                    ),
                    contactmomenten = listOf(IntakeContactmoment(datum = "morgen", status = "misschien")),
                    betrokkenen = listOf(
                        IntakeBetrokkene(medewerkerUuid = ONBEKEND),
                        IntakeBetrokkene(medewerkerUuid = MILA),
                        IntakeBetrokkene(medewerkerUuid = MILA)
                    )
                )
            )
        }

        assertEquals(HttpStatus.BAD_REQUEST, fout.statusCode)
        val reden = fout.reason!!
        assertTrue(reden.startsWith("Het plan kan niet worden aangemaakt: "), reden)
        listOf(
            "de titel is langer dan 255 tekens",
            "startdatum '1-2-2026' is geen geldige datum (jjjj-mm-dd)",
            "subdoel 'Onbekend' komt niet voor bij de subdoeltypen van dit plantype",
            "onbekende status 'bezig' bij subdoel 'Werk'",
            "onbekend resultaat 'half' bij subdoel 'Taal'",
            "de beoogde einddatum ligt niet na de startdatum (subdoel 'Werk')",
            "een afgerond subdoel kan niet in de toekomst zijn gestart (subdoel 'Taal')",
            "de beoogde einddatum van een subdoel kan niet in het verleden liggen (subdoel 'Werk')",
            "evaluatiedatum 'morgen' is geen geldige datum",
            "onbekende status 'misschien' bij een evaluatie",
            "medewerker $ONBEKEND is niet bekend in Open Organisatie",
            "medewerker $MILA staat meer dan eens bij de betrokkenen"
        ).forEach { assertTrue(reden.contains(it), "missing '$it' in: $reden") }
        assertNothingWritten()
    }

    @Test
    fun `the types must come from the Open Plan configuratie of the plan case type`() {
        val fout = assertFailsWith<ResponseStatusException> {
            service.createPlanFromIntake(request().copy(beginPositie = "Zelfredzaam", hoofddoel = "Wonen"))
        }

        val reden = fout.reason!!
        assertTrue(reden.contains("positie 'Zelfredzaam' komt niet voor bij de positietypen van dit plantype"), reden)
        assertTrue(reden.contains("hoofddoel 'Wonen' komt niet voor bij de doeltypen van dit plantype"), reden)
        assertNothingWritten()
    }

    @Test
    fun `subdoelen need a hoofddoel and a hoofddoel needs a beginpositie`() {
        val zonderHoofddoel = assertFailsWith<ResponseStatusException> { service.createPlanFromIntake(request().copy(hoofddoel = " ")) }
        assertTrue(zonderHoofddoel.reason!!.contains("subdoelen vragen om een hoofddoel"), zonderHoofddoel.reason)

        val zonderPositie = assertFailsWith<ResponseStatusException> { service.createPlanFromIntake(request().copy(beginPositie = null)) }
        assertTrue(zonderPositie.reason!!.contains("een hoofddoel vraagt om een beginpositie"), zonderPositie.reason)
        assertNothingWritten()
    }

    @Test
    fun `texts longer than the registers accept are refused`() {
        val lang = "x".repeat(PlanIntakeService.TEKST_MAX + 1)
        val fout = assertFailsWith<ResponseStatusException> {
            service.createPlanFromIntake(
                request().copy(
                    notitie = lang,
                    doelen = listOf(IntakeDoel(doelType = "Werk", beschrijving = lang, toelichting = lang)),
                    contactmomenten = listOf(IntakeContactmoment(datum = "2030-02-03", notitie = "x".repeat(KlantcontactService.INHOUD_MAX_LENGTH + 1)))
                )
            )
        }

        val reden = fout.reason!!
        assertTrue(reden.contains("de toelichting is langer dan 1000 tekens"), reden)
        assertTrue(reden.contains("de toelichting bij subdoel 'Werk' is langer dan 1000 tekens"), reden)
        assertTrue(reden.contains("de externe notitie bij subdoel 'Werk' is langer dan 1000 tekens"), reden)
        assertTrue(reden.contains("de notitie bij een evaluatie is langer dan ${KlantcontactService.INHOUD_MAX_LENGTH} tekens"), reden)
        assertNothingWritten()
    }

    @Test
    fun `a subdoel cannot end after the plan`() {
        val fout = assertFailsWith<ResponseStatusException> {
            service.createPlanFromIntake(
                request().copy(streefEinddatum = "2030-06-30", doelen = listOf(IntakeDoel(doelType = "Werk", streefEinddatum = "2030-07-01")))
            )
        }

        assertTrue(fout.reason!!.contains("(subdoel 'Werk')"), fout.reason)
        assertNothingWritten()
    }

    @Test
    fun `a plan cannot end on or before its startdatum`() {
        // Open Plan wants the beoogde einddatum strictly after the startdatum.
        val fout = assertFailsWith<ResponseStatusException> {
            service.createPlanFromIntake(request().copy(startdatum = "2030-01-07", streefEinddatum = "2030-01-07", doelen = emptyList()))
        }

        assertEquals(HttpStatus.BAD_REQUEST, fout.statusCode)
        assertNothingWritten()
    }

    @Test
    fun `a plan case type without Open Plan configuratie is refused`() {
        `when`(phaseConfigService.findByCaseDefinitionKey(PLAN_CASE)).thenReturn(PhaseConfig(caseDefinitionKey = PLAN_CASE))

        val fout = assertFailsWith<ResponseStatusException> { service.createPlanFromIntake(request()) }

        assertEquals(HttpStatus.BAD_REQUEST, fout.statusCode)
        assertEquals("Voor case type '$PLAN_CASE' is geen Open Plan-configuratie ingesteld", fout.reason)
        assertNothingWritten()
    }

    @Test
    fun `a dossier that is no intake case type is refused`() {
        `when`(gzacClient.getDocument(INTAKE)).thenReturn(mapOf("definitionId" to mapOf("name" to "losse-zaak")))

        val fout = assertFailsWith<ResponseStatusException> { service.createPlanFromIntake(request()) }

        assertEquals(HttpStatus.BAD_REQUEST, fout.statusCode)
        assertTrue(fout.reason!!.startsWith("Dossiertype 'losse-zaak' is geen intake-dossiertype"), fout.reason)
        assertNothingWritten()
    }

    // ------------------------------------------------------- unique titel

    @Test
    fun `a titel another plan carries is refused`() {
        bestaandPlan(PlanStatus.AFGEROND, naam = TITEL, sleutel = "111222333")

        val fout = assertFailsWith<ResponseStatusException> { service.createPlanFromIntake(request()) }

        assertEquals(HttpStatus.BAD_REQUEST, fout.statusCode)
        assertEquals("Het plan kan niet worden aangemaakt: ${PlanIntakeService.TITEL_BESTAAT}", fout.reason)
        assertNothingWritten()
    }

    @Test
    fun `the titel is compared trimmed`() {
        bestaandPlan(PlanStatus.AFGEROND, naam = TITEL, sleutel = "111222333")

        val fout = assertFailsWith<ResponseStatusException> { service.createPlanFromIntake(request().copy(titel = " $TITEL ")) }

        assertTrue(fout.reason!!.contains(PlanIntakeService.TITEL_BESTAAT), fout.reason)
    }

    // ----------------------------------------------- one active plan per inwoner

    @Test
    fun `an inwoner with an active plan of the plan case type gets no second one`() {
        bestaandPlan(PlanStatus.VASTGESTELD)

        val fout = assertFailsWith<ResponseStatusException> { service.createPlanFromIntake(request()) }

        assertEquals(HttpStatus.BAD_REQUEST, fout.statusCode)
        assertTrue(
            fout.reason!!.contains("deze inwoner heeft al een actief plan van het type '$PLAN_CASE'; rond dat plan eerst af of breek het af"),
            fout.reason
        )
        assertNothingWritten()
    }

    @Test
    fun `a concept or paused plan is active too`() {
        listOf(PlanStatus.CONCEPT, PlanStatus.PAUZE).forEach { status ->
            plannen.clear()
            planDetails.rows.clear()
            bestaandPlan(status)

            assertFailsWith<ResponseStatusException>(status) { service.createPlanFromIntake(request()) }
        }
    }

    @Test
    fun `an ended plan, a plan of another case type or a plan gone from Open Plan does not block a new one`() {
        bestaandPlan(PlanStatus.AFGEROND)
        bestaandPlan(PlanStatus.AFGEBROKEN)
        bestaandPlan(PlanStatus.VASTGESTELD, caseDefinitionKey = "schuldhulp")
        bestaandPlan(PlanStatus.VASTGESTELD).also { plannen.remove(it) }

        service.createPlanFromIntake(request())

        assertEquals(PlanIntakeStatus.GEREED, intakes.rows[INTAKE]!!.status)
    }

    // ---------------------------------------------------- idempotent retry

    @Test
    fun `a plan whose creation answer got lost is adopted by its naam instead of created again`() {
        falen += "plan-antwoord"
        assertFailsWith<ResponseStatusException> { service.createPlanFromIntake(request()) }
        assertEquals(1, plannen.size)
        assertTrue(planDetails.rows.isEmpty())

        val response = service.createPlanFromIntake(request())

        assertTrue(response.hervat)
        assertEquals(1, plannen.size)
        assertEquals(plannen.keys.single(), planDetails.rows.keys.single())
        assertEquals(plannen.keys.single(), intakes.rows[INTAKE]!!.planUuid)
        verify(openPlan, times(1)).createPlan(anyValue())
    }

    @Test
    fun `a retry after the plan dossier failed resumes without a second subject, positie or doel`() {
        falen += "dossier"
        assertFailsWith<ResponseStatusException> { service.createPlanFromIntake(request(IntakeInstrument("JOBCOACH", "Werk"))) }
        assertEquals(PlanIntakeStatus.IN_AANMAAK, intakes.rows[INTAKE]!!.status)
        assertNull(intakes.rows[INTAKE]!!.claimedUntil, "a failed attempt releases its claim")
        verify(ingeplandInstrumentService, never()).planIn(anyValue(), anyValue(), anyValue(), anyValue())

        val response = service.createPlanFromIntake(request(IntakeInstrument("JOBCOACH", "Werk")))

        assertTrue(response.hervat)
        assertEquals("plan-dossier", response.planDossierId)
        assertEquals(1, plannen.size)
        assertEquals(1, subjecten.size)
        assertEquals(1, posities.size)
        assertEquals(1, doelen.size)
        assertEquals(2, subdoelen.size)
        assertEquals(1, involvedParties.rows.size)
        assertEquals(1, response.instrumentenIngepland)
        assertEquals(PlanIntakeStatus.GEREED, intakes.rows[INTAKE]!!.status)
    }

    @Test
    fun `a retry finds the positie and hoofddoel whose creation answers got lost`() {
        falen += "positie-antwoord"
        assertFailsWith<ResponseStatusException> { service.createPlanFromIntake(request()) }
        falen += "doel-antwoord"
        assertFailsWith<ResponseStatusException> { service.createPlanFromIntake(request()) }
        assertTrue(doelDetails.rows.isEmpty(), "the attempt failed before the hoofddoel's overlay row")

        service.createPlanFromIntake(request())

        assertEquals(1, posities.size)
        assertEquals(1, doelen.size)
        assertEquals(PlanIntakeService.HOOFDDOEL_SORTERING, doelDetails.rows[doelen.single().uuid]!!.sortering)
        assertEquals(PlanIntakeStatus.GEREED, intakes.rows[INTAKE]!!.status)
    }

    @Test
    fun `a subject that could not be created is created on the retry`() {
        falen += "subject"
        assertFailsWith<ResponseStatusException> { service.createPlanFromIntake(request()) }
        assertTrue(planDetails.rows.isEmpty())

        service.createPlanFromIntake(request())

        assertEquals(1, plannen.size)
        assertEquals(1, subjecten.size)
        assertEquals(subjecten.single().uuid, planDetails.rows.values.single().subjectUuid)
    }

    @Test
    fun `a retry after a failed subdoel creates only the missing one, so two of one type stay two`() {
        val doelen = listOf(IntakeDoel(doelType = "Werk"), IntakeDoel(doelType = "Taal"), IntakeDoel(doelType = "Werk"))
        falen += "subdoel-Werk (2)"
        assertFailsWith<ResponseStatusException> { service.createPlanFromIntake(request().copy(doelen = doelen)) }
        assertEquals(listOf("Werk", "Taal"), subdoelen.map { it.naam })

        val response = service.createPlanFromIntake(request().copy(doelen = doelen))

        assertEquals(listOf("Werk", "Taal", "Werk (2)"), subdoelen.map { it.naam })
        assertEquals(3, response.doelen)
        assertEquals(listOf(0, 1, 2), subdoelen.map { doelDetails.rows[it.uuid]!!.sortering })
    }

    @Test
    fun `a retry after a failed instrument plans only the missing one`() {
        falen += "ingepland-JOBCOACH"
        val instrumenten = arrayOf(IntakeInstrument("TAALCOACH", "Taal"), IntakeInstrument("JOBCOACH", "Werk"))
        assertFailsWith<ResponseStatusException> { service.createPlanFromIntake(request(*instrumenten)) }
        assertEquals(PlanIntakeStatus.IN_AANMAAK, intakes.rows[INTAKE]!!.status)

        val response = service.createPlanFromIntake(request(*instrumenten))

        assertEquals(2, response.instrumentenIngepland)
        verify(ingeplandInstrumentService, times(1)).planIn(anyValue(), anyValue(), eqValue("TAALCOACH"), anyValue())
        assertEquals(2, ingeplande.size)
        verify(instrumentAanvraagService, never()).start(anyValue(), anyValue(), anyValue(), anyValue())
    }

    @Test
    fun `the intake's own plan is no titel conflict on a retry`() {
        falen += "dossier"
        assertFailsWith<ResponseStatusException> { service.createPlanFromIntake(request()) }
        assertTrue(planDetails.rows.isNotEmpty(), "the overlay row knows the plan by now")

        val response = service.createPlanFromIntake(request())

        assertTrue(response.hervat)
        assertEquals(1, plannen.size)
    }

    @Test
    fun `a second request while one is working gets a 409`() {
        intakes.rows[INTAKE] = PlanIntake(intakeDossierId = INTAKE, claimedUntil = LocalDateTime.now().plusMinutes(5))

        val fout = assertFailsWith<ResponseStatusException> { service.createPlanFromIntake(request()) }

        assertEquals(HttpStatus.CONFLICT, fout.statusCode)
        assertEquals("Het plan wordt al aangemaakt; wacht even en probeer het dan opnieuw", fout.reason)
        verify(openPlan, never()).createPlan(anyValue())
    }

    @Test
    fun `a request whose claim was taken over stops without completing or releasing the new holder`() {
        doAnswer {
            // The lease ran out meanwhile and another request claimed the intake.
            intakes.rows[INTAKE] = intakes.rows[INTAKE]!!.copy(claimToken = "ander", claimedUntil = LocalDateTime.now().plusMinutes(10))
            "plan-dossier" to true
        }.`when`(dossierLinkService).ensurePlanDossier(anyValue(), anyValue())

        val fout = assertFailsWith<ResponseStatusException> { service.createPlanFromIntake(request(IntakeInstrument("JOBCOACH", "Werk"))) }

        assertEquals(HttpStatus.CONFLICT, fout.statusCode)
        val reservering = intakes.rows[INTAKE]!!
        assertEquals(PlanIntakeStatus.IN_AANMAAK, reservering.status)
        assertEquals("ander", reservering.claimToken, "the new holder keeps its claim")
        verify(ingeplandInstrumentService, never()).planIn(anyValue(), anyValue(), anyValue(), anyValue())
    }

    @Test
    fun `only a GEREED plan is reported as existing`() {
        service.createPlanFromIntake(request())
        val planUuid = plannen.keys.single()
        intakes.rows[INTAKE] = intakes.rows[INTAKE]!!.copy(status = PlanIntakeStatus.IN_AANMAAK)

        // IN_AANMAAK: the plan is resumed (and completed), not reported.
        val hervat = service.createPlanFromIntake(request())
        assertFalse(hervat.bestaand)
        assertTrue(hervat.hervat)
        assertEquals(planUuid.toString(), hervat.planUuid)

        // GEREED: reported as existing, nothing is done.
        val bestaand = service.createPlanFromIntake(request())
        assertTrue(bestaand.bestaand)
        assertEquals(planUuid.toString(), bestaand.planUuid)
        assertEquals("plan-dossier", bestaand.planDossierId)
        verify(dossierLinkService, times(2)).ensurePlanDossier(anyValue(), anyValue())
        assertEquals(1, plannen.size)
    }

    @Test
    fun `a GEREED plan that is gone from Open Plan frees the intake for a new plan`() {
        service.createPlanFromIntake(request())
        val weg = plannen.keys.single()
        plannen.clear()

        val response = service.createPlanFromIntake(request())

        assertFalse(response.bestaand)
        verify(planOverlayService).deletePlanDetails(weg)
        val nieuw = plannen.keys.single()
        assertTrue(nieuw != weg)
        assertEquals(nieuw, intakes.rows[INTAKE]!!.planUuid)
        assertEquals(PlanIntakeStatus.GEREED, intakes.rows[INTAKE]!!.status)
    }

    // ------------------------------------------ contactmomenten -> evaluaties

    @Test
    fun `intake contactmomenten become klantcontacten with an evaluatie in Open Plan`() {
        val vorigeWeek = vandaag.minusWeeks(1)
        val response = service.createPlanFromIntake(
            request().copy(
                contactmomenten = listOf(
                    IntakeContactmoment(datum = "2030-02-03", notitie = "Agenda", deelnemers = "Erika, Mila", actiepunten = listOf("Cv opsturen")),
                    IntakeContactmoment(datum = vorigeWeek.toString(), notitie = "Goed gesprek", status = "Afgerond")
                )
            )
        )

        val planUuid = plannen.keys.single()
        assertEquals(2, response.contactmomenten)
        assertEquals(
            listOf(
                NewContactmoment(planUuid, ContactmomentService.plaatsgevondenOp(LocalDate.of(2030, 2, 3)), afgerond = false, inhoud = "Agenda"),
                NewContactmoment(planUuid, ContactmomentService.plaatsgevondenOp(vorigeWeek), afgerond = true, inhoud = "Goed gesprek")
            ),
            nieuweContactmomenten
        )
        val (gepland, afgerond) = klantcontacten.map { it.uuid }
        assertEquals(LocalDate.of(2030, 2, 3), contactmomentDetails.rows[gepland]!!.geplandeDatum)
        assertEquals("Erika, Mila", contactmomentDetails.rows[gepland]!!.deelnemers)
        assertEquals("""["Cv opsturen"]""", contactmomentDetails.rows[gepland]!!.actiepunten)
        assertNull(contactmomentDetails.rows[afgerond]!!.actiepunten)
        verify(evaluatieService).planIn(planUuid, gepland, LocalDate.of(2030, 2, 3))
        verify(evaluatieService).vastleggen(planUuid, afgerond, vorigeWeek)
        verify(evaluatieService, never()).planIn(anyValue(), eqValue(afgerond), anyValue())
    }

    @Test
    fun `a contactmoment without datum is planned today`() {
        service.createPlanFromIntake(request().copy(contactmomenten = listOf(IntakeContactmoment())))

        verify(evaluatieService).planIn(plannen.keys.single(), klantcontacten.single().uuid, vandaag)
    }

    @Test
    fun `a retry finds the contactmoment an earlier attempt created instead of creating it again`() {
        val contactmoment = IntakeContactmoment(datum = "2030-03-02", status = "gepland")
        falen += "klantcontact-antwoord"
        assertFailsWith<ResponseStatusException> { service.createPlanFromIntake(request().copy(contactmomenten = listOf(contactmoment))) }
        assertEquals(1, klantcontacten.size)
        assertTrue(contactmomentDetails.rows.isEmpty(), "the attempt failed before the overlay row")

        service.createPlanFromIntake(request().copy(contactmomenten = listOf(contactmoment)))

        assertEquals(1, klantcontacten.size)
        assertEquals(klantcontacten.single().uuid, contactmomentDetails.rows.keys.single())
        verify(evaluatieService).planIn(plannen.keys.single(), klantcontacten.single().uuid, LocalDate.of(2030, 3, 2))
    }

    @Test
    fun `a retry after the evaluatie failed records it for the contactmoment created before`() {
        val contactmoment = IntakeContactmoment(datum = "2030-03-02")
        falen += "evaluatie"
        assertFailsWith<ResponseStatusException> { service.createPlanFromIntake(request().copy(contactmomenten = listOf(contactmoment))) }

        service.createPlanFromIntake(request().copy(contactmomenten = listOf(contactmoment)))

        assertEquals(1, klantcontacten.size)
        verify(evaluatieService, times(2)).planIn(plannen.keys.single(), klantcontacten.single().uuid, LocalDate.of(2030, 3, 2))
        assertEquals(PlanIntakeStatus.GEREED, intakes.rows[INTAKE]!!.status)
    }

    // --------------------------------------------------------- instruments

    @Test
    fun `intake instruments are ingepland from their own startdatum, else their subdoel's, else the plan's`() {
        val response = service.createPlanFromIntake(
            request(
                IntakeInstrument("JOBCOACH", "Werk", startdatum = "2030-03-01T00:00:00+01:00"),
                IntakeInstrument("TAALCOACH", "Taal"),
                IntakeInstrument("CV", "Werk")
            ).copy(
                startdatum = "2030-01-07",
                doelen = listOf(IntakeDoel(doelType = "Werk"), IntakeDoel(doelType = "Taal", startdatum = "2030-02-01"))
            )
        )

        assertEquals(3, response.instrumentenIngepland)
        assertEquals(
            mapOf("JOBCOACH" to "2030-03-01", "TAALCOACH" to "2030-02-01", "CV" to "2030-01-07"),
            ingeplande.associate { it.productUrn.substringAfterLast(':') to it.startdatum }
        )
        val (werkUuid, taalUuid) = subdoelen.map { it.uuid }
        assertEquals(
            mapOf("JOBCOACH" to werkUuid, "TAALCOACH" to taalUuid, "CV" to werkUuid),
            ingeplande.associate { it.productUrn.substringAfterLast(':') to it.doelUuid }
        )
        verify(instrumentAanvraagService, never()).start(anyValue(), anyValue(), anyValue(), anyValue())
    }

    @Test
    fun `an instrument row with an ambiguous, unknown or missing subdoel or without product becomes a warning`() {
        val response = service.createPlanFromIntake(
            request(
                IntakeInstrument("JOBCOACH", "Werk"),
                IntakeInstrument("TAALCOACH", "Rekenen"),
                IntakeInstrument("CV"),
                IntakeInstrument(null, "Werk")
            ).copy(doelen = listOf(IntakeDoel(doelType = "Werk"), IntakeDoel(doelType = "Werk")))
        )

        assertEquals(2, response.instrumentenIngepland)
        assertEquals(
            listOf(
                "Instrument 'JOBCOACH': het plan heeft 2 subdoelen 'Werk'; gepland onder het eerste",
                "Instrument 'TAALCOACH' niet gepland: subdoel 'Rekenen' komt niet voor in het plan",
                "Instrument 'CV' noemt geen subdoel; gepland onder het eerste subdoel 'Werk'",
                "Instrument zonder producttype niet gepland"
            ),
            response.warnings
        )
        assertEquals(listOf("Werk", "Werk (2)"), subdoelen.map { it.naam })
    }

    @Test
    fun `an instrument in a plan without subdoelen becomes a warning`() {
        val response = service.createPlanFromIntake(request(IntakeInstrument("JOBCOACH")).copy(doelen = emptyList()))

        assertEquals(0, response.instrumentenIngepland)
        assertEquals(listOf("Instrument 'JOBCOACH' niet gepland: het plan heeft geen subdoel om het aan te koppelen"), response.warnings)
    }

    @Test
    fun `a product the registers refuse is a warning and the plan is still GEREED`() {
        doThrow(ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Producttype 'Zonder actie' kan niet worden aangevraagd"))
            .`when`(ingeplandInstrumentService).planIn(anyValue(), anyValue(), eqValue("ZONDERACTIE"), anyValue())

        val response = service.createPlanFromIntake(request(IntakeInstrument("ZONDERACTIE", "Werk")))

        assertEquals(listOf("Instrument 'ZONDERACTIE' niet gepland: Producttype 'Zonder actie' kan niet worden aangevraagd"), response.warnings)
        assertEquals(PlanIntakeStatus.GEREED, intakes.rows[INTAKE]!!.status)
    }

    @Test
    fun `two rows for the same subdoel and product are planned once, with a warning`() {
        val response = service.createPlanFromIntake(request(IntakeInstrument("JOBCOACH", "Werk"), IntakeInstrument("JOBCOACH", "Werk")))

        assertEquals(1, response.instrumentenIngepland)
        assertEquals(listOf("Instrument 'JOBCOACH' staat meer dan eens onder subdoel 'Werk'; één keer gepland"), response.warnings)
        verify(ingeplandInstrumentService, times(1)).planIn(anyValue(), anyValue(), eqValue("JOBCOACH"), anyValue())
    }

    @Test
    fun `an instrument under an afgerond subdoel is not ingepland, and one requested since is not planned again`() {
        val eerste = service.createPlanFromIntake(
            request(IntakeInstrument("JOBCOACH", "Werk"), IntakeInstrument("TAALCOACH", "Taal")).copy(
                doelen = listOf(IntakeDoel(doelType = "Werk"), IntakeDoel(doelType = "Taal", status = "afgerond", startdatum = vandaag.toString()))
            )
        )

        assertEquals(1, eerste.instrumentenIngepland)
        assertEquals(listOf("Instrument 'TAALCOACH' niet gepland: subdoel 'Taal' is afgerond"), eerste.warnings)

        // The plan was past concept: the job requested it and dropped the row before a retry.
        val rij = ingeplande.removeAt(0)
        verzoeken += InstrumentAanvraagService.VerzoekRecord(null, null, rij.doelUuid, rij.productUrn, "JOBCOACH", OffsetDateTime.now())
        intakes.rows[INTAKE] = intakes.rows[INTAKE]!!.copy(status = PlanIntakeStatus.IN_AANMAAK)
        val tweede = service.createPlanFromIntake(request(IntakeInstrument("JOBCOACH", "Werk")))

        assertTrue(ingeplande.isEmpty())
        assertEquals(1, tweede.instrumentenIngepland)
    }

    // ------------------------------------------------------------- helpers

    /**
     * A plan in Open Plan with [status] and its overlay row, about the
     * subject [sleutel] (the intake's inwoner by default) and created by
     * another intake; returns its uuid.
     */
    private fun bestaandPlan(
        status: String,
        naam: String = "Ander plan ${UUID.randomUUID()}",
        sleutel: String = BSN,
        soort: SubjectSoort = SubjectSoort.PERSON,
        caseDefinitionKey: String = PLAN_CASE
    ): UUID {
        val plan = Plan(uuid = UUID.randomUUID(), naam = naam, status = status)
        plannen[plan.uuid] = plan
        planDetails.rows[plan.uuid] = PlanDetails(
            planUuid = plan.uuid,
            subjectUuid = UUID.randomUUID(),
            subjectType = soort,
            subjectSleutel = sleutel,
            caseDefinitionKey = caseDefinitionKey,
            intakeDossierId = "andere-intake-${plan.uuid}"
        )
        return plan.uuid
    }

    /** Nothing was reserved and nothing was written to a register. */
    private fun assertNothingWritten() {
        assertTrue(intakes.rows.isEmpty(), "nothing is reserved")
        verify(openPlan, never()).createPlan(anyValue())
        verify(openPlan, never()).createSubject(anyValue())
        verify(klantcontactService, never()).create(anyValue())
    }

    /** The row [id] when it matches [condition] (the WHERE of a conditional UPDATE); null when it does not. */
    private fun matching(id: Any?, condition: (PlanIntake) -> Boolean): PlanIntake? =
        intakes.rows[id]?.takeIf(condition)

    private fun faal(stap: String) {
        if (falen.remove(stap)) throw RegisterErrors.unavailable(Register.OPENPLAN)
    }

    private fun request(vararg instrumenten: IntakeInstrument) = PlanIntakeRequest(
        documentId = INTAKE,
        subjectType = "PERSON",
        subjectId = BSN,
        subjectNaam = "Erika de Goede",
        titel = TITEL,
        notitie = NOTITIE,
        hoofddoel = "Werken",
        subdoelgroep = "Jongeren",
        beginPositie = "Werkfit",
        doelen = listOf(IntakeDoel(doelType = "Werk"), IntakeDoel(doelType = "Taal")),
        instrumenten = instrumenten.toList(),
        betrokkenen = listOf(IntakeBetrokkene(medewerkerUuid = MILA, casemanager = true))
    )

    private companion object {
        const val BSN = "999993653"
        const val INTAKE = "intake-dossier"
        const val PLAN_CASE = "inwonerplan"
        const val CONFIGURATIE = "Werk en participatie"
        const val TITEL = "Plan Erika"
        const val NOTITIE = "Wil weer aan het werk"
        val MILA: UUID = UUID.fromString("30000000-0000-0000-0000-000000000022")
        val JAN: UUID = UUID.fromString("30000000-0000-0000-0000-000000000023")
        val PIET: UUID = UUID.fromString("30000000-0000-0000-0000-000000000024")
        val ONBEKEND: UUID = UUID.fromString("30000000-0000-0000-0000-0000000000ff")
    }
}
