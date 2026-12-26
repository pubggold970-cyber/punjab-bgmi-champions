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
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class LiveOverlayService : Service() {
    private lateinit var wm: WindowManager
    private var root: FrameLayout? = null
    private var controlWindow: LinearLayout? = null
    private var controlList: LinearLayout? = null
    private var controlScroll: ScrollView? = null
    private var controlExpanded = false
    private var controlSignature = ""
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
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_SECURE,
                PixelFormat.TRANSLUCENT
            )
            wm.addView(root, params)
            PboLeaderboardVideoEncoderLayer.setView(root)
        }
        ensureControlWindow()
        handler.removeCallbacks(tick)
        handler.post(tick)
        return START_STICKY
    }

    private data class TeamRow(
        val index: Int,
        val name: String,
        val points: Int,
        val kills: Int,
        val players: List<Pair<String, Int>>,
        val alive: Int,
        val knocked: Int,
        val dead: Int,
        val grenades: Int,
        val smokes: Int,
        val medkits: Int,
        val winRate: String
    )

    private fun render() {
        val host = root ?: return
        val mainPrefs = getSharedPreferences("pbcc_scores", MODE_PRIVATE)
        val practiceMode = mainPrefs.getBoolean("active_data_mode_practice", false)
        val prefs = if (practiceMode) getSharedPreferences("pbcc_practice_scores", MODE_PRIVATE) else mainPrefs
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
                if (player.isBlank()) null else player to prefs.getInt("player_match_kills_$index", 0)
            }
            val matches = prefs.getInt("team_matches_$team", 0)
            val wins = prefs.getInt("team_wins_$team", 0)
            val savedRate = prefs.getFloat("team_win_rate_$team", -1f)
            val rate = when {
                savedRate >= 0f -> "%.1f%%".format(savedRate)
                matches > 0 -> "%.1f%%".format(wins * 100f / matches)
                else -> "—"
            }
            TeamRow(
                team, name, points, players.sumOf { it.second }, players,
                prefs.getInt("team_alive_$team", -1),
                prefs.getInt("team_knock_$team", -1),
                prefs.getInt("team_dead_$team", -1),
                prefs.getInt("team_grenade_$team", -1),
                prefs.getInt("team_smoke_$team", -1),
                prefs.getInt("team_medkit_$team", -1),
                rate
            )
        }
        updateControlPlayers(teams)
        val ranked = teams.sortedWith(compareByDescending<TeamRow> { it.points }.thenByDescending { it.kills }.thenBy { it.index })
        val survivors = ranked.filterNot { it.index in eliminated }

        host.removeAllViews()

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
                    addView(label("G ${shortStat(team.grenades)}   S ${shortStat(team.smokes)}   M ${shortStat(team.medkits)}", 8f, 0xFFDCE8FF.toInt()))
                    addView(label("A ${shortStat(team.alive)}  K ${shortStat(team.knocked)}  D ${shortStat(team.dead)}", 8f, 0xFFFFD447.toInt(), true))
                    addView(label("K ${team.kills}   P ${team.points}", 9f, Color.WHITE, true))
                    if (team.players.isNotEmpty()) {
                        addView(label(playerKillsLabel(team.players), 7f, 0xFFEAF1FF.toInt()).apply {
                            maxLines = 4
                        })
                    }
                    addView(label("WIN ${team.winRate}", 8f, 0xFFFFD447.toInt(), true))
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
            right.addView(label(if (practiceMode) "PRACTICE LEADERBOARD" else "MAIN LEADERBOARD", 13f, Color.WHITE, true).apply {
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
                row.addView(label("${rank + 1}", 10f, fg, true), LinearLayout.LayoutParams(dp(20), -2))
                row.addView(label(team.name.take(12) + if (isOut) " OUT" else "", 9f, fg, true), LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(label(team.points.toString(), 10f, fg, true), LinearLayout.LayoutParams(dp(32), -2))
                row.addView(label(team.kills.toString(), 9f, fg, true), LinearLayout.LayoutParams(dp(28), -2))
                right.addView(row)
                if (team.players.isNotEmpty()) {
                    right.addView(label(playerKillsLabel(team.players), 7.5f, 0xFFDCE8FF.toInt()).apply {
                        setPadding(dp(23), dp(0), dp(2), dp(2))
                        maxLines = 4
                    })
                }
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
            val pbcMark = LinearLayout(this@LiveOverlayService).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(5), dp(1), dp(7), dp(1))
                addView(label("♛", 10f, 0xFFFFD447.toInt(), true))
                addView(label("PBC", 12f, Color.WHITE, true))
            }
            addView(pbcMark)
            addView(label("UPI-7814244038", 11f, 0xFFFFD447.toInt(), true))
        }
        host.addView(upi, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.LEFT).apply {
            leftMargin = dp(7); bottomMargin = dp(7)
        })
    }


    // Touch controls are a separate secure overlay: they stay available over BGMI,
    // but FLAG_SECURE keeps this control window out of the MediaProjection broadcast.
    private fun ensureControlWindow() {
        if (controlWindow != null) return
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(5), dp(5), dp(5), dp(5))
            setBackgroundColor(0xEE071A38.toInt())
        }
        val toggle = Button(this).apply {
            text = "PBO"
            textSize = 12f
            setTextColor(Color.WHITE)
            setBackgroundColor(0xFF174B86.toInt())
            setOnClickListener {
                controlExpanded = !controlExpanded
                controlScroll?.visibility = if (controlExpanded) View.VISIBLE else View.GONE
                updateControlWindowSize()
            }
        }
        container.addView(toggle, LinearLayout.LayoutParams(dp(52), dp(42)))
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        controlList = list
        controlScroll = ScrollView(this).apply {
            addView(list)
            visibility = View.GONE
        }
        container.addView(controlScroll, LinearLayout.LayoutParams(dp(205), dp(300)))
        controlWindow = container
        val params = WindowManager.LayoutParams(
            dp(62), WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL
            x = dp(5)
        }
        try { wm.addView(container, params) } catch (_: Exception) { controlWindow = null }
    }

    private fun updateControlWindowSize() {
        val view = controlWindow ?: return
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        val params = WindowManager.LayoutParams(
            if (controlExpanded) dp(220) else dp(62),
            WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL
            x = dp(5)
        }
        try { wm.updateViewLayout(view, params) } catch (_: Exception) {}
    }

    private fun updateControlPlayers(teams: List<TeamRow>) {
        val list = controlList ?: return
        val signature = teams.joinToString("|") { team ->
            team.name + ":" + team.players.joinToString(",") { it.first }
        }
        if (signature == controlSignature) return
        controlSignature = signature
        list.removeAllViews()
        list.addView(label("SELECT PLAYER · INVITE", 10f, 0xFFFFD447.toInt(), true))
        teams.forEach { team ->
            if (team.players.isEmpty()) return@forEach
            list.addView(label(team.name, 10f, 0xFFFFD447.toInt(), true))
            team.players.forEachIndexed { slot, (playerName, _) ->
                val player = TextView(this).apply {
                    text = "›  $playerName"
                    textSize = 12f
                    setTextColor(Color.WHITE)
                    setPadding(dp(5), dp(7), dp(5), dp(7))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        val invite = Intent(ACTION_GUEST_INVITE_PLAYER).apply {
                            setPackage(packageName)
                            putExtra(EXTRA_GUEST_PLAYER_NAME, playerName)
                            putExtra(EXTRA_GUEST_PLAYER_INDEX, team.index * 4 + slot)
                        }
                        sendBroadcast(invite)
                        controlExpanded = false
                        controlScroll?.visibility = View.GONE
                        updateControlWindowSize()
                    }
                }
                list.addView(player)
            }
        }
        if (teams.none { it.players.isNotEmpty() }) {
            list.addView(label("No players added", 11f, Color.WHITE))
        }
    }

    companion object {
        const val ACTION_GUEST_INVITE_PLAYER = "com.punjabbgmi.scanner.ACTION_GUEST_INVITE_PLAYER"
        const val EXTRA_GUEST_PLAYER_NAME = "guest_player_name"
        const val EXTRA_GUEST_PLAYER_INDEX = "guest_player_index"
    }

    private fun playerKillsLabel(players: List<Pair<String, Int>>): String =
        players.joinToString("\n") { (name, kills) -> "${name.take(10)}    ${kills}" }

    private fun shortStat(value: Int): String = if (value < 0) "—" else value.toString()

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
        PboLeaderboardVideoEncoderLayer.setView(null)
        root?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        root = null
        controlWindow?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        controlWindow = null
        controlList = null
        controlScroll = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
