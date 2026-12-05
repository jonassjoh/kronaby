package io.github.jonassjoh.kronaby.core.dial

/** Capability field numbers in the `cap` response; these are not command IDs. */
data class DialCapabilities(
    val faceCount: Int = 0,
    val remoteDataFix: Boolean = false,
    val utcOffset: Boolean = false,
    val hundredScaleDials: Set<Int> = emptySet(),
    val dateScaleDials: Set<Int> = emptySet(),
    val weekdayScaleDials: Set<Int> = emptySet(),
    val uvScales: Map<Int, UvDialScale> = emptyMap(),
    val handCounts: List<Int> = emptyList(),
    // Faces whose scale offers 0–24 but not 0–12 (e.g. the Apex left subdial); world time runs 24-hour there.
    val twentyFourHourDials: Set<Int> = emptySet(),
) {
    companion object {
        /**
         * Layouts for watches whose `cap` is missing or unreadable, keyed by the Device Information model prefix.
         * Apex 43 mm (A1003): main dial, right subdial 0–100 (face 1), left subdial weekdays (face 2); from the printed
         * dial and victorcrimea/kronaby (firmware 20180911.01.03), where face 1 is the right and face 2 the left dial.
         */
        fun forModel(model: String?): DialCapabilities? = when {
            model == null -> null

            // remote_data is advertised by the Apex and used by the official app for weather/battery hands.
            model.startsWith("A1003") -> DialCapabilities(
                faceCount = 3,
                remoteDataFix = true,
                hundredScaleDials = setOf(1),
                weekdayScaleDials = setOf(2),
                handCounts = listOf(2, 1, 1),
                twentyFourHourDials = setOf(2),
            )

            else -> null
        }

        fun parse(fields: Map<Long, Any?>): DialCapabilities {
            val modern = fields[21L]
            val legacy = fields[1L]
            // More than three entries: only main + two subdials are addressable by this app; extra slots are ignored.
            val faces = ((modern ?: legacy) as? List<*> ?: emptyList<Any>()).take(3)
            faces.forEach { face ->
                require(face is List<*>) { "Invalid dial definition" }
                val hands = if (modern != null) face.getOrNull(0) as? List<*> else face
                require(hands != null && hands.size in 1..2 && hands.all { it is Long && it in 1..65535 }) {
                    "Invalid hand definition"
                }
                if (modern != null) {
                    require(face.getOrNull(1) is Long && (face[1] as Long) in 0..255) { "Invalid scale mask" }
                }
            }
            fun flag(key: Long): Boolean {
                val value = fields[key] ?: return false
                require(value is Boolean) { "Invalid dial capability flag" }
                return value
            }
            val hundredScaleDials = faces.indices.filter { index ->
                if (modern != null) {
                    // Capabilities.getSupportedScales: Scale.ZeroToHundred position 3 in the scale bitmask.
                    val face = faces[index] as List<*>
                    (face[1] as Long).toInt() and (1 shl 3) != 0
                } else {
                    // Without field 1 details, each subdial supports ZeroToHundred and ZeroToTwelve.
                    index > 0
                }
            }.toSet()
            fun explicitScaleDials(position: Int): Set<Int> = faces.indices.filter { index ->
                // Calendar scales are never implied by the legacy field-1 fallback.
                modern != null && ((faces[index] as List<*>)[1] as Long).toInt() and (1 shl position) != 0
            }.toSet()
            val twentyFourHour = faces.indices.filter { index ->
                modern != null && ((faces[index] as List<*>)[1] as Long).toInt().let { it and 2 != 0 && it and 1 == 0 }
            }.toSet()
            return DialCapabilities(
                faces.size,
                flag(4),
                flag(37),
                hundredScaleDials,
                explicitScaleDials(4), // Scale.ZeroToThirtyOne
                explicitScaleDials(5), // Scale.DaysOfWeek
                faces.indices.mapNotNull { index ->
                    val scale = if (modern != null) {
                        reportedUvScale(((faces[index] as List<*>)[1] as Long).toInt())
                    } else {
                        UvDialScale.TWELVE
                    }
                    scale?.let { index to it }
                }.toMap(),
                faces.map { face ->
                    val definition = face as List<*>
                    if (modern != null) (definition[0] as List<*>).size else definition.size
                },
                twentyFourHour,
            )
        }
    }
}
