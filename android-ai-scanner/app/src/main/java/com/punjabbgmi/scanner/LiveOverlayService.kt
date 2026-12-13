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

    private fun render() {
        val host = root ?: return
        val prefs = getSharedPreferences("pbcc_scores", MODE_PRIVATE)
        val count = prefs.getInt("active_team_count", 0).coerceIn(0, 16)
        val currentMatch = prefs.getInt("current_match", 1).coerceAtLeast(1)
        val eliminated = prefs.getString("elimination_order_$currentMatch", "")
            .orEmpty().split(",").mapNotNull { it.toIntOrNull() }.toSet()
        val lastEliminated = prefs.getInt("last_eliminated_team", -1)
        val lastEliminatedRank = prefs.getInt("last_eliminated_rank", 0)

        data class TeamRow(val index: Int, val name: String, val points: Int, val players: List<Pair<String, Int>>)
        val teams = (0 until count).map { team ->
            val name = prefs.getString("team_name_$team", "Team ${team + 1}") ?: "Team ${team + 1}"
            val points = prefs.getInt("team_$team", 0)
            val playerCount = prefs.getInt("player_count_$team", 0).coerceIn(0, 4)
            val players = (0 until playerCount).mapNotNull { slot ->
                val index = team * 4 + slot
                val player = prefs.getString("player_name_$index", "") ?: ""
                if (player.isBlank()) null else player to prefs.getInt("player_match_kills_$index", 0)
            }
            TeamRow(team, name, points, players)
        }
        val ranked = teams.sortedWith(compareByDescending<TeamRow> { it.points }.thenBy { it.index })

        host.removeAllViews()

        val logo = panel(0xCC071A42.toInt()).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(label("♛", 13f, 0xFFFFD447.toInt(), true))
            addView(label("PBC", 20f, Color.WHITE, true))
        }
        host.addView(logo, FrameLayout.LayoutParams(dp(78), dp(58), Gravity.TOP or Gravity.LEFT).apply {
            leftMargin = dp(7); topMargin = dp(5)
        })

        val header = panel(0xCC071A42.toInt()).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(label("TEAMS  $count", 12f, Color.WHITE, true))
            addView(label("   MATCH  $currentMatch", 12f, 0xFFFFD447.toInt(), true))
        }
        host.addView(header, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT).apply {
            leftMargin = dp(92); topMargin = dp(14)
        })

        val left = panel(0xCC071A42.toInt())
        left.addView(label("TEAM PLAYERS  ·  MATCH KILLS", 10f, 0xFFFFD447.toInt(), true))
        teams.forEach { team ->
            left.addView(label(team.name.take(18), 11f, Color.WHITE, true))
            team.players.forEach { player ->
                left.addView(label("  ${player.first.take(17)}   ${player.second}", 10f, 0xFFDCE8FF.toInt()))
            }
        }
        host.addView(left, FrameLayout.LayoutParams(dp(205), -2, Gravity.TOP or Gravity.LEFT).apply {
            leftMargin = dp(7); topMargin = dp(72)
        })

        // Keep the native BGMI minimap unobstructed at the upper-right.
        // The PBC leaderboard begins below the minimap, matching the supplied reference.
        val right = panel(0xE6071740.toInt())
        right.addView(label("MAIN LEADERBOARD", 15f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(5), 0, dp(5))
        })
        val columns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xFF102A63.toInt())
            addView(label("#", 10f, Color.WHITE, true), LinearLayout.LayoutParams(dp(22), -2))
            addView(label("TEAM", 10f, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(label("PTS", 10f, Color.WHITE, true), LinearLayout.LayoutParams(dp(34), -2))
            addView(label("ELMS", 10f, Color.WHITE, true), LinearLayout.LayoutParams(dp(38), -2))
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
            row.addView(label((rank + 1).toString(), 11f, fg, true), LinearLayout.LayoutParams(dp(22), -2))
            row.addView(label(team.name.take(14) + if (isOut) "  OUT" else "", 10f, fg, true), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(label(team.points.toString(), 11f, fg, true), LinearLayout.LayoutParams(dp(34), -2))
            row.addView(label(team.players.sumOf { it.second }.toString(), 10f, fg, true), LinearLayout.LayoutParams(dp(38), -2))
            right.addView(row)
        }
        host.addView(right, FrameLayout.LayoutParams(dp(248), -2, Gravity.TOP or Gravity.RIGHT).apply {
            rightMargin = dp(7); topMargin = dp(235)
        })

        if (lastEliminated in 0 until count && lastEliminatedRank > 0) {
            val banner = TextView(this).apply {
                text = "ELIMINATED  ·  #$lastEliminatedRank  " + teams[lastEliminated].name
                textSize = 17f
                setTextColor(Color.WHITE)
                setTypeface(null, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(7), dp(12), dp(7))
                setBackgroundColor(0xFFE21B2D.toInt())
            }
            host.addView(banner, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = dp(90)
            })
        }

        val support = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9), dp(5), dp(12), dp(5))
            setBackgroundColor(0xDD071A42.toInt())
            addView(label("UPI  ◀", 13f, Color.WHITE, true))
            addView(label("  7814244038", 17f, 0xFFFFD447.toInt(), true))
        }
        host.addView(support, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.LEFT).apply {
            leftMargin = dp(7); bottomMargin = dp(7)
        })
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
            setPadding(dp(2), dp(1), dp(2), dp(1))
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
