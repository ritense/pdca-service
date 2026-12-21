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

import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.PlanStatus
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Whether a plan is still in concept (ARCHITECTURE §6.7): its Open Plan
 * status is `concept`. Concept decides the plan lock and whether instruments
 * may be requested (§6.2).
 */
@Component
class PlanConcept(private val openPlanGateway: OpenPlanGateway) {

    /** Whether the plan is in concept; null for a plan Open Plan does not know. */
    fun van(planUuid: UUID): Boolean? = openPlanGateway.findPlan(planUuid)?.isConcept

    /** Whether the plan is in concept; an unknown plan is not. */
    fun inConcept(planUuid: UUID): Boolean = van(planUuid) == true

    /** Whether the plan is vastgesteld (not in concept, paused or closed); an unknown plan is not. */
    fun vastgesteld(planUuid: UUID): Boolean = openPlanGateway.findPlan(planUuid)?.status == PlanStatus.VASTGESTELD
}
