package com.tiltpit.game

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

/** Pure game rules: a 5 x rows x 12 pit, pieces fall from z = top (near camera) to z = 0 (floor). */
class Game {
    interface Listener {
        fun onStats()
        fun onMessage(text: String)
        fun onGameOver()
    }

    enum class State { MENU, PLAY, PAUSE, OVER }

    val gx = 5
    val gz = 12
    var gy = 7
        private set
    var grid = BooleanArray(gx * gy * gz)
        private set

    var state = State.MENU
    var score = 0
    var layers = 0
    var level = 1
    var best = 0

    var cells: Array<IntArray> = emptyArray()
    var px = 0
    var py = 0
    var pz = 0
    var hasPiece = false

    // Smoothed display position of the falling piece (grid units)
    var dispX = 0f
    var dispY = 0f
    var dispZ = 0f
    var landedDirty = true

    @Volatile var tiltOn = false
    @Volatile var tiltX = 0f
    @Volatile var tiltY = 0f

    var listener: Listener? = null

    private var fallT = 0f
    private var lockT = 0f
    private val rep = FloatArray(2)
    private val bag = ArrayList<Int>()
    private var nextShape = 0

    fun idx(x: Int, y: Int, z: Int) = (z * gy + y) * gx + x

    fun fits(c: Array<IntArray>, x0: Int, y0: Int, z0: Int): Boolean {
        for (p in c) {
            val x = p[0] + x0
            val y = p[1] + y0
            val z = p[2] + z0
            if (x < 0 || x >= gx || y < 0 || y >= gy || z < 0 || z >= gz) return false
            if (grid[idx(x, y, z)]) return false
        }
        return true
    }

    private fun drawShape(): Int {
        if (bag.isEmpty()) {
            bag.addAll(SHAPES.indices)
            bag.shuffle()
        }
        return bag.removeAt(bag.size - 1)
    }

    private fun shape(i: Int): Array<IntArray> {
        val s = SHAPES[i]
        val n = s.size / 3
        val c = Array(n) { intArrayOf(s[it * 3], s[it * 3 + 1], s[it * 3 + 2]) }
        for (a in 0..2) {
            val mean = c.sumOf { it[a] }.toFloat() / n
            val m = floor(mean - 0.01f + 0.5f).toInt()
            for (p in c) p[a] -= m
        }
        return c
    }

    fun newGame(rows: Int) {
        gy = rows.coerceIn(5, 7)
        grid = BooleanArray(gx * gy * gz)
        score = 0
        layers = 0
        level = 1
        bag.clear()
        nextShape = drawShape()
        landedDirty = true
        state = State.PLAY
        spawn()
        listener?.onStats()
    }

    private fun spawn() {
        val c = shape(nextShape)
        nextShape = drawShape()
        var x = gx / 2
        var y = gy / 2
        x = min(max(x, -c.minOf { it[0] }), gx - 1 - c.maxOf { it[0] })
        y = min(max(y, -c.minOf { it[1] }), gy - 1 - c.maxOf { it[1] })
        val z = gz - 1 - c.maxOf { it[2] }
        cells = c
        px = x
        py = y
        pz = z
        fallT = 0f
        lockT = 0f
        if (!fits(c, x, y, z)) {
            hasPiece = false
            state = State.OVER
            if (score > best) best = score
            listener?.onGameOver()
            return
        }
        hasPiece = true
        dispX = x.toFloat()
        dispY = y.toFloat()
        dispZ = z + 2.5f // swoops in from near the camera
    }

    fun move(dx: Int, dy: Int): Boolean {
        if (state != State.PLAY || !hasPiece) return false
        if (fits(cells, px + dx, py + dy, pz)) {
            px += dx
            py += dy
            lockT = 0f
            return true
        }
        return false
    }

    fun rotate(axis: Int) {
        if (state != State.PLAY || !hasPiece) return
        val nc = Array(cells.size) { i ->
            val (x, y, z) = cells[i]
            when (axis) {
                0 -> intArrayOf(x, -z, y)
                1 -> intArrayOf(z, y, -x)
                else -> intArrayOf(-y, x, z)
            }
        }
        for (k in KICKS) {
            if (fits(nc, px + k[0], py + k[1], pz + k[2])) {
                cells = nc
                px += k[0]
                py += k[1]
                pz += k[2]
                lockT = 0f
                return
            }
        }
    }

    fun drop() {
        if (state != State.PLAY || !hasPiece) return
        var n = 0
        while (fits(cells, px, py, pz - 1)) {
            pz--
            n++
        }
        score += n * 2
        lockPiece()
    }

    private fun lockPiece() {
        for (c in cells) grid[idx(c[0] + px, c[1] + py, c[2] + pz)] = true
        val a = gx * gy
        var cleared = 0
        var z = 0
        while (z < gz) {
            var full = true
            for (i in 0 until a) if (!grid[z * a + i]) {
                full = false
                break
            }
            if (full) {
                System.arraycopy(grid, (z + 1) * a, grid, z * a, (gz - 1 - z) * a)
                java.util.Arrays.fill(grid, (gz - 1) * a, gz * a, false)
                cleared++
            } else {
                z++
            }
        }
        score += 5 + POINTS[min(cleared, 4)] * level
        if (cleared > 0) {
            layers += cleared
            level = 1 + layers / 4
            listener?.onMessage(if (cleared > 1) "$cleared layers cleared!" else "Layer cleared!")
        }
        landedDirty = true
        hasPiece = false
        listener?.onStats()
        spawn()
    }

    private fun interval() = max(0.22f, 1.5f - (level - 1) * 0.14f)

    private fun tiltAxis(v: Float, i: Int, dt: Float) {
        val th = 9f
        if (abs(v) < th) {
            rep[i] = 0f
            return
        }
        rep[i] -= dt
        if (rep[i] <= 0f) {
            val s = sign(v).toInt()
            if (i == 0) move(s, 0) else move(0, s)
            rep[i] = 0.42f - 0.3f * min(1f, (abs(v) - th) / 25f)
        }
    }

    fun step(dt: Float) {
        if (state == State.PLAY && hasPiece && tiltOn) {
            tiltAxis(tiltX, 0, dt)
            tiltAxis(tiltY, 1, dt)
        }
        if (state == State.PLAY && hasPiece) {
            if (!fits(cells, px, py, pz - 1)) {
                fallT = 0f
                lockT += dt
                if (lockT > 0.6f) lockPiece()
            } else {
                lockT = 0f
                fallT += dt
                val iv = interval()
                if (fallT >= iv) {
                    fallT -= iv
                    pz--
                }
            }
        }
        if (hasPiece) {
            val grounded = !fits(cells, px, py, pz - 1)
            val tz = if (grounded) pz.toFloat() else pz + 1f - fallT / interval()
            val k = 1f - exp(-dt * 16f)
            val kz = 1f - exp(-dt * 10f)
            dispX += (px - dispX) * k
            dispY += (py - dispY) * k
            dispZ += (tz - dispZ) * kz
        }
    }

    fun ghostZ(): Int {
        var z = pz
        while (fits(cells, px, py, z - 1)) z--
        return z
    }

    companion object {
        val SHAPES = arrayOf(
            intArrayOf(0, 0, 0, 1, 0, 0, 2, 0, 0, 3, 0, 0),
            intArrayOf(0, 0, 0, 1, 0, 0, 0, 1, 0, 1, 1, 0),
            intArrayOf(0, 0, 0, 1, 0, 0, 2, 0, 0, 2, 1, 0),
            intArrayOf(0, 0, 0, 1, 0, 0, 2, 0, 0, 1, 1, 0),
            intArrayOf(0, 0, 0, 1, 0, 0, 1, 1, 0, 2, 1, 0),
            intArrayOf(0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 1),
            intArrayOf(0, 0, 0, 1, 0, 0, 1, 1, 0, 1, 1, 1),
            intArrayOf(0, 0, 0, 1, 0, 0, 0, 1, 0),
        )
        val KICKS = arrayOf(
            intArrayOf(0, 0, 0), intArrayOf(1, 0, 0), intArrayOf(-1, 0, 0),
            intArrayOf(0, 1, 0), intArrayOf(0, -1, 0), intArrayOf(0, 0, 1), intArrayOf(0, 0, -1),
            intArrayOf(2, 0, 0), intArrayOf(-2, 0, 0), intArrayOf(0, 2, 0), intArrayOf(0, -2, 0),
        )
        val POINTS = intArrayOf(0, 100, 300, 600, 1000)
    }
}
