package com.hwalux.launcher

import android.app.WallpaperColors
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.view.Choreographer
import android.view.SurfaceHolder
import android.hardware.SensorManager

/**
 * Fondo animado "Luz inmersiva". Dibuja el shader LIGHT en el canvas por
 * hardware de la superficie del fondo. Solo anima mientras es visible y
 * limita a ~60 fps para cuidar la batería.
 */
class LightWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = LightEngine()

    inner class LightEngine : Engine(), Choreographer.FrameCallback {
        private val tilt = TiltSensor(this@LightWallpaperService, SensorManager.SENSOR_DELAY_UI)
        private val paint = Paint()
        private var shader: RuntimeShader? = null
        private var visible = false
        private var width = 0
        private var height = 0
        private var page = 0f
        private var lastFrameNanos = 0L
        private var dark = false
        private val light = LightClock()
        private var saver = false
        /** Mientras nada se mueve no se pide ningún cuadro. */
        private fun stir() {
            if (!visible) return
            light.stir()
            Choreographer.getInstance().let { it.removeFrameCallback(this); it.postFrameCallback(this) }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            shader = try { RuntimeShader(Shaders.LIGHT) } catch (_: Throwable) { null }
            paint.shader = shader
            tilt.onWake = { stir() }
            dark = Prefs.isDark(this@LightWallpaperService)
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
            super.onSurfaceChanged(holder, format, w, h)
            width = w
            height = h
            drawFrame()
        }

        override fun onVisibilityChanged(isVisible: Boolean) {
            visible = isVisible
            val choreographer = Choreographer.getInstance()
            if (isVisible) {
                val newDark = Prefs.isDark(this@LightWallpaperService)
                if (newDark != dark) {
                    dark = newDark
                    notifyColorsChanged()
                }
                saver = PowerSave.read(this@LightWallpaperService) || HomeSettings.load(this@LightWallpaperService).saver
                if (!saver) tilt.start()
                light.skip(); stir()
            } else {
                tilt.stop()
                choreographer.removeFrameCallback(this)
            }
        }

        override fun onOffsetsChanged(
            xOffset: Float, yOffset: Float, xOffsetStep: Float, yOffsetStep: Float,
            xPixelOffset: Int, yPixelOffset: Int,
        ) {
            if (page != xOffset) { page = xOffset; stir() }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            visible = false
            tilt.stop()
            Choreographer.getInstance().removeFrameCallback(this)
            super.onSurfaceDestroyed(holder)
        }

        override fun onDestroy() {
            tilt.stop()
            Choreographer.getInstance().removeFrameCallback(this)
            super.onDestroy()
        }

        override fun onComputeColors(): WallpaperColors {
            return if (dark) {
                WallpaperColors(Color.valueOf(0xFF0B1240.toInt()), Color.valueOf(0xFF3A1670.toInt()), null)
            } else {
                WallpaperColors(
                    Color.valueOf(0xFF8FA8F0.toInt()), Color.valueOf(0xFFB38BF5.toInt()), null,
                    WallpaperColors.HINT_SUPPORTS_DARK_TEXT,
                )
            }
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (!visible) return
            if (frameTimeNanos - lastFrameNanos >= 15_000_000L) {
                lastFrameNanos = frameTimeNanos
                drawFrame()
            }
            // Fluido al inclinar o pasar de página, despacio en reposo y nada en calma.
            if (tilt.gliding) light.stir()
            if (tilt.gliding || light.fresh) Choreographer.getInstance().postFrameCallback(this)
            else if (!light.still) Choreographer.getInstance().postFrameCallbackDelayed(this, 80L)
            tilt.rest(!tilt.gliding && light.still)
        }

        private fun drawFrame() {
            val s = shader ?: return
            tilt.advance()
            if (width == 0 || height == 0) return
            val holder = surfaceHolder
            val canvas = try { holder.lockHardwareCanvas() } catch (_: Throwable) { null } ?: return
            try {
                s.setFloatUniform("iResolution", width.toFloat(), height.toFloat())
                s.setFloatUniform("iTime", light.step(saver))
                s.setFloatUniform("iTilt", tilt.x, tilt.y)
                s.setFloatUniform("iPage", page)
                s.setFloatUniform("iDark", if (dark) 1f else 0f)
                Palettes.apply(s, Palettes.index(applicationContext), dark)
                canvas.drawPaint(paint)
            } finally {
                holder.unlockCanvasAndPost(canvas)
            }
        }
    }
}
