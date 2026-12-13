package app.skyplan.core.planner

/** Parte la lista de waypoints en tramos de a lo sumo [max], cortando en fronteras de línea de vuelo. */
object WaypointChunker {
    fun split(all: List<Waypoint>, max: Int): List<List<Waypoint>> {
        require(max >= 2) { "max >= 2" }
        val lines = ArrayList<MutableList<Waypoint>>()
        for (w in all) {
            if (lines.isNotEmpty() && lines.last().first().lineIndex == w.lineIndex) lines.last() += w
            else lines += mutableListOf(w)
        }
        val parts = ArrayList<List<Waypoint>>()
        var cur = ArrayList<Waypoint>()
        for (line in lines) for (piece in if (line.size > max) line.chunked(max) else listOf(line)) {
            if (cur.isNotEmpty() && cur.size + piece.size > max) { parts += cur; cur = ArrayList() }
            cur.addAll(piece)
        }
        if (cur.isNotEmpty()) parts += cur
        return parts
    }
}
