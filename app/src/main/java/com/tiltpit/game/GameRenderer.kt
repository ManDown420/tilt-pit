package com.tiltpit.game

import android.opengl.GLES20.GL_BLEND
import android.opengl.GLES20.GL_COLOR_BUFFER_BIT
import android.opengl.GLES20.GL_DEPTH_BUFFER_BIT
import android.opengl.GLES20.GL_DEPTH_TEST
import android.opengl.GLES20.GL_FLOAT
import android.opengl.GLES20.GL_FRAGMENT_SHADER
import android.opengl.GLES20.GL_LEQUAL
import android.opengl.GLES20.GL_LINES
import android.opengl.GLES20.GL_ONE_MINUS_SRC_ALPHA
import android.opengl.GLES20.GL_POLYGON_OFFSET_FILL
import android.opengl.GLES20.GL_SRC_ALPHA
import android.opengl.GLES20.GL_TRIANGLES
import android.opengl.GLES20.GL_VERTEX_SHADER
import android.opengl.GLES20.glAttachShader
import android.opengl.GLES20.glBlendFunc
import android.opengl.GLES20.glClear
import android.opengl.GLES20.glClearColor
import android.opengl.GLES20.glCompileShader
import android.opengl.GLES20.glCreateProgram
import android.opengl.GLES20.glCreateShader
import android.opengl.GLES20.glDepthFunc
import android.opengl.GLES20.glDepthMask
import android.opengl.GLES20.glDisable
import android.opengl.GLES20.glDrawArrays
import android.opengl.GLES20.glEnable
import android.opengl.GLES20.glEnableVertexAttribArray
import android.opengl.GLES20.glGetAttribLocation
import android.opengl.GLES20.glGetUniformLocation
import android.opengl.GLES20.glLineWidth
import android.opengl.GLES20.glLinkProgram
import android.opengl.GLES20.glPolygonOffset
import android.opengl.GLES20.glShaderSource
import android.opengl.GLES20.glUniformMatrix4fv
import android.opengl.GLES20.glUseProgram
import android.opengl.GLES20.glVertexAttribPointer
import android.opengl.GLES20.glViewport
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.exp
import kotlin.math.min

/** Growable list of vertices: x, y, z, r, g, b, a. */
class Mesh(initial: Int) {
    private var data = FloatArray(initial * 7)
    private var fb: FloatBuffer = alloc(initial)
    private var dirty = true
    var n = 0
        private set

    private fun alloc(count: Int): FloatBuffer =
        ByteBuffer.allocateDirect(count * 28).order(ByteOrder.nativeOrder()).asFloatBuffer()

    fun clear() {
        n = 0
        dirty = true
    }

    fun v(x: Float, y: Float, z: Float, c: FloatArray) {
        if ((n + 1) * 7 > data.size) data = data.copyOf(data.size * 2)
        var o = n * 7
        data[o++] = x; data[o++] = y; data[o++] = z
        data[o++] = c[0]; data[o++] = c[1]; data[o++] = c[2]; data[o] = c[3]
        n++
        dirty = true
    }

    fun buffer(): FloatBuffer {
        if (dirty) {
            if (fb.capacity() < n * 7) fb = alloc(data.size / 7)
            fb.clear()
            fb.put(data, 0, n * 7)
            dirty = false
        }
        return fb
    }
}

class GameRenderer(private val game: Game) : GLSurfaceView.Renderer {
    @Volatile var gain = 1f
    @Volatile var mirror = false
    @Volatile var headActive = false
    @Volatile var resetRef = true
    @Volatile private var fcx = 0f
    @Volatile private var fcy = 0f
    @Volatile private var ffw = 0.3f
    @Volatile private var faceTime = 0L

    /** Face centre and width, as fractions of the (upright) camera image width. */
    fun face(cx: Float, cy: Float, fw: Float) {
        fcx = cx; fcy = cy; ffw = fw
        faceTime = SystemClock.uptimeMillis()
    }

    private var refX = 0f
    private var refY = 0f
    private var refW = 0.3f
    private var vw = 1
    private var vh = 1
    private var aPos = 0
    private var aCol = 0
    private var uMvp = 0
    private val proj = FloatArray(16)
    private val view = FloatArray(16)
    private val mvp = FloatArray(16)
    private var ex = 0f
    private var ey = 0f
    private var ez = 8f
    private var lastNs = 0L
    private var builtGy = -1

    private val roomTri = Mesh(1024)
    private val roomLine = Mesh(1024)
    private val landed = Mesh(16384)
    private val piece = Mesh(256)
    private val pieceLine = Mesh(256)
    private val ghost = Mesh(256)

    private val wallTop = floatArrayOf(0.29f, 0.54f, 0.525f, 1f)
    private val wallBot = floatArrayOf(0.03f, 0.07f, 0.08f, 1f)
    private val floorC = floatArrayOf(0.063f, 0.153f, 0.165f, 1f)
    private val rimC = floatArrayOf(0.114f, 0.208f, 0.22f, 1f)
    private val gridC = floatArrayOf(0.62f, 0.84f, 0.81f, 0.3f)
    private val amber = floatArrayOf(1f, 0.72f, 0.3f, 1f)
    private val pieceC = floatArrayOf(1f, 0.95f, 0.84f, 0.8f)
    private val ghostC = floatArrayOf(1f, 1f, 1f, 0.45f)
    private val pal = intArrayOf(
        0xff6b5b, 0xffa64d, 0xffd84d, 0x9be15d, 0x3ccf91, 0x34c6d3,
        0x4d9bff, 0x8a7bff, 0xc06cff, 0xf06bd0, 0xff7f9e, 0xe8d9b5,
    ).map { floatArrayOf(((it shr 16) and 255) / 255f, ((it shr 8) and 255) / 255f, (it and 255) / 255f, 1f) }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        val prog = glCreateProgram()
        glAttachShader(prog, shader(GL_VERTEX_SHADER, VS))
        glAttachShader(prog, shader(GL_FRAGMENT_SHADER, FS))
        glLinkProgram(prog)
        glUseProgram(prog)
        aPos = glGetAttribLocation(prog, "aPos")
        aCol = glGetAttribLocation(prog, "aCol")
        uMvp = glGetUniformLocation(prog, "uMvp")
        glEnableVertexAttribArray(aPos)
        glEnableVertexAttribArray(aCol)
        glClearColor(0.055f, 0.102f, 0.11f, 1f)
        glEnable(GL_BLEND)
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
        glDepthFunc(GL_LEQUAL)
        glLineWidth(2f)
        builtGy = -1
        lastNs = System.nanoTime()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        glViewport(0, 0, width, height)
        vw = maxOf(1, width)
        vh = maxOf(1, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()
        val dt = min(0.05f, (now - lastNs) / 1e9f)
        lastNs = now
        val gy: Int
        synchronized(game) {
            game.step(dt)
            if (game.gy != builtGy) {
                buildRoom()
                game.landedDirty = true
            }
            if (game.landedDirty) {
                buildLanded()
                game.landedDirty = false
            }
            buildPiece()
            gy = game.gy
        }

        // The screen is a window onto the pit: size the window in world units.
        var sw = game.gx + 0.9f
        var sh = sw * vh / vw
        if (sh < gy + 0.9f) {
            sh = gy + 0.9f
            sw = sh * vw / vh
        }
        val d = min(sw, sh) * 1.3f

        var tx = 0f
        var ty = 0f
        var tz = d
        if (headActive && SystemClock.uptimeMillis() - faceTime < 1500) {
            if (resetRef) {
                refX = fcx; refY = fcy; refW = ffw
                resetRef = false
            }
            val zf = (refW / ffw).coerceIn(0.6f, 1.8f)
            tz = d * (1f + (zf - 1f) * min(gain, 1.2f))
            val s = 1.84f * tz * gain
            tx = -(fcx - refX) * s * (if (mirror) -1f else 1f)
            ty = -(fcy - refY) * s
        }
        val k = 1f - exp(-dt * 10f)
        ex += (tx - ex) * k
        ey += (ty - ey) * k
        ez += (tz - ez) * k

        // Off-axis (asymmetric) frustum through the fixed screen rectangle at z = 0.
        val near = ez * 0.5f
        val far = ez + game.gz + 10f
        val f = near / ez
        Matrix.frustumM(proj, 0, (-sw / 2 - ex) * f, (sw / 2 - ex) * f, (-sh / 2 - ey) * f, (sh / 2 - ey) * f, near, far)
        Matrix.setIdentityM(view, 0)
        Matrix.translateM(view, 0, -ex, -ey, -ez)
        Matrix.multiplyMM(mvp, 0, proj, 0, view, 0)

        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
        glEnable(GL_DEPTH_TEST)
        glEnable(GL_POLYGON_OFFSET_FILL)
        glPolygonOffset(1f, 1f)
        draw(roomTri, GL_TRIANGLES)
        draw(landed, GL_TRIANGLES)
        glDisable(GL_POLYGON_OFFSET_FILL)
        draw(roomLine, GL_LINES)
        draw(ghost, GL_LINES)
        draw(pieceLine, GL_LINES)
        glDepthMask(false)
        draw(piece, GL_TRIANGLES)
        glDepthMask(true)
    }

    private fun draw(m: Mesh, mode: Int) {
        if (m.n == 0) return
        val fb = m.buffer()
        fb.position(0)
        glVertexAttribPointer(aPos, 3, GL_FLOAT, false, 28, fb)
        fb.position(3)
        glVertexAttribPointer(aCol, 4, GL_FLOAT, false, 28, fb)
        glDrawArrays(mode, 0, m.n)
    }

    private fun wx(x: Float) = x - game.gx / 2f + 0.5f
    private fun wy(y: Float) = y - game.gy / 2f + 0.5f
    private fun wz(z: Float) = z - game.gz + 0.5f

    private fun quad(m: Mesh, a: FloatArray, b: FloatArray, c: FloatArray, e: FloatArray,
                     ca: FloatArray, cb: FloatArray, cc: FloatArray, ce: FloatArray) {
        m.v(a[0], a[1], a[2], ca); m.v(b[0], b[1], b[2], cb); m.v(c[0], c[1], c[2], cc)
        m.v(a[0], a[1], a[2], ca); m.v(c[0], c[1], c[2], cc); m.v(e[0], e[1], e[2], ce)
    }

    private fun line(m: Mesh, x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float, c: FloatArray) {
        m.v(x0, y0, z0, c); m.v(x1, y1, z1, c)
    }

    private fun rect(m: Mesh, x0: Float, y0: Float, x1: Float, y1: Float, c: FloatArray) {
        quad(m, floatArrayOf(x0, y0, 0f), floatArrayOf(x1, y0, 0f), floatArrayOf(x1, y1, 0f), floatArrayOf(x0, y1, 0f), c, c, c, c)
    }

    private fun buildRoom() {
        builtGy = game.gy
        roomTri.clear()
        roomLine.clear()
        val hx = game.gx / 2f
        val hy = game.gy / 2f
        val d = -game.gz.toFloat()
        val walls = arrayOf(
            floatArrayOf(-hx, -hy, -hx, hy), floatArrayOf(hx, hy, hx, -hy),
            floatArrayOf(-hx, hy, hx, hy), floatArrayOf(hx, -hy, -hx, -hy),
        )
        val shade = floatArrayOf(1f, 0.75f, 0.9f, 0.65f)
        for (i in 0..3) {
            val w = walls[i]
            val s = shade[i]
            val t = floatArrayOf(wallTop[0] * s, wallTop[1] * s, wallTop[2] * s, 1f)
            quad(roomTri, floatArrayOf(w[0], w[1], 0f), floatArrayOf(w[2], w[3], 0f),
                floatArrayOf(w[2], w[3], d), floatArrayOf(w[0], w[1], d), t, t, wallBot, wallBot)
        }
        quad(roomTri, floatArrayOf(-hx, -hy, d), floatArrayOf(hx, -hy, d), floatArrayOf(hx, hy, d),
            floatArrayOf(-hx, hy, d), floorC, floorC, floorC, floorC)
        // Surface around the hole, in the plane of the screen
        val big = 80f
        rect(roomTri, -big, -big, -hx, big, rimC)
        rect(roomTri, hx, -big, big, big, rimC)
        rect(roomTri, -hx, hy, hx, big, rimC)
        rect(roomTri, -hx, -big, hx, -hy, rimC)

        for (zi in 0..game.gz) {
            val z = -zi.toFloat()
            line(roomLine, -hx, -hy, z, hx, -hy, z, gridC)
            line(roomLine, hx, -hy, z, hx, hy, z, gridC)
            line(roomLine, hx, hy, z, -hx, hy, z, gridC)
            line(roomLine, -hx, hy, z, -hx, -hy, z, gridC)
        }
        for (i in 0..game.gx) {
            val x = -hx + i
            line(roomLine, x, -hy, 0f, x, -hy, d, gridC)
            line(roomLine, x, hy, 0f, x, hy, d, gridC)
            line(roomLine, x, -hy, d, x, hy, d, gridC)
        }
        for (i in 0..game.gy) {
            val y = -hy + i
            line(roomLine, -hx, y, 0f, -hx, y, d, gridC)
            line(roomLine, hx, y, 0f, hx, y, d, gridC)
            line(roomLine, -hx, y, d, hx, y, d, gridC)
        }
        val e = 0.01f
        line(roomLine, -hx, -hy, e, hx, -hy, e, amber)
        line(roomLine, hx, -hy, e, hx, hy, e, amber)
        line(roomLine, hx, hy, e, -hx, hy, e, amber)
        line(roomLine, -hx, hy, e, -hx, -hy, e, amber)
    }

    private fun buildLanded() {
        landed.clear()
        for (z in 0 until game.gz) for (y in 0 until game.gy) for (x in 0 until game.gx) {
            if (game.grid[game.idx(x, y, z)]) {
                cube(landed, wx(x.toFloat()), wy(y.toFloat()), wz(z.toFloat()), 0.92f, pal[z % pal.size])
            }
        }
    }

    private fun buildPiece() {
        piece.clear()
        pieceLine.clear()
        ghost.clear()
        if (!game.hasPiece) return
        val gz = game.ghostZ().toFloat()
        for (c in game.cells) {
            val x = wx(game.dispX + c[0])
            val y = wy(game.dispY + c[1])
            val z = wz(game.dispZ + c[2])
            cube(piece, x, y, z, 0.92f, pieceC)
            edges(pieceLine, x, y, z, 0.96f, amber)
            edges(ghost, wx((game.px + c[0]).toFloat()), wy((game.py + c[1]).toFloat()), wz(gz + c[2]), 0.96f, ghostC)
        }
    }

    private fun shaded(c: FloatArray, s: Float) = floatArrayOf(c[0] * s, c[1] * s, c[2] * s, c[3])

    private fun cube(m: Mesh, x: Float, y: Float, z: Float, size: Float, c: FloatArray) {
        val h = size / 2
        fun face(p: Array<FloatArray>, s: Float) {
            val col = shaded(c, s)
            quad(m, p[0], p[1], p[2], p[3], col, col, col, col)
        }
        fun p(a: Float, b: Float, d: Float) = floatArrayOf(x + a, y + b, z + d)
        face(arrayOf(p(h, -h, -h), p(h, h, -h), p(h, h, h), p(h, -h, h)), 0.8f)
        face(arrayOf(p(-h, -h, -h), p(-h, -h, h), p(-h, h, h), p(-h, h, -h)), 0.6f)
        face(arrayOf(p(-h, h, -h), p(-h, h, h), p(h, h, h), p(h, h, -h)), 0.9f)
        face(arrayOf(p(-h, -h, -h), p(h, -h, -h), p(h, -h, h), p(-h, -h, h)), 0.7f)
        face(arrayOf(p(-h, -h, h), p(h, -h, h), p(h, h, h), p(-h, h, h)), 1f)
        face(arrayOf(p(-h, -h, -h), p(-h, h, -h), p(h, h, -h), p(h, -h, -h)), 0.4f)
    }

    private fun edges(m: Mesh, x: Float, y: Float, z: Float, size: Float, c: FloatArray) {
        val h = size / 2
        for (i in 0..3) {
            val a = if ((i and 1) == 0) -h else h
            val b = if ((i and 2) == 0) -h else h
            line(m, x - h, y + a, z + b, x + h, y + a, z + b, c)
            line(m, x + a, y - h, z + b, x + a, y + h, z + b, c)
            line(m, x + a, y + b, z - h, x + a, y + b, z + h, c)
        }
    }

    private fun shader(type: Int, src: String): Int {
        val s = glCreateShader(type)
        glShaderSource(s, src)
        glCompileShader(s)
        return s
    }

    companion object {
        const val VS = """
            uniform mat4 uMvp;
            attribute vec3 aPos;
            attribute vec4 aCol;
            varying vec4 vCol;
            void main() { gl_Position = uMvp * vec4(aPos, 1.0); vCol = aCol; }
        """
        const val FS = """
            precision mediump float;
            varying vec4 vCol;
            void main() { gl_FragColor = vCol; }
        """
    }
}
