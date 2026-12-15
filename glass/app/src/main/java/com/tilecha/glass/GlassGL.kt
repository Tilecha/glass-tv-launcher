package com.tilecha.glass

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Optical liquid glass, rendered by the GPU but "baked".
 *
 * The wallpaper is uploaded once to an offscreen OpenGL ES context and blurred
 * with a proper Gaussian. For every glass tile the GPU renders its real look at
 * its real place on screen: the backdrop refracted by the lens-shaped edge,
 * slight chromatic dispersion, fresnel rim light from the top-left, frost and
 * the app colour glow. The result is a bitmap the tile simply draws, so the UI
 * itself stays as light as a plain view tree (no extra surface to composite,
 * which is what made the live version stutter on this TV chip).
 */
object GlassGL {
    var active = false
    val tiles = LinkedHashSet<Tile>()
    var ownerRoot: android.view.View? = null

    class Req(val x: Float, val y: Float, val w: Int, val h: Int, val r: Float, val tint: Int,
              val glow: Int, val focus: Float, val s: Float, val cb: (Bitmap?) -> Unit)

    private var thread: HandlerThread? = null
    private var gl: Handler? = null
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var sceneGen = 0
    @Volatile var ready = false

    private var dpy: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surf: EGLSurface = EGL14.EGL_NO_SURFACE
    private var progBlur = 0; private var progPanel = 0
    private var sceneTex = 0
    private val fbo = IntArray(3); private val fboTex = IntArray(3)
    private var sw = 1; private var sh = 1; private var qw = 1; private var qh = 1; private var hw = 1; private var hh = 1
    private var outFbo = 0; private var outTex = 0; private var outW = 0; private var outH = 0
    private lateinit var quad: FloatBuffer
    private val pq: FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    private fun handler(): Handler {
        gl?.let { return it }
        val t = HandlerThread("glass-gl").apply { start() }
        thread = t
        return Handler(t.looper).also { gl = it; it.post { initEgl() } }
    }

    /** New wallpaper: re-blur on the GPU, then every tile re-bakes. */
    fun setScene(b: Bitmap, onReady: () -> Unit) {
        val gen = ++sceneGen
        val copy = b.copy(Bitmap.Config.ARGB_8888, false)
        handler().post {
            try { uploadScene(copy); ready = true; android.util.Log.i("GlassGL", "scene ready ${sw}x${sh}") } catch (e: Throwable) { ready = false; android.util.Log.e("GlassGL", "scene", e) }
            copy.recycle()
            if (gen == sceneGen) ui.post(onReady)
        }
    }

    fun bake(r: Req) {
        val gen = sceneGen
        handler().post {
            if (!ready || gen != sceneGen) { android.util.Log.w("GlassGL", "skip ready=$ready"); ui.post { r.cb(null) }; return@post }
            val bmp = try { render(r) } catch (e: Throwable) { android.util.Log.e("GlassGL", "render", e); null }
            ui.post { r.cb(bmp) }
        }
    }

    // ---------------- GL thread ----------------
    private fun initEgl() { try { initEgl0() } catch (e: Throwable) { android.util.Log.e("GlassGL", "egl", e) } }
    private fun initEgl0() {
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2); EGL14.eglInitialize(dpy, v, 0, v, 1)
        val attrs = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE)
        val cfg = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        EGL14.eglChooseConfig(dpy, attrs, 0, cfg, 0, 1, n, 0)
        ctx = EGL14.eglCreateContext(dpy, cfg[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        surf = EGL14.eglCreatePbufferSurface(dpy, cfg[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(dpy, surf, surf, ctx)
        quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        quad.put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0)
        progBlur = program(VS_FULL, FS_BLUR)
        progPanel = program(VS_PANEL, FS_PANEL)
    }

    private fun texParams() {
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun uploadScene(b: Bitmap) {
        sw = b.width; sh = b.height
        hw = maxOf(2, sw / 2); hh = maxOf(2, sh / 2); qw = maxOf(2, sw / 4); qh = maxOf(2, sh / 4)
        if (sceneTex == 0) { val t = IntArray(1); GLES20.glGenTextures(1, t, 0); sceneTex = t[0] }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sceneTex); texParams()
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0)
        if (fbo[0] != 0) { GLES20.glDeleteFramebuffers(3, fbo, 0); GLES20.glDeleteTextures(3, fboTex, 0) }
        GLES20.glGenFramebuffers(3, fbo, 0); GLES20.glGenTextures(3, fboTex, 0)
        for (i in 0..2) {
            val w = if (i == 0) hw else qw; val h = if (i == 0) hh else qh
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex[i]); texParams()
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[i])
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, fboTex[i], 0)
        }
        // the uploaded bitmap has screen row 0 at v=0; FBO row 0 is at v=0 too, so no flips needed
        blur(sceneTex, fbo[0], 0f, 0f, hw, hh)
        blur(fboTex[0], fbo[1], 2f / hw, 0f, qw, qh)
        blur(fboTex[1], fbo[2], 0f, 1f / qh, qw, qh)
        blur(fboTex[2], fbo[1], 1.6f / qw, 0f, qw, qh)
        blur(fboTex[1], fbo[2], 0f, 1.6f / qh, qw, qh)
        blur(fboTex[2], fbo[1], 1.2f / qw, 0f, qw, qh)
        blur(fboTex[1], fbo[2], 0f, 1.2f / qh, qw, qh)
        GLES20.glFinish()
    }

    private fun blur(src: Int, dst: Int, dx: Float, dy: Float, w: Int, h: Int) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, dst); GLES20.glViewport(0, 0, w, h)
        GLES20.glUseProgram(progBlur)
        val a = GLES20.glGetAttribLocation(progBlur, "aPos")
        quad.position(0); GLES20.glVertexAttribPointer(a, 2, GLES20.GL_FLOAT, false, 0, quad); GLES20.glEnableVertexAttribArray(a)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, src)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(progBlur, "uTex"), 0)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(progBlur, "uDir"), dx, dy)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun render(r: Req): Bitmap? {
        val w = r.w; val h = r.h
        if (w < 2 || h < 2) return null
        if (w > outW || h > outH) {
            if (outFbo != 0) { GLES20.glDeleteFramebuffers(1, intArrayOf(outFbo), 0); GLES20.glDeleteTextures(1, intArrayOf(outTex), 0) }
            outW = maxOf(w, outW); outH = maxOf(h, outH)
            val t = IntArray(1); GLES20.glGenTextures(1, t, 0); outTex = t[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, outTex); texParams()
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, outW, outH, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            val f = IntArray(1); GLES20.glGenFramebuffers(1, f, 0); outFbo = f[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outFbo)
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, outTex, 0)
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outFbo)
        GLES20.glViewport(0, 0, w, h)
        GLES20.glClearColor(0f, 0f, 0f, 0f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(progPanel)
        val aPos = GLES20.glGetAttribLocation(progPanel, "aPos")
        val x0 = r.x; val y0 = r.y; val x1 = r.x + w; val y1 = r.y + h
        pq.position(0); pq.put(floatArrayOf(x0, y0, x1, y0, x0, y1, x1, y1)).position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, pq); GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex[2])
        GLES20.glUniform1i(GLES20.glGetUniformLocation(progPanel, "uBlur"), 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex[0])
        GLES20.glUniform1i(GLES20.glGetUniformLocation(progPanel, "uSharp"), 1)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(progPanel, "uScreen"), sw.toFloat(), sh.toFloat())
        GLES20.glUniform1f(GLES20.glGetUniformLocation(progPanel, "uS"), r.s)
        GLES20.glUniform4f(GLES20.glGetUniformLocation(progPanel, "uRect"), r.x, r.y, w.toFloat(), h.toFloat())
        GLES20.glUniform1f(GLES20.glGetUniformLocation(progPanel, "uRad"), r.r)
        GLES20.glUniform4f(GLES20.glGetUniformLocation(progPanel, "uTint"),
            ((r.tint shr 16) and 255) / 255f, ((r.tint shr 8) and 255) / 255f, (r.tint and 255) / 255f, if (r.glow == 2) 0f else 1f)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(progPanel, "uParam"), r.focus, r.glow.toFloat())
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        buf.rewind()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(buf)
        return bmp
    }

    private fun shader(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src); GLES20.glCompileShader(s)
        val ok = IntArray(1); GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("shader: " + GLES20.glGetShaderInfoLog(s))
        return s
    }

    private fun program(vs: String, fs: String): Int {
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        return p
    }

    private const val VS_FULL = """
attribute vec2 aPos; varying vec2 vUv;
void main(){ vUv = aPos*0.5+0.5; gl_Position = vec4(aPos,0.0,1.0); }"""

    // 9-tap Gaussian through linear filtering (5 fetches)
    private const val FS_BLUR = """
precision mediump float; varying vec2 vUv; uniform sampler2D uTex; uniform vec2 uDir;
void main(){
  vec4 c = texture2D(uTex, vUv) * 0.2270270270;
  c += texture2D(uTex, vUv + uDir*1.3846153846) * 0.3162162162;
  c += texture2D(uTex, vUv - uDir*1.3846153846) * 0.3162162162;
  c += texture2D(uTex, vUv + uDir*3.2307692308) * 0.0702702703;
  c += texture2D(uTex, vUv - uDir*3.2307692308) * 0.0702702703;
  gl_FragColor = c;
}"""

    // quad in screen pixels; the tile's top edge lands on FBO row 0, which glReadPixels returns first
    private const val VS_PANEL = """
attribute vec2 aPos; uniform vec4 uRect; varying vec2 vP;
void main(){ vP = aPos; vec2 n = (aPos - uRect.xy) / uRect.zw * 2.0 - 1.0; gl_Position = vec4(n.x, n.y, 0.0, 1.0); }"""

    private const val FS_PANEL = """
precision highp float;
varying vec2 vP;
uniform sampler2D uBlur; uniform sampler2D uSharp; uniform vec2 uScreen; uniform float uS;
uniform vec4 uRect; uniform float uRad; uniform vec4 uTint; uniform vec2 uParam;
float sdf(vec2 p){
  vec2 c = uRect.xy + uRect.zw*0.5; vec2 b = uRect.zw*0.5 - vec2(uRad);
  vec2 q = abs(p - c) - b;
  return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - uRad;
}
void main(){
  float focus = uParam.x;
  vec2 p = vP;
  float d = sdf(p);
  if (d > 0.5) { gl_FragColor = vec4(0.0); return; }
  float aa = clamp(0.5 - d, 0.0, 1.0);
  vec2 e = vec2(1.0, 0.0);
  vec2 n = normalize(vec2(sdf(p+e.xy)-sdf(p-e.xy), sdf(p+e.yx)-sdf(p-e.yx)) + 1e-5);
  float bevel = 20.0*uS + uRad*0.4;
  float t = clamp(-d / bevel, 0.0, 1.0);
  float lens = pow(1.0 - t, 2.0);
  vec2 c = uRect.xy + uRect.zw*0.5;
  // refraction: the rim bends the backdrop inward like a thick lens, the middle magnifies a little
  vec2 off = -n * lens * (16.0*uS) - clamp((p - c) * (0.04 + 0.02*focus), vec2(-10.0*uS), vec2(10.0*uS));
  vec2 uv = (p + off) / uScreen;
  vec2 disp = -n * lens * (3.0*uS) / uScreen;
  vec3 bl, sh;
  bl.r = texture2D(uBlur, uv + disp).r;  sh.r = texture2D(uSharp, uv + disp).r;
  bl.g = texture2D(uBlur, uv).g;         sh.g = texture2D(uSharp, uv).g;
  bl.b = texture2D(uBlur, uv - disp).b;  sh.b = texture2D(uSharp, uv - disp).b;
  // clear glass: mostly the sharp backdrop, a touch of frost toward the rim
  vec3 col = mix(sh, bl, 0.25 + 0.65*lens);
  col = col * (1.03 + 0.08*focus) + vec3(0.012 + 0.04*focus);
  // app colour light
  if (uTint.w > 0.5) {
    vec2 o = uParam.y < 0.5 ? vec2(uRect.x + uRect.z, uRect.y) : vec2(uRect.x, uRect.y + uRect.w*0.5);
    float rr = uParam.y < 0.5 ? uRect.z*1.15 : uRect.z*0.75;
    float g = 1.0 - clamp(length(p - o)/rr, 0.0, 1.0);
    col += uTint.rgb * g*g * (0.22 + 0.18*focus);
  }
  // fresnel rim, lit from the top-left
  vec2 L = normalize(vec2(-0.7, -1.0));
  float rim = pow(1.0 - t, 5.0);
  float lit = max(dot(n, L), 0.0);
  col += vec3(1.0) * rim * (0.18 + 0.60*lit) * (0.8 + 0.6*focus);
  col -= vec3(0.12) * rim * max(dot(n, -L), 0.0);
  float line = 1.0 - smoothstep(0.0, 1.5*uS + 0.8*focus + 0.6, -d);
  col += vec3(0.40 + 0.45*focus) * line * (0.35 + 0.65*lit);
  // top gloss
  float gy = clamp((p.y - uRect.y) / (uRect.w*0.55), 0.0, 1.0);
  col += vec3(0.05) * (1.0 - gy) * (1.0 - gy);
  col = clamp(col, 0.0, 1.0);
  gl_FragColor = vec4(col * aa, aa);
}"""
}
