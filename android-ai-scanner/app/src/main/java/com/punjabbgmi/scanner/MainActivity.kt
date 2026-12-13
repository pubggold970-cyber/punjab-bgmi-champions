package com.punjabbgmi.scanner

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.AdapterView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var recognized: TextView
    private lateinit var candidate: TextView
    private lateinit var teamSpinner: Spinner
    private lateinit var scoreBoard: TextView
    private lateinit var playerNamesPanel: TextView
    private lateinit var teamAdapter: ArrayAdapter<String>
    private val requestCode = 701
    private val teamPoints = IntArray(16)
    private val playerNames = MutableList(64) { "" }
    private lateinit var scorePreferences: SharedPreferences
    private var candidateReady = false
    private val teamNames = MutableList(16) { "Team %02d".format(it + 1) }

    private val ocrReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val text = intent?.getStringExtra(CaptureService.EXTRA_OCR_TEXT).orEmpty()
            if (text.isBlank()) return
            recognized.text = text
            val possibleLine = text.split("|", "\n")
                .map { it.trim() }
                .firstOrNull { line ->
                    val lower = line.lowercase()
                    listOf("killed", "eliminated", "knocked", "knockout", "finished")
                        .any { keyword -> lower.contains(keyword) }
                }
            if (possibleLine != null) {
                candidate.text = "Possible kill-feed text (check manually):\n$possibleLine"
                candidateReady = true
            } else {
                candidate.text = "No clear kill-feed wording found. BGMI may show names and weapon icons without these words."
                candidateReady = false
            }
            status.text = "Status: Screen capture active · OCR text received"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scorePreferences = getSharedPreferences("pbcc_scores", MODE_PRIVATE)
        for (index in teamPoints.indices) {
            teamPoints[index] = scorePreferences.getInt("team_$index", 0)
            teamNames[index] = scorePreferences.getString("team_name_$index", teamNames[index]) ?: teamNames[index]
            for (slot in 0 until 4) {
                val playerIndex = index * 4 + slot
                playerNames[playerIndex] = scorePreferences.getString("player_name_$playerIndex", "") ?: ""
            }
        }
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 32, 24, 24)
            setBackgroundColor(0xFF071321.toInt())
        }
        val title = label("PUNJAB BGMI CHAMPIONS\n16-TEAM KILL REVIEW", 21f, 0xFFF3C45B.toInt())
        status = label("Status: Not started. Start capture and approve Android's screen-sharing prompt.", 16f)
        val start = Button(this).apply {
            text = "START SCREEN CAPTURE"
            setOnClickListener { startActivityForResult(manager.createScreenCaptureIntent(), requestCode) }
        }
        val stop = Button(this).apply {
            text = "STOP CAPTURE"
            setOnClickListener {
                stopService(Intent(this@MainActivity, CaptureService::class.java))
                status.text = "Status: Stopped"
            }
        }
        recognized = panel("Waiting for screen text…")
        candidate = panel("No candidate yet. OCR text will appear here for review.")
        teamAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, teamNames)
        teamSpinner = Spinner(this).apply {
            adapter = teamAdapter
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                    refreshPlayerNames()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        val renameTeam = Button(this).apply {
            text = "RENAME SELECTED TEAM"
            setOnClickListener { showRenameTeamDialog() }
        }
        playerNamesPanel = panel("")
        val editPlayers = Button(this).apply {
            text = "EDIT 4 PLAYER NAMES"
            setOnClickListener { showEditPlayersDialog() }
        }
        val confirm = Button(this).apply {
            text = "CONFIRM 1 KILL (+1 POINT)"
            setOnClickListener {
                if (!candidateReady) {
                    status.text = "Status: No possible kill-feed text to review yet."
                } else {
                    val selected = teamSpinner.selectedItemPosition
                    teamPoints[selected] += 1
                    scorePreferences.edit().putInt("team_$selected", teamPoints[selected]).apply()
                    refreshScoreBoard()
                    candidateReady = false
                    status.text = "Status: 1 kill manually confirmed for ${teamNames[selected]}. Review a new feed before confirming again."
                }
            }
        }
        scoreBoard = panel("")
        refreshScoreBoard()
        refreshPlayerNames()
        val note = label("Scores are saved on this phone and remain after closing/reopening the app. Important: OCR suggestions are not verified kills. Confirm only after checking the BGMI screen/replay. Clearing app data or reinstalling may erase saved scores.", 13f)
        layout.addView(title)
        layout.addView(status)
        layout.addView(start)
        layout.addView(stop)
        layout.addView(label("LATEST SCREEN TEXT · ON-DEVICE OCR", 14f, 0xFFF3C45B.toInt()))
        layout.addView(recognized)
        layout.addView(label("POSSIBLE KILL-FEED REVIEW", 14f, 0xFFF3C45B.toInt()))
        layout.addView(candidate)
        layout.addView(label("SELECT THE TEAM THAT GOT THE KILL", 14f, 0xFFF3C45B.toInt()))
        layout.addView(teamSpinner)
        layout.addView(renameTeam)
        layout.addView(label("PLAYERS IN SELECTED TEAM", 14f, 0xFFF3C45B.toInt()))
        layout.addView(playerNamesPanel)
        layout.addView(editPlayers)
        layout.addView(confirm)
        layout.addView(label("LIVE POINTS · 1 KILL = 1 POINT", 14f, 0xFFF3C45B.toInt()))
        layout.addView(scoreBoard)
        layout.addView(note)
        setContentView(ScrollView(this).apply { addView(layout) })
    }


    private fun showRenameTeamDialog() {
        val selected = teamSpinner.selectedItemPosition
        val input = EditText(this).apply {
            setText(teamNames[selected])
            setSelection(text.length)
            hint = "Enter team name"
        }
        AlertDialog.Builder(this)
            .setTitle("Rename ${teamNames[selected]}")
            .setView(input)
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("SAVE") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty()) {
                    teamNames[selected] = newName
                    scorePreferences.edit().putString("team_name_$selected", newName).apply()
                    teamAdapter.notifyDataSetChanged()
                    refreshScoreBoard()
                    status.text = "Status: Team name saved."
                } else {
                    status.text = "Status: Team name cannot be empty."
                }
            }
            .show()
    }

    private fun showEditPlayersDialog() {
        val teamIndex = teamSpinner.selectedItemPosition
        val fields = (0 until 4).map { slot ->
            EditText(this).apply {
                hint = "Player ${slot + 1} name"
                setSingleLine(true)
                setText(playerNames[teamIndex * 4 + slot])
            }
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 8, 24, 0)
            fields.forEach { addView(it) }
        }
        AlertDialog.Builder(this)
            .setTitle("${teamNames[teamIndex]} · Player Names")
            .setView(form)
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("SAVE") { _, _ ->
                val editor = scorePreferences.edit()
                fields.forEachIndexed { slot, field ->
                    val index = teamIndex * 4 + slot
                    val name = field.text.toString().trim()
                    playerNames[index] = name
                    editor.putString("player_name_$index", name)
                }
                editor.apply()
                refreshPlayerNames()
                status.text = "Status: Player names saved for ${teamNames[teamIndex]}."
            }
            .show()
    }

    private fun refreshPlayerNames() {
        if (!::playerNamesPanel.isInitialized || !::teamSpinner.isInitialized) return
        val teamIndex = teamSpinner.selectedItemPosition
        playerNamesPanel.text = (0 until 4).joinToString("\n") { slot ->
            val name = playerNames[teamIndex * 4 + slot]
            if (name.isBlank()) "Player ${slot + 1}" else name
        }
    }

    private fun label(value: String, size: Float, color: Int = 0xFFFFFFFF.toInt()) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            setPadding(0, 12, 0, 10)
        }

    private fun panel(value: String) =
        TextView(this).apply {
            text = value
            textSize = 14f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(12, 12, 12, 12)
            setBackgroundColor(0xFF142638.toInt())
        }

    private fun refreshScoreBoard() {
        if (!::scoreBoard.isInitialized) return
        scoreBoard.text = teamNames.mapIndexed { index, name ->
            "$name   ${teamPoints[index]} pts"
        }.joinToString("\n")
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(CaptureService.ACTION_OCR_TEXT)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(ocrReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(ocrReceiver, filter)
        }
    }

    override fun onStop() {
        try {
            unregisterReceiver(ocrReceiver)
        } catch (_: IllegalArgumentException) {
            // Receiver was not registered.
        }
        super.onStop()
    }

    @Deprecated("Legacy callback retained for broad Android compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != this.requestCode) return
        if (resultCode == RESULT_OK && data != null) {
            val service = Intent(this, CaptureService::class.java).apply {
                putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(CaptureService.EXTRA_RESULT_DATA, data)
            }
            startForegroundService(service)
            status.text = "Status: Permission approved · starting screen capture and OCR"
        } else {
            status.text = "Status: Screen-sharing permission not granted."
        }
    }
}
