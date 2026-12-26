package com.punjabbgmi.scanner

import android.app.Activity
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.net.Uri
import android.widget.ArrayAdapter
import android.widget.AdapterView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.text.Normalizer
import java.util.UUID
import io.livekit.android.LiveKit
import io.livekit.android.room.Room
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.room.track.RemoteAudioTrack
import io.livekit.android.room.track.RemoteVideoTrack
import livekit.org.webrtc.AudioTrackSink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var recognized: TextView
    private lateinit var candidate: TextView
    private lateinit var teamSpinner: Spinner
    private lateinit var scoreBoard: TextView
    private lateinit var liveTeamPlayersPanel: LinearLayout
    private lateinit var totalPlayerKillsPanel: TextView
    private lateinit var playerNamesPanel: TextView
    private lateinit var teamAdapter: ArrayAdapter<String>
    private val requestCode = 701
    private val faceCameraPermissionCode = 702
    private val youtubeLiveRequestCode = 705
    private val microphonePermissionCode = 706
    private val guestSmsPermissionCode = 707
    private var pendingGuestSmsPlayerName = ""
    private var pendingGuestSmsPlayerIndex = -1
    private var pendingLiveUrl = ""
    private var guestCommentaryRoom: Room? = null
    private var guestHostAuthorizationKey = ""
    private var guestCommentaryRoomName = ""
    private var guestCommentaryInviteUrl = ""
    private var guestCommentaryJob: Job? = null
    private var guestCommentaryEventsJob: Job? = null
    private val guestAudioSinks = mutableMapOf<String, Pair<RemoteAudioTrack, AudioTrackSink>>()
    private lateinit var guestCommentaryPanel: TextView
    private lateinit var youtubeServerInput: EditText
    private lateinit var youtubeKeyInput: EditText
    private val PBO_BACKUP_CREATE_REQUEST = 703
    private val PBO_BACKUP_RESTORE_REQUEST = 704
    private var autoCaptureRequestLaunched = false
    private var overlayStartPending = true
    private var overlayRunning = false
    private var pboReceiverRegistered = false
    private var launchBgmiPending = false
    private val teamPoints = IntArray(16)
    private val playerNames = MutableList(64) { "" }
    private val playerIds = MutableList(64) { "" }
    private val playerKills = IntArray(64)
    private val playerMatchKills = IntArray(64)
    private val playerCounts = IntArray(16)
    private lateinit var scorePreferences: SharedPreferences
    private lateinit var mainScorePreferences: SharedPreferences
    private lateinit var modeButton: Button
    private var isPracticeMode = false
    private var candidateReady = false
    private var activeTeamCount = 0
    private var currentMatch = 1
    private var matchEnded = false
    private var resultScreenSightings = 0
    private var lobbyScreenSightings = 0
    private val eliminationOrder = mutableListOf<Int>()
    private var candidateFingerprint = ""
    private val activeFeedEvents = mutableSetOf<String>()
    private val pendingFeedSightings = mutableMapOf<String, Int>()
    private val missingFeedSightings = mutableMapOf<String, Int>()
    private val matchStartPoints = IntArray(16)
    private lateinit var matchStatus: TextView
    private lateinit var cloudTokenInput: EditText
    private lateinit var cloudDayInput: EditText
    private lateinit var cloudMatchInput: EditText
    private val teamNames = MutableList(16) { "Team %02d".format(it + 1) }

    private data class RegisteredPlayer(val id: String, val name: String, val normalizedName: String, val team: Int, val index: Int)
    private data class KillFeedEvent(val killerId: String, val killerName: String, val killerTeam: Int, val victimName: String)

    private val ocrReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == LiveOverlayService.ACTION_GUEST_INVITE_PLAYER) {
                val selectedPlayer = intent.getStringExtra(LiveOverlayService.EXTRA_GUEST_PLAYER_NAME).orEmpty()
                val selectedIndex = intent.getIntExtra(LiveOverlayService.EXTRA_GUEST_PLAYER_INDEX, -1)
                if (selectedPlayer.isNotBlank() && selectedIndex in 0 until 64) requestPlayerGuestInvite(selectedPlayer, selectedIndex)
                return
            }
            if (intent?.action == FaceCameraOverlayService.ACTION_CREATE_GUEST_INVITE) {
                createGuestCommentaryInvite()
                return
            }
            val text = intent?.getStringExtra(CaptureService.EXTRA_OCR_TEXT).orEmpty()
            if (text.isBlank()) return
            recognized.text = text
            processAutomaticElimination(text)
            processAutomaticTeamStats(text)
            processAutomaticMatchLifecycle(text)
            processAutomaticKillFeed(text)
            status.text = "Status: Screen capture active · automatic player-name scan running"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mainScorePreferences = getSharedPreferences("pbcc_scores", MODE_PRIVATE)
        isPracticeMode = mainScorePreferences.getBoolean("active_data_mode_practice", false)
        scorePreferences = if (isPracticeMode) getSharedPreferences("pbcc_practice_scores", MODE_PRIVATE) else mainScorePreferences
        loadActiveDataState()
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 32, 24, 24)
            setBackgroundColor(0xFF071321.toInt())
        }
        val title = label("PUNJAB BGMI CHAMPIONS\nAUTO KILL SCANNER", 21f, 0xFFF3C45B.toInt())

        status = label("Status: Not started. Start capture and approve Android's screen-sharing prompt.", 16f)
        val start = Button(this).apply {
            text = "START SCREEN CAPTURE"
            setOnClickListener { requestScreenCapture(manager) }
        }
        val stop = Button(this).apply {
            text = "STOP CAPTURE"
            setOnClickListener {
                stopService(Intent(this@MainActivity, CaptureService::class.java))
                status.text = "Status: Stopped"
            }
        }
        val showOverlay = Button(this).apply {
            text = "SHOW FLOATING LEADERBOARD"
            setOnClickListener {
                overlayStartPending = true
                if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this@MainActivity)) {
                    status.text = "Allow display over other apps, then return here."
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + packageName)))
                } else {
                    startFloatingOverlay()
                }
            }
        }
        val hideOverlay = Button(this).apply {
            text = "HIDE FLOATING LEADERBOARD"
            setOnClickListener {
                overlayStartPending = false
                stopService(Intent(this@MainActivity, LiveOverlayService::class.java))
                stopService(Intent(this@MainActivity, FaceCameraOverlayService::class.java))
                overlayRunning = false
                status.text = "Status: Floating leaderboard hidden."
            }
        }
        val stopFaceCamera = Button(this).apply {
            text = "STOP FACE CAMERA ONLY"
            setOnClickListener {
                stopService(Intent(this@MainActivity, FaceCameraOverlayService::class.java).setAction(FaceCameraOverlayService.ACTION_STOP))
                status.text = "Status: Face camera stopped."
            }
        }
        youtubeServerInput = EditText(this).apply { hint = "YouTube RTMP Server"; setSingleLine(true); setText(scorePreferences.getString("youtube_rtmp_server", "rtmps://a.rtmps.youtube.com:443/live2")) }
        youtubeKeyInput = EditText(this).apply { hint = "YouTube Stream Key"; inputType = 129; setSingleLine(true); setText(scorePreferences.getString("youtube_stream_key", "")) }
        val startYouTubeLive = Button(this).apply {
            text = "START YOUTUBE LIVE · GAME + FACE + MIC"
            setOnClickListener { startYouTubeLive() }
        }
        val stopYouTubeLive = Button(this).apply {
            text = "END YOUTUBE LIVE"
            setOnClickListener {
                stopService(Intent(this@MainActivity, YouTubeLiveService::class.java).setAction(YouTubeLiveService.ACTION_STOP))
                status.text = "YouTube Live stopped. Restarting BGMI OCR permission…"
                window.decorView.postDelayed({
                    autoCaptureRequestLaunched = false
                    val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    requestScreenCapture(manager)
                }, 1200L)
            }
        }
        guestCommentaryPanel = panel("Guest Commentary is not connected.")
        val createGuestInvite = Button(this).apply {
            text = "CREATE GUEST COMMENTARY INVITE"
            setOnClickListener { createGuestCommentaryInvite() }
        }
        val guestControls = Button(this).apply {
            text = "GUEST COMMENTARY · MANAGE GUESTS"
            setOnClickListener { showGuestCommentaryControls() }
        }
        val endGuestCommentaryButton = Button(this).apply {
            text = "END GUEST COMMENTARY"
            setOnClickListener { endGuestCommentary() }
        }
        val openBgmi = Button(this).apply {
            text = "OPEN BGMI + SHOW TEAM LEADERBOARD"
            setOnClickListener { launchBgmiFromApp() }
        }
        recognized = panel("Waiting for screen text…")
        candidate = panel("Automatic mode: add player names for every team. Confirm button is not used.")
        teamAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, teamNames.take(activeTeamCount).toMutableList())
        teamSpinner = Spinner(this).apply {
            adapter = teamAdapter
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                    refreshPlayerNames()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        val addTeam = Button(this).apply {
            text = "ADD TEAM"
            setOnClickListener { addTeam() }
        }
        val renameTeam = Button(this).apply {
            text = "RENAME SELECTED TEAM"
            setOnClickListener { if (activeTeamCount > 0) showRenameTeamDialog() }
        }
        val removeTeam = Button(this).apply {
            text = "REMOVE SELECTED TEAM"
            setOnClickListener { removeSelectedTeam() }
        }
        playerNamesPanel = panel("")
        val addPlayer = Button(this).apply {
            text = "ADD PLAYER"
            setOnClickListener { addPlayer() }
        }
        val editPlayers = Button(this).apply {
            text = "EDIT PLAYER NAMES"
            setOnClickListener { if (activeTeamCount > 0) showEditPlayersDialog() }
        }
        val removePlayer = Button(this).apply {
            text = "REMOVE PLAYER"
            setOnClickListener { removeSelectedPlayer() }
        }
        val playerStats = Button(this).apply {
            text = "VIEW PLAYER STATISTICS"
            setOnClickListener { showPlayerStatistics() }
        }
        val roomAccess = Button(this).apply {
            text = "ROOM PLAYER WHITELIST · ACCESS APPROVAL"
            setOnClickListener { showRoomAccessApproval() }
        }
        val undoPoint = Button(this).apply {
            text = "UNDO LAST POINT"
            setOnClickListener { undoLastPoint() }
        }
        matchStatus = label(if (isPracticeMode) "PRACTICE MATCH: $currentMatch · SEPARATE PRACTICE POINTS" else "TOURNAMENT MATCH: $currentMatch · TOTAL POINTS CARRY FORWARD", 15f, 0xFFF3C45B.toInt())
        modeButton = Button(this).apply {
            text = if (isPracticeMode) "SWITCH TO MAIN TOURNAMENT" else "SWITCH TO PRACTICE MATCH"
            setOnClickListener { switchDataMode() }
        }
        val nextMatch = Button(this).apply {
            text = "START NEXT MATCH · KEEP TOTAL POINTS"
            setOnClickListener { startNextMatch() }
        }
        val endMatch = Button(this).apply {
            text = "END MATCH · SAVE RESULT"
            setOnClickListener { confirmEndMatch() }
        }
        val matchHistory = Button(this).apply {
            text = "VIEW MATCH HISTORY · SEPARATE FROM LIVE LEADERBOARD"
            setOnClickListener { showMatchHistory() }
        }
        val shareLeaderboard = Button(this).apply {
            text = "SHARE LEADERBOARD"
            setOnClickListener { shareLeaderboard() }
        }
        val finalResult = Button(this).apply {
            text = "FINAL TOURNAMENT RESULT · SHARE TOP 3"
            setOnClickListener { shareFinalResult() }
        }
        cloudTokenInput = EditText(this).apply { hint = "Private Cloud Sync Key"; inputType = 129; setText(scorePreferences.getString("cloud_sync_key", "")) }
        cloudDayInput = EditText(this).apply { hint = "Tournament Day (1-3)"; inputType = 2; setText(scorePreferences.getInt("cloud_day", 1).toString()) }
        cloudMatchInput = EditText(this).apply { hint = "Match Number (1-10)"; inputType = 2; setText(scorePreferences.getInt("cloud_match", 1).toString()) }
        val saveCloud = Button(this).apply { text = "SAVE CLOUD SYNC SETTINGS"; setOnClickListener { if (isPracticeMode) { status.text = "Cloud publishing is disabled in Practice Match. Practice scores stay private on this phone."; return@setOnClickListener }; scorePreferences.edit().putString("cloud_sync_key", cloudTokenInput.text.toString().trim()).putInt("cloud_day", cloudDayInput.text.toString().toIntOrNull() ?: 1).putInt("cloud_match", cloudMatchInput.text.toString().toIntOrNull() ?: 1).apply(); status.text = "Cloud sync settings saved on this phone." } }

        val backupData = Button(this).apply {
            text = "BACKUP ALL PBO DATA · SAVE FILE"
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("SAVE PBO BACKUP")
                    .setMessage("This backup includes PBO teams, players, kills, points and match history. Your private cloud sync key is not exported.")
                    .setPositiveButton("CONTINUE") { _, _ ->
                        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "application/json"
                            putExtra(Intent.EXTRA_TITLE, "PBO-Backup-${System.currentTimeMillis()}.json")
                        }
                        startActivityForResult(intent, PBO_BACKUP_CREATE_REQUEST)
                    }
                    .setNegativeButton("CANCEL", null).show()
            }
        }
        val restoreData = Button(this).apply {
            text = "RESTORE PBO BACKUP · IMPORT FILE"
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("RESTORE PBO DATA")
                    .setMessage("Choose a PBO backup JSON file. Existing saved data will be replaced. Make a fresh backup first.")
                    .setPositiveButton("CHOOSE BACKUP") { _, _ ->
                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "application/json"
                        }
                        startActivityForResult(intent, PBO_BACKUP_RESTORE_REQUEST)
                    }
                    .setNegativeButton("CANCEL", null).show()
            }
        }

        val resetPoints = Button(this).apply {
            text = "RESET TOURNAMENT POINTS"
            setOnClickListener { confirmResetMatchPoints() }
        }
        scoreBoard = panel("")
        liveTeamPlayersPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 12, 12, 12)
            setBackgroundColor(0xFF142638.toInt())
        }
        totalPlayerKillsPanel = panel("")
        refreshScoreBoard()
        refreshPlayerNames()
        val note = label("AUTO MODE: A point is added when OCR reads at least two registered player names on one kill-feed line. The first name is treated as the killer. Test in a room match: OCR can misread names or order. Clearing app data or reinstalling may erase saved scores.", 13f)
        layout.addView(title)
        layout.addView(status)
        layout.addView(modeButton)
        layout.addView(start)
        layout.addView(stop)
        layout.addView(showOverlay)
        layout.addView(hideOverlay)
        layout.addView(stopFaceCamera)
        layout.addView(label("DIRECT YOUTUBE LIVE · RTMPS", 14f, 0xFFF3C45B.toInt()))
        layout.addView(label("NOTE: Live streaming uses a fresh Android screen-capture session. Automatic OCR scanning pauses during the stream and is requested again after End Live.", 12f))
        layout.addView(youtubeServerInput)
        layout.addView(youtubeKeyInput)
        layout.addView(startYouTubeLive)
        layout.addView(stopYouTubeLive)
        layout.addView(label("GUEST COMMENTARY", 14f, 0xFFF3C45B.toInt()))
        layout.addView(createGuestInvite)
        layout.addView(guestControls)
        layout.addView(endGuestCommentaryButton)
        layout.addView(guestCommentaryPanel)
        layout.addView(openBgmi)
        layout.addView(label("LATEST SCREEN TEXT · ON-DEVICE OCR", 14f, 0xFFF3C45B.toInt()))
        layout.addView(recognized)
        layout.addView(label("AUTOMATIC KILL DETECTION LOG", 14f, 0xFFF3C45B.toInt()))
        layout.addView(candidate)
        layout.addView(addTeam)
        layout.addView(teamSpinner)
        layout.addView(renameTeam)
        layout.addView(removeTeam)
        layout.addView(label("PLAYERS IN SELECTED TEAM", 14f, 0xFFF3C45B.toInt()))
        layout.addView(playerNamesPanel)
        layout.addView(addPlayer)
        layout.addView(editPlayers)
        layout.addView(removePlayer)
        layout.addView(playerStats)
        layout.addView(roomAccess)
        layout.addView(undoPoint)
        layout.addView(matchStatus)
        layout.addView(nextMatch)
        layout.addView(endMatch)
        layout.addView(matchHistory)
        layout.addView(shareLeaderboard)
        layout.addView(finalResult)
        layout.addView(resetPoints)
        layout.addView(label("CLOUD LIVE SYNC · PRIVATE KEY", 14f, 0xFFF3C45B.toInt()))
        layout.addView(cloudTokenInput)
        layout.addView(cloudDayInput)
        layout.addView(cloudMatchInput)
        layout.addView(saveCloud)
        layout.addView(label("DATA SAFETY · BACKUP BEFORE APP REINSTALL", 14f, 0xFFF3C45B.toInt()))
        layout.addView(backupData)
        layout.addView(restoreData)
        layout.addView(label(if (isPracticeMode) "PRACTICE LIVE POINTS · KILLS + PLACEMENT" else "LIVE POINTS · 1 KILL = 1 POINT", 14f, 0xFFF3C45B.toInt()))
        layout.addView(scoreBoard)
        val bottomStatsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            val leftColumn = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(label("TEAM PLAYERS · MATCH KILLS", 12f, 0xFFF3C45B.toInt()))
                addView(liveTeamPlayersPanel)
            }
            val centerColumn = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(label("PLAYER TOTAL KILLS", 12f, 0xFFF3C45B.toInt()))
                addView(totalPlayerKillsPanel)
            }
            addView(leftColumn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(centerColumn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        layout.addView(bottomStatsRow)
        layout.addView(note)
        setContentView(ScrollView(this).apply { addView(layout) })
        receiveCloudSyncIntent(intent)
        receiveLiveControlIntent(intent)

        // Start the permission flow automatically when the app opens. Android still
        // requires the user to approve screen sharing for each capture session.
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) {
            status.text = "Allow display over other apps once; screen capture will start automatically when you return."
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + packageName)))
        } else {
            requestScreenCapture(manager)
        }
    }


    private fun showRoomAccessApproval() {
        val registered = playerNames.indices.filter { playerNames[it].isNotBlank() }
        if (registered.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("ROOM PLAYER APPROVAL")
                .setMessage("Add registered player names first. Then return here to manage room access.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val states = listOf("NOT INVITED", "INVITE SENT", "APPROVED", "IN ROOM", "REJECTED", "REMOVED")
        val rows = registered.map { index ->
            val teamIndex = index / 4
            val playerId = playerIds[index].ifBlank { "slot_$index" }
            val state = scorePreferences.getString("room_access_$playerId", "NOT INVITED") ?: "NOT INVITED"
            "Team: ${teamNames[teamIndex]}\n${playerNames[index]}  ·  ${state}"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("ROOM PLAYER WHITELIST · HOST ONLY")
            .setMessage("Tap a registered player to change their approval state. This list is stored on this phone and is separate from kills and points.\n\nBGMI room-password access is not blocked by PBO; use BGMI host controls to remove an unauthorized player where available.")
            .setItems(rows) { _, which ->
                val index = registered[which]
                val playerId = playerIds[index].ifBlank { "slot_$index" }
                val current = scorePreferences.getString("room_access_$playerId", "NOT INVITED") ?: "NOT INVITED"
                val next = states[(states.indexOf(current).coerceAtLeast(0) + 1) % states.size]
                scorePreferences.edit().putString("room_access_$playerId", next).apply()
                showRoomAccessApproval()
            }
            .setPositiveButton("CLOSE", null)
            .show()
    }

    private fun loadActiveDataState() {
        activeTeamCount = scorePreferences.getInt("active_team_count", 0).coerceIn(0, 16)
        currentMatch = scorePreferences.getInt("current_match", 1).coerceAtLeast(1)
        matchEnded = scorePreferences.getBoolean("match_ended", false)
        eliminationOrder.clear()
        val savedEliminations = scorePreferences.getString("elimination_order_$currentMatch", "").orEmpty()
        eliminationOrder.addAll(savedEliminations.split(",").mapNotNull { it.toIntOrNull() }.filter { it in 0..15 }.distinct())
        for (index in teamPoints.indices) {
            teamPoints[index] = scorePreferences.getInt("team_$index", 0)
            matchStartPoints[index] = scorePreferences.getInt("match_start_points_$index", 0)
            teamNames[index] = scorePreferences.getString("team_name_$index", "Team %02d".format(index + 1)) ?: "Team %02d".format(index + 1)
            var savedPlayerCount = scorePreferences.getInt("player_count_$index", -1)
            for (slot in 0 until 4) {
                val playerIndex = index * 4 + slot
                playerNames[playerIndex] = scorePreferences.getString("player_name_$playerIndex", "") ?: ""
                val savedId = scorePreferences.getString("player_id_$playerIndex", "").orEmpty()
                playerIds[playerIndex] = if (playerNames[playerIndex].isNotBlank()) savedId.ifBlank { "PBO-" + UUID.randomUUID().toString() } else savedId
                val id = playerIds[playerIndex]
                playerKills[playerIndex] = if (id.isNotBlank()) scorePreferences.getInt("player_total_kills_$id", scorePreferences.getInt("player_kills_$playerIndex", 0)) else scorePreferences.getInt("player_kills_$playerIndex", 0)
                playerMatchKills[playerIndex] = scorePreferences.getInt("player_match_kills_$playerIndex", 0)
                if (id.isNotBlank()) scorePreferences.edit().putString("player_id_$playerIndex", id).putInt("player_total_kills_$id", playerKills[playerIndex]).apply()
            }
            if (savedPlayerCount < 0) savedPlayerCount = (0 until 4).count { slot -> playerNames[index * 4 + slot].isNotBlank() }
            playerCounts[index] = savedPlayerCount.coerceIn(0, 4)
        }
        activeFeedEvents.clear()
        pendingFeedSightings.clear()
        missingFeedSightings.clear()
        candidateFingerprint = ""
        candidateReady = false
        resultScreenSightings = 0
        lobbyScreenSightings = 0
    }

    private fun switchDataMode() {
        isPracticeMode = !isPracticeMode
        mainScorePreferences.edit().putBoolean("active_data_mode_practice", isPracticeMode).apply()
        scorePreferences = if (isPracticeMode) getSharedPreferences("pbcc_practice_scores", MODE_PRIVATE) else mainScorePreferences
        loadActiveDataState()
        if (::teamAdapter.isInitialized) {
            teamAdapter.clear()
            teamAdapter.addAll(teamNames.take(activeTeamCount))
            teamAdapter.notifyDataSetChanged()
            if (activeTeamCount > 0) teamSpinner.setSelection(0)
        }
        if (::matchStatus.isInitialized) matchStatus.text = if (isPracticeMode) "PRACTICE MATCH: $currentMatch · SEPARATE PRACTICE POINTS" else "TOURNAMENT MATCH: $currentMatch · TOTAL POINTS CARRY FORWARD"
        if (::modeButton.isInitialized) modeButton.text = if (isPracticeMode) "SWITCH TO MAIN TOURNAMENT" else "SWITCH TO PRACTICE MATCH"
        if (::cloudTokenInput.isInitialized) cloudTokenInput.setText(scorePreferences.getString("cloud_sync_key", ""))
        if (::cloudDayInput.isInitialized) cloudDayInput.setText(scorePreferences.getInt("cloud_day", 1).toString())
        if (::cloudMatchInput.isInitialized) cloudMatchInput.setText(scorePreferences.getInt("cloud_match", 1).toString())
        if (::candidate.isInitialized) candidate.text = if (isPracticeMode) "PRACTICE MODE · Scores stay separate from the main tournament." else "MAIN TOURNAMENT MODE · Official tournament data."
        refreshPlayerNames()
        refreshScoreBoard()
        status.text = if (isPracticeMode) "Practice Match is active. Teams, players, kills and points are separate from the main tournament." else "Main Tournament is active. Official tournament data is unchanged."
    }

    private fun requestGuestHostAction(action: String, identity: String = "", trackSid: String = "", muted: Boolean? = null): JSONObject {
        val body = JSONObject().put("action", action).put("room_name", guestCommentaryRoomName)
        if (identity.isNotBlank()) body.put("identity", identity)
        if (trackSid.isNotBlank()) body.put("track_sid", trackSid)
        if (muted != null) body.put("muted", muted)
        val connection = (URL("https://bvsyqlbyttkadfvbfgbf.supabase.co/functions/v1/pbo-guest-token").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12000
            readTimeout = 15000
            doOutput = true
            setRequestProperty("Authorization", "Bearer " + guestHostAuthorizationKey)
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("apikey", "sb_publishable_QVM0ZrTt7vlq7bNSmQgIrw_m9GqAm2M")
        }
        connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        connection.disconnect()
        val json = JSONObject(response.ifBlank { "{}" })
        if (code !in 200..299) throw IllegalStateException(json.optString("error", "Guest control request failed (" + code + ")"))
        return json
    }

    private fun setGuestMutedFromWindow(muted: Boolean) {
        PboGuestAudioBridge.setMuted(muted)
        setGuestPublishedTrackMutedFromWindow("MICROPHONE", muted, "Guest microphone")
    }

    private fun setGuestCameraMutedFromWindow(cameraOff: Boolean) {
        setGuestPublishedTrackMutedFromWindow("CAMERA", cameraOff, "Guest camera")
    }

    private fun setGuestPublishedTrackMutedFromWindow(source: String, muted: Boolean, label: String) {
        thread(name = "pbo-guest-window-track-control") {
            try {
                val result = requestGuestHostAction("list")
                val guests = result.optJSONArray("participants") ?: JSONArray()
                val guest = if (guests.length() > 0) guests.getJSONObject(0) else null
                if (guest == null) throw IllegalStateException("No guest is connected.")
                val identity = guest.optString("identity")
                val tracks = guest.optJSONArray("tracks") ?: JSONArray()
                var trackSid = ""
                for (index in 0 until tracks.length()) {
                    val track = tracks.optJSONObject(index) ?: continue
                    val trackSource = track.optString("source").uppercase()
                    val trackType = track.optString("type").uppercase()
                    val matches = if (source == "CAMERA") {
                        trackSource.contains("CAMERA") || trackType.contains("VIDEO")
                    } else {
                        trackSource.contains("MICROPHONE") || trackType.contains("AUDIO")
                    }
                    if (matches) {
                        trackSid = track.optString("sid")
                        break
                    }
                }
                if (trackSid.isBlank()) throw IllegalStateException("Guest $label track was not found.")
                requestGuestHostAction("mute", identity, trackSid, muted)
                runOnUiThread {
                    guestCommentaryPanel.text = when {
                        source == "CAMERA" && muted -> "$label turned off."
                        source == "CAMERA" -> "$label turned on."
                        muted -> "$label muted."
                        else -> "$label unmuted."
                    }
                }
            } catch (error: Exception) {
                if (source == "MICROPHONE") PboGuestAudioBridge.setMuted(false)
                runOnUiThread {
                    guestCommentaryPanel.text = "$label control failed: " + (error.message ?: "network error")
                }
            }
        }
    }

    private fun disconnectGuestFromWindow() {
        AlertDialog.Builder(this)
            .setTitle("Disconnect guest?")
            .setMessage("The guest will be removed. Your PBO Live Studio stream will continue.")
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("DISCONNECT") { _, _ ->
                thread(name = "pbo-guest-window-disconnect") {
                    try {
                        val result = requestGuestHostAction("list")
                        val guests = result.optJSONArray("participants") ?: JSONArray()
                        if (guests.length() > 0) {
                            requestGuestHostAction("remove", guests.getJSONObject(0).optString("identity"))
                        }
                        PboGuestVideoOverlay.detach(this)
                        PboGuestAudioBridge.setMuted(false)
                        runOnUiThread { guestCommentaryPanel.text = "Guest disconnected. Your live stream continues." }
                    } catch (error: Exception) {
                        runOnUiThread { guestCommentaryPanel.text = "Disconnect failed: " + (error.message ?: "network error") }
                    }
                }
            }
            .show()
    }

    private fun showGuestCommentaryControls() {
        if (guestCommentaryRoom == null || guestHostAuthorizationKey.isBlank() || guestCommentaryRoomName.isBlank()) {
            guestCommentaryPanel.text = "Create and connect a Guest Commentary invite first."
            return
        }
        guestCommentaryPanel.text = "Loading connected guests…"
        thread(name = "pbo-guest-list") {
            try {
                val result = requestGuestHostAction("list")
                val guests = result.optJSONArray("participants") ?: JSONArray()
                runOnUiThread {
                    if (guests.length() == 0) {
                        guestCommentaryPanel.text = "No guests are connected yet. Share the invite code with a guest."
                        return@runOnUiThread
                    }
                    val labels = Array(guests.length()) { index ->
                        val guest = guests.getJSONObject(index)
                        val name = guest.optString("name").ifBlank { guest.optString("identity") }
                        name + " · " + guest.optString("identity")
                    }
                    AlertDialog.Builder(this)
                        .setTitle("CONNECTED GUESTS")
                        .setItems(labels) { _, which -> showGuestParticipantActions(guests.getJSONObject(which)) }
                        .setNegativeButton("CLOSE", null)
                        .show()
                    guestCommentaryPanel.text = "Connected guests: " + guests.length() + ". Tap MANAGE GUESTS to control them."
                }
            } catch (error: Exception) {
                runOnUiThread { guestCommentaryPanel.text = "Could not load guests: " + (error.message ?: "network error") }
            }
        }
    }

    private fun showGuestParticipantActions(guest: JSONObject) {
        val identity = guest.optString("identity")
        val name = guest.optString("name").ifBlank { identity }
        val tracks = guest.optJSONArray("tracks") ?: JSONArray()
        var microphoneSid = ""
        var microphoneMuted = false
        for (index in 0 until tracks.length()) {
            val track = tracks.optJSONObject(index) ?: continue
            val source = track.optString("source").uppercase()
            val type = track.optString("type").uppercase()
            if (source.contains("MICROPHONE") || type.contains("AUDIO")) {
                microphoneSid = track.optString("sid")
                microphoneMuted = track.optBoolean("muted", false)
                break
            }
        }
        val actions = mutableListOf<String>()
        if (microphoneSid.isNotBlank()) actions.add(if (microphoneMuted) "Unmute microphone" else "Mute microphone")
        actions.add("Remove guest from room")
        AlertDialog.Builder(this)
            .setTitle(name)
            .setItems(actions.toTypedArray()) { _, which ->
                val selected = actions[which]
                if (selected == "Remove guest from room") {
                    AlertDialog.Builder(this)
                        .setTitle("Remove " + name + "?")
                        .setMessage("This guest will be disconnected from the commentary room.")
                        .setNegativeButton("CANCEL", null)
                        .setPositiveButton("REMOVE") { _, _ -> runGuestHostControl("remove", identity) }
                        .show()
                } else {
                    runGuestHostControl("mute", identity, microphoneSid, selected == "Mute microphone")
                }
            }
            .setNegativeButton("BACK") { _, _ -> showGuestCommentaryControls() }
            .show()
    }

    private fun runGuestHostControl(action: String, identity: String, trackSid: String = "", muted: Boolean? = null) {
        guestCommentaryPanel.text = "Updating guest…"
        thread(name = "pbo-guest-control") {
            try {
                requestGuestHostAction(action, identity, trackSid, muted)
                runOnUiThread {
                    guestCommentaryPanel.text = if (action == "remove") "Guest removed from commentary room." else if (muted == true) "Guest microphone muted." else "Guest microphone unmuted."
                    showGuestCommentaryControls()
                }
            } catch (error: Exception) {
                runOnUiThread { guestCommentaryPanel.text = "Guest control failed: " + (error.message ?: "network error") }
            }
        }
    }

    private fun endGuestCommentary() {
        val room = guestCommentaryRoom
        if (room == null) {
            guestCommentaryPanel.text = "No active Guest Commentary room."
            return
        }
        guestCommentaryPanel.text = "Closing Guest Commentary room…"
        CoroutineScope(Dispatchers.Main).launch {
            var closeError: String? = null
            try {
                withContext(Dispatchers.IO) { requestGuestHostAction("close") }
            } catch (error: Exception) {
                closeError = error.message ?: "network error"
            }
            guestCommentaryEventsJob?.cancel()
            guestCommentaryEventsJob = null
            guestCommentaryJob?.cancel()
            guestCommentaryJob = null
            guestAudioSinks.values.forEach { (track, sink) -> track.removeSink(sink) }
            guestAudioSinks.clear()
            PboGuestAudioBridge.setMuted(false)
            PboGuestVideoOverlay.detach(this@MainActivity)
            guestCommentaryRoom = null
            guestHostAuthorizationKey = ""
            guestCommentaryRoomName = ""
            guestCommentaryInviteUrl = ""
            try { room.disconnect() } catch (_: Exception) {}
            guestCommentaryPanel.text = if (closeError == null) {
                "Guest Commentary ended. You can create a new invite."
            } else {
                "Disconnected on this phone, but the room could not be closed: $closeError. The invite will expire automatically."
            }
        }
    }

    private fun requestPlayerGuestInvite(playerName: String, playerIndex: Int) {
        val playerId = playerIds[playerIndex].ifBlank { ensurePlayerId(playerIndex) }
        val phone = scorePreferences.getString("player_phone_$playerId", "").orEmpty().trim()
        if (!phone.matches(Regex("(?:\\+91)?[6-9][0-9]{9}"))) {
            guestCommentaryPanel.text = "Add a valid mobile number for $playerName in EDIT PLAYER NAMES."
            status.text = guestCommentaryPanel.text
            return
        }
        if (checkSelfPermission(android.Manifest.permission.SEND_SMS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingGuestSmsPlayerName = playerName
            pendingGuestSmsPlayerIndex = playerIndex
            requestPermissions(arrayOf(android.Manifest.permission.SEND_SMS), guestSmsPermissionCode)
            return
        }
        createGuestCommentaryInvite(playerName, playerIndex)
    }

    private fun sendPlayerGuestSms(playerName: String, playerIndex: Int, inviteUrl: String) {
        val playerId = playerIds[playerIndex].ifBlank { ensurePlayerId(playerIndex) }
        val phone = scorePreferences.getString("player_phone_$playerId", "").orEmpty().trim()
        val digits = phone.removePrefix("+91")
        if (!digits.matches(Regex("[6-9][0-9]{9}"))) {
            guestCommentaryPanel.text = "Invite not sent: invalid mobile number for $playerName."
            return
        }
        try {
            val defaultSmsSubscriptionId = SubscriptionManager.getDefaultSmsSubscriptionId()
            if (defaultSmsSubscriptionId == SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                throw IllegalStateException("No default SMS SIM is selected. Set your Jio SIM as the default SMS SIM in Android SIM settings.")
            }
            val sms = SmsManager.getSmsManagerForSubscriptionId(defaultSmsSubscriptionId)
            val body = "Punjab BGMI Champions invites $playerName to join live commentary. Open and tap ACCEPT INVITATION: $inviteUrl"
            val parts = sms.divideMessage(body)
            if (parts.size > 1) sms.sendMultipartTextMessage(digits, null, parts, null, null)
            else sms.sendTextMessage(digits, null, body, null, null)
            guestCommentaryPanel.text = "Invite SMS submitted from this phone's default SIM to $playerName. Delivery is not confirmed by Android."
            status.text = "Guest invite SMS submitted for $playerName."
        } catch (error: Exception) {
            guestCommentaryPanel.text = "SMS failed for $playerName: ${error.message ?: "check SIM, signal and SMS balance"}."
            status.text = guestCommentaryPanel.text
        }
    }

    private fun createGuestCommentaryInvite(playerName: String? = null, playerIndex: Int? = null) {
        val hostKey = mainScorePreferences.getString("cloud_sync_key", "").orEmpty().trim()
        if (hostKey.isBlank()) {
            guestCommentaryPanel.text = "Set up PBO Cloud Sync first. The private Cloud Sync key authorizes the host."
            return
        }
        if (guestCommentaryRoom != null) {
            val existingInvite = guestCommentaryInviteUrl
            if (existingInvite.isBlank()) {
                guestCommentaryPanel.text = "The current guest room has no shareable invite link. End it and create a new invite."
                return
            }
            if (playerIndex != null && !playerName.isNullOrBlank()) {
                sendPlayerGuestSms(playerName, playerIndex, existingInvite)
            } else {
                val shareText = "You are invited to join Punjab BGMI Champions live commentary.\nOpen this link and tap ACCEPT INVITATION: $existingInvite\nNo app installation is needed."
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "PBO Guest Commentary Invite")
                    putExtra(Intent.EXTRA_TEXT, shareText)
                }
                startActivity(Intent.createChooser(shareIntent, "Share Guest Commentary invite"))
            }
            return
        }
        guestCommentaryPanel.text = "Creating a private invitation…"
        thread(name = "pbo-guest-room-create") {
            var responseCode = 0
            var responseText = ""
            try {
                val connection = (URL("https://bvsyqlbyttkadfvbfgbf.supabase.co/functions/v1/pbo-guest-token").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15000
                    readTimeout = 20000
                    doOutput = true
                    setRequestProperty("Authorization", "Bearer $hostKey")
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("apikey", "sb_publishable_QVM0ZrTt7vlq7bNSmQgIrw_m9GqAm2M")
                }
                connection.outputStream.use { it.write("{\"action\":\"create\"}".toByteArray(Charsets.UTF_8)) }
                responseCode = connection.responseCode
                val source = if (responseCode in 200..299) connection.inputStream else connection.errorStream
                responseText = source?.bufferedReader()?.use { it.readText() }.orEmpty()
                connection.disconnect()
            } catch (error: Exception) {
                responseText = error.message ?: "Network error"
            }
            runOnUiThread {
                try {
                    val data = JSONObject(responseText)
                    val invite = data.optString("guest_code")
                    val serverUrl = data.optString("server_url")
                    val token = data.optString("host_token")
                    val roomName = data.optString("room_name")
                    if (responseCode !in 200..299 || invite.isBlank() || serverUrl.isBlank() || token.isBlank() || roomName.isBlank()) {
                        guestCommentaryPanel.text = "Could not create invite: " + data.optString("error", responseText.take(180))
                        return@runOnUiThread
                    }
                    guestHostAuthorizationKey = hostKey
                    guestCommentaryRoomName = roomName
                    val room = LiveKit.create(applicationContext)
                    guestCommentaryJob?.cancel()
                    guestCommentaryEventsJob?.cancel()
                    guestCommentaryEventsJob = CoroutineScope(Dispatchers.Main).launch {
                        room.events.collect { event ->
                            when (event) {
                                is RoomEvent.TrackSubscribed -> {
                                    val remoteVideo = event.track as? RemoteVideoTrack
                                    if (remoteVideo != null) {
                                        try {
                                            PboGuestVideoOverlay.attach(this@MainActivity, room, remoteVideo, ::setGuestMutedFromWindow, ::setGuestCameraMutedFromWindow, ::disconnectGuestFromWindow)
                                            guestCommentaryPanel.post { guestCommentaryPanel.text = "Guest video connected. INVITE CODE: $invite" }
                                        } catch (error: Exception) {
                                            guestCommentaryPanel.post { guestCommentaryPanel.text = "Guest video received, but overlay could not start: ${error.message ?: "overlay error"}" }
                                        }
                                    }
                                    val remoteAudio = event.track as? RemoteAudioTrack
                                    if (remoteAudio != null) {
                                        val sink = object : AudioTrackSink {
                                            override fun onData(audioData: ByteBuffer, bitsPerSample: Int, sampleRate: Int, numberOfChannels: Int, numberOfFrames: Int, absoluteCaptureTimestampMs: Long) {
                                                PboGuestAudioBridge.submitPcm16(audioData, bitsPerSample, sampleRate, numberOfChannels, numberOfFrames)
                                            }
                                        }
                                        remoteAudio.setVolume(0.0)
                                        remoteAudio.addSink(sink)
                                        val key = remoteAudio.sid ?: remoteAudio.hashCode().toString()
                                        guestAudioSinks.put(key, remoteAudio to sink)?.let { (oldTrack, oldSink) -> oldTrack.removeSink(oldSink) }
                                        guestCommentaryPanel.post { guestCommentaryPanel.text = "Guest audio connected. INVITE CODE: $invite" }
                                    }
                                }
                                is RoomEvent.TrackUnsubscribed -> {
                                    val remoteVideo = event.track as? RemoteVideoTrack
                                    if (remoteVideo != null) PboGuestVideoOverlay.detach(this@MainActivity, remoteVideo)
                                    val remoteAudio = event.track as? RemoteAudioTrack
                                    if (remoteAudio != null) {
                                        val key = remoteAudio.sid ?: remoteAudio.hashCode().toString()
                                        guestAudioSinks.remove(key)?.let { (track, sink) -> track.removeSink(sink) }
                                    }
                                }
                                is RoomEvent.Disconnected -> {
                                    guestAudioSinks.values.forEach { (track, sink) -> track.removeSink(sink) }
                                    guestAudioSinks.clear()
                                    PboGuestVideoOverlay.detach(this@MainActivity)
                                    if (guestCommentaryRoom === room) {
                                        guestCommentaryRoom = null
                                        guestCommentaryJob = null
                                        guestHostAuthorizationKey = ""
                                        guestCommentaryRoomName = ""
                                        guestCommentaryInviteUrl = ""
                                        guestCommentaryPanel.post {
                                            guestCommentaryPanel.text = "Guest Commentary disconnected. Create a new invite to reconnect."
                                        }
                                    }
                                }
                                else -> Unit
                            }
                        }
                    }
                    guestCommentaryJob = CoroutineScope(Dispatchers.Main).launch {
                        try {
                            room.connect(serverUrl, token)
                            guestCommentaryRoom = room
                            val guestPage = "https://pubggold970-cyber.github.io/punjab-bgmi-champions/guest-commentary.html"
                            val inviteUrl = Uri.parse(guestPage).buildUpon().appendQueryParameter("code", invite).build().toString()
                            guestCommentaryInviteUrl = inviteUrl
                            guestCommentaryPanel.text = "GUEST INVITATION READY\n$inviteUrl\nRoom valid for up to 4 hours."
                            if (playerIndex != null && !playerName.isNullOrBlank()) {
                                sendPlayerGuestSms(playerName, playerIndex, inviteUrl)
                            } else {
                                val shareText = "You are invited to join Punjab BGMI Champions live commentary.\nOpen this link and tap ACCEPT INVITATION: $inviteUrl\nNo app installation is needed."
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, "PBO Guest Commentary Invite")
                                    putExtra(Intent.EXTRA_TEXT, shareText)
                                }
                                startActivity(Intent.createChooser(shareIntent, "Share Guest Commentary invite"))
                            }
                        } catch (error: Exception) {
                            guestCommentaryEventsJob?.cancel()
                            guestAudioSinks.values.forEach { (track, sink) -> track.removeSink(sink) }
                            guestAudioSinks.clear()
                            PboGuestVideoOverlay.detach(this@MainActivity)
                            guestHostAuthorizationKey = ""
                            guestCommentaryRoomName = ""
                            guestCommentaryPanel.text = "Invite created, but host connection failed: ${error.message ?: "connection error"}. Do not share this code yet."
                            try { room.disconnect() } catch (_: Exception) {}
                        }
                    }
                } catch (error: Exception) {
                    guestCommentaryPanel.text = "Guest invite response could not be read: ${error.message ?: "invalid response"}"
                }
            }
        }
    }

    private fun startYouTubeLive() {
        val server = youtubeServerInput.text.toString().trim().trimEnd('/')
        val key = youtubeKeyInput.text.toString().trim()
        if (!server.startsWith("rtmp://") && !server.startsWith("rtmps://")) {
            status.text = "Enter a valid YouTube RTMP server URL."
            return
        }
        if (key.isBlank()) {
            status.text = "Paste your YouTube stream key. Keep it private."
            return
        }
        pendingLiveUrl = "$server/$key"
        scorePreferences.edit()
            .putString("youtube_rtmp_server", server)
            .putString("youtube_stream_key", key)
            .apply()
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), microphonePermissionCode)
            return
        }
        launchYouTubeScreenCapture()
    }

    private fun launchYouTubeScreenCapture() {
        // Android 14+ permits only one MediaProjection session per consent token.
        // Stop OCR capture before requesting the dedicated live projection.
        stopService(Intent(this, CaptureService::class.java))
        autoCaptureRequestLaunched = true
        status.text = "Approve Android screen sharing to start the YouTube stream."
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), youtubeLiveRequestCode)
    }

    @Deprecated("Legacy permission callback")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == guestSmsPermissionCode) {
            if (grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED && pendingGuestSmsPlayerIndex in 0 until 64) {
                val name = pendingGuestSmsPlayerName
                val index = pendingGuestSmsPlayerIndex
                pendingGuestSmsPlayerName = ""
                pendingGuestSmsPlayerIndex = -1
                createGuestCommentaryInvite(name, index)
            } else {
                pendingGuestSmsPlayerName = ""
                pendingGuestSmsPlayerIndex = -1
                status.text = "SMS permission denied. PBO could not send the guest invite."
                if (::guestCommentaryPanel.isInitialized) guestCommentaryPanel.text = status.text
            }
        } else if (requestCode == faceCameraPermissionCode) {
            if (grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                startFloatingOverlay()
            } else {
                status.text = "Camera permission denied. Allow camera access to show your movable PBO face camera window."
            }
        } else if (requestCode == microphonePermissionCode) {
            if (grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                launchYouTubeScreenCapture()
            } else {
                status.text = "Microphone permission is required for commentary audio."
            }
        }
    }

    private fun receiveCloudSyncIntent(source: Intent?) {
        val data = source?.data ?: return
        if (data.scheme != "pbccscanner" || data.host != "sync") return
        val token = data.getQueryParameter("token")?.trim().orEmpty()
        if (token.isBlank()) return
        val day = data.getQueryParameter("day")?.toIntOrNull()?.coerceIn(1, 3) ?: 1
        val match = data.getQueryParameter("match")?.toIntOrNull()?.coerceIn(1, 10) ?: 1
        scorePreferences.edit().putString("cloud_sync_key", token).putInt("cloud_day", day).putInt("cloud_match", match).apply()
        if (::cloudTokenInput.isInitialized) cloudTokenInput.setText(token)
        if (::cloudDayInput.isInitialized) cloudDayInput.setText(day.toString())
        if (::cloudMatchInput.isInitialized) cloudMatchInput.setText(match.toString())
        if (::status.isInitialized) status.text = "Cloud Sync connected automatically. No manual key entry needed."
    }

    private fun receiveLiveControlIntent(source: Intent?) {
        val data = source?.data ?: return
        if (data.scheme != "pbccscanner" || data.host != "live") return
        when (data.path?.trim('/')) {
            "start" -> {
                status.text = "PBO Live Studio: preparing YouTube Live. Approve Android screen sharing when asked."
                startYouTubeLive()
            }
            "stop" -> {
                stopService(Intent(this, YouTubeLiveService::class.java).setAction(YouTubeLiveService.ACTION_STOP))
                status.text = "PBO Live Studio: YouTube Live stopped."
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveCloudSyncIntent(intent)
        receiveLiveControlIntent(intent)
    }

    private fun requestScreenCapture(manager: MediaProjectionManager) {
        if (autoCaptureRequestLaunched) return
        autoCaptureRequestLaunched = true
        startActivityForResult(manager.createScreenCaptureIntent(), requestCode)
    }

    override fun onResume() {
        super.onResume()
        if (overlayStartPending && Build.VERSION.SDK_INT >= 23 && Settings.canDrawOverlays(this)) {
            startFloatingOverlay()
        }
        if (launchBgmiPending && overlayRunning) {
            openBgmiAfterOverlayStart()
        }
        if (!autoCaptureRequestLaunched && Build.VERSION.SDK_INT >= 23 && Settings.canDrawOverlays(this)) {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            requestScreenCapture(manager)
        }
    }

    private fun launchBgmiFromApp() {
        launchBgmiPending = true
        overlayStartPending = true
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) {
            status.text = "Allow display over other apps once; BGMI will open automatically after you return."
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + packageName)))
            return
        }
        startFloatingOverlay()
        if (overlayRunning) openBgmiAfterOverlayStart()
    }

    private fun openBgmiAfterOverlayStart() {
        if (!launchBgmiPending) return
        val launchIntent = packageManager.getLaunchIntentForPackage("com.pubg.imobile")
        if (launchIntent == null) {
            launchBgmiPending = false
            status.text = "BGMI app not found. Install/update BGMI, then try again."
            return
        }
        launchBgmiPending = false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(launchIntent)
            status.text = "BGMI opened with the floating team leaderboard."
        } catch (error: Exception) {
            status.text = "Could not open BGMI: ${error.message ?: "unknown error"}"
        }
    }

    private fun startFloatingOverlay() {
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            status.text = "Allow camera access to show your movable PBO face camera window."
            requestPermissions(arrayOf(android.Manifest.permission.CAMERA), faceCameraPermissionCode)
            return
        }
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) {
            overlayStartPending = true
            status.text = "Status: Allow display over other apps first."
            return
        }
        if (overlayRunning) return
        try {
            startService(Intent(this, LiveOverlayService::class.java))
            val faceCameraIntent = Intent(this, FaceCameraOverlayService::class.java)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(faceCameraIntent) else startService(faceCameraIntent)
            overlayRunning = true
            overlayStartPending = false
            status.text = "Status: Floating leaderboard and face camera started. Open BGMI Spectator Mode."
        } catch (error: Exception) {
            overlayRunning = false
            status.text = "Status: Could not start floating leaderboard: ${error.message ?: "unknown error"}"
        }
    }

    private fun addTeam() {
        if (activeTeamCount >= 16) {
            status.text = "Status: Maximum 16 teams allowed."
            return
        }
        val newIndex = activeTeamCount
        activeTeamCount++
        scorePreferences.edit().putInt("active_team_count", activeTeamCount).apply()
        teamAdapter.clear()
        teamAdapter.addAll(teamNames.take(activeTeamCount))
        teamAdapter.notifyDataSetChanged()
        teamSpinner.setSelection(newIndex)
        refreshPlayerNames()
        refreshScoreBoard()
        status.text = "${teamNames[newIndex]} added."
    }

    private fun undoLastPoint() {
        val lastTeam = scorePreferences.getInt("last_confirmed_team", -1)
        val lastPlayer = scorePreferences.getInt("last_confirmed_player", -1)
        if (lastTeam !in 0 until activeTeamCount) {
            status.text = "Status: No recent point available to undo."
            return
        }
        if (teamPoints[lastTeam] <= 0) {
            scorePreferences.edit().remove("last_confirmed_team").apply()
            status.text = "Status: That team's points are already zero."
            return
        }
        teamPoints[lastTeam] -= 1
        val editor = scorePreferences.edit()
            .putInt("team_$lastTeam", teamPoints[lastTeam])
            .remove("last_confirmed_team")
            .remove("last_confirmed_player")
        if (lastPlayer in 0 until playerKills.size && playerKills[lastPlayer] > 0) {
            playerKills[lastPlayer] -= 1
            editor.putInt("player_kills_$lastPlayer", playerKills[lastPlayer])
                playerMatchKills[lastPlayer] = (playerMatchKills[lastPlayer] - 1).coerceAtLeast(0)
                editor.putInt("player_match_kills_$lastPlayer", playerMatchKills[lastPlayer])
        }
        editor
            .apply()
        refreshScoreBoard()
        status.text = "Status: Last point removed from " + teamNames[lastTeam] + "."
    }

    private fun teamTotalKills(teamIndex: Int): Int =
        (teamIndex * 4 until teamIndex * 4 + playerCounts[teamIndex]).sumOf { playerKills[it] }

    private fun teamMatchKills(teamIndex: Int): Int =
        (teamIndex * 4 until teamIndex * 4 + playerCounts[teamIndex]).sumOf { playerMatchKills[it] }

    private fun shareLeaderboard() {
        if (activeTeamCount == 0) {
            status.text = "Status: Add teams before sharing the leaderboard."
            return
        }
        val lines = (0 until activeTeamCount)
            .sortedWith(compareByDescending<Int> { teamPoints[it] }.thenByDescending { teamTotalKills(it) }.thenBy { it })
            .mapIndexed { rank, index ->
                val roster = (0 until playerCounts[index])
                    .mapNotNull { slot -> playerNames[index * 4 + slot].takeIf { it.isNotBlank() } }
                val playerText = if (roster.isEmpty()) "" else " | " + roster.joinToString(", ")
                "${rank + 1}. ${teamNames[index]} — ${teamPoints[index]} points$playerText"
            }
        val boardTitle = if (isPracticeMode) "PRACTICE MATCH $currentMatch · LIVE LEADERBOARD" else "MATCH $currentMatch · OVERALL LEADERBOARD"
        val message = "PUNJAB BGMI CHAMPIONS\n$boardTitle\n\n" +
            lines.joinToString("\n") +
            "\n\nScoring: 1 Kill = 1 Point"
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Punjab BGMI Champions Leaderboard")
            putExtra(Intent.EXTRA_TEXT, message)
        }
        startActivity(Intent.createChooser(sendIntent, "Share leaderboard"))
        status.text = "Status: Leaderboard ready to share."
    }

    private fun shareFinalResult() {
        if (isPracticeMode) {
            status.text = "Practice results are separate. Switch to Main Tournament to share the official final result."
            return
        }
        if (activeTeamCount == 0) {
            status.text = "Status: Add teams before creating the final result."
            return
        }
        val ranked = (0 until activeTeamCount)
            .sortedWith(compareByDescending<Int> { teamPoints[it] }.thenByDescending { teamTotalKills(it) }.thenBy { it })
        val topThree = ranked.take(3).mapIndexed { rank, index ->
            "${rank + 1}. ${teamNames[index]} — ${teamPoints[index]} points"
        }
        val fullStandings = ranked.mapIndexed { rank, index ->
            val roster = (0 until playerCounts[index])
                .mapNotNull { slot -> playerNames[index * 4 + slot].takeIf { it.isNotBlank() } }
            val playerText = if (roster.isEmpty()) "" else " | " + roster.joinToString(", ")
            "${rank + 1}. ${teamNames[index]} — ${teamPoints[index]} points$playerText"
        }
        val message = "PUNJAB BGMI CHAMPIONS\nFINAL TOURNAMENT RESULT\nMATCHES COMPLETED: $currentMatch\n\nTOP 3 TEAMS\n" +
            topThree.joinToString("\n") +
            "\n\nFULL FINAL STANDINGS\n" + fullStandings.joinToString("\n") +
            "\n\nScoring: 1 Kill = 1 Point"
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Punjab BGMI Champions · Final Result")
            putExtra(Intent.EXTRA_TEXT, message)
        }
        startActivity(Intent.createChooser(sendIntent, "Share final tournament result"))
        status.text = "Status: Final result ready to share. Points have not been changed."
    }

    private fun placementPointsFor(place: Int): Int = when (place) {
        1 -> 10
        2 -> 6
        3 -> 5
        4 -> 4
        5 -> 3
        6 -> 2
        7 -> 1
        else -> 0
    }

    // Map an OCR elimination banner to exactly one registered team/player.
    private fun processAutomaticElimination(text: String) {
        if (activeTeamCount == 0) return
        val normalized = text.lowercase()
        if (!normalized.contains("eliminated") && !normalized.contains("elimination")) return
        val matches = (0 until activeTeamCount).filter { team ->
            val tn = teamNames[team].trim()
            (tn.length >= 3 && normalized.contains(tn.lowercase())) ||
                (0 until playerCounts[team]).any { slot ->
                    val pn = playerNames[team * 4 + slot].trim()
                    pn.length >= 3 && normalized.contains(pn.lowercase())
                }
        }
        if (matches.size != 1) return
        val team = matches.single()
        if (team in eliminationOrder) return
        eliminationOrder.add(team)
        val position = (activeTeamCount - eliminationOrder.size + 1).coerceAtLeast(1)
        val placementPoints = if (isPracticeMode) placementPointsFor(position) else 0
        if (placementPoints > 0) teamPoints[team] += placementPoints
        scorePreferences.edit()
            .putString("elimination_order_$currentMatch", eliminationOrder.joinToString(","))
            .putInt("team_$team", teamPoints[team])
            .putInt("eliminated_rank_${currentMatch}_$team", position)
            .putInt("last_eliminated_team", team)
            .putInt("last_eliminated_rank", position)
            .apply()
        candidate.text = "ELIMINATED · #$position ${teamNames[team]}"
        refreshScoreBoard()
        syncEliminationToCloud(team, position)
    }
    private fun syncEliminationToCloud(team: Int, position: Int) {
        if (isPracticeMode) return
        val token = scorePreferences.getString("cloud_sync_key", "").orEmpty().trim()
        if (token.isBlank()) { status.text = "Elimination saved on phone. Add Cloud Sync Key to publish it live."; return }
        val day = scorePreferences.getInt("cloud_day", 1).coerceIn(1, 3)
        val match = scorePreferences.getInt("cloud_match", currentMatch).coerceIn(1, 10)
        val teamRows = JSONArray()
        val currentMatchPoints = (0 until activeTeamCount).map { i -> (teamPoints[i] - matchStartPoints[i]).coerceAtLeast(0) }
        val rankedTeams = (0 until activeTeamCount).sortedWith(
            compareByDescending<Int> { currentMatchPoints[it] }.thenByDescending { teamMatchKills(it) }.thenBy { it }
        )
        val livePlacement = IntArray(activeTeamCount)
        rankedTeams.forEachIndexed { rank, teamIndex -> livePlacement[teamIndex] = rank + 1 }
        for (i in 0 until activeTeamCount) {
            teamRows.put(JSONObject().put("team_no", i + 1).put("team_name", teamNames[i])
                .put("kills", currentMatchPoints[i]).put("placement", livePlacement[i]))
        }
        val events = JSONArray().put(JSONObject().put("event_key", "android-eliminated-m${currentMatch}-t${team + 1}")
            .put("event_type", "eliminated").put("team_no", team + 1).put("elimination_rank", position).put("victim_name", teamNames[team]))
        val payload = JSONObject().put("day_no", day).put("match_no", match).put("match_status", "live").put("teams", teamRows).put("events", events).toString()
        thread(name = "pbcc-cloud-sync") {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL("https://bvsyqlbyttkadfvbfgbf.supabase.co/functions/v1/pbcc-admin-sync").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; connectTimeout = 12000; readTimeout = 12000; doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Bearer $token")
                }
                connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                val body = (if (code in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                runOnUiThread { status.text = if (code in 200..299 && body.contains("\"ok\":true")) "CLOUD LIVE · #$position ${teamNames[team]} synced." else "Cloud sync failed ($code): ${body.take(160)}" }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Elimination saved on phone; cloud sync failed: ${e.message}" }
            } finally { connection?.disconnect() }
        }
    }
    // Detect strong BGMI result/lobby screen signals so match history and
    // match transitions do not require organizer button presses.
    // Read explicit text-backed stats only. Icon-only values are never guessed.
    private fun processAutomaticTeamStats(text: String) {
        if (activeTeamCount == 0) return
        val lines = text.split("|", "\\n").map { it.trim() }.filter { it.isNotBlank() }
        val editor = scorePreferences.edit()
        var changed = false
        for (team in 0 until activeTeamCount) {
            val name = teamNames[team].trim()
            if (name.isBlank()) continue
            val at = lines.indexOfFirst { it.contains(name, ignoreCase = true) }
            if (at < 0) continue
            val block = lines.drop(at).take(7).joinToString(" ").uppercase()
            Regex("(?:WWCD|WIN\\s*RATE|WINRATE)\\s*[: ]*([0-9]{1,3}(?:\\.[0-9])?)\\s*%")
                .find(block)?.groupValues?.getOrNull(1)?.toFloatOrNull()?.takeIf { it in 0f..100f }?.let {
                    editor.putFloat("team_win_rate_$team", it); changed = true
                }
            val patterns = listOf(
                "team_grenade_$team" to Regex("(?:GRENADE|GRENADES|FRAG)\\s*[:X-]?\\s*(\\d{1,2})"),
                "team_smoke_$team" to Regex("(?:SMOKE|SMOKES)\\s*[:X-]?\\s*(\\d{1,2})"),
                "team_medkit_$team" to Regex("(?:MEDKIT|MED KITS|FIRST AID)\\s*[:X-]?\\s*(\\d{1,2})"),
                "team_alive_$team" to Regex("ALIVE\\s*[:=]?\\s*(\\d)"),
                "team_knock_$team" to Regex("(?:KNOCKED|KNOCK)\\s*[:=]?\\s*(\\d)"),
                "team_dead_$team" to Regex("(?:DEAD|ELIMINATED)\\s*[:=]?\\s*(\\d)")
            )
            for ((key, pattern) in patterns) {
                pattern.find(block)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 0..99 }?.let {
                    editor.putInt(key, it); changed = true
                }
            }
        }
        if (changed) {
            editor.putLong("team_stats_last_ocr_at", System.currentTimeMillis()).apply()
            syncLiveSnapshotToCloud()
        }
    }

    private fun recordAutomaticWinRate(resultText: String) {
        if (scorePreferences.getBoolean("win_rate_recorded_match_$currentMatch", false)) return

        val normalized = resultText.lowercase()
        val winnerTeam = (0 until activeTeamCount).firstOrNull { team ->
            (0 until playerCounts[team]).any { slot ->
                val player = playerNames[team * 4 + slot].trim()
                player.length >= 3 && normalized.contains(player.lowercase())
            }
        }

        // Count this completed match once for every active team. Only award a win
        // when a registered player name is actually visible on the result screen.
        if (isPracticeMode && winnerTeam != null && !scorePreferences.getBoolean("practice_winner_awarded_match_$currentMatch", false)) {
            teamPoints[winnerTeam] += placementPointsFor(1)
            scorePreferences.edit().putInt("team_$winnerTeam", teamPoints[winnerTeam])
                .putBoolean("practice_winner_awarded_match_$currentMatch", true).apply()
        }
        val editor = scorePreferences.edit()
        for (team in 0 until activeTeamCount) {
            val matches = scorePreferences.getInt("team_matches_$team", 0) + 1
            editor.putInt("team_matches_$team", matches)
            val oldWins = scorePreferences.getInt("team_wins_$team", 0)
            val wins = oldWins + if (winnerTeam == team) 1 else 0
            editor.putInt("team_wins_$team", wins)
            editor.putFloat("team_win_rate_$team", wins * 100f / matches)
        }
        editor.putBoolean("win_rate_recorded_match_$currentMatch", true).apply()
        syncLiveSnapshotToCloud()
        candidate.text = if (winnerTeam != null) {
            "MATCH $currentMatch WIN RATE UPDATED · ${teamNames[winnerTeam]} recorded as winner."
        } else {
            "MATCH $currentMatch completed · no registered winner name found; no win awarded."
        }
    }

    private fun processAutomaticMatchLifecycle(text: String) {
        if (activeTeamCount == 0) return
        val normalized = text.lowercase().replace(Regex("\\s+"), " ")
        val resultScreen =
            normalized.contains("winner winner chicken dinner") ||
            normalized.contains("match result") ||
            normalized.contains("match results") ||
            (normalized.contains("survival time") && normalized.contains("eliminations")) ||
            (normalized.contains("rank") && normalized.contains("total results"))

        val lobbyScreen =
            (normalized.contains("start") && normalized.contains("classic")) ||
            (normalized.contains("start") && normalized.contains("ranked")) ||
            (normalized.contains("start") && normalized.contains("team deathmatch"))

        if (!matchEnded) {
            lobbyScreenSightings = 0
            resultScreenSightings = if (resultScreen) resultScreenSightings + 1 else 0
            if (resultScreenSightings >= 3) {
                recordAutomaticWinRate(text)
                saveCurrentMatchHistory()
                matchEnded = true
                scorePreferences.edit().putBoolean("match_ended", true).apply()
                activeFeedEvents.clear()
                pendingFeedSightings.clear()
                missingFeedSightings.clear()
                resultScreenSightings = 0
                candidate.text = "MATCH $currentMatch RESULT DETECTED · history saved automatically."
                status.text = "Status: Match $currentMatch saved automatically. Waiting for next lobby."
            }
        } else {
            resultScreenSightings = 0
            lobbyScreenSightings = if (lobbyScreen) lobbyScreenSightings + 1 else 0
            if (lobbyScreenSightings >= 3) {
                lobbyScreenSightings = 0
                startNextMatch()
            }
        }
    }

    /**
     * Update life status only from explicit OCR text tied to a registered player.
     * Kill totals are deliberately not changed here: life status and scoring are separate.
     *
     * BGMI may show a Recall notification without the player's name. In that case OCR
     * cannot safely identify which roster member returned, so keep the previous status
     * rather than guessing. A player-specific "recalled/revived" text line is required.
     */
    private fun processAutomaticPlayerStatuses(text: String) {
        if (activeTeamCount == 0) return
        val lines = text.split("|", "\\n").map { it.trim() }.filter { it.isNotBlank() }
        val roster = mutableListOf<RegisteredPlayer>()
        for (team in 0 until activeTeamCount) {
            for (slot in 0 until playerCounts[team]) {
                val index = team * 4 + slot
                val name = playerNames[index].trim()
                val normalizedName = normalizePlayerName(name)
                if (normalizedName.length >= 3) {
                    roster.add(RegisteredPlayer(ensurePlayerId(index), name, normalizedName, team, index))
                }
            }
        }
        if (roster.isEmpty()) return

        val editor = scorePreferences.edit()
        var changed = false
        for (line in lines) {
            val normalizedLine = normalizePlayerName(line)
            val matches = roster.mapNotNull { player ->
                val pattern = Regex("(?<![\\\\p{L}\\\\p{N}])" + Regex.escape(player.normalizedName) + "(?![\\\\p{L}\\\\p{N}])")
                val found = pattern.find(normalizedLine)
                if (found != null) Triple(found.range.first, player, found.range.last) else null
            }.distinctBy { it.second.id }.sortedBy { it.first }

            if (matches.isEmpty()) continue
            val nextStatus = when {
                Regex("\\b(revived|resurrected|recalled)\\b").containsMatchIn(line.lowercase()) -> "alive"
                Regex("\\b(knocked|knock|downed)\\b").containsMatchIn(line.lowercase()) -> "knocked"
                Regex("\\b(eliminated|finished|dead|spectating)\\b").containsMatchIn(line.lowercase()) -> "dead"
                else -> null
            } ?: continue

            // A revive message must identify exactly one player. For a death/knock
            // kill-feed row with two names, the last registered name is the victim.
            val target = when {
                nextStatus == "alive" && matches.size == 1 -> matches.single().second
                nextStatus == "alive" -> null
                else -> matches.last().second
            } ?: continue

            val idKey = "player_status_${target.id}"
            val legacyKey = "player_status_${target.index}"
            val previous = scorePreferences.getString(idKey,
                scorePreferences.getString(legacyKey, "alive"))
            if (previous != nextStatus) {
                editor.putString(idKey, nextStatus)
                    .putString(legacyKey, nextStatus)
                changed = true
            }
        }
        if (changed) {
            editor.putLong("player_status_last_ocr_at", System.currentTimeMillis()).apply()
        }
    }
    private fun processAutomaticKillFeed(text: String) {
        processAutomaticPlayerStatuses(text)
        if (matchEnded || activeTeamCount == 0) {
            activeFeedEvents.clear()
            pendingFeedSightings.clear()
            missingFeedSightings.clear()
            return
        }

        val roster = mutableListOf<RegisteredPlayer>()
        for (team in 0 until activeTeamCount) {
            for (slot in 0 until playerCounts[team]) {
                val index = team * 4 + slot
                val name = playerNames[index].trim()
                val normalized = normalizePlayerName(name)
                if (normalized.length >= 3) {
                    roster.add(RegisteredPlayer(ensurePlayerId(index), name, normalized, team, index))
                }
            }
        }
        if (roster.size < 2) {
            activeFeedEvents.clear()
            pendingFeedSightings.clear()
            missingFeedSightings.clear()
            candidate.text = "AUTO SCAN WAITING: Add at least 2 player names to identify killer and victim."
            return
        }

        // A duplicate registered name assigned to different teams is ambiguous; never score it.
        val duplicateNames = roster.groupBy { it.normalizedName }
            .filterValues { entries -> entries.size > 1 }
            .keys
        val uniqueRoster = roster.filterNot { it.normalizedName in duplicateNames }
        val lines = text.split("|", "\\n").map { it.trim() }.filter { it.isNotBlank() }
        val visibleEvents = linkedMapOf<String, KillFeedEvent>()

        for (line in lines) {
            // Match registered names against the original OCR line. Do not delete weapon words:
            // a legitimate player name may contain the same letters as a weapon or vehicle.
            val normalizedLine = normalizePlayerName(line)
            val matches = uniqueRoster.mapNotNull { player ->
                val pattern = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(player.normalizedName) + "(?![\\p{L}\\p{N}])")
                val found = pattern.find(normalizedLine)
                if (found != null) Triple(found.range.first, player, player.team) else null
            }.distinctBy { it.second.id }.sortedBy { it.first }

            // Score only when exactly two distinct registered players match this OCR row.
            if (matches.size != 2) continue
            val killer = matches[0].second
            val victim = matches[1].second
            if (killer.id == victim.id) continue

            val fingerprint = "${killer.id} > ${victim.id}"
            visibleEvents[fingerprint] = KillFeedEvent(killer.id, killer.name, killer.team, victim.name)
        }

        // Award once while a particular feed row remains visible. When it disappears from
        // subsequent OCR text, it is cleared so a later repeat of the same player matchup
        // can score as a new event.
        // Require the same OCR event in two consecutive scans before scoring.
        // Keep an active event latched until it has been absent for three scans,
        // which reduces duplicate points caused by a brief OCR miss.
        val visibleKeys = visibleEvents.keys
        for (key in pendingFeedSightings.keys.toList()) {
            if (key !in visibleKeys) pendingFeedSightings.remove(key)
        }
        for (key in visibleKeys) {
            pendingFeedSightings[key] = (pendingFeedSightings[key] ?: 0) + 1
        }
        for (key in activeFeedEvents.toList()) {
            if (key in visibleKeys) {
                missingFeedSightings.remove(key)
            } else {
                val misses = (missingFeedSightings[key] ?: 0) + 1
                if (misses >= 3) {
                    activeFeedEvents.remove(key)
                    missingFeedSightings.remove(key)
                } else {
                    missingFeedSightings[key] = misses
                }
            }
        }
        val newEvents = visibleEvents.filter { (key, _) ->
            key !in activeFeedEvents && (pendingFeedSightings[key] ?: 0) >= 2
        }
        activeFeedEvents.addAll(newEvents.keys)

        if (newEvents.isEmpty()) {
            candidate.text = if (visibleEvents.isEmpty()) {
                "Scanning kill feed… Waiting for exactly two registered player names on one OCR line."
            } else {
                "Kill-feed row already read · waiting for the next new event."
            }
            return
        }

        var awarded = 0
        for ((_, event) in newEvents) {
            val killerTeam = event.killerTeam
            teamPoints[killerTeam] += 1
            val killerPlayerIndex = playerIds.indexOf(event.killerId).takeIf { it >= 0 }
            val editor = scorePreferences.edit()
                .putInt("team_$killerTeam", teamPoints[killerTeam])
                .putInt("last_confirmed_team", killerTeam)
            if (killerPlayerIndex != null) {
                playerKills[killerPlayerIndex] += 1
                playerMatchKills[killerPlayerIndex] += 1
                editor.putInt("player_kills_$killerPlayerIndex", playerKills[killerPlayerIndex])
                    .putInt("player_total_kills_${event.killerId}", playerKills[killerPlayerIndex])
                    .putInt("last_confirmed_player", killerPlayerIndex)
                    .putInt("player_match_kills_$killerPlayerIndex", playerMatchKills[killerPlayerIndex])
            } else {
                teamPoints[killerTeam] = (teamPoints[killerTeam] - 1).coerceAtLeast(0)
                editor.putInt("team_$killerTeam", teamPoints[killerTeam]).remove("last_confirmed_player")
            }
            editor.apply()
            candidate.text = "AUTO +1: ${event.killerName} ( ${teamNames[killerTeam]} ) → ${event.victimName}"
            awarded++
        }
        refreshScoreBoard()
        syncLiveSnapshotToCloud()
        if (awarded > 1) candidate.text = "AUTO +$awarded: Multiple new kill-feed rows detected. Check OCR text for accuracy."
    }

    private fun syncLiveSnapshotToCloud() {
        if (isPracticeMode) return
        val token = scorePreferences.getString("cloud_sync_key", "").orEmpty().trim()
        if (token.isBlank() || activeTeamCount == 0) return
        val day = scorePreferences.getInt("cloud_day", 1).coerceIn(1, 3)
        val match = scorePreferences.getInt("cloud_match", currentMatch).coerceIn(1, 10)
        val teamRows = JSONArray()
        val points = (0 until activeTeamCount).map { i -> (teamPoints[i] - matchStartPoints[i]).coerceAtLeast(0) }
        val ranked = (0 until activeTeamCount).sortedWith(compareByDescending<Int> { points[it] }.thenByDescending { teamMatchKills(it) }.thenBy { it })
        val placements = IntArray(activeTeamCount)
        ranked.forEachIndexed { rank, teamIndex -> placements[teamIndex] = rank + 1 }
        for (i in 0 until activeTeamCount) {
            teamRows.put(JSONObject().put("team_no", i + 1).put("team_name", teamNames[i])
                .put("kills", points[i]).put("placement", placements[i]))
        }
        val playerRows = JSONArray()
        for (team in 0 until activeTeamCount) {
            for (slot in 0 until playerCounts[team]) {
                val playerIndex = team * 4 + slot
                val playerName = playerNames[playerIndex].trim()
                if (playerName.isNotBlank()) {
                    playerRows.put(JSONObject()
                        .put("event_key", "player-kills:${team + 1}:${slot + 1}")
                        .put("event_type", "kill")
                        .put("killer_name", playerName)
                        .put("team_no", team + 1)
                        .put("player_slot", slot)
                        .put("player_kills", playerMatchKills[playerIndex]))
                }
            }
        }
        val payload = JSONObject().put("day_no", day).put("match_no", match)
            .put("match_status", "live").put("teams", teamRows).put("events", playerRows).toString()
        thread(name = "pbcc-cloud-live-snapshot") {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL("https://bvsyqlbyttkadfvbfgbf.supabase.co/functions/v1/pbcc-admin-sync").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; connectTimeout = 12000; readTimeout = 12000; doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Bearer $token")
                }
                connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                val body = (if (code in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299 || !body.contains("\"ok\":true")) {
                    runOnUiThread { status.text = "Live leaderboard sync failed ($code). Points remain saved on this phone." }
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Live points saved on this phone; cloud sync unavailable: ${e.message}" }
            } finally { connection?.disconnect() }
        }
    }

    private fun normalizeFeedEvent(line: String): String =
        line.lowercase()
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")

    private fun saveCurrentMatchHistory(): Boolean {
        val key = "match_history_$currentMatch"
        if (scorePreferences.contains(key)) return false
        val historyLines = (0 until activeTeamCount).map { index ->
            val encodedName = Base64.encodeToString(teamNames[index].toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            val matchPoints = (teamPoints[index] - matchStartPoints[index]).coerceAtLeast(0)
            val playerRows = (0 until playerCounts[index]).mapNotNull { slot ->
                val playerIndex = index * 4 + slot
                val playerName = playerNames[playerIndex].trim()
                if (playerName.isBlank()) null else {
                    val encodedPlayer = Base64.encodeToString(playerName.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                    "$encodedPlayer~${playerMatchKills[playerIndex]}"
                }
            }
            "$encodedName:$matchPoints:${playerRows.joinToString(",")}"
        }
        scorePreferences.edit().putString(key, historyLines.joinToString(";")).apply()
        return true
    }

    private fun confirmEndMatch() {
        if (activeTeamCount == 0) {
            status.text = "Status: Add teams before ending a match."
            return
        }
        if (matchEnded || scorePreferences.contains("match_history_$currentMatch")) {
            status.text = "Status: Match $currentMatch is already saved. No duplicate record created."
            return
        }
        AlertDialog.Builder(this)
            .setTitle("End Match $currentMatch?")
            .setMessage("Save this match's points to Match History? The live leaderboard totals will stay unchanged. You cannot add more points to this match after ending it.")
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("END & SAVE") { _, _ ->
                saveCurrentMatchHistory()
                matchEnded = true
                scorePreferences.edit().putBoolean("match_ended", true).apply()
                status.text = "Status: Match $currentMatch saved to history. Live total points unchanged."
            }
            .show()
    }

    private fun startNextMatch() {
        if (activeTeamCount == 0) {
            status.text = "Status: Add teams before starting the next match."
            return
        }
        if (!matchEnded) saveCurrentMatchHistory()
        for (index in teamPoints.indices) {
            matchStartPoints[index] = teamPoints[index]
        }
        eliminationOrder.clear()
        val editor = scorePreferences.edit()
            .remove("elimination_order_$currentMatch")
            .remove("last_eliminated_team")
            .remove("last_eliminated_rank")
            .putBoolean("match_ended", false)
            .remove("last_confirmed_team")
            .remove("last_confirmed_player")
        for (index in teamPoints.indices) {
            editor.putInt("match_start_points_$index", matchStartPoints[index])
        }
        for (index in playerMatchKills.indices) {
            playerMatchKills[index] = 0
            editor.putInt("player_match_kills_$index", 0)
        }
        currentMatch += 1
        matchEnded = false
        activeFeedEvents.clear()
        pendingFeedSightings.clear()
        missingFeedSightings.clear()
        candidateFingerprint = ""
        candidateReady = false
        candidate.text = "New match started. Waiting for fresh kill-feed rows."
        editor.putInt("current_match", currentMatch).apply()
        matchStatus.text = if (isPracticeMode) "PRACTICE MATCH: $currentMatch · SEPARATE PRACTICE POINTS" else "TOURNAMENT MATCH: $currentMatch · TOTAL POINTS CARRY FORWARD"
        status.text = "Status: Match $currentMatch started. Previous match saved separately; total points unchanged."
        syncLiveSnapshotToCloud()
    }

    private fun showMatchHistory() {
        val history = (1..currentMatch).mapNotNull { match ->
            val saved = scorePreferences.getString("match_history_$match", null) ?: return@mapNotNull null
            val rows = saved.split(";").mapNotNull { item ->
                val parts = item.split(":", limit = 3)
                if (parts.size < 2) return@mapNotNull null
                val name = try {
                    String(Base64.decode(parts[0], Base64.NO_WRAP), Charsets.UTF_8)
                } catch (_: Exception) { "Unknown Team" }
                val points = parts[1].toIntOrNull() ?: 0
                val playerRows = if (parts.size >= 3 && parts[2].isNotBlank()) {
                    parts[2].split(",").mapNotNull { playerRow ->
                        val playerParts = playerRow.split("~", limit = 2)
                        if (playerParts.size != 2) return@mapNotNull null
                        val playerName = try {
                            String(Base64.decode(playerParts[0], Base64.NO_WRAP), Charsets.UTF_8)
                        } catch (_: Exception) { "Unknown Player" }
                        val kills = playerParts[1].toIntOrNull() ?: 0
                        "   • $playerName — $kills kills"
                    }
                } else emptyList()
                (listOf("$name — $points match points") + playerRows).joinToString("\n")
            }
            "MATCH $match\n" + rows.joinToString("\n")
        }
        if (history.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("MATCH HISTORY")
                .setMessage("No completed match has been saved yet. Use END MATCH · SAVE RESULT to save the current match. This history does not appear on the live leaderboard and does not add points.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val message = history.joinToString("\n\n")
        AlertDialog.Builder(this)
            .setTitle("MATCH HISTORY · NOT LIVE LEADERBOARD")
            .setMessage(message)
            .setNeutralButton("SHARE") { _, _ ->
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Punjab BGMI Champions · Match History")
                    putExtra(Intent.EXTRA_TEXT, "PUNJAB BGMI CHAMPIONS\nMATCH HISTORY\n\n$message\n\nHistory only — live leaderboard and total points are unchanged.")
                }
                startActivity(Intent.createChooser(sendIntent, "Share match history"))
            }
            .setPositiveButton("CLOSE", null)
            .show()
    }

    private fun confirmResetMatchPoints() {
        if (activeTeamCount == 0) {
            status.text = "Status: No teams added yet."
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Reset tournament points?")
            .setMessage("Use this only when starting a NEW TOURNAMENT. All teams' total points become 0 and match number returns to 1. Team and player names stay saved. This cannot be undone.")
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("RESET POINTS") { _, _ ->
                for (index in teamPoints.indices) {
                    teamPoints[index] = 0
                    matchStartPoints[index] = 0
                }
                for (index in playerKills.indices) {
                    playerKills[index] = 0
                    playerMatchKills[index] = 0
                }
                currentMatch = 1
                matchEnded = false
                activeFeedEvents.clear()
                pendingFeedSightings.clear()
                missingFeedSightings.clear()
                candidateFingerprint = ""
                candidateReady = false
                matchStatus.text = if (isPracticeMode) "PRACTICE MATCH: 1 · SEPARATE PRACTICE POINTS" else "TOURNAMENT MATCH: 1 · TOTAL POINTS CARRY FORWARD"
                val editor = scorePreferences.edit().putInt("current_match", currentMatch).putBoolean("match_ended", false).remove("last_confirmed_team")
                for (match in 1..100) {
                    editor.remove("match_history_$match")
                }
                for (index in teamPoints.indices) {
                    editor.putInt("team_$index", 0).putInt("match_start_points_$index", 0)
                }
                for (index in playerKills.indices) {
                    editor.putInt("player_kills_$index", 0)
                    editor.putInt("player_match_kills_$index", 0)
                }
                editor.remove("last_confirmed_player")
                editor.apply()
                refreshScoreBoard()
                status.text = "Status: All match points reset. Team and player names are saved."
            }
            .show()
    }

    private fun removeSelectedTeam() {
        if (activeTeamCount == 0 || teamSpinner.selectedItemPosition < 0) { status.text = "Status: No team to remove."; return }
        val selected = teamSpinner.selectedItemPosition
        AlertDialog.Builder(this).setTitle("Remove " + teamNames[selected] + "?")
            .setMessage("This will also remove the team players and points. This cannot be undone.")
            .setNegativeButton("CANCEL", null).setPositiveButton("REMOVE") { _, _ ->
                for (index in selected until 15) {
                    teamNames[index] = teamNames[index + 1]; teamPoints[index] = teamPoints[index + 1]; matchStartPoints[index] = matchStartPoints[index + 1]; playerCounts[index] = playerCounts[index + 1]
                    for (slot in 0 until 4) {
                        val destination = index * 4 + slot
                        val source = (index + 1) * 4 + slot
                        playerNames[destination] = playerNames[source]
                        playerKills[destination] = playerKills[source]
                        playerMatchKills[destination] = playerMatchKills[source]
                    }
                }
                teamNames[15] = "Team 16"; teamPoints[15] = 0; matchStartPoints[15] = 0; playerCounts[15] = 0
                for (slot in 0 until 4) {
                    playerNames[60 + slot] = ""
                    playerKills[60 + slot] = 0
                    playerMatchKills[60 + slot] = 0
                }
                activeTeamCount--
                eliminationOrder.replaceAll { team ->
                    when {
                        team == selected -> -1
                        team > selected -> team - 1
                        else -> team
                    }
                }
                eliminationOrder.removeAll { it < 0 }
                activeFeedEvents.clear()
                pendingFeedSightings.clear()
                missingFeedSightings.clear()
                candidateFingerprint = ""
                candidateReady = false
                val editor = scorePreferences.edit()
                    .remove("last_confirmed_team")
                    .remove("last_confirmed_player")
                    .putInt("active_team_count", activeTeamCount)
                    .putString("elimination_order_$currentMatch", eliminationOrder.joinToString(","))
                    .remove("last_eliminated_team")
                    .remove("last_eliminated_rank")
                val statPrefixes = listOf(
                    "team_matches", "team_wins", "team_win_rate", "team_alive",
                    "team_knock", "team_dead", "team_grenade", "team_smoke", "team_medkit"
                )
                val savedStats = scorePreferences.all
                for (index in selected until 15) {
                    for (prefix in statPrefixes) {
                        val value = savedStats["${prefix}_${index + 1}"]
                        val destination = "${prefix}_$index"
                        when (value) {
                            is Int -> editor.putInt(destination, value)
                            is Float -> editor.putFloat(destination, value)
                            is Long -> editor.putLong(destination, value)
                            else -> editor.remove(destination)
                        }
                    }
                }
                for (prefix in statPrefixes) editor.remove("${prefix}_15")
                for (index in 0 until 16) {
                    editor.putString("team_name_$index", teamNames[index]).putInt("team_$index", teamPoints[index]).putInt("match_start_points_$index", matchStartPoints[index]).putInt("player_count_$index", playerCounts[index])
                    for (slot in 0 until 4) {
                        val p = index * 4 + slot
                        val id = playerIds[p]
                editor.putString("player_name_$p", playerNames[p])
                    .putString("player_id_$p", id)
                    .putInt("player_kills_$p", playerKills[p])
                    .putInt("player_match_kills_$p", playerMatchKills[p])
                if (id.isNotBlank()) editor.putInt("player_total_kills_$id", playerKills[p]).putInt("player_match_kills_$p", playerMatchKills[p]).putInt("player_match_kills_$p", playerMatchKills[p])
                    }
                }
                editor.apply(); teamAdapter.clear(); teamAdapter.addAll(teamNames.take(activeTeamCount)); teamAdapter.notifyDataSetChanged()
                if (activeTeamCount > 0) teamSpinner.setSelection(selected.coerceAtMost(activeTeamCount - 1))
                refreshPlayerNames(); refreshScoreBoard(); status.text = "Status: Team removed. Remaining teams: $activeTeamCount."
            }.show()
    }

    private fun ensurePlayerId(index: Int): String {
        if (playerIds[index].isBlank()) {
            playerIds[index] = "PBO-" + UUID.randomUUID().toString()
            scorePreferences.edit().putString("player_id_$index", playerIds[index]).apply()
        }
        return playerIds[index]
    }

    private fun normalizePlayerName(value: String): String {
        val decomposed = Normalizer.normalize(value, Normalizer.Form.NFKD)
        return decomposed.lowercase()
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")
    }

    private fun removeSelectedPlayer() {
        if (activeTeamCount == 0 || teamSpinner.selectedItemPosition < 0) return
        val teamIndex = teamSpinner.selectedItemPosition; val count = playerCounts[teamIndex]
        val slots = (0 until count).filter { playerNames[teamIndex * 4 + it].isNotBlank() }
        if (slots.isEmpty()) { status.text = "Status: No player to remove from this team."; return }
        val names = slots.map { playerNames[teamIndex * 4 + it] }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Choose player to remove").setItems(names) { _, choice ->
            val removed = slots[choice]
            for (slot in removed until count - 1) {
                val destination = teamIndex * 4 + slot
                val source = teamIndex * 4 + slot + 1
                playerNames[destination] = playerNames[source]
                playerIds[destination] = playerIds[source]
                playerKills[destination] = playerKills[source]
                playerMatchKills[destination] = playerMatchKills[source]
            }
            val lastSlotIndex = teamIndex * 4 + count - 1
            playerNames[lastSlotIndex] = ""
            playerIds[lastSlotIndex] = ""
            playerKills[lastSlotIndex] = 0
            playerMatchKills[lastSlotIndex] = 0
            playerCounts[teamIndex] = (count - 1).coerceAtLeast(0)
            val editor = scorePreferences.edit().putInt("player_count_$teamIndex", playerCounts[teamIndex])
            for (slot in 0 until 4) {
                val p = teamIndex * 4 + slot
                editor.putString("player_name_$p", playerNames[p]).putInt("player_kills_$p", playerKills[p])
            }
            editor.apply(); refreshPlayerNames(); refreshScoreBoard(); status.text = "Status: Player removed from " + teamNames[teamIndex] + "."
        }.setNegativeButton("CANCEL", null).show()
    }

    private fun addPlayer() {
        if (activeTeamCount == 0 || teamSpinner.selectedItemPosition < 0) {
            status.text = "Status: Add a team first."
            return
        }
        val teamIndex = teamSpinner.selectedItemPosition
        if (playerCounts[teamIndex] >= 4) {
            status.text = "Status: Maximum 4 players per team."
            return
        }
        // Do not increase the saved roster until a non-empty player name is saved.
        showEditPlayersDialog(addNewPlayer = true)
    }

    private fun showRenameTeamDialog() {
        if (activeTeamCount == 0) return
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

    private fun showEditPlayersDialog(addNewPlayer: Boolean = false) {
        if (activeTeamCount == 0) return
        val teamIndex = teamSpinner.selectedItemPosition
        val fieldCount = (playerCounts[teamIndex] + if (addNewPlayer) 1 else 0).coerceAtMost(4)
        val fields = (0 until fieldCount).map { slot ->
            EditText(this).apply {
                hint = "Player ${slot + 1} name"
                setSingleLine(true)
                setText(playerNames[teamIndex * 4 + slot])
            }
        }
        val phoneFields = (0 until fieldCount).map { slot ->
            val playerIndex = teamIndex * 4 + slot
            val playerId = playerIds[playerIndex]
            EditText(this).apply {
                hint = "Player ${slot + 1} mobile number (10 digits)"
                setSingleLine(true)
                inputType = 3
                setText(if (playerId.isBlank()) "" else scorePreferences.getString("player_phone_$playerId", "").orEmpty())
            }
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 8, 24, 0)
            fields.forEach { addView(it) }
            phoneFields.forEach { addView(it) }
        }
        AlertDialog.Builder(this)
            .setTitle("${teamNames[teamIndex]} · Player Names")
            .setView(form)
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("SAVE") { _, _ ->
                if (addNewPlayer && fields.last().text.toString().trim().isEmpty()) {
                    status.text = "Status: Enter the new player's name before saving."
                    return@setPositiveButton
                }
                val editor = scorePreferences.edit()
                fields.forEachIndexed { slot, field ->
                    val index = teamIndex * 4 + slot
                    val name = field.text.toString().trim()
                    playerNames[index] = name
                    val id = if (name.isNotBlank()) ensurePlayerId(index) else playerIds[index]
                    val phone = phoneFields[slot].text.toString().trim().replace(" ", "").replace("-", "")
                    if (phone.isNotBlank() && !phone.matches(Regex("(?:\\+91)?[6-9][0-9]{9}"))) {
                        status.text = "Status: Enter a valid Indian mobile number for Player ${slot + 1}."
                        return@setPositiveButton
                    }
                    if (id.isNotBlank()) editor.putString("player_phone_$id", phone)
                    editor.putString("player_name_$index", name)
                        .putString("player_id_$index", id)
                        .putInt("player_kills_$index", playerKills[index])
                        .putInt("player_match_kills_$index", playerMatchKills[index])
                    if (id.isNotBlank()) editor.putInt("player_total_kills_$id", playerKills[index])
                }
                if (addNewPlayer) playerCounts[teamIndex] = fieldCount
                editor.putInt("player_count_$teamIndex", playerCounts[teamIndex])
                editor.apply()
                refreshPlayerNames()
                refreshScoreBoard()
                status.text = "Status: Player names saved for ${teamNames[teamIndex]}."
            }
            .show()
    }


    private fun showPlayerStatistics() {
        val rows = (0 until activeTeamCount).flatMap { team ->
            (0 until playerCounts[team]).mapNotNull { slot ->
                val index = team * 4 + slot
                val name = playerNames[index].takeIf { it.isNotBlank() } ?: return@mapNotNull null
                Triple(name, teamNames[team], playerKills[index])
            }
        }.sortedWith(compareByDescending<Triple<String, String, Int>> { it.third }.thenBy { it.second }.thenBy { it.first })
        val message = if (rows.isEmpty()) {
            "No registered players yet. Add player names to start tracking kills."
        } else {
            rows.mapIndexed { rank, row ->
                "${rank + 1}. ${row.first} — ${row.third} kills · ${row.second}"
            }.joinToString("\n")
        }
        AlertDialog.Builder(this)
            .setTitle("PLAYER STATISTICS · TOTAL KILLS")
            .setMessage(message)
            .setPositiveButton("CLOSE", null)
            .show()
    }

    private fun refreshPlayerNames() {
        if (!::playerNamesPanel.isInitialized || !::teamSpinner.isInitialized) return
        if (activeTeamCount == 0 || teamSpinner.selectedItemPosition < 0) {
            playerNamesPanel.text = "No teams added yet. Tap ADD TEAM."
            return
        }
        val teamIndex = teamSpinner.selectedItemPosition
        val names = (0 until playerCounts[teamIndex]).mapNotNull { slot ->
            playerNames[teamIndex * 4 + slot].takeIf { it.isNotBlank() }
        }
        playerNamesPanel.text = if (names.isEmpty()) "No players added yet. Tap ADD PLAYER." else names.joinToString("\n")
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
        if (activeTeamCount == 0) {
            scoreBoard.text = "No teams added yet."
            liveTeamPlayersPanel.removeAllViews()
            liveTeamPlayersPanel.addView(label("No team players added yet.", 13f))
            totalPlayerKillsPanel.text = "No player statistics yet."
            return
        }

        // Keep the existing YouTube-facing team leaderboard unchanged.
        scoreBoard.text = (0 until activeTeamCount)
            .sortedWith(compareByDescending<Int> { teamPoints[it] }.thenByDescending { teamTotalKills(it) }.thenBy { it })
            .mapIndexed { rank, index ->
                "${rank + 1}. ${teamNames[index]}   ${teamPoints[index]} pts"
            }
            .joinToString("\n")

        // Existing team/player panel: show current-match kills and tournament total.
        // A team elimination dims its header and every player row; Invite remains available.
        liveTeamPlayersPanel.removeAllViews()
        var visiblePlayers = 0
        for (team in 0 until activeTeamCount) {
            val players = (0 until playerCounts[team]).mapNotNull { slot ->
                val playerIndex = team * 4 + slot
                playerNames[playerIndex].takeIf { it.isNotBlank() }?.let { playerIndex to it }
            }
            if (players.isEmpty()) continue
            val eliminated = team in eliminationOrder
            val dimColor = 0xFF777777.toInt()
            liveTeamPlayersPanel.addView(TextView(this).apply {
                text = if (eliminated) "${teamNames[team]} · ELIMINATED" else teamNames[team]
                textSize = 13f
                setTextColor(if (eliminated) dimColor else 0xFFF3C45B.toInt())
                setPadding(0, 8, 0, 4)
            })
            for ((playerIndex, playerName) in players) {
                visiblePlayers++
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(0, 2, 0, 2)
                }
                row.addView(TextView(this).apply {
                    text = "$playerName   ${playerMatchKills[playerIndex]} (${playerKills[playerIndex]})"
                    textSize = 12f
                    setTextColor(if (eliminated) dimColor else 0xFFFFFFFF.toInt())
                    setPadding(0, 4, 4, 4)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { requestPlayerGuestInvite(playerName, playerIndex) }
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                liveTeamPlayersPanel.addView(row)
            }
        }
        if (visiblePlayers == 0) {
            liveTeamPlayersPanel.addView(label("No players added yet. Add players to each team.", 13f))
        }

        // Keep the existing all-player tournament kill ranking panel unchanged.
        val totalRows = (0 until activeTeamCount).flatMap { team ->
            (0 until playerCounts[team]).mapNotNull { slot ->
                val playerIndex = team * 4 + slot
                playerNames[playerIndex].takeIf { it.isNotBlank() }?.let { name ->
                    Triple(name, teamNames[team], playerKills[playerIndex])
                }
            }
        }.sortedWith(compareByDescending<Triple<String, String, Int>> { it.third }
            .thenBy { it.second }.thenBy { it.first })
        totalPlayerKillsPanel.text = if (totalRows.isEmpty()) {
            "No player statistics yet."
        } else totalRows.mapIndexed { rank, row ->
            "${rank + 1}. ${row.first} — ${row.third} total kills · ${row.second}"
        }.joinToString("\n")
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(CaptureService.ACTION_OCR_TEXT).apply {
            addAction(FaceCameraOverlayService.ACTION_CREATE_GUEST_INVITE)
            addAction(LiveOverlayService.ACTION_GUEST_INVITE_PLAYER)
        }
        if (!pboReceiverRegistered) {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(ocrReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(ocrReceiver, filter)
            }
            pboReceiverRegistered = true
        }
    }

    // Keep the OCR receiver registered while BGMI is foregrounded.
    // Unregister only when Android actually destroys the organizer activity.
    override fun onStop() {
        super.onStop()
    }

    override fun onDestroy() {
        if (pboReceiverRegistered) {
            try {
                unregisterReceiver(ocrReceiver)
            } catch (_: IllegalArgumentException) {
                // Receiver was already unregistered.
            }
            pboReceiverRegistered = false
        }
        super.onDestroy()
    }

    @Deprecated("Legacy callback retained for broad Android compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode == PBO_BACKUP_CREATE_REQUEST || requestCode == PBO_BACKUP_RESTORE_REQUEST) {
            if (resultCode != RESULT_OK) return
        }
        val selectedBackupUri = data?.data ?: if (requestCode == PBO_BACKUP_CREATE_REQUEST || requestCode == PBO_BACKUP_RESTORE_REQUEST) return else null
        if (requestCode == PBO_BACKUP_CREATE_REQUEST) {
            try {
                val backup = JSONObject()
                backup.put("format", "PBO_BACKUP")
                backup.put("version", 1)
                backup.put("created_at", System.currentTimeMillis())
                val entries = JSONObject()
                for ((key, value) in scorePreferences.all) {
                    // Never place the private cloud sync credential in a portable JSON backup.
                    if (key == "cloud_sync_key") continue
                    val item = JSONObject()
                    when (value) {
                        is String -> { item.put("type", "string"); item.put("value", value) }
                        is Int -> { item.put("type", "int"); item.put("value", value) }
                        is Long -> { item.put("type", "long"); item.put("value", value) }
                        is Float -> { item.put("type", "float"); item.put("value", value.toDouble()) }
                        is Boolean -> { item.put("type", "boolean"); item.put("value", value) }
                        is Set<*> -> {
                            item.put("type", "string_set")
                            val values = JSONArray()
                            value.filterIsInstance<String>().forEach { values.put(it) }
                            item.put("value", values)
                        }
                        else -> continue
                    }
                    entries.put(key, item)
                }
                backup.put("preferences", entries)
                contentResolver.openOutputStream(selectedBackupUri ?: throw IllegalStateException("No backup file was selected"))?.use { it.write(backup.toString(2).toByteArray(Charsets.UTF_8)) }
                    ?: throw IllegalStateException("Could not open the selected backup file")
                status.text = "PBO backup saved successfully. Keep the JSON file safe."
                AlertDialog.Builder(this).setMessage("PBO backup saved. Do not uninstall the old app until you can see this file in your phone's Files app.").setPositiveButton("OK", null).show()
            } catch (e: Exception) {
                status.text = "Backup failed: " + (e.message ?: "Could not save file")
            }
            return
        }
        if (requestCode == PBO_BACKUP_RESTORE_REQUEST) {
            try {
                val jsonText = contentResolver.openInputStream(selectedBackupUri ?: throw IllegalStateException("No backup file was selected"))?.bufferedReader()?.use { it.readText() }
                    ?: throw IllegalStateException("Could not read the selected backup file")
                val backup = JSONObject(jsonText)
                require(backup.optString("format") == "PBO_BACKUP") { "This is not a PBO backup file" }
                val entries = backup.getJSONObject("preferences")
                // Preserve the current device's private cloud sync key; it is intentionally not exported.
                val existingCloudSyncKey = scorePreferences.getString("cloud_sync_key", null)
                val editor = scorePreferences.edit().clear()
                if (!existingCloudSyncKey.isNullOrBlank()) editor.putString("cloud_sync_key", existingCloudSyncKey)
                val keys = entries.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val item = entries.getJSONObject(key)
                    when (item.getString("type")) {
                        "string" -> editor.putString(key, item.getString("value"))
                        "int" -> editor.putInt(key, item.getInt("value"))
                        "long" -> editor.putLong(key, item.getLong("value"))
                        "float" -> editor.putFloat(key, item.getDouble("value").toFloat())
                        "boolean" -> editor.putBoolean(key, item.getBoolean("value"))
                        "string_set" -> {
                            val values = item.getJSONArray("value")
                            val set = mutableSetOf<String>()
                            for (i in 0 until values.length()) set.add(values.getString(i))
                            editor.putStringSet(key, set)
                        }
                    }
                }
                check(editor.commit()) { "Could not write restored data" }
                AlertDialog.Builder(this).setTitle("PBO DATA RESTORED").setMessage("Backup imported successfully. PBO will reload the restored teams, players, scores and match history now.").setPositiveButton("RELOAD") { _, _ -> recreate() }.setCancelable(false).show()
            } catch (e: Exception) {
                status.text = "Restore failed: " + (e.message ?: "Invalid backup file")
                AlertDialog.Builder(this).setTitle("RESTORE FAILED").setMessage(status.text).setPositiveButton("OK", null).show()
            }
            return
        }
        if (requestCode == youtubeLiveRequestCode) {
            if (resultCode == RESULT_OK && data != null) {
                val liveIntent = Intent(this, YouTubeLiveService::class.java).apply {
                    action = YouTubeLiveService.ACTION_START
                    putExtra(YouTubeLiveService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(YouTubeLiveService.EXTRA_RESULT_DATA, data)
                    putExtra(YouTubeLiveService.EXTRA_RTMP_URL, pendingLiveUrl)
                }
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(liveIntent) else startService(liveIntent)
                status.text = "YouTube Live starting · Game capture + microphone. Face camera is optional."
            } else {
                status.text = "YouTube screen-sharing permission cancelled. Restarting OCR…"
                autoCaptureRequestLaunched = false
                val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                requestScreenCapture(manager)
            }
            return
        }
        if (requestCode != this.requestCode) return
        if (resultCode == RESULT_OK && data != null) {
            val service = Intent(this, CaptureService::class.java).apply {
                putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(CaptureService.EXTRA_RESULT_DATA, data)
            }
            startForegroundService(service)
            status.text = "Status: Permission approved · starting screen capture and OCR"
        } else {
            autoCaptureRequestLaunched = false
            status.text = "Status: Screen-sharing permission not granted. Tap START SCREEN CAPTURE to try again."
        }
    }
}
