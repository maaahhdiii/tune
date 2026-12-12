package app.tune.music.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import app.tune.music.MainActivity
import app.tune.music.R
import app.tune.music.data.session.SessionManager
import app.tune.music.player.PlayerController
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetEntryPoint {
    fun player(): PlayerController
    fun sessions(): SessionManager
}

private fun entry(context: Context) = EntryPointAccessors.fromApplication(context, WidgetEntryPoint::class.java)

/** Home-screen widget: cover, title, artist and transport buttons. */
class PlayerWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val e = entry(context)
        val state = e.player().state.value
        val song = state.current
        val cover: Bitmap? = song?.coverArt?.let { e.sessions().coverUrl(it, 300) }?.let { url ->
            val r = context.imageLoader.execute(ImageRequest.Builder(context).data(url).allowHardware(false).size(300).build())
            ((r as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap
        }
        val text = ColorProvider(Color(0xFFFFFFFF))
        val muted = ColorProvider(Color(0xFFB3B3B3))

        provideContent {
            Row(
                GlanceModifier.fillMaxSize().background(Color(0xFF202020)).cornerRadius(16.dp).padding(10.dp)
                    .clickable(actionStartActivity<MainActivity>()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(GlanceModifier.size(64.dp).cornerRadius(8.dp).background(Color(0xFF282828)), contentAlignment = Alignment.Center) {
                    if (cover != null) Image(ImageProvider(cover), null, GlanceModifier.size(64.dp).cornerRadius(8.dp))
                    else Image(ImageProvider(R.drawable.ic_launcher_foreground), null, GlanceModifier.size(48.dp))
                }
                Spacer(GlanceModifier.width(12.dp))
                Column(GlanceModifier.defaultWeight()) {
                    Text(song?.title ?: "Nothing playing", maxLines = 1,
                        style = TextStyle(color = text, fontSize = 15.sp, fontWeight = FontWeight.Bold))
                    Text(song?.artist ?: "Open Tune to start", maxLines = 1, style = TextStyle(color = muted, fontSize = 13.sp))
                    Row(GlanceModifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Image(ImageProvider(R.drawable.ic_widget_prev), "Previous",
                            GlanceModifier.size(32.dp).clickable(actionRunCallback<PrevAction>()))
                        Spacer(GlanceModifier.width(16.dp))
                        Image(ImageProvider(if (state.isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play),
                            if (state.isPlaying) "Pause" else "Play",
                            GlanceModifier.size(36.dp).clickable(actionRunCallback<PlayPauseAction>()))
                        Spacer(GlanceModifier.width(16.dp))
                        Image(ImageProvider(R.drawable.ic_widget_next), "Next",
                            GlanceModifier.size(32.dp).clickable(actionRunCallback<NextAction>()))
                    }
                }
            }
        }
    }

    companion object {
        suspend fun refresh(context: Context) {
            if (GlanceAppWidgetManager(context).getGlanceIds(PlayerWidget::class.java).isNotEmpty()) {
                PlayerWidget().updateAll(context)
            }
        }
    }
}

class PlayPauseAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        entry(context).player().togglePlay()
    }
}

class NextAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        entry(context).player().next()
    }
}

class PrevAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        entry(context).player().previous()
    }
}

class PlayerWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = PlayerWidget()
}
