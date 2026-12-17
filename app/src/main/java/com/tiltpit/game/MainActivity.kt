package com.tiltpit.game

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.min

class MainActivity : ComponentActivity(), SensorEventListener, Game.Listener {
    private val game = Game()
    private val renderer = GameRenderer(game)
    private lateinit var glView: GLSurfaceView
    private lateinit var scoreTv: TextView
    private lateinit var layersTv: TextView
    private lateinit var levelTv: TextView
    private lateinit var msgTv: TextView
    private lateinit var overlay: FrameLayout
    private lateinit var titleTv: TextView
    private lateinit var bodyTv: TextView
    private lateinit var settings: LinearLayout
    private lateinit var goBtn: Button
    private lateinit var tiltChk: CheckBox
    private lateinit var headChk: CheckBox
    private lateinit var mirChk: CheckBox
    private lateinit var gainBar: SeekBar
    private lateinit var camFrame: FrameLayout
    private lateinit var previewView: PreviewView

    private var tracker: FaceTracker? = null
    private var sensors: SensorManager? = null
    private var tiltSensor: Sensor? = null
    private var t0: FloatArray? = null
    private var faceFound = false
    private val ui = Handler(Looper.getMainLooper())
    private val hideMsg = Runnable { msgTv.animate().alpha(0f).setDuration(400).start() }
    private val prefs by lazy { getSharedPreferences("tiltpit", MODE_PRIVATE) }

    private val camPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startCamera() else message("Camera permission denied, so head tracking is off")
    }

    private val amber = Color.rgb(255, 184, 77)
    private val ink = Color.rgb(243, 239, 230)
    private val muted = Color.rgb(157, 181, 179)
    private val card = Color.rgb(21, 39, 41)
    private val glass = Color.argb(46, 255, 255, 255)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun rounded(color: Int, r: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(r).toFloat()
    }

    private inline fun act(block: () -> Unit) = synchronized(game) { block() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        game.listener = this
        game.best = prefs.getInt("best", 0)
        sensors = getSystemService(SENSOR_SERVICE) as SensorManager
        tiltSensor = sensors?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        val root = FrameLayout(this)
        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            setRenderer(renderer)
        }
        root.addView(glView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // ---- HUD ----
        val hud = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(18), dp(14), dp(8))
        }
        scoreTv = stat(hud, "score")
        layersTv = stat(hud, "layers")
        levelTv = stat(hud, "level")
        hud.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        hud.addView(smallBtn("Re-center") { recenter() })
        hud.addView(View(this), LinearLayout.LayoutParams(dp(8), 1))
        hud.addView(smallBtn("Pause") { togglePause() })
        root.addView(hud, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))

        // ---- camera preview thumbnail ----
        previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        camFrame = FrameLayout(this).apply {
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = rounded(Color.GRAY, 12)
            addView(previewView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            visibility = View.GONE
        }
        root.addView(camFrame, FrameLayout.LayoutParams(dp(68), dp(90), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(84)
            marginEnd = dp(14)
        })

        // ---- message line ----
        msgTv = TextView(this).apply {
            setTextColor(ink)
            textSize = 15f
            gravity = Gravity.CENTER
            setShadowLayer(6f, 0f, 2f, Color.BLACK)
            alpha = 0f
        }
        root.addView(msgTv, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply {
            bottomMargin = dp(118)
            leftMargin = dp(12)
            rightMargin = dp(12)
        })

        // ---- rotate / drop buttons ----
        val ctl = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), 0, dp(10), dp(34))
        }
        ctl.addView(bigBtn("Turn", "spin flat", false) { act { game.rotate(2) } }, weight())
        ctl.addView(bigBtn("Tip", "top / bottom", false) { act { game.rotate(0) } }, weight())
        ctl.addView(bigBtn("Roll", "left / right", false) { act { game.rotate(1) } }, weight())
        ctl.addView(bigBtn("Drop", "slam down", true) { act { game.drop() } }, weight())
        root.addView(ctl, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))

        // ---- swipe to move, tap to turn ----
        var sx = 0f
        var sy = 0f
        var st = 0L
        var moved = false
        glView.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.x; sy = e.y; st = e.eventTime; moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val step = min(v.width, v.height) / 9f
                    var dx = e.x - sx
                    var dy = e.y - sy
                    while (abs(dx) >= step) {
                        val s = if (dx > 0) 1 else -1
                        act { game.move(s, 0) }
                        sx += s * step; dx -= s * step; moved = true
                    }
                    while (abs(dy) >= step) {
                        val s = if (dy > 0) 1 else -1
                        act { game.move(0, -s) }
                        sy += s * step; dy -= s * step; moved = true
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved && e.eventTime - st < 300) act { game.rotate(2) }
                    v.performClick()
                }
            }
            true
        }

        // ---- start / pause / game-over card ----
        overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(190, 6, 12, 13))
            isClickable = true
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(card, 22)
            setPadding(dp(22), dp(24), dp(22), dp(22))
        }
        titleTv = TextView(this).apply {
            textSize = 38f
            setTextColor(amber)
            typeface = Typeface.DEFAULT_BOLD
        }
        bodyTv = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.rgb(213, 222, 220))
            setPadding(0, dp(6), 0, dp(10))
        }
        box.addView(titleTv)
        box.addView(bodyTv)
        settings = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tiltChk = check("Tilt to steer", prefs.getBoolean("tilt", true))
        headChk = check("Head tracking 3D (front camera)", prefs.getBoolean("head", true))
        mirChk = check("Swap head left/right", prefs.getBoolean("mirror", false))
        settings.addView(tiltChk)
        settings.addView(headChk)
        settings.addView(mirChk)
        settings.addView(TextView(this).apply {
            text = "3D strength"
            setTextColor(ink)
            textSize = 16f
            setPadding(0, dp(8), 0, 0)
        })
        gainBar = SeekBar(this).apply {
            max = 20
            progress = prefs.getInt("gain", 10)
            progressTintList = ColorStateList.valueOf(amber)
            thumbTintList = ColorStateList.valueOf(amber)
            minimumHeight = dp(44)
        }
        settings.addView(gainBar)
        box.addView(settings)
        goBtn = Button(this).apply {
            isAllCaps = false
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(29, 20, 6))
            background = rounded(amber, 14)
            stateListAnimator = null
            setOnClickListener { onGo() }
        }
        box.addView(goBtn, LinearLayout.LayoutParams(MATCH_PARENT, dp(56)).apply { topMargin = dp(14) })
        overlay.addView(box, FrameLayout.LayoutParams(min(dp(420), resources.displayMetrics.widthPixels - dp(40)),
            WRAP_CONTENT, Gravity.CENTER))
        root.addView(overlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        setContentView(root)
        showOverlay(
            "Tilt Pit",
            "Look down into the pit. Blocks sink toward the floor. Tilt the phone to steer them, use the buttons to rotate, and fill a whole layer to clear it.",
            "Start", true,
        )
        onStats()
    }

    private fun weight() = LinearLayout.LayoutParams(0, dp(60), 1f).apply {
        marginStart = dp(4); marginEnd = dp(4)
    }

    private fun stat(parent: LinearLayout, label: String): TextView {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, dp(16), 0)
        }
        val v = TextView(this).apply {
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ink)
            setShadowLayer(6f, 0f, 2f, Color.BLACK)
        }
        col.addView(v)
        col.addView(TextView(this).apply {
            text = label
            textSize = 13f
            setTextColor(muted)
        })
        parent.addView(col)
        return v
    }

    private fun smallBtn(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        setTextColor(ink)
        background = rounded(glass, 12)
        stateListAnimator = null
        minHeight = dp(44); minimumHeight = dp(44)
        minWidth = dp(44); minimumWidth = dp(44)
        setPadding(dp(12), 0, dp(12), 0)
        setOnClickListener { onClick() }
    }

    private fun bigBtn(label: String, sub: String, primary: Boolean, onClick: () -> Unit) = Button(this).apply {
        text = "$label\n$sub"
        isAllCaps = false
        textSize = 14f
        setTextColor(if (primary) Color.rgb(29, 20, 6) else ink)
        background = rounded(if (primary) amber else glass, 14)
        stateListAnimator = null
        setPadding(0, 0, 0, 0)
        setOnClickListener { onClick() }
    }

    private fun check(label: String, on: Boolean) = CheckBox(this).apply {
        text = label
        isChecked = on
        textSize = 16f
        setTextColor(ink)
        buttonTintList = ColorStateList.valueOf(amber)
        minHeight = dp(44)
    }

    private fun showOverlay(title: String, body: String, button: String, showSettings: Boolean) {
        titleTv.text = title
        bodyTv.text = body
        goBtn.text = button
        settings.visibility = if (showSettings) View.VISIBLE else View.GONE
        overlay.visibility = View.VISIBLE
    }

    private fun onGo() {
        if (game.state == Game.State.PAUSE) {
            act { game.state = Game.State.PLAY }
            overlay.visibility = View.GONE
            return
        }
        prefs.edit()
            .putBoolean("tilt", tiltChk.isChecked)
            .putBoolean("head", headChk.isChecked)
            .putBoolean("mirror", mirChk.isChecked)
            .putInt("gain", gainBar.progress)
            .apply()
        renderer.gain = gainBar.progress / 10f
        renderer.mirror = mirChk.isChecked
        game.tiltOn = tiltChk.isChecked
        t0 = null
        val w = maxOf(1, glView.width)
        val rows = Math.round(5f * glView.height * 0.8f / w).coerceIn(5, 7)
        act { game.newGame(rows) }
        overlay.visibility = View.GONE

        if (tiltChk.isChecked && tiltSensor == null) message("No tilt sensor found, so swipe to move instead")
        if (headChk.isChecked) {
            if (tracker == null) {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    startCamera()
                } else {
                    camPerm.launch(Manifest.permission.CAMERA)
                }
            } else {
                renderer.resetRef = true
            }
        } else {
            tracker?.stop()
            tracker = null
            renderer.headActive = false
            camFrame.visibility = View.GONE
        }
    }

    private fun startCamera() {
        camFrame.visibility = View.VISIBLE
        val t = FaceTracker(this, previewView,
            onFace = { cx, cy, fw ->
                renderer.face(cx, cy, fw)
                setFound(true)
            },
            onLost = { setFound(false) },
            onError = {
                message("Couldn't start the front camera, so head tracking is off")
                camFrame.visibility = View.GONE
                renderer.headActive = false
            },
        )
        tracker = t
        t.start()
        renderer.resetRef = true
        renderer.headActive = true
        message("Head tracking on: move your head to look around the pit")
    }

    private fun setFound(found: Boolean) {
        if (found == faceFound) return
        faceFound = found
        camFrame.background = rounded(if (found) Color.rgb(123, 224, 165) else Color.GRAY, 12)
    }

    private fun recenter() {
        t0 = null
        renderer.resetRef = true
        message("Re-centered: this is your new neutral position")
    }

    private fun togglePause() {
        when (game.state) {
            Game.State.PLAY -> {
                act { game.state = Game.State.PAUSE }
                showOverlay("Paused", "Score ${game.score} · ${game.layers} layers", "Resume", false)
            }
            Game.State.PAUSE -> onGo()
            else -> Unit
        }
    }

    private fun message(text: String) {
        msgTv.text = text
        msgTv.animate().cancel()
        msgTv.alpha = 1f
        ui.removeCallbacks(hideMsg)
        ui.postDelayed(hideMsg, 3500)
    }

    // ---- Game.Listener (called from the render thread) ----
    override fun onStats() {
        runOnUiThread {
            scoreTv.text = game.score.toString()
            layersTv.text = game.layers.toString()
            levelTv.text = game.level.toString()
        }
    }

    override fun onMessage(text: String) {
        runOnUiThread { message(text) }
    }

    override fun onGameOver() {
        runOnUiThread {
            prefs.edit().putInt("best", game.best).apply()
            showOverlay("Game over", "Score ${game.score} · ${game.layers} layers · best ${game.best}", "Play again", true)
        }
    }

    // ---- tilt sensor ----
    override fun onSensorChanged(e: SensorEvent) {
        val g = 9.81f
        val ax = Math.toDegrees(asin((-e.values[0] / g).coerceIn(-1f, 1f)).toDouble()).toFloat()
        val ay = Math.toDegrees(asin((-e.values[1] / g).coerceIn(-1f, 1f)).toDouble()).toFloat()
        val zero = t0 ?: floatArrayOf(ax, ay).also { t0 = it }
        game.tiltX = ax - zero[0]
        game.tiltY = ay - zero[1]
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onResume() {
        super.onResume()
        glView.onResume()
        tiltSensor?.let { sensors?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    override fun onPause() {
        super.onPause()
        sensors?.unregisterListener(this)
        if (game.state == Game.State.PLAY) {
            act { game.state = Game.State.PAUSE }
            showOverlay("Paused", "Score ${game.score} · ${game.layers} layers", "Resume", false)
        }
        glView.onPause()
    }

    override fun onDestroy() {
        tracker?.stop()
        super.onDestroy()
    }
}
