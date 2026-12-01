package com.ritense.pdca.devsetup

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import java.io.File

/**
 * The Documenten API the plan documents live in (CG-DMF of the docker
 * compose stack): its ZGW authentication and Documenten API plugin
 * configurations, the process links of GZAC's upload process that links an
 * uploaded document to the object of its case, and the informatieobjecttypen
 * of the plan case types' object links (environment values the zips leave
 * out).
 */
class DocumentenApi(private val api: GzacApi, private val values: DevValues, private val repoDir: File) {
    private val classic = ClassicPlugins(api)
    private val documenten = values.documentenApi

    /** The configurations and the upload process links; needs only GZAC. */
    fun apply() {
        val authentication = documenten.authentication
        classic.createOrUpdate(
            authentication.id, AUTHENTICATION, authentication.title,
            Json.mapper.createObjectNode().put("clientId", authentication.clientId).put("clientSecret", authentication.clientSecret),
            "ZGW authentication for the Documenten API"
        )
        classic.createOrUpdate(documenten.configuration.id, DOCUMENTEN_API, documenten.configuration.title, configurationProperties(), "Documenten API configuration")
        uploadProcessLinks()
    }

    /** The informatieobjecttypen of the plan case types' object links; after their import. */
    fun applyObjectLinks() {
        objectLinks().forEach { (key, desired) ->
            val current = currentObjectLink(key)
            if (current == desired) {
                Console.info("$key: Documenten API object link up to date")
            } else {
                api.put("$CASE_DEFINITION/$key/zgw-document/object-link", desired).orThrow("Setting the Documenten API object link of $key")
                Console.info("$key: Documenten API object link set (${desired.path("objectUrl").asText()}, ${desired.path("informatieobjecttypen").size()} informatieobjecttype(n))")
            }
        }
    }

    /** What GZAC lacks of the Documenten API setup, without changing anything. */
    fun missing(): List<String> {
        val missing = mutableListOf<String>()
        if (classic.list(AUTHENTICATION).none { it.text("id") == documenten.authentication.id }) missing += "Documenten API authentication configuration"
        val configuration = classic.list(DOCUMENTEN_API).firstOrNull { it.text("id") == documenten.configuration.id }
        if (configuration == null || configuration.path("properties").path("apiVersion").asText() != documenten.configuration.apiVersion) {
            missing += "Documenten API configuration ${documenten.configuration.title}"
        }
        val links = latestUploadProcess()?.path("processLinks")?.items().orEmpty()
        if (UPLOAD_ACTIONS.keys.any { activity -> links.none { it.text("activityId") == activity && it.text("pluginConfigurationId") == documenten.configuration.id } }) {
            missing += "process links of ${documenten.uploadProcess}"
        }
        objectLinks().forEach { (key, desired) -> if (currentObjectLink(key) != desired) missing += "Documenten API object link of $key" }
        return missing
    }

    private fun configurationProperties(): ObjectNode = Json.mapper.createObjectNode()
        .put("url", documenten.configuration.url)
        .put("bronorganisatie", documenten.configuration.bronorganisatie)
        .put("apiVersion", documenten.configuration.apiVersion)
        .put("authenticationPluginConfiguration", documenten.authentication.id)

    /** Links GZAC's upload process to the Documenten API configuration: store the upload, link it to the case's object. */
    private fun uploadProcessLinks() {
        val process = latestUploadProcess()
            ?: throw SetupException("GZAC has no process ${documenten.uploadProcess}; it needs a Valtimo with the Documenten API object links")
        val processDefinitionId = process.path("processDefinition").text("id")!!
        val links = process.path("processLinks").items()
        UPLOAD_ACTIONS.forEach { (activityId, action) ->
            val existing = links.firstOrNull { it.text("activityId") == activityId }
            val link = mapOf(
                "processLinkType" to "plugin",
                "pluginConfigurationId" to documenten.configuration.id,
                "pluginActionDefinitionKey" to action,
                "actionProperties" to emptyMap<String, Any>(),
            )
            when {
                existing == null -> api.post(PROCESS_LINK, link + mapOf("processDefinitionId" to processDefinitionId, "activityId" to activityId, "activityType" to "bpmn:ServiceTask:start"))
                    .orThrow("Linking $activityId of ${documenten.uploadProcess}")
                existing.text("pluginConfigurationId") != documenten.configuration.id || existing.text("pluginActionDefinitionKey") != action ->
                    api.put(PROCESS_LINK, link + mapOf("id" to existing.text("id")!!)).orThrow("Relinking $activityId of ${documenten.uploadProcess}")
                else -> null
            }
        }
        Console.info("${documenten.uploadProcess}: linked to the Documenten API configuration (${documenten.configuration.id})")
    }

    private fun latestUploadProcess(): JsonNode? = api.get("$PROCESS_DEFINITION/key/${documenten.uploadProcess}").let { response ->
        if (response.status == 404) null
        else response.orThrow("Reading process definition ${documenten.uploadProcess}").json().items().maxByOrNull { it.path("processDefinition").path("version").asInt() }
    }

    /** The desired object link per plan case type: the zip's own, with the stack's informatieobjecttypen. */
    private fun objectLinks(): Map<String, JsonNode> {
        val catalogiUrl = classic.existing("catalogiapi", "Catalogi API").path("properties").text("url")!!.trimEnd('/')
        val types = documenten.informatieobjecttypeUuids.map { "$catalogiUrl/informatieobjecttypen/$it" }
        return values.caseDefinitions.zips.mapNotNull { name ->
            val zip = CaseZip(repoDir.resolve("gzac/case-definitions/$name.zip").readBytes())
            zip.file("zgw/document-object-link/${zip.key}.zgw-document-object-link.json")?.let { content ->
                val link = Json.mapper.readTree(content) as ObjectNode
                link.set<JsonNode>("informatieobjecttypen", Json.mapper.valueToTree(types))
                zip.key to link
            }
        }.toMap()
    }

    private fun currentObjectLink(key: String): JsonNode? = api.get("$CASE_DEFINITION/$key/zgw-document/object-link").let {
        if (it.status == 204 || it.status == 404) null else it.orThrow("Reading the Documenten API object link of $key").json()
    }

    private companion object {
        const val AUTHENTICATION = "openzaak"
        const val DOCUMENTEN_API = "documentenapi"
        const val CASE_DEFINITION = "/api/management/v1/case-definition"
        const val PROCESS_DEFINITION = "/api/management/v1/process-definition"
        const val PROCESS_LINK = "/api/v1/process-link"

        /** The activities of GZAC's upload process to a case's object, and their Documenten API actions. */
        val UPLOAD_ACTIONS = mapOf("upload-document" to "store-uploaded-document", "link-document-to-case-object" to "link-document-to-case-object")
    }
}
