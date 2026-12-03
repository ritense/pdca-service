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

package com.ritense.pdca.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.LocalDateTime
import java.util.UUID

/**
 * A betrokkene of a plan: a reference to a medewerker of Open Organisatie
 * ([medewerkerUuid]), once per plan. Name, functie and contact details are
 * the register's and are read from it when shown (`MedewerkerService`).
 * The betrokkene with [isPrimary] is the plan's casemanager, at most one
 * per plan (partial unique index), mirrored to Open Plan's
 * `plan.medewerker`.
 */
@Entity
@Table(name = "involved_party")
data class InvolvedParty(
    @Id
    val id: UUID = UUID.randomUUID(),

    @Column(name = "plan_uuid", nullable = false)
    val planUuid: UUID,

    @Column(name = "medewerker_uuid", nullable = false)
    val medewerkerUuid: UUID,

    @Column(name = "is_primary", nullable = false)
    var isPrimary: Boolean = false,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: LocalDateTime = LocalDateTime.now()
)
