package io.github.romanvht.byedpi.ui

import androidx.annotation.StringRes
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.data.StrategyResult

/** One finished profile, reduced to the numbers the dashboard shows. */
data class ProfileStat(
    val name: String,
    val command: String,
    /** Sites with at least one successful request. */
    val reachable: Int,
    val sites: Int,
    /** Successful requests as a percentage of all requests, 0–100. */
    val successRate: Int,
    /** Average time to headers over the sites that answered. */
    val avgLatencyMs: Long?,
    /** For each link list (by id): how many of its tested sites this profile reached. */
    val reachByList: Map<String, Int> = emptyMap()
) {
    val working: Boolean get() = reachable > 0
}

/** How one link list fared across the whole run. */
data class ListStat(
    val id: String,
    val name: String,
    /** Sites of this list that were tested. */
    val sites: Int,
    /** Of those, how many at least one profile reached. */
    val reachable: Int,
    /** Average of each reachable site's fastest latency. */
    val avgLatencyMs: Long?
) {
    val reachPercent: Int get() = if (sites == 0) 0 else reachable * 100 / sites
}

data class Dashboard(
    /** Finished profiles, in the order they were tested. */
    val profiles: List<ProfileStat> = emptyList(),
    /** Most reachable first, then fastest. */
    val lists: List<ListStat> = emptyList()
) {
    val isEmpty: Boolean get() = profiles.isEmpty()
}

fun buildDashboard(
    strategies: List<StrategyResult>,
    lists: List<ListItemUi>,
    nameOf: (String) -> String
): Dashboard {
    val done = strategies.filter { it.isCompleted }
    if (done.isEmpty()) return Dashboard()

    val siteSet = done.flatMap { st -> st.siteResults.map { it.site } }.toSet()
    val listSites: List<Pair<ListItemUi, List<String>>> = lists
        .map { it to it.domains.filter { d -> d in siteSet }.distinct() }
        .filter { it.second.isNotEmpty() }

    val profiles = done.map { r ->
        val reached = r.siteResults.filter { it.successCount > 0 }.map { it.site }.toSet()
        ProfileStat(
            name = nameOf(r.command),
            command = r.command,
            reachable = reached.size,
            sites = r.siteResults.size,
            successRate = r.successPercentage,
            avgLatencyMs = r.avgLatencyMs(),
            reachByList = listSites.associate { (list, domains) -> list.id to domains.count { it in reached } }
        )
    }

    // Fastest successful latency per site, over every finished profile.
    val bestLatency = HashMap<String, Long?>()
    val reachedAnywhere = HashSet<String>()
    for (st in done) for (s in st.siteResults) {
        if (s.successCount <= 0) continue
        reachedAnywhere += s.site
        val current = bestLatency[s.site]
        if (s.latencyMs != null && (current == null || s.latencyMs < current)) bestLatency[s.site] = s.latencyMs
        else if (!bestLatency.containsKey(s.site)) bestLatency[s.site] = s.latencyMs
    }

    val listStats = listSites.map { (list, domains) ->
        val reached = domains.filter { it in reachedAnywhere }
        val latencies = reached.mapNotNull { bestLatency[it] }
        ListStat(
            id = list.id,
            name = list.name,
            sites = domains.size,
            reachable = reached.size,
            avgLatencyMs = if (latencies.isEmpty()) null else latencies.sum() / latencies.size
        )
    }.sortedWith(
        compareByDescending<ListStat> { it.reachPercent }.thenBy { it.avgLatencyMs ?: Long.MAX_VALUE }.thenBy { it.name }
    )
    return Dashboard(profiles = profiles, lists = listStats)
}

/** A plain-language speed rating for people who don't read milliseconds. */
enum class Speed(@StringRes val label: Int) {
    Fast(R.string.pg_speed_fast),
    Ok(R.string.pg_speed_ok),
    Slow(R.string.pg_speed_slow);

    companion object {
        fun of(latencyMs: Long): Speed = when {
            latencyMs < 200 -> Fast
            latencyMs < 500 -> Ok
            else -> Slow
        }
    }
}
