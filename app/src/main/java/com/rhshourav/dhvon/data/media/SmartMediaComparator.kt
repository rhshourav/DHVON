// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.data.media

import com.rhshourav.dhvon.domain.MediaFile
import java.util.Comparator

/**
 * "Smart episode & natural sort": file names compare in true number order, and the many ways of writing season / episode / part
 * (ep01, EP 2, e.p.03, Episode 4, episod, espsoid, Session 1, S01E02, 1x02, Pt. 2, Ch 3, Vol 1 …) are first reduced to one form,
 * so `ep01, ep02 … ep10, ep11, ep12` sort 1, 2 … 10, 11, 12 — not 1, 10, 11, 12, 2.
 *
 * Never throws: numbers are compared digit by digit (any length, any leading zeros), nothing is parsed into an Int / Long.
 */
object SmartMediaComparator : Comparator<String> {

    // Combined Season + Episode: e.g. "S01E02", "Season 1 Episode 10", "Session_02_Espsoid_03", "S1-E.P.04"
    private val combinedSeasonEpRegex = Regex(
        """(?i)(?<![a-zA-Z0-9])(?:season|session|seas|ssn|s)\s*[-_.:#]?\s*(\d{1,4})\s*[-_.:#]?\s*(?:episode|episod|espsoid|eposide|eps|e\s*\.\s*p\s*\.?|ep|e)\s*[-_.:#]?\s*(\d{1,5})(?![a-zA-Z0-9])"""
    )

    // Alternate Season x Episode: e.g. "1x02", "02x12"
    private val xNotationRegex = Regex(
        """(?i)(?<![a-zA-Z0-9])(\d{1,3})\s*[xX]\s*(\d{1,4})(?![a-zA-Z0-9])"""
    )

    // Standalone dotted "e.p" / "e.p.": e.g. "e.p01", "E.P. 10", "e.p-02"
    private val dottedEpRegex = Regex(
        """(?i)(?<![a-zA-Z0-9])e\s*\.\s*p\s*\.?\s*[-_.:#]?\s*(\d{1,5})(?![a-zA-Z0-9])"""
    )

    // Standalone Episode variants: e.g. "ep01", "EP 2", "episode 10", "espsoid 03", "E04"
    private val episodeRegex = Regex(
        """(?i)(?<![a-zA-Z0-9])(?:episode|episod|espsoid|eposide|eps|ep|e)\s*[-_.:#]?\s*(\d{1,5})(?![a-zA-Z0-9])"""
    )

    // Standalone Season / Session variants: e.g. "Season 1", "Session 02", "S03"
    private val seasonRegex = Regex(
        """(?i)(?<![a-zA-Z0-9])(?:season|session|seas|ssn|s)\s*[-_.:#]?\s*(\d{1,4})(?![a-zA-Z0-9])"""
    )

    // Part / Chapter / Volume variants: e.g. "Part 2", "Pt. 10", "Ch 3", "Vol 1"
    private val partRegex = Regex(
        """(?i)(?<![a-zA-Z0-9])(?:part|pt|chapter|ch|volume|vol)\s*[-_.:#]?\s*(\d{1,5})(?![a-zA-Z0-9])"""
    )

    private val mediaExtensions: Set<String> = SupportedMediaFormats.VIDEO_EXTENSIONS + SupportedMediaFormats.AUDIO_EXTENSIONS

    /**
     * Drops a real media extension (.mp3 .mkv .m4a .3gp …) so its digits never take part in the comparison. Only known extensions are
     * dropped: the text after the last dot of "Mr. Robot", "Ep.10" or "Season 1.5" is not an extension and must stay.
     */
    private fun stripExtension(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        if (dot <= 0) return fileName
        return if (fileName.substring(dot + 1).lowercase() in mediaExtensions) fileName.substring(0, dot) else fileName
    }

    /** "Show S01E02.mkv" → "Show S01 E02"; "ep10.mp3" → "E10"; "Part 2" → "P2". Anything unrecognised is left as it is. */
    fun normalizeTitle(fileName: String): String = runCatching {
        var s = stripExtension(fileName).trim()
        s = combinedSeasonEpRegex.replace(s) { m -> "S${m.groupValues[1]} E${m.groupValues[2]}" }
        s = xNotationRegex.replace(s) { m -> "S${m.groupValues[1]} E${m.groupValues[2]}" }
        s = dottedEpRegex.replace(s) { m -> "E${m.groupValues[1]}" }
        s = episodeRegex.replace(s) { m -> "E${m.groupValues[1]}" }
        s = seasonRegex.replace(s) { m -> "S${m.groupValues[1]}" }
        s = partRegex.replace(s) { m -> "P${m.groupValues[1]}" }
        s
    }.getOrDefault(fileName)

    override fun compare(a: String?, b: String?): Int {
        if (a === b) return 0
        if (a == null) return -1
        if (b == null) return 1
        return compareKeys(normalizeTitle(a), a, normalizeTitle(b), b)
    }

    /**
     * [compare] for names whose [normalizeTitle] is already known: sorting a list normalises every name once, not once per comparison
     * (a 5 000-file folder would otherwise run the regexes about a million times). Equal numbers fall back to the plain names, so the
     * order is always total and the same every time.
     */
    fun compareKeys(normA: String, rawA: String, normB: String, rawB: String): Int {
        val primary = compareNatural(normA, normB)
        return if (primary != 0) primary else rawA.compareTo(rawB, ignoreCase = true)
    }

    fun compareNatural(a: String, b: String): Int {
        var ia = 0
        var ib = 0
        val lenA = a.length
        val lenB = b.length

        while (ia < lenA && ib < lenB) {
            val ca = a[ia]
            val cb = b[ib]

            if (ca in '0'..'9' && cb in '0'..'9') {
                var endA = ia
                while (endA < lenA && a[endA] in '0'..'9') endA++
                var endB = ib
                while (endB < lenB && b[endB] in '0'..'9') endB++

                // Skip leading zeros for true numerical comparison
                var nzA = ia
                while (nzA < endA - 1 && a[nzA] == '0') nzA++
                var nzB = ib
                while (nzB < endB - 1 && b[nzB] == '0') nzB++

                val digitsA = endA - nzA
                val digitsB = endB - nzB
                if (digitsA != digitsB) {
                    return digitsA.compareTo(digitsB)
                }

                for (k in 0 until digitsA) {
                    val da = a[nzA + k]
                    val db = b[nzB + k]
                    if (da != db) return da.compareTo(db)
                }

                ia = endA
                ib = endB
            } else {
                // Treat underscores and dots between tokens consistently as spaces
                val normCa = if (ca == '_' || ca == '.') ' ' else ca.lowercaseChar()
                val normCb = if (cb == '_' || cb == '.') ' ' else cb.lowercaseChar()
                if (normCa != normCb) {
                    return normCa.compareTo(normCb)
                }
                ia++
                ib++
            }
        }
        return (lenA - ia).compareTo(lenB - ib)
    }
}

/**
 * Name order of a media list. On: smart episode / natural order of the file names, each name normalised once. Off: the plain
 * case-insensitive A–Z by title the app has always used. Folder browsing and the queue built from the list share this one order,
 * so playing ep01 moves on to ep02, not ep10.
 */
fun List<MediaFile>.sortedByPreference(smartSortEnabled: Boolean): List<MediaFile> =
    if (smartSortEnabled) {
        map { SmartMediaComparator.normalizeTitle(it.displayName) to it }
            .sortedWith { x, y -> SmartMediaComparator.compareKeys(x.first, x.second.displayName, y.first, y.second.displayName) }
            .map { it.second }
    } else {
        sortedWith(compareBy<MediaFile, String>(String.CASE_INSENSITIVE_ORDER) { it.title })
    }
