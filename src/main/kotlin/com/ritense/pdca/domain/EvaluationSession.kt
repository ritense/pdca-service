/*
 * Copyright 2015-2024 Ritense BV, the Netherlands.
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
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.LocalDateTime
import java.util.UUID

/**
 * An evaluation a user runs on a plan, shown in GZAC's side panel while
 * [EvaluationSessionStatus.RUNNING]. Belongs to user + plan: only its owner
 * sees a running session, colleagues only see it once completed. The
 * evaluation is the set of [EvaluationChange]s made to the plan while it runs
 * plus the contactmoment information below. It ends explicitly: completed
 * (it becomes a contactmoment) or cancelled (nothing is recorded in Open
 * Klant; its changes stay with the cancelled session, the plan changes
 * themselves remain in the registers). One that changed a locked part of
 * the plan ([vastgesteldGewijzigd]) can only be completed. Hiding the panel
 * does not touch it.
 */
@Entity
@Table(name = "evaluation_session")
data class EvaluationSession(
    @Id
    @Column(name = "id")
    val id: UUID = UUID.randomUUID(),

    @Column(name = "dossier_id", nullable = false)
    val dossierId: String,

    @Column(name = "case_definition_key")
    val caseDefinitionKey: String? = null,

    @Column(name = "plan_uuid", nullable = false)
    val planUuid: UUID,

    /** GZAC login of the owner, as verified by user-token introspection. */
    @Column(name = "user_login", nullable = false)
    val userLogin: String,

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    var status: EvaluationSessionStatus = EvaluationSessionStatus.RUNNING,

    @Column(name = "started_at", nullable = false)
    val startedAt: LocalDateTime = LocalDateTime.now(),

    @Column(name = "ended_at")
    var endedAt: LocalDateTime? = null,

    /** Who took part in the conversation, free text; filled in at the start ([com.ritense.pdca.service.EvaluationSessionService.start]). */
    @Column(name = "deelnemers", columnDefinition = "TEXT")
    var deelnemers: String? = null,

    /**
     * Gespreksverslag, of any length: the record of the conversation. On
     * completion the klantcontact in Open Klant gets its klantbeeld entry
     * ([com.ritense.pdca.service.KlantcontactService.klantbeeldInhoud]).
     * Null when the evaluation has none ([geenVerslag]).
     */
    @Column(name = "verslag", columnDefinition = "TEXT")
    var verslag: String? = null,

    /**
     * The evaluation has no gespreksverslag; [geenVerslagToelichting] says
     * why. Completing needs either a verslag or this flag with its
     * toelichting, and clears the other.
     */
    @Column(name = "geen_verslag", nullable = false)
    var geenVerslag: Boolean = false,

    @Column(name = "geen_verslag_toelichting", columnDefinition = "TEXT")
    var geenVerslagToelichting: String? = null,

    /**
     * The planned contactmoment (klantcontact in Open Klant that has not taken
     * place yet) this evaluation carries out; completing the session records
     * it as having taken place instead of creating a new klantcontact.
     */
    @Column(name = "gepland_contactmoment_uuid")
    val geplandContactmomentUuid: UUID? = null,

    /** The contactmoment (klantcontact in Open Klant) this evaluation became on completion. */
    @Column(name = "contactmoment_uuid")
    var contactmomentUuid: UUID? = null,

    /**
     * Whether a locked part of the plan was changed in this evaluation
     * (ARCHITECTURE §6.7): it can then no longer be cancelled. Set only by
     * [com.ritense.pdca.repository.EvaluationSessionRepository.markVastgesteldGewijzigd]
     * (and taken back by `unmarkVastgesteldGewijzigd` when that change is
     * refused), so saving the session never resets it.
     */
    @Column(name = "vastgesteld_gewijzigd", nullable = false, updatable = false)
    val vastgesteldGewijzigd: Boolean = false
)

enum class EvaluationSessionStatus { RUNNING, COMPLETED, CANCELLED }
