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

package com.ritense.pdca.registers.openplan

import com.fasterxml.jackson.databind.ObjectMapper
import com.ritense.pdca.config.PdcaProperties
import com.ritense.pdca.registers.Register
import com.ritense.pdca.registers.RegisterGateway
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.util.UUID

/** Open Plan (Plannen API v1) for the backend's services; see [RegisterGateway]. */
@Component
class OpenPlanGateway(
    openPlanRestClient: RestClient,
    objectMapper: ObjectMapper,
    properties: PdcaProperties
) : RegisterGateway(Register.OPENPLAN, openPlanRestClient, objectMapper, properties.registers.maxPages) {

    // ---------------------------------------------------------------- plan

    fun getPlan(uuid: UUID): Plan = get(uri("plan", uuid), Plan::class.java, "plan $uuid")

    fun findPlan(uuid: UUID): Plan? = find(uri("plan", uuid), Plan::class.java, "plan $uuid")

    /** The plan with exactly this naam (plan names are unique in Open Plan). */
    fun findPlanByNaam(naam: String): Plan? =
        list(uri("plan", query = mapOf("naam" to naam)), Plan::class.java, "plan '$naam'").firstOrNull { it.naam == naam }

    fun createPlan(plan: NewPlan): Plan = post(uri("plan"), plan, Plan::class.java, "nieuw plan")

    fun patchPlan(uuid: UUID, patch: PlanPatch) = patch(uri("plan", uuid), patch, "plan $uuid")

    fun reopenPlan(uuid: UUID) = patch(uri("plan", uuid), PlanHeropening(), "plan $uuid")

    // ------------------------------------------------------------- subject

    fun getSubject(uuid: UUID): Subject = get(uri("subject", uuid), Subject::class.java, "subject $uuid")

    fun createSubject(subject: NewSubject): Subject = post(uri("subject"), subject, Subject::class.java, "nieuw subject")

    // ------------------------------------------------------------- positie

    fun getPositie(uuid: UUID): Positie = get(uri("positie", uuid), Positie::class.java, "positie $uuid")

    fun findPositie(uuid: UUID): Positie? = find(uri("positie", uuid), Positie::class.java, "positie $uuid")

    /** The positie of a subject (a plan's subject has one). */
    fun findPositieOfSubject(subjectUuid: UUID): Positie? = list(
        uri("positie", query = mapOf("subject__uuid" to subjectUuid)), Positie::class.java, "positie van subject $subjectUuid"
    ).firstOrNull()

    fun createPositie(positie: NewPositie): Positie = post(uri("positie"), positie, Positie::class.java, "nieuwe positie")

    fun patchPositie(uuid: UUID, patch: PositiePatch) = patch(uri("positie", uuid), patch, "positie $uuid")

    // ---------------------------------------------------------------- doel

    fun getDoel(uuid: UUID): Doel = get(uri("doel", uuid), Doel::class.java, "doel $uuid")

    fun findDoel(uuid: UUID): Doel? = find(uri("doel", uuid), Doel::class.java, "doel $uuid")

    /** The doelen under a positie (a plan's positie holds one: the hoofddoel). */
    fun listDoelenOfPositie(positieUuid: UUID): List<Doel> = list(
        uri("doel", query = mapOf("positie__uuid" to positieUuid)), Doel::class.java, "doelen van positie $positieUuid"
    )

    fun createDoel(doel: NewDoel): Doel = post(uri("doel"), doel, Doel::class.java, "nieuw doel")

    fun patchDoel(uuid: UUID, patch: DoelPatch) = patch(uri("doel", uuid), patch, "doel $uuid")

    // ------------------------------------------------------------- subdoel

    fun getSubdoel(uuid: UUID): Subdoel = get(uri("subdoel", uuid), Subdoel::class.java, "subdoel $uuid")

    fun findSubdoel(uuid: UUID): Subdoel? = find(uri("subdoel", uuid), Subdoel::class.java, "subdoel $uuid")

    /** The subdoelen of a doel (server-side filter on the doel). */
    fun listSubdoelen(doelUuid: UUID): List<Subdoel> = list(
        uri("subdoel", query = mapOf("doel__uuid" to doelUuid)), Subdoel::class.java, "subdoelen van doel $doelUuid"
    )

    /** The subdoelen of a doel in one status (server-side filters on doel and status). */
    fun listSubdoelen(doelUuid: UUID, status: String): List<Subdoel> = list(
        uri("subdoel", query = mapOf("doel__uuid" to doelUuid, "status" to status)), Subdoel::class.java,
        "$status subdoelen van doel $doelUuid"
    )

    /** The subdoel that holds this product URN (server-side filter on `producten`). */
    fun findSubdoelByProduct(productUrn: String): Subdoel? = list(
        uri("subdoel", query = mapOf("producten" to productUrn)), Subdoel::class.java, "subdoel van $productUrn"
    ).firstOrNull()

    fun createSubdoel(subdoel: NewSubdoel): Subdoel = post(uri("subdoel"), subdoel, Subdoel::class.java, "nieuw subdoel")

    fun patchSubdoel(uuid: UUID, patch: DoelPatch) = patch(uri("subdoel", uuid), patch, "subdoel $uuid")

    /** False when the subdoel was already gone. */
    fun deleteSubdoel(uuid: UUID): Boolean = delete(uri("subdoel", uuid), "subdoel $uuid")

    // ----------------------------------------------------------- evaluatie

    fun listEvaluaties(planUuid: UUID): List<Evaluatie> = list(
        uri("evaluatie", query = mapOf("plan__uuid" to planUuid)), Evaluatie::class.java, "evaluaties van plan $planUuid"
    )

    /** The evaluatie of a contactmoment (server-side filter on the contactmoment URN). */
    fun findEvaluatieByContactmoment(contactmomentUrn: String): Evaluatie? = list(
        uri("evaluatie", query = mapOf("contactmoment" to contactmomentUrn)), Evaluatie::class.java,
        "evaluatie van $contactmomentUrn"
    ).firstOrNull { it.contactmoment == contactmomentUrn }

    fun createEvaluatie(evaluatie: NewEvaluatie): Evaluatie =
        post(uri("evaluatie"), evaluatie, Evaluatie::class.java, "nieuwe evaluatie")

    fun patchEvaluatie(uuid: UUID, patch: EvaluatiePatch) = patch(uri("evaluatie", uuid), patch, "evaluatie $uuid")

    // --------------------------------------------------------------- types

    fun listDoeltypen(configuratieUuid: UUID): List<Doeltype> = list(
        uri("doeltype", query = mapOf("configuraties__uuid" to configuratieUuid)), Doeltype::class.java, "doeltypen"
    )

    fun listSubdoeltypen(configuratieUuid: UUID): List<Subdoeltype> = list(
        uri("subdoeltype", query = mapOf("configuraties__uuid" to configuratieUuid)), Subdoeltype::class.java, "subdoeltypen"
    )

    /** The positietypen of a configuratie (Open Plan has no configuratie filter on positietypen: filtered here). */
    fun listPositietypen(configuratieUuid: UUID): List<Positietype> =
        list(uri("positietype"), Positietype::class.java, "positietypen")
            .filter { type -> type.configuraties.any { it.uuid == configuratieUuid } }

    fun listEvaluatietypen(configuratieUuid: UUID): List<Evaluatietype> = list(
        uri("evaluatietype", query = mapOf("configuraties__uuid" to configuratieUuid)), Evaluatietype::class.java,
        "evaluatietypen"
    )

    fun findConfiguratieByNaam(naam: String): Configuratie? =
        findInList(uri("configuratie"), Configuratie::class.java, "configuraties") { it.naam == naam }
}
