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

import com.ritense.pdca.config.PdcaProperties
import com.ritense.pdca.registers.openorganisatie.Medewerker
import com.ritense.pdca.registers.openorganisatie.OpenOrganisatieGateway
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * A medewerker of Open Organisatie as the app shows one: the name, the
 * contact details, the functie(s) held today and the organisatorische
 * eenheid they belong to. [actief] is false once the medewerker has left
 * (`datumUitDienst` in the past): such a medewerker is still named on the
 * plans that refer to it, but no longer offered as a new betrokkene.
 */
data class MedewerkerInfo(
    val uuid: UUID,
    val naam: String,
    val email: String,
    val telefoon: String,
    val functie: String,
    val organisatie: String,
    val actief: Boolean
)

/**
 * The medewerkers of Open Organisatie, the register every betrokkene of a
 * plan refers to (ARCHITECTURE §6.9). Its API filters medewerkers on
 * nothing the app can search by, so the app reads the medewerkers and the
 * organisatorische eenheden whole, keeps them for
 * `pdca.registers.medewerkerDirectoryTtl` (the directory) and searches
 * them itself. A page view never costs more than one refresh; the
 * directory is read again when it has expired, not before.
 *
 * A medewerker the directory does not hold is looked up once in the
 * register ([find]) before it is refused as unknown, so a medewerker added
 * a moment ago can be chosen right away. A register that cannot be read
 * fails the call with the register's error (503 when Open Organisatie is
 * not bound), as for every other register.
 */
@Service
class MedewerkerService(
    private val openOrganisatieGateway: OpenOrganisatieGateway,
    properties: PdcaProperties,
    private val clock: Clock = Clock.systemDefaultZone()
) {

    private val log = LoggerFactory.getLogger(javaClass)
    private val ttl = properties.registers.medewerkerDirectoryTtl

    private class Directory(val medewerkers: Map<UUID, MedewerkerInfo>, val organisatieVanFunctie: Map<UUID, String>, val loadedAt: Instant)

    @Volatile
    private var directory: Directory? = null

    /**
     * The active medewerkers whose name or e-mail address contains [tekst]
     * (case-insensitive; blank matches all), by name, at most [max].
     */
    fun zoek(tekst: String?, max: Int = MAX_RESULTS): List<MedewerkerInfo> {
        val needle = tekst?.trim()?.lowercase().orEmpty()
        return directory().medewerkers.values
            .filter { it.actief }
            .filter { needle.isEmpty() || it.naam.lowercase().contains(needle) || it.email.lowercase().contains(needle) }
            .sortedWith(compareBy({ it.naam.lowercase() }, { it.uuid }))
            .take(max)
    }

    /** The medewerker as the directory holds it; null when the directory does not hold it (no register call). */
    fun lookup(uuid: UUID): MedewerkerInfo? = directory().medewerkers[uuid]

    /** The medewerker, from the directory or else from the register; null when Open Organisatie does not know it. */
    fun find(uuid: UUID): MedewerkerInfo? {
        val directory = directory()
        return directory.medewerkers[uuid]
            ?: openOrganisatieGateway.findMedewerker(uuid)?.let { info(it, directory.organisatieVanFunctie, LocalDate.now(clock)) }
    }

    /** Forgets the directory, so the next call reads the register again. */
    fun invalidate() {
        directory = null
    }

    private fun directory(): Directory {
        val now = Instant.now(clock)
        directory?.takeIf { it.loadedAt.plus(ttl).isAfter(now) }?.let { return it }
        synchronized(this) {
            directory?.takeIf { it.loadedAt.plus(ttl).isAfter(Instant.now(clock)) }?.let { return it }
            val loaded = load()
            directory = loaded
            return loaded
        }
    }

    private fun load(): Directory {
        val today = LocalDate.now(clock)
        val organisatieVanFunctie = openOrganisatieGateway.listOrganisatorischeEenheden()
            .flatMap { eenheid -> eenheid.functies.map { it.uuid to eenheid.naam.orEmpty().trim() } }
            .filter { (_, naam) -> naam.isNotEmpty() }
            .toMap()
        val medewerkers = openOrganisatieGateway.listMedewerkers().associate { it.uuid to info(it, organisatieVanFunctie, today) }
        log.debug("Read {} medewerkers and {} organisatorische eenheden from Open Organisatie", medewerkers.size, organisatieVanFunctie.size)
        return Directory(medewerkers, organisatieVanFunctie, Instant.now(clock))
    }

    private fun info(medewerker: Medewerker, organisatieVanFunctie: Map<UUID, String>, today: LocalDate): MedewerkerInfo {
        val functies = medewerker.functies.filter { it.geldigOp(today) }
        return MedewerkerInfo(
            uuid = medewerker.uuid,
            naam = medewerker.naam,
            email = medewerker.emailadres.orEmpty().trim(),
            telefoon = medewerker.telefoonnummer.orEmpty().trim(),
            functie = functies.mapNotNull { it.functieOmschrijving?.trim()?.takeIf(String::isNotEmpty) }.distinct().joinToString(", "),
            organisatie = functies.mapNotNull { organisatieVanFunctie[it.uuid] }.distinct().joinToString(", "),
            actief = medewerker.datumUitDienst?.isBefore(today) != true
        )
    }

    companion object {
        /** Most medewerkers one search answers. */
        const val MAX_RESULTS = 20
    }
}
