package com.punjabbgmi.scanner

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

class LiveOverlayService : Service() {
    private lateinit var wm: WindowManager
    private var root: FrameLayout? = null
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 900L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= 23 && !android.provider.Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (root == null) {
            root = FrameLayout(this)
            val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
            wm.addView(root, params)
        }
        handler.removeCallbacks(tick)
        handler.post(tick)
        return START_STICKY
    }

    private data class TeamRow(
        val index: Int,
        val name: String,
        val points: Int,
        val kills: Int,
        val players: List<Triple<String, Int, String>>,
        val alive: Int,
        val knocked: Int,
        val dead: Int,
        val grenades: Int,
        val smokes: Int,
        val medkits: Int,
        val lwr: String,
        val molotovs: Int
    )

    private fun render() {
        val host = root ?: return
        val prefs = getSharedPreferences("pbo_scores", MODE_PRIVATE)
        val count = prefs.getInt("active_team_count", 0).coerceIn(0, 16)
        val currentMatch = prefs.getInt("current_match", 1).coerceAtLeast(1)
        val eliminated = prefs.getString("elimination_order_$currentMatch", "")
            .orEmpty().split(",").mapNotNull { it.toIntOrNull() }.toSet()
        val teams = (0 until count).map { team ->
            val name = prefs.getString("team_name_$team", "Team ${team + 1}") ?: "Team ${team + 1}"
            val points = prefs.getInt("team_$team", 0)
            val playerCount = prefs.getInt("player_count_$team", 0).coerceIn(0, 4)
            val players = (0 until playerCount).mapNotNull { slot ->
                val index = team * 4 + slot
                val player = prefs.getString("player_name_$index", "") ?: ""
                if (player.isBlank()) null else Triple(player, prefs.getInt("player_match_kills_$index", 0), prefs.getString("player_status_$index", "ALIVE") ?: "ALIVE")
            }
            val matches = prefs.getInt("team_matches_$team", 0)
            val wins = prefs.getInt("team_wins_$team", 0)
            val playerStatuses = (0 until playerCount).map { slot ->
                prefs.getString("player_status_${team * 4 + slot}", "ALIVE") ?: "ALIVE"
            }
            val lwr = if (playerStatuses.isEmpty()) "—" else {
                val score = playerStatuses.fold(0) { total, state ->
                    total + when (state.uppercase())
                    when (state.uppercase()) {
                        "KNOCKED", "KNOCK" -> 50
                        "DEAD", "ELIMINATED" -> 0
                        else -> 100
                    }
                }.toFloat() / playerStatuses.size
                "%.1f%%".format(score)
            }
            TeamRow(
                team, name, points, players.sumOf { it.second }, players,
                prefs.getInt("team_alive_$team", -1),
                prefs.getInt("team_knock_$team", -1),
                prefs.getInt("team_dead_$team", -1),
                prefs.getInt("team_grenade_$team", -1),
                prefs.getInt("team_smoke_$team", -1),
                prefs.getInt("team_medkit_$team", -1),
                lwr,
                prefs.getInt("team_molotov_$team", -1)
            )
        }
        val ranked = teams.sortedWith(compareByDescending<TeamRow> { it.points }.thenBy { it.index })
        val survivors = ranked.filterNot { it.index in eliminated }

        host.removeAllViews()
        val lastEliminatedAt = prefs.getLong("last_eliminated_at", 0L)
        val lastEliminatedName = prefs.getString("last_eliminated_name", "").orEmpty()
        val lastEliminatedRank = prefs.getInt("last_eliminated_rank", 0)
        if (lastEliminatedAt > 0L && System.currentTimeMillis() - lastEliminatedAt in 0L..3000L &&
            lastEliminatedName.isNotBlank() && lastEliminatedRank > 0) {
            val banner = panel(0xF0D50000.toInt()).apply {
                gravity = Gravity.CENTER
                setPadding(dp(18), dp(10), dp(18), dp(10))
                addView(label("ELIMINATED", 25f, Color.WHITE, true).apply { gravity = Gravity.CENTER })
                addView(label("#$lastEliminatedRank  $lastEliminatedName", 17f, Color.WHITE, true).apply { gravity = Gravity.CENTER })
            }
            host.addView(banner, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply {
                leftMargin = dp(36); rightMargin = dp(36)
            })
        }
        val logo = panel(0xCC071A42.toInt()).apply {
            gravity = Gravity.CENTER
            addView(label("♛", 12f, 0xFFFFD447.toInt(), true))
            addView(label("PBC", 19f, Color.WHITE, true))
        }
        host.addView(logo, FrameLayout.LayoutParams(dp(76), dp(56), Gravity.TOP or Gravity.LEFT).apply {
            leftMargin = dp(7); topMargin = dp(5)
        })

        if (survivors.size <= 4 && survivors.isNotEmpty()) {
            // Final teams strip: compact cards, no central FINAL 4 banner.
            val cards = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
            }
            survivors.forEachIndexed { rank, team ->
                val card = panel(if (rank == 0) 0xEE102B62.toInt() else 0xE6071740.toInt()).apply {
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                    addView(label("#${rank + 1}  ${team.name.take(10)}", 10f, Color.WHITE, true))
                    addView(label("Nade ${shortStat(team.grenades)}  Smoke ${shortStat(team.smokes)}  Molly ${shortStat(team.molotovs)}", 8f, 0xFFDCE8FF.toInt()))
                    addView(label("A ${shortStat(team.alive)}  K ${shortStat(team.knocked)}  D ${shortStat(team.dead)}", 8f, 0xFFFFD447.toInt(), true))
                    addView(label("K ${team.kills}   P ${team.points}", 9f, Color.WHITE, true))
                    addView(label("LWR ${team.lwr}", 8f, 0xFFFFD447.toInt(), true))
                    addView(playerStatusLines(team.players))
                }
                cards.addView(card, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    marginEnd = dp(3)
                })
            }
            host.addView(cards, FrameLayout.LayoutParams(-1, -2, Gravity.TOP or Gravity.LEFT).apply {
                leftMargin = dp(7); rightMargin = dp(7); topMargin = dp(66)
            })
        } else {
            // Before the final four, keep the compact points leaderboard.
            val right = panel(0xE6071740.toInt())
            right.addView(label("MAIN LEADERBOARD", 13f, Color.WHITE, true).apply {
                gravity = Gravity.CENTER
            })
            val columns = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setBackgroundColor(0xFF102A63.toInt())
                addView(label("#", 9f, Color.WHITE, true), LinearLayout.LayoutParams(dp(20), -2))
                addView(label("TEAM", 9f, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
                addView(label("PTS", 9f, Color.WHITE, true), LinearLayout.LayoutParams(dp(32), -2))
                addView(label("K", 9f, Color.WHITE, true), LinearLayout.LayoutParams(dp(28), -2))
            }
            right.addView(columns)
            ranked.forEachIndexed { rank, team ->
                val isOut = team.index in eliminated
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(2), dp(2), dp(2), dp(2))
                    setBackgroundColor(if (rank == 0 && !isOut) 0xFFFFD21F.toInt() else if (rank % 2 == 0) 0xCC10234B.toInt() else 0xCC071A38.toInt())
                    alpha = if (isOut) 0.48f else 1f
                }
                val fg = if (rank == 0 && !isOut) Color.BLACK else Color.WHITE
                row.addView(label((rank + 1).toString(), 10f, fg, true), LinearLayout.LayoutParams(dp(20), -2))
                row.addView(label(team.name.take(12) + if (isOut) " OUT" else "", 9f, fg, true), LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(label(team.points.toString(), 10f, fg, true), LinearLayout.LayoutParams(dp(32), -2))
                row.addView(label(team.kills.toString(), 9f, fg, true), LinearLayout.LayoutParams(dp(28), -2))
                val teamBlock = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(row)
                    addView(playerStatusLines(team.players))
                }
                right.addView(teamBlock)
            }
            host.addView(right, FrameLayout.LayoutParams(dp(220), -2, Gravity.TOP or Gravity.RIGHT).apply {
                rightMargin = dp(7); topMargin = dp(235)
            })
        }

        val upi = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setBackgroundColor(0xDD071A42.toInt())
            addView(label("UPI-7814244038", 11f, 0xFFFFD447.toInt(), true))
        }
        host.addView(upi, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.LEFT).apply {
            leftMargin = dp(7); bottomMargin = dp(7)
        })
    }

    private fun shortStat(value: Int): String = if (value < 0) "—" else value.toString()

    // One thin status line per registered player: green alive, red knocked, grey dead.
    private fun playerStatusLines(players: List<Triple<String, Int, String>>): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(22), 0, dp(5), dp(2))
            players.forEach { player ->
                val color = when (player.third.uppercase()) {
                    "KNOCKED", "KNOCK" -> 0xFFDC2626.toInt()
                    "DEAD", "ELIMINATED" -> 0xFF9CA3AF.toInt()
                    else -> 0xFF16A34A.toInt()
                }
                addView(android.view.View(this@LiveOverlayService).apply {
                    setBackgroundColor(color)
                }, LinearLayout.LayoutParams(0, dp(3), 1f).apply {
                    marginEnd = dp(3)
                })
            }
        }

    private fun panel(color: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(6), dp(5), dp(6), dp(5))
        setBackgroundColor(color)
    }

    private fun label(value: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(dp(1), dp(1), dp(1), dp(1))
            maxLines = 1
        }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        root?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        root = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
