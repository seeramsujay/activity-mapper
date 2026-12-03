package org.opensource.turnback.map

/**
 * A raster tile provider. Each keeps its tiles in its own cache folder (by [id]) so providers
 * never overwrite each other.
 *
 * [allowsBulkDownload] gates offline packs. The OpenStreetMap tile policy states "Offline use is
 * not permitted on tile.openstreetmap.org" (operations.osmfoundation.org/policies/tiles), so the
 * public servers are live-view only; offline packs need a [custom] server whose terms permit
 * prefetching (self-hosted, or a provider plan that allows it).
 */
data class TileSource(
    val id: String,
    val label: String,
    private val urlTemplate: String,
    val attribution: String,
    val maxZoom: Int,
    val allowsBulkDownload: Boolean,
) {
    fun url(z: Int, x: Int, y: Int): String =
        urlTemplate.replace("{z}", z.toString()).replace("{x}", x.toString()).replace("{y}", y.toString())

    companion object {
        const val CUSTOM_ID = "custom"

        val OSM = TileSource(
            id = "osm",
            label = "OpenStreetMap",
            urlTemplate = "https://tile.openstreetmap.org/{z}/{x}/{y}.png",
            attribution = "© OpenStreetMap contributors",
            maxZoom = 19,
            allowsBulkDownload = false,
        )

        val TOPO = TileSource(
            id = "topo",
            label = "OpenTopoMap",
            urlTemplate = "https://tile.opentopomap.org/{z}/{x}/{y}.png",
            attribution = "© OpenStreetMap contributors, SRTM | © OpenTopoMap (CC-BY-SA)",
            maxZoom = 17,
            allowsBulkDownload = false,
        )

        /** Public servers selectable in Settings (live view only). */
        val builtins = listOf(OSM, TOPO)

        /** A user-configured server (`https://…/{z}/{x}/{y}.png`); offline packs are allowed. */
        fun custom(urlTemplate: String) = TileSource(
            // Cache folder per URL, so switching servers never shows the previous server's tiles.
            id = "$CUSTOM_ID-" + Integer.toHexString(urlTemplate.hashCode()),
            label = "Custom server",
            urlTemplate = urlTemplate,
            attribution = "Map data © OpenStreetMap contributors",
            maxZoom = 19,
            allowsBulkDownload = true,
        )

        /** Whether [template] is a usable https tile URL template. */
        fun isValidTemplate(template: String): Boolean =
            template.startsWith("https://") && listOf("{z}", "{x}", "{y}").all { it in template }

        fun resolve(id: String?, customTemplate: String): TileSource = when {
            id == CUSTOM_ID && isValidTemplate(customTemplate) -> custom(customTemplate)
            else -> builtins.firstOrNull { it.id == id } ?: OSM
        }
    }
}
