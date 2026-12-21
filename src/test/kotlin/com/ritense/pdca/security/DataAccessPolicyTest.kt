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

package com.ritense.pdca.security

import com.fasterxml.jackson.databind.ObjectMapper
import com.ritense.pdca.domain.DoelDetails
import com.ritense.pdca.domain.EvaluationSession
import com.ritense.pdca.domain.EvaluationSessionStatus
import com.ritense.pdca.domain.InstrumentDetails
import com.ritense.pdca.domain.PdcaUrn
import com.ritense.pdca.domain.PlanDetails
import com.ritense.pdca.domain.SubjectSoort
import com.ritense.pdca.registers.openplan.Doel
import com.ritense.pdca.registers.openplan.DoelRef
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.Positie
import com.ritense.pdca.registers.openplan.PositieRef
import com.ritense.pdca.registers.openplan.Subdoel
import com.ritense.pdca.registers.openplan.SubjectRef
import com.ritense.pdca.registers.openproduct.OpenProductGateway
import com.ritense.pdca.repository.ActionRepository
import com.ritense.pdca.repository.ContactmomentDetailsRepository
import com.ritense.pdca.repository.DocumentAanvraagRepository
import com.ritense.pdca.repository.DoelDetailsRepository
import com.ritense.pdca.repository.EvaluationSessionRepository
import com.ritense.pdca.repository.IngeplandInstrumentRepository
import com.ritense.pdca.repository.InstrumentDetailsRepository
import com.ritense.pdca.repository.InvolvedPartyRepository
import com.ritense.pdca.repository.PlanDetailsRepository
import com.ritense.pdca.service.InstrumentLifecycleService
import com.ritense.pdca.service.PlanStructuur
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.web.server.ResponseStatusException
import java.util.Optional
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DataAccessPolicyTest {

    private val planUuid = UUID.randomUUID()
    private val subjectUuid = UUID.randomUUID()
    private val positieUuid = UUID.randomUUID()
    private val hoofddoelUuid = UUID.randomUUID()
    private val subdoelUuid = UUID.randomUUID()
    private val productUuid = UUID.randomUUID()

    private val planDetails = mock(PlanDetailsRepository::class.java)
    private val doelDetails = mock(DoelDetailsRepository::class.java)
    private val instrumentDetails = mock(InstrumentDetailsRepository::class.java)
    private val openPlan = mock(OpenPlanGateway::class.java)
    private val sessions = mock(EvaluationSessionRepository::class.java)
    private val documenten = mock(DocumentAanvraagRepository::class.java)
    private val ingepland = mock(IngeplandInstrumentRepository::class.java)
    private val planStructuur = PlanStructuur(openPlan, planDetails, doelDetails)
    private val policy = DataAccessPolicy(
        PlanScope(
            planDetails, mock(ContactmomentDetailsRepository::class.java), mock(ActionRepository::class.java),
            mock(InvolvedPartyRepository::class.java), sessions, documenten, ingepland, planStructuur,
            InstrumentLifecycleService(openPlan, mock(OpenProductGateway::class.java), instrumentDetails, planStructuur)
        )
    )
    private val json = ObjectMapper()

    init {
        // The plan in Open Plan: plan → subject → positie → hoofddoel → subdoel → product. Only the
        // subdoel has an overlay row; the hoofddoel and the product resolve through the register.
        val details = PlanDetails(
            planUuid = planUuid, subjectUuid = subjectUuid, subjectType = SubjectSoort.PERSON,
            subjectSleutel = "999993653", dossierId = "plan-dossier"
        )
        `when`(planDetails.findById(planUuid)).thenReturn(Optional.of(details))
        `when`(planDetails.findBySubjectUuid(subjectUuid)).thenReturn(details)
        `when`(openPlan.findPositie(positieUuid)).thenReturn(Positie(uuid = positieUuid, subject = SubjectRef(subjectUuid)))
        `when`(openPlan.findDoel(hoofddoelUuid)).thenReturn(Doel(uuid = hoofddoelUuid, positie = PositieRef(positieUuid)))
        `when`(doelDetails.findById(subdoelUuid)).thenReturn(Optional.of(DoelDetails(doelUuid = subdoelUuid, planUuid = planUuid)))
        `when`(openPlan.findSubdoelByProduct(PdcaUrn.product(productUuid).toString()))
            .thenReturn(Subdoel(uuid = subdoelUuid, doel = DoelRef(hoofddoelUuid)))
    }

    private fun call(method: String, path: String, query: Map<String, String> = emptyMap(), body: String? = null, context: Map<String, Any?> = emptyMap()) =
        DataCall(method, path, query, body?.let { json.readTree(it) }, context)

    private fun requirement(method: String, path: String, query: Map<String, String> = emptyMap(), body: String? = null) =
        policy.resolve(call(method, path, query, body)).requirement

    private val planDossier = Requirement.Dossiers(setOf("plan-dossier"))
    private val openPlanApi = "/openplan/plannen/api/v1"

    @Test
    fun `reference data is open to every verified user, PDCA Beheer to administrators`() {
        val configuratie = mapOf("configuraties__uuid" to "${UUID.randomUUID()}", "page" to "1")
        listOf("doeltype", "subdoeltype", "evaluatietype").forEach {
            assertEquals(Requirement.AnyUser, requirement("GET", "$openPlanApi/$it", configuratie), it)
        }
        assertEquals(Requirement.AnyUser, requirement("GET", "$openPlanApi/positietype", mapOf("pageSize" to "100")))
        denied(call("GET", "$openPlanApi/positietype", configuratie))
        denied(call("GET", "$openPlanApi/plantype"))
        assertEquals(Requirement.AnyUser, requirement("GET", "/api/v1/pdca/configuratie/inwonerplan"))
        assertEquals(
            Requirement.AnyUser,
            requirement("GET", "/openproduct/producttypen/api/v1/facettypen", mapOf("naam__iexact" to "doelcategorie"))
        )
        assertEquals(
            Requirement.AnyUser,
            requirement("GET", "/openproduct/producttypen/api/v1/producttypen", mapOf("facetwaarden__uuid__in" to "a,b", "page" to "2"))
        )
        denied(call("GET", "/openproduct/producttypen/api/v1/producttypen", mapOf("facet" to "[doelcategorie:Werk]")))
        assertEquals(Requirement.AnyUser, requirement("GET", "/api/v1/admin/phase-configs/inwonerplan"))
        assertEquals(Requirement.Admin, requirement("PUT", "/api/v1/admin/phase-configs/inwonerplan", body = "{}"))
        assertEquals(Requirement.Admin, requirement("GET", "/api/v1/pdca/case-definitions"))
    }

    @Test
    fun `the plan's structure in Open Plan resolves to the plan dossier, through the overlay or the register`() {
        assertTrue(policy.resolve(call("GET", "$openPlanApi/plan/$planUuid")).route.register)
        assertEquals(planDossier, requirement("GET", "$openPlanApi/plan/$planUuid"))
        assertEquals(planDossier, requirement("GET", "$openPlanApi/positie", mapOf("subject__uuid" to "$subjectUuid")))
        assertEquals(planDossier, requirement("GET", "$openPlanApi/doel", mapOf("positie__uuid" to "$positieUuid", "page" to "1")))
        assertEquals(planDossier, requirement("GET", "$openPlanApi/subdoel", mapOf("doel__uuid" to "$hoofddoelUuid")))
        assertEquals(planDossier, requirement("GET", "$openPlanApi/evaluatie", mapOf("plan__uuid" to "$planUuid")))

        denied(call("GET", "$openPlanApi/positie", mapOf("subject__uuid" to "${UUID.randomUUID()}")))
        denied(call("GET", "$openPlanApi/doel", mapOf("positie__uuid" to "${UUID.randomUUID()}")))
        denied(call("GET", "$openPlanApi/subdoel", mapOf("doel__uuid" to "${UUID.randomUUID()}")))
        denied(call("GET", "$openPlanApi/evaluatie", mapOf("plan__uuid" to "${UUID.randomUUID()}")))
    }

    @Test
    fun `plan data resolves to the plan dossier, also through a doel or an instrument`() {
        assertEquals(planDossier, requirement("GET", "/api/v1/pdca/doeldetails", mapOf("planUuid" to "$planUuid")))
        assertEquals(planDossier, requirement("DELETE", "/api/v1/pdca/doelen/$subdoelUuid"))
        assertEquals(planDossier, requirement("POST", "/api/v1/pdca/doelen/$hoofddoelUuid/starten"))
        assertEquals(planDossier, requirement("GET", "/api/v1/pdca/instrumenten", mapOf("planUuid" to "$planUuid")))
        assertEquals(planDossier, requirement("POST", "/api/v1/pdca/instrumenten/$productUuid/starten"))
        assertEquals(planDossier, requirement("POST", "/api/v1/pdca/plannen/$planUuid/vaststellen"))

        val metOverlay = UUID.randomUUID()
        `when`(instrumentDetails.findById(metOverlay)).thenReturn(Optional.of(InstrumentDetails(instrumentUuid = metOverlay, planUuid = planUuid)))
        assertEquals(planDossier, requirement("PUT", "/api/v1/pdca/instrumentdetails/$metOverlay", body = "{}"))

        denied(call("POST", "/api/v1/pdca/instrumenten/${UUID.randomUUID()}/starten"))
        denied(call("DELETE", "/api/v1/pdca/doelen/${UUID.randomUUID()}"))
    }

    @Test
    fun `the intake and an evaluation start check the dossier they name`() {
        assertEquals(
            Requirement.Dossiers(setOf("intake-1")),
            policy.resolve(call("POST", "/api/v1/pdca/plan-intake", body = """{"documentId":"intake-1"}""")).requirement
        )
        assertEquals(
            Requirement.Dossiers(setOf("tab-dossier")),
            policy.resolve(call("POST", "/api/v1/pdca/evaluation-sessions", context = mapOf("documentId" to "tab-dossier"))).requirement
        )
        assertFailsWith<ResponseStatusException> { policy.resolve(call("POST", "/api/v1/pdca/evaluation-sessions")) }
    }

    @Test
    fun `documents resolve to the plan of the query, of the request or of the evaluation they are about`() {
        val sessionId = UUID.randomUUID()
        val aanvraagId = UUID.randomUUID()
        `when`(sessions.findById(sessionId)).thenReturn(
            Optional.of(
                EvaluationSession(
                    id = sessionId, dossierId = "plan-dossier", planUuid = planUuid, userLogin = "jan",
                    status = EvaluationSessionStatus.COMPLETED
                )
            )
        )
        `when`(documenten.findPlanUuidById(aanvraagId)).thenReturn(planUuid)

        assertEquals(planDossier, requirement("GET", "/api/v1/pdca/documenten", mapOf("planUuid" to "$planUuid")))
        assertEquals(Requirement.AnyUser, requirement("GET", "/api/v1/pdca/documenten/instellingen"))
        assertEquals(planDossier, requirement("GET", "/api/v1/pdca/documenten/$aanvraagId/inhoud"))
        assertEquals(planDossier, requirement("POST", "/api/v1/pdca/documenten", body = """{"soort":"EVALUATIEVERSLAG","bronUuid":"$sessionId"}"""))

        denied(call("GET", "/api/v1/pdca/documenten"))
        denied(call("GET", "/api/v1/pdca/documenten/${UUID.randomUUID()}/inhoud"))
        denied(call("POST", "/api/v1/pdca/documenten", body = """{"soort":"EVALUATIEVERSLAG","bronUuid":"${UUID.randomUUID()}"}"""))
        denied(call("POST", "/api/v1/pdca/documenten", body = """{"soort":"EVALUATIEVERSLAG"}"""))
        denied(call("DELETE", "/api/v1/pdca/documenten/$aanvraagId"))
    }

    @Test
    fun `the only register write is the hoofddoel's omschrijving, as a change`() {
        val doel = "$openPlanApi/doel/$hoofddoelUuid"
        assertEquals(planDossier, requirement("PATCH", doel, body = """{"omschrijving":"Toelichting"}"""))
        assertEquals(planDossier, requirement("PATCH", doel, body = """{"omschrijving":"Toelichting","redenWijziging":"wijzigen"}"""))

        denied(call("PATCH", doel, body = """{"omschrijving":"t","redenWijziging":"registratie"}"""))
        denied(call("PATCH", doel, body = """{"omschrijving":"t","redenWijziging":null}"""))
        denied(call("PATCH", doel, body = """{"omschrijving":"t","redenWijziging":1}"""))
        denied(call("PATCH", doel, body = """{"status":"behaald"}"""))
        denied(call("PATCH", doel, body = """{"naam":"Werk"}"""))
        denied(call("PATCH", doel, body = """["omschrijving"]"""))
        denied(call("PATCH", doel))
        denied(call("PATCH", "$openPlanApi/doel/${UUID.randomUUID()}", body = """{"omschrijving":"t"}"""))

        denied(call("POST", "$openPlanApi/doel", body = """{"positieUuid":"$positieUuid"}"""))
        denied(call("DELETE", doel))
        denied(call("PATCH", "$openPlanApi/plan/$planUuid", body = """{"omschrijving":"n"}"""))
        denied(call("PATCH", "$openPlanApi/subdoel/$subdoelUuid", body = """{"omschrijving":"n"}"""))
        denied(call("POST", "$openPlanApi/subdoel", body = """{"doelUuid":"$hoofddoelUuid"}"""))
        denied(call("PATCH", "$openPlanApi/positie/$positieUuid", body = """{"naam":"n"}"""))
        denied(call("POST", "$openPlanApi/evaluatie", body = """{"planUuid":"$planUuid"}"""))
        denied(call("GET", "$openPlanApi/instrument", mapOf("doelen__uuid__in" to "$subdoelUuid")))
    }

    @Test
    fun `a checked body field that is not a non-blank string is refused`() {
        assertEquals(planDossier, requirement("POST", "/api/v1/pdca/doelen", body = """{"planUuid":"$planUuid","naam":"Werk"}"""))
        denied(call("POST", "/api/v1/pdca/doelen", body = """{"planUuid":5}"""))
        denied(call("POST", "/api/v1/pdca/doelen", body = """{"planUuid":""}"""))
        denied(call("POST", "/api/v1/pdca/doelen", body = """{"naam":"Werk"}"""))

        denied(call("PUT", "/api/v1/pdca/doeldetails/$subdoelUuid", body = """{"planUuid":5}"""))
        denied(call("PUT", "/api/v1/pdca/doeldetails/$subdoelUuid", body = """{"planUuid":" "}"""))
        assertEquals(planDossier, requirement("PUT", "/api/v1/pdca/doeldetails/$subdoelUuid", body = """{"planUuid":null}"""))
        assertEquals(planDossier, requirement("PUT", "/api/v1/pdca/doeldetails/$subdoelUuid", body = """{"planUuid":"$planUuid"}"""))
        denied(call("PUT", "/api/v1/pdca/doeldetails/$subdoelUuid", body = """{"planUuid":"${UUID.randomUUID()}"}"""))
    }

    @Test
    fun `changes to locked plan parts name their plan for the lock, other changes do not`() {
        val vast = listOf(SlotWijziging(planUuid))
        fun slot(method: String, path: String, body: String? = null, query: Map<String, String> = emptyMap()) =
            policy.resolve(call(method, path, query, body)).slot

        assertEquals(vast, slot("PATCH", "$openPlanApi/doel/$hoofddoelUuid", """{"omschrijving":"n"}"""))
        assertEquals(vast, slot("POST", "/api/v1/pdca/doelen", """{"planUuid":"$planUuid","subdoeltypeUuid":"x"}"""))
        assertEquals(vast, slot("PATCH", "/api/v1/pdca/doelen/$subdoelUuid", """{"omschrijving":"o"}"""))
        assertEquals(vast, slot("POST", "/api/v1/pdca/doelen/$subdoelUuid/afronden", "{}"))
        assertEquals(vast, slot("POST", "/api/v1/pdca/doelen/$subdoelUuid/afbreken", """{"reden":"r"}"""))
        assertEquals(vast, slot("DELETE", "/api/v1/pdca/doelen/$subdoelUuid"))
        assertEquals(vast, slot("PATCH", "/api/v1/pdca/plannen/$planUuid", """{"beoogdeEinddatum":"2027-01-01"}"""))
        assertEquals(vast, slot("PUT", "/api/v1/pdca/plannen/$planUuid/positie", """{"positietypeUuid":"x"}"""))
        assertEquals(vast, slot("POST", "/api/v1/pdca/instrumenten/start", """{"doelUuid":"$subdoelUuid","producttypeUuid":"x"}"""))
        val ingeplandId = UUID.randomUUID()
        `when`(ingepland.findPlanUuidById(ingeplandId)).thenReturn(planUuid)
        assertEquals(vast, slot("PATCH", "/api/v1/pdca/instrumenten/ingepland/$ingeplandId", """{"startdatum":"2027-07-01"}"""))
        assertEquals(vast, slot("POST", "/api/v1/pdca/instrumenten/ingepland/$ingeplandId/aanvragen"))
        assertEquals(vast, slot("DELETE", "/api/v1/pdca/instrumenten/ingepland/$ingeplandId"))

        listOf(
            "/api/v1/pdca/doelen/$subdoelUuid/starten",
            "/api/v1/pdca/instrumenten/$productUuid/starten",
            "/api/v1/pdca/plannen/$planUuid/vaststellen",
            "/api/v1/pdca/plannen/$planUuid/pauzeren",
            "/api/v1/pdca/plannen/$planUuid/hervatten",
            "/api/v1/pdca/plannen/$planUuid/afronden",
            "/api/v1/pdca/plannen/$planUuid/afbreken",
            "/api/v1/pdca/plannen/$planUuid/heractiveren"
        ).forEach { assertEquals(emptyList(), slot("POST", it, "{}"), it) }
        assertEquals(emptyList(), slot("PUT", "/api/v1/pdca/doeldetails/$subdoelUuid", """{"voortgangStatus":"MEE_BEZIG"}"""))
        assertEquals(emptyList(), slot("PUT", "/api/v1/pdca/plandetails/$planUuid", """{"subdoelgroep":"x"}"""))
        assertEquals(emptyList(), slot("POST", "/api/v1/pdca/acties", """{"doelUuid":"$subdoelUuid","title":"Bellen"}"""))
        assertEquals(emptyList(), slot("GET", "/api/v1/pdca/instrumenten/ingepland", query = mapOf("planUuid" to "$planUuid")))
        assertEquals(emptyList(), slot("GET", "$openPlanApi/plan/$planUuid"))
    }

    @Test
    fun `routes of the old model are gone`() {
        denied(call("PUT", "/api/v1/pdca/plannen/$planUuid/hoofddoel", body = """{"doeltypeUuid":"x"}"""))
        denied(call("POST", "/api/v1/pdca/instrumenten/$productUuid/afronden", body = "{}"))
        denied(call("POST", "/api/v1/pdca/instrumenten/$productUuid/afbreken", body = "{}"))
        denied(call("GET", "/openplan/plannen/api/v0/plan/$planUuid"))
    }

    @Test
    fun `listings must carry their scoping filter and nothing else`() {
        denied(call("GET", "$openPlanApi/positie"))
        denied(call("GET", "$openPlanApi/doel"))
        denied(call("GET", "$openPlanApi/subdoel"))
        denied(call("GET", "$openPlanApi/evaluatie"))
        denied(call("GET", "$openPlanApi/doel", mapOf("positie__uuid" to "$positieUuid", "status" to "gepland")))
        denied(call("GET", "$openPlanApi/subdoel", mapOf("doel__uuid" to "$hoofddoelUuid", "producten__urn" to "x")))
        denied(call("GET", "$openPlanApi/doeltype", mapOf("naam" to "Werk")))
        denied(call("GET", "/openklant/klantinteracties/api/v1/klantcontacten", mapOf("onderwerpobject__onderwerpobjectidentificatorObjectId" to "$planUuid")))
        denied(call("GET", "/api/v1/pdca/acties", mapOf("planUuid" to "$planUuid", "doelUuid" to "$subdoelUuid")))
        assertEquals(
            planDossier,
            requirement(
                "GET", "/openklant/klantinteracties/api/v1/klantcontacten",
                mapOf(
                    "onderwerpobject__onderwerpobjectidentificatorObjectId" to "$planUuid",
                    "onderwerpobject__onderwerpobjectidentificatorCodeObjecttype" to "plan",
                    "onderwerpobject__onderwerpobjectidentificatorCodeRegister" to "open-plan"
                )
            )
        )
    }

    @Test
    fun `unknown targets, unknown routes and odd paths are refused`() {
        denied(call("GET", "/api/v1/pdca/plannen/${UUID.randomUUID()}/afsluitcheck"))
        denied(call("GET", "/api/v1/pdca/plandetails"))
        denied(call("GET", "/api/host/configurations"))
        denied(call("GET", "/api/v1/pdca/plandetails/../plandetails"))
        denied(call("GET", "/api/v1/pdca//plandetails"))
        denied(call("GET", "/api/v1/pdca/plandetails/%2e%2e"))
        assertEquals(400, assertFailsWith<ResponseStatusException> { policy.resolve(call("GET", "/api/v1/pdca/plannen/not-a-uuid/afsluitcheck")) }.statusCode.value())
        assertEquals(
            400,
            assertFailsWith<ResponseStatusException> {
                policy.resolve(call("GET", "$openPlanApi/positie", mapOf("subject__uuid" to "not-a-uuid")))
            }.statusCode.value()
        )
    }

    private fun denied(call: DataCall) {
        assertEquals(403, assertFailsWith<ResponseStatusException> { policy.resolve(call) }.statusCode.value())
    }
}
