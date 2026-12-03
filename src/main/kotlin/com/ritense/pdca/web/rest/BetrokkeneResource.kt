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

package com.ritense.pdca.web.rest

import com.ritense.pdca.service.BetrokkeneService
import com.ritense.pdca.web.rest.dto.BetrokkeneDto
import com.ritense.pdca.web.rest.dto.CreateBetrokkeneRequest
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * The betrokkenen of a plan: medewerkers of Open Organisatie added to the
 * plan. The primary betrokkene is the plan's casemanager (at most one),
 * kept in sync with Open Plan's `plan.medewerker` by [BetrokkeneService].
 */
@RestController
@RequestMapping("/api/v1/pdca/betrokkenen", produces = [MediaType.APPLICATION_JSON_VALUE])
class BetrokkeneResource(
    private val betrokkeneService: BetrokkeneService
) {

    @GetMapping
    fun list(@RequestParam(name = "planUuid") planUuid: UUID): List<BetrokkeneDto> =
        betrokkeneService.list(planUuid)

    /** With isPrimary the new betrokkene becomes the casemanager, replacing the current one. */
    @PostMapping
    fun create(@Valid @RequestBody request: CreateBetrokkeneRequest): ResponseEntity<BetrokkeneDto> {
        val party = betrokkeneService.create(request.planUuid!!, request.medewerkerUuid!!, request.isPrimary ?: false)
        return ResponseEntity.status(HttpStatus.CREATED).body(party)
    }

    /** Makes this betrokkene the casemanager; returns the plan's betrokkenen. */
    @PutMapping("/{id}/casemanager")
    fun makeCasemanager(@PathVariable(name = "id") id: UUID): List<BetrokkeneDto> =
        betrokkeneService.makeCasemanager(id)

    /** Deleting the casemanager leaves the plan without one. */
    @DeleteMapping("/{id}")
    fun delete(@PathVariable(name = "id") id: UUID): ResponseEntity<Unit> {
        betrokkeneService.delete(id)
        return ResponseEntity.noContent().build()
    }
}
