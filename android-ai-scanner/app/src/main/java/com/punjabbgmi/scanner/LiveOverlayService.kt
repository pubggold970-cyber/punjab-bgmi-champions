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
            handler.postDelayed(this, 1200L)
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
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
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
        data class TeamRow(val name: String, val points: Int, val players: List<Pair<String, Int>>)
        val currentMatch = prefs.getInt("current_match", 1).coerceAtLeast(1)
        val eliminated = prefs.getString("elimination_order_" + currentMatch, "").orEmpty().split(",").mapNotNull { it.toIntOrNull() }.toSet()
        val lastEliminated = prefs.getInt("last_eliminated_team", -1)
        val lastEliminatedRank = prefs.getInt("last_eliminated_rank", 0)
        val teams = (0 until count).map { team ->
            val name = prefs.getString("team_name_" + team, "Team " + (team + 1)) ?: ("Team " + (team + 1))
            val points = prefs.getInt("team_" + team, 0)
            val playerCount = prefs.getInt("player_count_" + team, 0).coerceIn(0, 4)
            val players = (0 until playerCount).mapNotNull { slot ->
                val index = team * 4 + slot
                val player = prefs.getString("player_name_" + index, "") ?: ""
                if (player.isBlank()) null else player to prefs.getInt("player_match_kills_" + index, 0)
            }
            TeamRow(name, points, players)
        }
        host.removeAllViews()
        val left = panel()
        left.addView(label("TEAM PLAYERS", 11f, Color.WHITE, true))
        teams.forEach { team ->
            left.addView(label(team.name, 11f, Color.WHITE, true))
            team.players.forEach { player ->
                left.addView(label(player.first + "   " + player.second + " K", 10f))
            }
        }
        val right = panel()
        right.addView(label("RANK   TEAM       ALIVE  PTS  ELM", 9f, Color.WHITE, true))
        teams.sortedByDescending { it.points }.forEachIndexed { rank, team ->
            val teamIndex = teams.indexOf(team)
            val isEliminated = teamIndex in eliminated
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val faded = if (isEliminated) 0xFF718096.toInt() else Color.WHITE
            row.alpha = if (isEliminated) 0.48f else 1f
            row.addView(label((rank + 1).toString() + ". ", 10f, faded, true))
            row.addView(label(team.name.take(11) + if (isEliminated) "  OUT" else "", 10f, faded, true), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(label("▮▮▮▮", 10f, 0xFF32E080.toInt(), true))
            row.addView(label(" " + team.points, 10f, Color.WHITE, true))
            row.addView(label(" " + team.players.sumOf { it.second }, 10f, Color.WHITE, true))
            right.addView(row)
        }
        host.addView(left, FrameLayout.LayoutParams(dp(188), -2, Gravity.TOP or Gravity.LEFT).apply {
            leftMargin = dp(7); topMargin = dp(45)
        })
        host.addView(right, FrameLayout.LayoutParams(dp(225), -2, Gravity.TOP or Gravity.RIGHT).apply {
            rightMargin = dp(7); topMargin = dp(45)
        })
        if (lastEliminated in 0 until count && lastEliminatedRank > 0) {
            val eliminationBanner = TextView(this).apply {
                text = "ELIMINATED  ·  #$lastEliminatedRank  " + teams[lastEliminated].name
                textSize = 19f
                setTextColor(Color.WHITE)
                setTypeface(null, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(9), dp(14), dp(9))
                setBackgroundColor(0xFFE21B2D.toInt())
            }
            host.addView(eliminationBanner, FrameLayout.LayoutParams(-1, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                leftMargin = dp(250); rightMargin = dp(250); topMargin = dp(115)
            })
        }
        val brand = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setBackgroundColor(0x9907121D.toInt())
            addView(label("PBC", 18f, Color.WHITE, true))
            addView(label("UPI 7814244038", 10f, Color.WHITE, true))
        }
        host.addView(brand, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.LEFT).apply {
            leftMargin = dp(7); bottomMargin = dp(7)
        })
    }

    private fun panel() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(6), dp(5), dp(6), dp(5))
        setBackgroundColor(0x9907121D.toInt())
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
