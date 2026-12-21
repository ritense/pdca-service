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
 * PDCA process overlay for a plan in Open Plan (pk = Open Plan plan uuid).
 * Everything else about a plan (naam, omschrijving, status, dates, positie,
 * doelen) lives in Open Plan itself and is accessed directly. The overlay
 * indexes the plan's subject ([subjectUuid], [subjectType],
 * [subjectSleutel]): Open Plan cannot filter plans by subject, and the one
 * active plan per subject and case type is checked here.
 */
@Entity
@Table(name = "plan_details")
data class PlanDetails(
    @Id
    @Column(name = "plan_uuid")
    val planUuid: UUID,

    /** The plan's subject in Open Plan. */
    @Column(name = "subject_uuid", nullable = false)
    val subjectUuid: UUID,

    @Enumerated(EnumType.STRING)
    @Column(name = "subject_type", nullable = false)
    val subjectType: SubjectSoort,

    /** The subject's key: the bsn of an inwoner, the object id of an object. */
    @Column(name = "subject_sleutel", nullable = false)
    val subjectSleutel: String,

    /** GZAC case definition driving the PDCA configuration. */
    @Column(name = "case_definition_key")
    var caseDefinitionKey: String? = null,

    /**
     * Direct link to the plan dossier in GZAC (documentId). Unique: plan =
     * dossier (1:1) is enforced by the database. Set when the plan dossier is
     * created right after the plan ([com.ritense.pdca.service.DossierLinkService]).
     */
    @Column(name = "dossier_id", unique = true)
    var dossierId: String? = null,

    /**
     * The intake dossier this plan was created from (a case type with
     * `planCaseDefinitionKey`); unique, one plan per intake. The plan itself
     * belongs to the plan dossier in [dossierId]; this is the only trace back
     * to the intake. The creation itself is tracked in [PlanIntake].
     */
    @Column(name = "intake_dossier_id", unique = true)
    var intakeDossierId: String? = null,

    /**
     * The inwoner's subdoelgroep (W&P segmentation): the finer segment the
     * inwonerpositie aggregates. Advised by the DVKM decision tables in the
     * intake (the subdoelgroep catalog lives in the DMN, not in a config);
     * the vervolggesprek confirms or overrides it.
     */
    @Column(name = "subdoelgroep")
    var subdoelgroep: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: LocalDateTime = LocalDateTime.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: LocalDateTime = LocalDateTime.now()
)

/** The kind of subject of a plan: an inwoner (Open Plan `persoon`) or an object (`fysiek_object`). */
enum class SubjectSoort { PERSON, OBJECT }
