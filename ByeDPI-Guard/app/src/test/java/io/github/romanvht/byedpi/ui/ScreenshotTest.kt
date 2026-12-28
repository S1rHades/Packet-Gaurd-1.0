package io.github.romanvht.byedpi.ui

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import io.github.romanvht.byedpi.data.TestState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Screenshots of the main screens in English and Russian.
 * The goldens live in app/src/test/snapshots; CI's verifyPaparazziDebug fails when a screen
 * changes. After an intended change, run ./gradlew recordPaparazziDebug and commit the images.
 */
@RunWith(Parameterized::class)
class ScreenshotTest(private val locale: String) {

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun params(): List<Array<Any>> = listOf("en", "ru").map { arrayOf<Any>(it) }
    }

    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_5.copy(locale = locale),
        theme = "android:Theme.Material.NoActionBar",
        maxPercentDifference = 0.5
    )

    private val lists = listOf(
        ListItemUi("youtube", "YouTube", (1..8).map { "y$it.com" }, true, true),
        ListItemUi("discord", "Discord", listOf("discord.com", "discord.gg", "d3.com", "d4.com"), true, true),
        ListItemUi("social", "Social", listOf("a.com", "b.com"), false, true)
    )
    private val decision = decide(
        Dashboard(
            profiles = listOf(
                ProfileStat("TLS record split (SNI)", "-s1 -r1+s", 9, 12, 100, 96, mapOf("youtube" to 8, "discord" to 1)),
                ProfileStat("Fake + TLS record + SNI split", "-f-1 -t8 -r1+s", 6, 12, 90, 150, mapOf("youtube" to 2, "discord" to 4)),
                ProfileStat("Disorder @1", "-d1", 7, 12, 100, 62, mapOf("youtube" to 6, "discord" to 1))
            ),
            lists = listOf(ListStat("youtube", "YouTube", 8, 8, 90), ListStat("discord", "Discord", 4, 4, 120))
        ),
        lists
    )
    private val ui = BenchUi(
        lists = lists,
        profiles = BenchPresets.basic.map { ProfileItem(it.second, it.first, ProfilePack.Basic) },
        selected = BenchPresets.basic.map { it.second }.toSet()
    )
    private val noResults = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {}
        }
    }

    private fun shot(content: @Composable () -> Unit) = paparazzi.snapshot {
        CompositionLocalProvider(LocalInspectionMode provides true, LocalActivityResultRegistryOwner provides noResults) {
            PacketGuardTheme { content() }
        }
    }

    @Test
    fun connectProtected() = shot {
        GlassBackground {
            ConnectScreen(
                ConnectionState.Connected(io.github.romanvht.byedpi.data.Mode.VPN), LiveMetrics(96, 100),
                ActiveProfile("TLS record split (SNI)", "-s1 -r1+s", "VPN"), onToggle = {}
            )
        }
    }

    @Test
    fun connectOff() = shot {
        GlassBackground {
            ConnectScreen(ConnectionState.Disconnected, LiveMetrics(), ActiveProfile("TLS record split (SNI)", "-s1 -r1+s", "VPN"), onToggle = {})
        }
    }

    @Test
    fun benchmarkRecommended() = shot {
        GlassBackground { Column(Modifier.padding(16.dp)) { RecommendedCard(decision, false, null, {}) } }
    }

    @Test
    fun benchmarkTest() = shot {
        GlassBackground {
            Column(Modifier.padding(16.dp)) {
                TestCard(
                    ui, anyDone = false, generate = false, bypassActive = true, linesOpen = false, onToggleLines = {},
                    onToggleList = {}, onSelectPack = {}, onSelectAll = {}, onClear = {}, onToggleProfile = {},
                    onEditCustom = {}, onTest = {}
                )
                GeneratorCard(GenState(), SearchPlan.Quick, folded = false, enabled = true, onToggleFold = {}, onPlan = {}, onGenerate = {}, modifier = Modifier.padding(top = 16.dp))
            }
        }
    }

    @Test
    fun firstRunWelcome() = shot { FirstRunGuide(onDone = {}, onFind = {}) }

    @Test
    fun firstRunFind() = shot { FirstRunGuide(onDone = {}, onFind = {}, startPage = 2) }

    @Test
    fun generatorCompare() = shot {
        GlassBackground {
            Column(Modifier.padding(16.dp)) {
                AppCard {
                    CompareLines(
                        listOf(
                            GenAlternative("-d1 -s1+s -d1+s -s3+s -At,s -r0+sm", 93, 96, 410, 95, "new"),
                            GenAlternative("-s1 -r1+s", 81, 96, 120, 97, "basic", "TLS record split (SNI)"),
                            GenAlternative("-d1 -s1+s -d1+s -s3+s -s6+s -d9+s -r1+s -S -a1", 87, 96, 528, 90, "community", "Community #12"),
                            GenAlternative("-o1 -r6", 84, 96, 598, 88, "new")
                        ),
                        winner = "-d1 -s1+s -d1+s -s3+s -At,s -r0+sm", applied = null, onApply = {}
                    )
                }
            }
        }
    }

    @Test
    fun benchmarkMadeVsBest() = shot {
        GlassBackground {
            Column(Modifier.padding(16.dp)) {
                AppCard {
                    MadeVsBestSection(
                        decide(
                            Dashboard(
                                profiles = listOf(
                                    ProfileStat("Community #12", "-d1 -s1+s -d1+s -s3+s", 10, 12, 92, 420, mapOf("youtube" to 8, "discord" to 2)),
                                    ProfileStat("Made for you", "-d1 -s1+s -d1+s -s3+s -At,s -r0+sm", 12, 12, 96, 380, mapOf("youtube" to 8, "discord" to 4)),
                                    ProfileStat("Disorder @1", "-d1", 7, 12, 100, 62, mapOf("youtube" to 6, "discord" to 1))
                                ),
                                lists = listOf(ListStat("youtube", "YouTube", 8, 8, 90), ListStat("discord", "Discord", 4, 4, 120))
                            ),
                            lists
                        ),
                        madeCommand = "-d1 -s1+s -d1+s -s3+s -At,s -r0+sm", applied = null, canApply = true, onApply = {}
                    )
                }
            }
        }
    }

    private val genResult = GenResult(
        command = "-d1 -s1+s -d1+s -s3+s -At,s -r0+sm", opened = 93, blocked = 30, latencyMs = 410, totalSites = 96, tested = 41,
        generated = true, how = "Fallback", madeFrom = listOf("-d1 -s1+s -d1+s -s3+s", "-r0+sm"), built = 30, successRate = 95, learnedFrom = 12,
        sites = 96, openedBlocked = 28,
        compared = listOf(
            GenAlternative("-d1 -s1+s -d1+s -s3+s -At,s -r0+sm", 93, 96, 410, 95, "new"),
            GenAlternative("-d1 -s1+s -d1+s -s3+s -s6+s -d9+s -r1+s -S -a1", 87, 96, 528, 90, "community", "Community #12"),
            GenAlternative("-s1 -r1+s", 81, 96, 120, 97, "basic", "TLS record split (SNI)")
        )
    )

    @Test
    fun generatorResult() = shot {
        GlassBackground { Column(Modifier.padding(16.dp)) { AppCard { GenResultPanel(GenState(phase = GenPhase.Done, result = genResult), null, {}, {}) } } }
    }

    @Test
    fun generatorRunning() = shot {
        GlassBackground {
            Column(Modifier.padding(16.dp)) {
                RunningCard(
                    TestState(isRunning = true), GenState(running = true, phase = GenPhase.Searching, round = 2, rounds = 3, done = 14, budget = 34, plan = SearchPlan.Quick),
                    ui, SearchPlan.Quick, "google.com", "Custom", onStop = {}
                )
            }
        }
    }

    @Test
    fun benchmarkFolded() = shot {
        GlassBackground {
            Column(Modifier.padding(16.dp)) {
                TestSummaryCard(ui, onEdit = {}, onTest = {})
                GeneratorCard(GenState(), SearchPlan.Quick, folded = true, enabled = true, onToggleFold = {}, onPlan = {}, onGenerate = {}, modifier = Modifier.padding(top = 16.dp))
                OtherOptionsCard(decision, null, {}, {}, Modifier.padding(top = 16.dp))
            }
        }
    }

    @Test
    fun connectWeak() = shot {
        GlassBackground {
            ConnectScreen(
                ConnectionState.Connected(io.github.romanvht.byedpi.data.Mode.VPN), LiveMetrics(310, 22),
                ActiveProfile("TLS record split (SNI)", "-s1 -r1+s", "VPN"), onToggle = {}, struggling = true
            )
        }
    }
}
