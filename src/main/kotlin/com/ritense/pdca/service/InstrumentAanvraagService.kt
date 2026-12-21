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

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.ritense.pdca.domain.PdcaUrn
import com.ritense.pdca.domain.SubjectSoort
import com.ritense.pdca.registers.objecten.NewObject
import com.ritense.pdca.registers.objecten.NewObjectRecord
import com.ritense.pdca.registers.objecten.ObjectenGateway
import com.ritense.pdca.registers.openplan.OpenPlanGateway
import com.ritense.pdca.registers.openplan.Plan
import com.ritense.pdca.registers.openplan.PlanStatus
import com.ritense.pdca.registers.openplan.Subdoel
import com.ritense.pdca.registers.openproduct.Actie
import com.ritense.pdca.registers.openproduct.OpenProductGateway
import com.ritense.pdca.registers.openproduct.ProductType
import com.ritense.pdca.repository.PlanDetailsRepository
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock

/**
 * Product requests the way the registers describe them (ARCHITECTURE §6.2).
 *
 * Which products can be requested, and how, lives in Open Product: a
 * producttype that carries an actie named [START_ACTIE] can be requested
 * for a subdoel. This is the only way an instrument gets into a plan, and it
 * happens only for a vastgesteld plan: before that, and for a later
 * startdatum, the product is ingepland and requested on its date
 * ([IngeplandInstrumentService]). Requesting one files a **verzoek**: an
 * object in the Objecten API of the objecttype named in that actie, with the
 * plan, subdoel (`doelUuid`), subject, producttype and the instrument's
 * startdatum as its data. GZAC's Verzoek plugin picks the object up (through
 * Open Notificaties) and starts the instrument dossier `instrument-verzoek`,
 * which creates and ends the instrument — a product in Open Product listed
 * in the subdoel's `producten` — through the plugin actions
 * aanmaak-instrument and update-instrument ([InstrumentActionService]). The
 * app creates nothing in the plan and keeps no record of the request: the
 * verzoek is in the Objecten API, the dossier in GZAC, and the product's
 * aanvraag zaak points at the dossier.
 *
 * A producttype whose actie has type `formulier` needs data the plan does
 * not hold: the app does not file the verzoek itself but puts the same data
 * as a **prefill object** in the Objecten API (objecttype `prefillObjecttype`,
 * with who opened it as `aangevraagdDoor`) and answers with the actie's
 * `url` (an Open Formulieren form) carrying `initial_data_reference=<uuid>`
 * of that object. The form shows the data prefilled, asks what is missing
 * and on submission files the verzoek itself; from there on nothing differs.
 * A prefill object that is never submitted is no verzoek and counts nowhere.
 * Since nobody fills in a form for a job, such a product cannot be
 * ingepland ([aanvraagbaar] with `voorInplannen`).
 *
 * A verzoek is **open** as long as its instrument has not appeared: per
 * subdoel and producttype, the verzoeken outnumber the products the subdoel
 * lists of that producttype ([openVerzoeken], oldest verzoeken matched
 * first). The plan page
 * shows open verzoeken as "Aangevraagd", and [start] refuses a second
 * request for a doel and product while one is open (409), so a slow or
 * broken notification route never leads to duplicates. The check and the
 * filing run under a lock per doel and product, so two concurrent requests
 * cannot both pass the check; the lock is held in memory, so with several
 * replicas two requests for the same doel and product that reach different
 * replicas at the same moment can still both be filed.
 *
 * The actie is read as the start recipe. Its `type` says how the product is
 * requested: an `api` actie (with `method` `post`) files a verzoek, a
 * `formulier` actie opens a form; any other type cannot be requested. Of
 * its `mapping` (the shape Open Product validates for api and formulier
 * acties) the `static` map holds the control keys `objecttype` and
 * `objecttypeVersion` (the objecttype of the verzoek, for `api`) or
 * `prefillObjecttype` and `prefillObjecttypeVersion` (the objecttype of the
 * prefill object, for `formulier`); every other static entry is copied into
 * the verzoek data; and `variabelen` maps, per source `plan`, `doel` (the
 * subdoel) or `producttype`, a field of the verzoek data onto a value of
 * that register object (its path, e.g. `$.uuid`).
 */
@Service
class InstrumentAanvraagService(
    private val openPlanGateway: OpenPlanGateway,
    private val openProductGateway: OpenProductGateway,
    private val objectenGateway: ObjectenGateway,
    private val planStructuur: PlanStructuur,
    private val planDetailsRepository: PlanDetailsRepository,
    private val objectMapper: ObjectMapper
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** The lock per doel and product that [start] files under. */
    private val requestLocks = KeyedLocks()

    companion object {
        /** Name of the Open Product actie that makes a producttype requestable. */
        const val START_ACTIE = "StartInstrument"

        /** The `type` of every verzoek this app files; the Verzoek plugin routes it to the instrument dossier. */
        const val VERZOEK_TYPE = "instrument"

        /** Producttype parameter with the start status of the instrument (actief or gepland). */
        const val START_STATUS_PARAMETER = "startStatus"

        /** Query parameter of an Open Formulieren form with the uuid of its prefill object. */
        private const val PREFILL_PARAMETER = "initial_data_reference"

        /** Actie type of the verzoek route: an `api` actie that posts the verzoek. */
        private const val TYPE_API = "api"

        /** Actie type of the form route. */
        private const val TYPE_FORMULIER = "formulier"

        private const val METHOD_POST = "post"

        /** The control keys of the mapping's `static` map; the other entries go into the verzoek data. */
        private const val OBJECTTYPE = "objecttype"
        private const val OBJECTTYPE_VERSION = "objecttypeVersion"
        private const val PREFILL_OBJECTTYPE = "prefillObjecttype"
        private const val PREFILL_OBJECTTYPE_VERSION = "prefillObjecttypeVersion"
        private val CONTROL_STATICS = setOf(OBJECTTYPE, OBJECTTYPE_VERSION, PREFILL_OBJECTTYPE, PREFILL_OBJECTTYPE_VERSION)
    }

    /** Outcome of a request: a verzoek filed, or a form prepared that files it. */
    sealed interface Uitkomst

    /** The created verzoek object and the requested product. */
    data class Verzoek(val objectUrl: String?, val productTitel: String) : Uitkomst

    /** The form to open ([url] carries the prefill object's uuid) for the requested product. */
    data class Formulier(val url: String, val productTitel: String, val prefillObjectUrl: String?) : Uitkomst

    /**
     * A verzoek whose instrument has not appeared in the plan yet. [aangevraagdOp]
     * is when it was filed (ISO date-time; for an older verzoek only its
     * registration date), [minutenOpen] how long ago that is.
     */
    data class OpenVerzoek(
        val objectUrl: String?,
        val planUuid: UUID?,
        val doelUuid: UUID,
        val productUrn: String?,
        val productTitel: String?,
        val aangevraagdOp: String?,
        val minutenOpen: Long?
    )

    /** A verzoek as read back from the Objecten API. */
    data class VerzoekRecord(
        val objectUrl: String?,
        val planUuid: UUID?,
        val doelUuid: UUID,
        val productUrn: String?,
        val productTitel: String?,
        val aangevraagdOp: OffsetDateTime?
    )

    /** The start recipe of a producttype, read from its StartInstrument actie. */
    data class StartActie(
        /** The actie's type: `api` files a verzoek, `formulier` opens a form; any other cannot be requested. */
        val type: String?,
        /** The method of an `api` actie; filing a verzoek needs `post`. */
        val method: String?,
        val objecttype: String?,
        val objecttypeVersion: Int,
        /** The form of a `formulier` actie: the actie's url (`direct_url` in Open Product). */
        val url: String? = null,
        val prefillObjecttype: String? = null,
        val prefillObjecttypeVersion: Int = 1,
        /** Static entries other than the control keys; copied into the verzoek data. */
        val statics: Map<String, String>,
        /** Per source (`plan`, `doel`, `producttype`): field name → path into that object. */
        val mappings: Map<String, List<Pair<String, String>>>
    ) {
        val isFormulier: Boolean get() = type == TYPE_FORMULIER
    }

    /**
     * Requests a product under a doel, now: files the verzoek, or for a
     * `formulier` product puts the prefill object in place and returns the
     * form; [aangevraagdDoor] (the user's login) goes into the prefill
     * object. [startdatum] is the planned start of the instrument; an
     * earlier date (one that passed while the plan was in concept) becomes
     * today, since an instrument does not start before it is requested; a
     * form starts today. Refused (409) for a plan in concept, a doel or plan
     * that no longer runs and a doel and product with an open verzoek.
     */
    fun start(doelUuid: UUID, producttypeUuid: UUID, startdatum: LocalDate? = null, aangevraagdDoor: String? = null): Uitkomst =
        vraagAan(doelUuid, producttypeUuid, startdatum, null, aangevraagdDoor)

    /**
     * Files the verzoek of an ingepland instrument, as [start] does;
     * [ingeplandInstrumentId] marks the verzoek, so a retry finds it
     * ([isIngediend]). A product that became a `formulier` product after it
     * was ingepland is refused (422).
     */
    fun startIngepland(doelUuid: UUID, producttypeUuid: UUID, startdatum: LocalDate, ingeplandInstrumentId: UUID): Verzoek =
        vraagAan(doelUuid, producttypeUuid, startdatum, ingeplandInstrumentId, null) as Verzoek

    private fun vraagAan(
        doelUuid: UUID,
        producttypeUuid: UUID,
        startdatum: LocalDate?,
        ingeplandInstrumentId: UUID?,
        aangevraagdDoor: String?
    ): Uitkomst {
        val (doel, plan) = lopend(doelUuid)
        if (plan.isConcept) {
            throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "Het plan is nog een concept; een instrument wordt pas aangevraagd als het plan is vastgesteld"
            )
        }
        val producttype = openProductGateway.getProducttype(producttypeUuid)
        val productUrn = productUrn(producttypeUuid, producttype)
        val vandaag = LocalDate.now()
        val start = startdatum?.takeIf { it.isAfter(vandaag) } ?: vandaag
        return requestLocks.withLock("$doelUuid $productUrn") {
            weigerAlsOpen(doelUuid, productUrn, titel(producttypeUuid, producttype))
            val actie = aanvraagbaar(producttypeUuid, producttype, voorInplannen = ingeplandInstrumentId != null || start.isAfter(vandaag))
            if (actie.isFormulier) {
                prepareFormulier(actie, doel, plan, producttypeUuid, producttype, productUrn, aangevraagdDoor)
            } else {
                fileVerzoek(actie, doel, plan, producttypeUuid, producttype, productUrn, start, ingeplandInstrumentId)
            }
        }
    }

    /**
     * The subdoel and its plan: the subdoel gepland or gestart, the plan in
     * concept (refused by the caller) or vastgesteld; 409 otherwise.
     */
    fun lopend(subdoelUuid: UUID): Pair<Subdoel, Plan> {
        val subdoel = openPlanGateway.getSubdoel(subdoelUuid)
        val planUuid = planStructuur.planVanDoel(subdoelUuid)
            ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Subdoel $subdoelUuid hangt niet onder een plan")
        val plan = openPlanGateway.getPlan(planUuid)
        if (plan.status != PlanStatus.CONCEPT && plan.status != PlanStatus.VASTGESTELD) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Het plan is ${plan.status}; er kan geen instrument worden aangevraagd")
        }
        if (!subdoel.isLopend) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Het subdoel is ${subdoel.status}; er kan geen instrument meer onder worden aangevraagd")
        }
        return subdoel to plan
    }

    /** The URN a producttype is known by in verzoeken and instruments. */
    fun productUrn(producttypeUuid: UUID, producttype: ProductType): String =
        PdcaUrn.producttype(producttype.code ?: producttypeUuid.toString()).toString()

    /**
     * The start recipe of a producttype, checked: it has a [START_ACTIE]
     * actie of type `api` with method `post` that names the verzoek
     * objecttype, or of type `formulier` with a url and the prefill
     * objecttype. A `formulier` product cannot be ingepland
     * ([voorInplannen]). 422 with the reason otherwise.
     */
    fun aanvraagbaar(producttypeUuid: UUID, producttype: ProductType, voorInplannen: Boolean = false): StartActie {
        val titel = titel(producttypeUuid, producttype)
        val actie = startActie(producttypeUuid, titel)
        fun onvolledig(reden: String): Nothing = throw ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, reden)
        when (actie.type) {
            TYPE_API -> {
                if (actie.method != METHOD_POST) {
                    onvolledig(
                        "De actie $START_ACTIE van '$titel' heeft method '${actie.method ?: ""}'; " +
                            "een api-actie die een verzoek indient heeft method 'post'"
                    )
                }
                if (actie.objecttype == null) {
                    onvolledig(
                        "De actie $START_ACTIE van '$titel' noemt geen objecttype van het verzoek " +
                            "(static '$OBJECTTYPE' in de mapping); vul die in Open Product in"
                    )
                }
            }
            TYPE_FORMULIER -> {
                if (actie.url == null) {
                    onvolledig("De actie $START_ACTIE van '$titel' heeft geen formulier-url (direct_url in Open Product)")
                }
                if (actie.prefillObjecttype == null) {
                    onvolledig(
                        "De actie $START_ACTIE van '$titel' noemt geen objecttype van het prefill-object " +
                            "(static '$PREFILL_OBJECTTYPE' in de mapping); vul die in Open Product in"
                    )
                }
                if (voorInplannen) {
                    onvolledig(
                        "'$titel' wordt via een formulier aangevraagd en kan niet worden ingepland; " +
                            "open het formulier op de dag dat het instrument start, als het plan is vastgesteld"
                    )
                }
            }
            else -> onvolledig(
                "De actie $START_ACTIE van '$titel' ${actie.type?.let { "heeft type '$it'" } ?: "heeft geen type"}; " +
                    "alleen 'api' (een verzoek) en 'formulier' worden ondersteund"
            )
        }
        return actie
    }

    /** Whether the verzoek of an ingepland instrument was filed already (by an earlier attempt). */
    fun isIngediend(ingeplandInstrumentId: UUID): Boolean =
        objectenGateway.listObjects(mapOf("type" to VERZOEK_TYPE, "data__ingeplandInstrumentId" to ingeplandInstrumentId.toString()))
            .isNotEmpty()

    private fun titel(producttypeUuid: UUID, producttype: ProductType): String =
        producttype.naam ?: producttype.code ?: producttypeUuid.toString()

    /** 409 when a verzoek for this doel and product is open; runs under the lock of [start]. */
    private fun weigerAlsOpen(doelUuid: UUID, productUrn: String, titel: String) {
        openVerzoekVoor(doelUuid, productUrn)?.let { open ->
            throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "'$titel' is voor dit doel al aangevraagd${open.aangevraagdOp?.let { " (${weergave(it)})" } ?: ""}; " +
                    "het instrument verschijnt zodra GZAC het instrumentdossier heeft aangemaakt"
            )
        }
    }

    /** Files the verzoek for [doel] and [producttype]; runs under the lock of [start]. */
    private fun fileVerzoek(
        actie: StartActie,
        doel: Subdoel,
        plan: Plan,
        producttypeUuid: UUID,
        producttype: ProductType,
        productUrn: String,
        startdatum: LocalDate,
        ingeplandInstrumentId: UUID?
    ): Verzoek {
        val objecttype = checkNotNull(actie.objecttype) { "checked by aanvraagbaar" }
        val verzoek = verzoekObject(actie, doel, plan, producttypeUuid, producttype, productUrn, startdatum, ingeplandInstrumentId)
        val created = objectenGateway.createObject(
            NewObject(
                type = objecttype,
                record = NewObjectRecord(typeVersion = actie.objecttypeVersion, startAt = LocalDate.now().toString(), data = verzoek)
            )
        )
        val code = producttype.code ?: producttypeUuid.toString()
        log.info("Verzoek for product '$code' filed for doel ${doel.uuid} of plan ${plan.uuid}: ${created.url ?: "(no url)"}")
        return Verzoek(created.url, titel(producttypeUuid, producttype))
    }

    /**
     * Puts the prefill object of a `formulier` product in place: the verzoek
     * as [fileVerzoek] would file it, plus [aangevraagdDoor], of the prefill
     * objecttype. Returns the form url with the object's uuid; runs under
     * the lock of [start].
     */
    private fun prepareFormulier(
        actie: StartActie,
        doel: Subdoel,
        plan: Plan,
        producttypeUuid: UUID,
        producttype: ProductType,
        productUrn: String,
        aangevraagdDoor: String?
    ): Formulier {
        val url = checkNotNull(actie.url) { "checked by aanvraagbaar" }
        val objecttype = checkNotNull(actie.prefillObjecttype) { "checked by aanvraagbaar" }
        val prefill = verzoekObject(actie, doel, plan, producttypeUuid, producttype, productUrn, LocalDate.now(), null)
        aangevraagdDoor?.let { prefill["aangevraagdDoor"] = it }
        val created = objectenGateway.createObject(
            NewObject(
                type = objecttype,
                record = NewObjectRecord(typeVersion = actie.prefillObjecttypeVersion, startAt = LocalDate.now().toString(), data = prefill)
            )
        )
        val uuid = created.uuid?.toString() ?: created.url?.trimEnd('/')?.substringAfterLast('/')
            ?: throw ResponseStatusException(HttpStatus.BAD_GATEWAY, "De Objecten API gaf het prefill-object geen uuid terug")
        val code = producttype.code ?: producttypeUuid.toString()
        log.info("Prefill object for product '$code' created for doel ${doel.uuid} of plan ${plan.uuid}: ${created.url ?: uuid}")
        return Formulier(
            url = url + (if ('?' in url) "&" else "?") + "$PREFILL_PARAMETER=$uuid",
            productTitel = titel(producttypeUuid, producttype),
            prefillObjectUrl = created.url
        )
    }

    /** The verzoek's record data: `{type, bsn?, data}` with the plan, doel, subject, product and the recipe's values. */
    private fun verzoekObject(
        actie: StartActie,
        doel: Subdoel,
        plan: Plan,
        producttypeUuid: UUID,
        producttype: ProductType,
        productUrn: String,
        startdatum: LocalDate,
        ingeplandInstrumentId: UUID?
    ): MutableMap<String, Any?> {
        val doelUuid = doel.uuid
        val planUuid = plan.uuid
        val code = producttype.code ?: producttypeUuid.toString()
        val titel = producttype.naam ?: code
        val (subjectId, bsn) = subjectOf(plan)
        val data = linkedMapOf<String, Any?>(
            "planUuid" to planUuid.toString(),
            "doelUuid" to doelUuid.toString(),
            "subjectId" to subjectId,
            "productTypeUuid" to producttypeUuid.toString(),
            "productTypeCode" to code,
            "productTitel" to titel,
            "productUrn" to productUrn,
            "startStatus" to producttype.parameter(START_STATUS_PARAMETER),
            "startdatum" to startdatum.toString(),
            "aangevraagdOp" to OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS).toString(),
            "ingeplandInstrumentId" to ingeplandInstrumentId?.toString()
        )
        data += actie.statics
        data += resolveMappings(
            actie,
            mapOf(
                "plan" to objectMapper.valueToTree(plan),
                "doel" to objectMapper.valueToTree(doel),
                "producttype" to objectMapper.valueToTree(producttype)
            )
        )

        val verzoek = linkedMapOf<String, Any?>("type" to VERZOEK_TYPE)
        bsn?.let { verzoek["bsn"] = it }
        verzoek["data"] = data.filterValues { it != null }
        return verzoek
    }

    // ------------------------------------------------------- open verzoeken

    /** An instrument as the matching sees it: the subdoel that lists it and its producttype URN. */
    data class Gekoppeld(val subdoelUuid: UUID, val productUrn: String)

    /** The open verzoeken of a plan, for the subdoelen it (still) has; oldest first. */
    fun openVerzoeken(planUuid: UUID): List<OpenVerzoek> {
        val subdoelen = planStructuur.subdoelen(planUuid)
        val uuids = subdoelen.map { it.uuid }.toSet()
        val verzoeken = verzoeken(mapOf("data__planUuid" to planUuid.toString())).filter { it.doelUuid in uuids }
        if (verzoeken.isEmpty()) return emptyList()
        val metVerzoek = verzoeken.map { it.doelUuid }.toSet()
        return open(verzoeken, subdoelen.filter { it.uuid in metVerzoek }.flatMap { gekoppeld(it) })
    }

    /** All verzoeken ever filed for a subdoel (open or not), as read back from the Objecten API. */
    fun verzoekenVoor(doelUuid: UUID): List<VerzoekRecord> = verzoeken(mapOf("data__doelUuid" to doelUuid.toString()))

    /** The open verzoeken of one subdoel, oldest first. */
    fun openVerzoekenVoor(doelUuid: UUID): List<OpenVerzoek> {
        val verzoeken = verzoekenVoor(doelUuid)
        if (verzoeken.isEmpty()) return emptyList()
        return open(verzoeken, gekoppeld(doelUuid))
    }

    /** The oldest open verzoek for this subdoel and product, or null. */
    fun openVerzoekVoor(doelUuid: UUID, productUrn: String): OpenVerzoek? {
        val verzoeken = verzoekenVoor(doelUuid).filter { it.productUrn == productUrn }
        if (verzoeken.isEmpty()) return null
        return open(verzoeken, gekoppeld(doelUuid)).firstOrNull()
    }

    private fun gekoppeld(subdoelUuid: UUID): List<Gekoppeld> =
        openPlanGateway.findSubdoel(subdoelUuid)?.let { gekoppeld(it) }.orEmpty()

    /** The instruments a subdoel lists, by producttype URN (one product read each). */
    private fun gekoppeld(subdoel: Subdoel): List<Gekoppeld> =
        InstrumentLifecycleService.productUuids(subdoel).mapNotNull { uuid ->
            openProductGateway.findProduct(uuid)?.producttype?.let { type ->
                Gekoppeld(subdoel.uuid, PdcaUrn.producttype(type.code ?: type.uuid.toString()).toString())
            }
        }

    /**
     * Count-based matching: per subdoel and producttype the oldest verzoeken
     * are fulfilled by the products the subdoel lists of that producttype;
     * the rest is open. (A verzoek does not know its dossier and a product
     * not its verzoek, so counting is the only match there is.)
     */
    fun open(verzoeken: List<VerzoekRecord>, instrumenten: List<Gekoppeld>, nu: OffsetDateTime = OffsetDateTime.now()): List<OpenVerzoek> =
        verzoeken.groupBy { it.doelUuid to it.productUrn }
            .flatMap { (sleutel, groep) ->
                val (doelUuid, productUrn) = sleutel
                val vervuld = instrumenten.count { it.subdoelUuid == doelUuid && it.productUrn == productUrn }
                groep.sortedBy { it.aangevraagdOp ?: OffsetDateTime.MIN }.drop(vervuld)
            }
            .sortedBy { it.aangevraagdOp ?: OffsetDateTime.MIN }
            .map { v ->
                OpenVerzoek(
                    objectUrl = v.objectUrl,
                    planUuid = v.planUuid,
                    doelUuid = v.doelUuid,
                    productUrn = v.productUrn,
                    productTitel = v.productTitel,
                    aangevraagdOp = v.aangevraagdOp?.toString(),
                    minutenOpen = v.aangevraagdOp?.let { Duration.between(it, nu).toMinutes().coerceAtLeast(0) }
                )
            }

    private fun verzoeken(dataAttrs: Map<String, String>): List<VerzoekRecord> =
        objectenGateway.listObjects(mapOf("type" to VERZOEK_TYPE) + dataAttrs).mapNotNull { obj ->
            val data = obj.record?.data?.path("data") ?: return@mapNotNull null
            val doelUuid = data.path("doelUuid").asText("").let { runCatching { UUID.fromString(it) }.getOrNull() }
                ?: return@mapNotNull null
            VerzoekRecord(
                objectUrl = obj.url,
                planUuid = data.path("planUuid").asText("").let { runCatching { UUID.fromString(it) }.getOrNull() },
                doelUuid = doelUuid,
                productUrn = data.path("productUrn").takeIf { it.isTextual }?.asText(),
                productTitel = data.path("productTitel").takeIf { it.isTextual }?.asText(),
                aangevraagdOp = data.path("aangevraagdOp").takeIf { it.isTextual }?.asText()
                    ?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() }
                    ?: (obj.record.registrationAt ?: obj.record.startAt)
                        ?.let { runCatching { LocalDate.parse(it).atStartOfDay().atOffset(ZoneOffset.UTC) }.getOrNull() }
            )
        }

    private fun weergave(aangevraagdOp: String): String = runCatching {
        val moment = OffsetDateTime.parse(aangevraagdOp).atZoneSameInstant(ZoneId.systemDefault())
        "op ${moment.format(DateTimeFormatter.ofPattern("d-M-yyyy 'om' HH:mm"))}"
    }.getOrDefault("eerder")

    // ---------------------------------------------------------- the recipe

    /** The StartInstrument actie of a producttype, read from Open Product (the acties list carries the mapping). */
    private fun startActie(producttypeUuid: UUID, titel: String): StartActie {
        val actie = openProductGateway.listActies(producttypeUuid)
            .firstOrNull { it.naam?.equals(START_ACTIE, ignoreCase = true) == true }
            ?: throw ResponseStatusException(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "Producttype '$titel' heeft geen actie '$START_ACTIE' in Open Product en kan niet worden aangevraagd"
            )
        return parseStartActie(actie)
    }

    /**
     * Reads the start recipe out of a StartInstrument actie: its type, method
     * and url, and the `static` map and `variabelen` of its mapping (see the
     * class doc). Static values are read as text; a version that is no
     * number counts as 1.
     */
    fun parseStartActie(actie: Actie): StartActie {
        val root = actie.mapping?.takeIf { it.isObject }
        val statics = root?.path("static")?.takeIf { it.isObject }?.properties().orEmpty()
            .mapNotNull { (name, value) -> value.takeIf { it.isValueNode && !it.isNull }?.let { name to it.asText() } }
            .toMap()
        val mappings = root?.path("variabelen")?.takeIf { it.isObject }?.properties().orEmpty()
            .filter { (_, fields) -> fields.isObject }
            .associate { (source, fields) ->
                source.lowercase() to fields.properties().mapNotNull { (name, path) -> path.takeIf { it.isTextual }?.let { name to it.asText() } }
            }
        fun waarde(key: String) = statics[key]?.trim()?.takeIf { it.isNotBlank() }
        fun versie(key: String) = waarde(key)?.toIntOrNull() ?: 1
        return StartActie(
            type = actie.type?.trim()?.lowercase()?.takeIf { it.isNotBlank() },
            method = actie.method?.trim()?.lowercase()?.takeIf { it.isNotBlank() },
            objecttype = waarde(OBJECTTYPE),
            objecttypeVersion = versie(OBJECTTYPE_VERSION),
            url = actie.url?.trim()?.takeIf { it.isNotBlank() },
            prefillObjecttype = waarde(PREFILL_OBJECTTYPE),
            prefillObjecttypeVersion = versie(PREFILL_OBJECTTYPE_VERSION),
            statics = statics.filterKeys { it !in CONTROL_STATICS },
            mappings = mappings
        )
    }

    /** Applies the per-source mappings of the recipe; unknown sources and missing values are skipped. */
    fun resolveMappings(actie: StartActie, sources: Map<String, JsonNode>): Map<String, Any?> = buildMap {
        actie.mappings.forEach { (source, items) ->
            val sourceObject = sources[source]
            if (sourceObject == null) {
                log.warn("The start recipe maps from unknown source '$source'; skipped")
                return@forEach
            }
            items.forEach { (name, path) ->
                valueAt(sourceObject, path)?.let { put(name.removePrefix("data."), it) }
            }
        }
    }

    /** The value at a `$.a.b` (or `a.b`) path in a register object; null when absent. */
    private fun valueAt(source: JsonNode, path: String): Any? {
        val node = path.removePrefix("$").trim('.').split('.').filter { it.isNotBlank() }
            .fold(source) { current, key -> current.path(key) }
        return if (node.isMissingNode || node.isNull) null else objectMapper.treeToValue(node, Any::class.java)
    }

    /**
     * The subject of the plan (the overlay's subject index): the bsn or
     * object id, plus the bsn when the subject is a persoon — that bsn is the
     * verzoek's initiator.
     */
    private fun subjectOf(plan: Plan): Pair<String?, String?> {
        val details = planDetailsRepository.findById(plan.uuid).orElse(null) ?: return null to null
        return when (details.subjectType) {
            SubjectSoort.PERSON -> details.subjectSleutel to details.subjectSleutel
            SubjectSoort.OBJECT -> details.subjectSleutel to null
        }
    }
}

/**
 * In-memory locks per key, held only while someone uses them: [withLock]
 * runs a block exclusively per key, and a key's lock is dropped once no
 * caller holds or waits for it.
 */
internal class KeyedLocks {
    private class Entry(val lock: ReentrantLock = ReentrantLock(), var users: Int = 0)

    private val entries = HashMap<String, Entry>()

    fun <T> withLock(key: String, block: () -> T): T {
        val entry = synchronized(entries) { entries.getOrPut(key) { Entry() }.also { it.users++ } }
        entry.lock.lock()
        try {
            return block()
        } finally {
            entry.lock.unlock()
            synchronized(entries) { if (--entry.users == 0) entries.remove(key) }
        }
    }
}
