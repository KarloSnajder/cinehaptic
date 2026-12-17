package hr.snajder.cinehaptic

import org.json.JSONObject

// Modeli poruka koje mobitel prima od poslužitelja i parsiranje JSON-a.
// Koristi se org.json koji je ugrađen u Android, pa nije potrebna dodatna biblioteka.

data class Category(val id: String, val label: String)

enum class EffectType { VIBRATE, FLASH }

data class EffectEvent(
    val id: String,
    val atMs: Long,
    val category: String,
    val effect: EffectType,
    val durationMs: Long,
    val intensity: Int,          // 1–255, koristi se samo za vibraciju
)

data class Profile(
    val movieId: String,
    val categories: List<Category>,
    val events: List<EffectEvent>,
)

sealed interface ServerMessage {
    data class Welcome(val sessionId: String) : ServerMessage
    data class ProfileMsg(val profile: Profile) : ServerMessage
    data class State(
        val seq: Long,
        val reason: String,
        val playing: Boolean,
        val positionMs: Long,
        val rate: Double,
    ) : ServerMessage
    data class Pong(val t0: Long) : ServerMessage
}

object Protocol {

    /** Vraća null za neispravne ili nepoznate poruke – takve se poruke ignoriraju. */
    fun parse(text: String): ServerMessage? = try {
        val o = JSONObject(text)
        when (o.optString("type")) {
            "welcome" -> ServerMessage.Welcome(o.getString("sessionId"))
            "profile" -> ServerMessage.ProfileMsg(parseProfile(o.getJSONObject("profile")))
            "state" -> ServerMessage.State(
                seq = o.getLong("seq"),
                reason = o.optString("reason", "tick"),
                playing = o.getBoolean("playing"),
                positionMs = o.getLong("positionMs"),
                rate = o.optDouble("rate", 1.0),
            )
            "pong" -> ServerMessage.Pong(o.getLong("t0"))
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    private fun parseProfile(o: JSONObject): Profile {
        val cats = o.optJSONArray("categories")
        val evs = o.optJSONArray("events")
        val categories = buildList {
            for (i in 0 until (cats?.length() ?: 0)) {
                val c = cats!!.getJSONObject(i)
                add(Category(c.getString("id"), c.optString("label", c.getString("id"))))
            }
        }
        val events = buildList {
            for (i in 0 until (evs?.length() ?: 0)) {
                val e = evs!!.getJSONObject(i)
                val type = when (e.optString("effect")) {
                    "vibrate" -> EffectType.VIBRATE
                    "flash" -> EffectType.FLASH
                    else -> continue            // nepoznat efekt se preskače
                }
                add(
                    EffectEvent(
                        id = e.getString("id"),
                        atMs = e.getLong("atMs"),
                        category = e.optString("category", "other"),
                        effect = type,
                        durationMs = e.optLong("durationMs", 200).coerceIn(10, 5000),
                        intensity = e.optInt("intensity", 255).coerceIn(1, 255),
                    )
                )
            }
        }
        return Profile(o.optString("movieId", "?"), categories, events.sortedBy { it.atMs })
    }

    // --- poruke koje mobitel šalje ---

    fun hello(name: String): String =
        JSONObject().put("type", "hello").put("role", "phone").put("name", name).toString()

    fun ping(t0: Long): String =
        JSONObject().put("type", "ping").put("t0", t0).toString()

    fun metrics(rttMs: Long): String =
        JSONObject().put("type", "metrics").put("rttMs", rttMs).toString()

    fun report(r: FiredReport, rttMs: Long?): String =
        JSONObject()
            .put("type", "report")
            .put("eventId", r.event.id)
            .put("category", r.event.category)
            .put("effect", r.event.effect.name.lowercase())
            .put("atMs", r.event.atMs)
            .put("estPosMs", r.estimatedPositionMs)
            .put("lateMs", r.lateMs)
            .put("rttMs", rttMs ?: JSONObject.NULL)
            .put("status", r.status.name.lowercase())
            .toString()
}
