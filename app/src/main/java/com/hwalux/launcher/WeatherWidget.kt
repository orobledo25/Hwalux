package com.hwalux.launcher

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews

/**
 * Widget de clima de 2×2 con los mismos datos que el reloj. Es un widget de Android normal: sale en
 * el selector, se apila y se arrastra como los demás. Tocarlo abre la app de clima del teléfono.
 */
class WeatherWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, awm: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        update(ctx, true) { pending.finish() }
        Weather.refreshIfNeeded(ctx, Runnable { })
    }

    companion object {
        private const val HUAWEI_WEATHER = "com.huawei.android.totemweather"
        /** Lo último que se mostró: si nada ha cambiado no se repite. */
        @Volatile private var shown = ""

        private fun ids(ctx: Context): IntArray = try {
            AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, WeatherWidget::class.java))
        } catch (_: Throwable) { IntArray(0) }

        fun placed(ctx: Context) = ids(ctx).isNotEmpty()

        /** Pone al día los widgets colocados, en segundo plano. */
        fun update(context: Context, force: Boolean = false, done: () -> Unit = {}) {
            val ctx = context.applicationContext
            Thread {
                try {
                    val key = "${System.currentTimeMillis() / 600000L} ${Weather.updatedAt(ctx)} ${place(ctx)}"
                    if (force || key != shown) {
                        val ids = ids(ctx)
                        if (ids.isNotEmpty()) { AppWidgetManager.getInstance(ctx).updateAppWidget(ids, views(ctx, Weather.latest(ctx))); shown = key }
                    }
                } catch (t: Throwable) { Log.e("Hwalux", "Widget de clima", t) }
                done()
            }.start()
        }

        private fun place(ctx: Context): String =
            (if (Weather.manual(ctx)) Weather.cityName(ctx) else Weather.zoneName(ctx))?.substringBefore(',')?.trim().orEmpty().ifEmpty { L("Clima", "Weather") }

        // Se compila sin clase R: los recursos se buscan por nombre.
        private fun id(ctx: Context, type: String, name: String) = ctx.resources.getIdentifier(name, type, "com.hwalux.launcher")

        private fun icon(ctx: Context, symbol: String, dp: Float): Bitmap {
            val px = (dp * ctx.resources.displayMetrics.density).toInt()
            val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
            WeatherIcon.draw(Canvas(b), symbol, px / 2f, px / 2f, px * 0.82f)
            return b
        }

        private fun views(ctx: Context, now: Weather.Now?): RemoteViews {
            val v = RemoteViews(ctx.packageName, id(ctx, "layout", "weather_widget"))
            fun i(name: String) = id(ctx, "id", name)
            v.setTextViewText(i("w_city"), place(ctx))
            v.setViewVisibility(i("w_icon"), if (now != null) View.VISIBLE else View.GONE)
            if (now == null) {
                v.setTextViewText(i("w_temp"), "--°")
                v.setTextViewText(i("w_state"), if (!Weather.manual(ctx) && !Weather.hasPermission(ctx)) L("Falta la ubicación", "Location needed") else L("Sin datos", "No data"))
            } else {
                v.setTextViewText(i("w_temp"), Weather.degrees(now.tempC))
                v.setImageViewBitmap(i("w_icon"), icon(ctx, now.symbol, 30f))
                v.setTextViewText(i("w_state"), Weather.describe(now.symbol))
            }
            val open = (if (now != null) ctx.packageManager.getLaunchIntentForPackage(HUAWEI_WEATHER) else null) ?: Intent(ctx, HomeSettingsActivity::class.java)
            v.setOnClickPendingIntent(i("w_root"), PendingIntent.getActivity(ctx, if (now != null) 1 else 2, open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            return v
        }

        /** Muestra para el selector de widgets, con el tiempo de ahora si se sabe. */
        fun preview(ctx: Context): Drawable? = try {
            val now = try { Weather.latest(ctx) } catch (_: Throwable) { null }
            val v = views(ctx, now ?: Weather.Now(24, "partlycloudy_day")).apply(ctx, FrameLayout(ctx))
            val s = (148 * ctx.resources.displayMetrics.density).toInt()
            v.measure(View.MeasureSpec.makeMeasureSpec(s, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(s, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, s, s)
            val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(b))
            BitmapDrawable(ctx.resources, b)
        } catch (t: Throwable) { Log.e("Hwalux", "Muestra del clima", t); null }
    }
}
