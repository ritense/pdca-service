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

import com.ritense.pdca.service.MedewerkerInfo
import com.ritense.pdca.service.MedewerkerService
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import java.util.UUID

/**
 * The medewerkers of Open Organisatie for the bundles' medewerker pickers
 * ([MedewerkerService]): a search by name or e-mail address, and one
 * medewerker by uuid.
 */
@RestController
@RequestMapping("/api/v1/pdca/medewerkers", produces = [MediaType.APPLICATION_JSON_VALUE])
class MedewerkerResource(
    private val medewerkerService: MedewerkerService
) {

    /** The active medewerkers whose name or e-mail address contains [zoek] (blank: the first by name), at most 20. */
    @GetMapping
    fun zoek(@RequestParam(name = "zoek", required = false) zoek: String?): List<MedewerkerInfo> =
        medewerkerService.zoek(zoek)

    /** One medewerker, also one that has left; 404 when Open Organisatie does not know it. */
    @GetMapping("/{uuid}")
    fun get(@PathVariable(name = "uuid") uuid: UUID): MedewerkerInfo =
        medewerkerService.find(uuid) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Medewerker niet gevonden in Open Organisatie")
}
