package cn.roadmeter

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.text.Spanned
import android.widget.TextView
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.MarkwonConfiguration
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.commonmark.node.AbstractVisitor
import org.commonmark.node.Image
import org.commonmark.node.Link
import org.commonmark.node.Node
import org.commonmark.node.Text
import java.net.URI

internal fun releaseNoteLink(tag: String, destination: String): String? = runCatching {
    require(destination.isNotBlank())
    val base = if (destination.startsWith('#')) URI("${ProjectUpdates.releases}/tag/$tag")
        else URI("${ProjectUpdates.repository}/blob/$tag/")
    val url = base.resolve(destination)
    url.toASCIIString().takeIf { url.scheme in setOf("https", "http") && !url.host.isNullOrEmpty() }
}.getOrNull()

@Composable
internal fun ReleaseNotes(notes: String, tag: String) {
    val context = LocalContext.current
    val colors = rc
    val renderer = remember(context, colors, tag) {
        Markwon.builder(context)
            .usePlugin(TablePlugin.create(context))
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureTheme(builder: MarkwonTheme.Builder) {
                    builder.linkColor(colors.green.toArgb())
                        .listItemColor(colors.green.toArgb())
                        .blockQuoteColor(colors.line.toArgb())
                        .codeBackgroundColor(colors.tint.toArgb())
                        .codeBlockBackgroundColor(colors.tint.toArgb())
                        .headingBreakHeight(0)
                        .headingTextSizeMultipliers(floatArrayOf(1.32f, 1.2f, 1.1f, 1f, 1f, 1f))
                }

                override fun configureConfiguration(builder: MarkwonConfiguration.Builder) {
                    builder.linkResolver { view, destination ->
                        val url = releaseNoteLink(tag, destination) ?: return@linkResolver
                        try {
                            view.context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(view.context, "没有可用的浏览器", Toast.LENGTH_SHORT).show()
                        }
                    }
                }

                // Keep the dialog compact and readable while offline. Linked illustrations open on demand.
                override fun beforeRender(node: Node) {
                    node.accept(object : AbstractVisitor() {
                        override fun visit(image: Image) {
                            if (image.parent is Link) {
                                if (image.firstChild == null) image.insertBefore(Text("查看配图"))
                                while (image.firstChild != null) image.insertBefore(image.firstChild)
                                image.unlink()
                                return
                            }
                            val link = Link(image.destination, image.title)
                            while (image.firstChild != null) link.appendChild(image.firstChild)
                            if (link.firstChild == null) link.appendChild(Text("查看配图"))
                            image.insertBefore(link)
                            image.unlink()
                        }
                    })
                }
            }).build()
    }
    val styled by produceState<Spanned?>(initialValue = null, renderer, notes) {
        value = withContext(Dispatchers.Default) { renderer.toMarkdown(notes) }
    }
    val content = styled ?: return
    AndroidView(
        factory = { TextView(it).apply {
            textSize = 15f
            includeFontPadding = false
            setLineSpacing(0f, 1.17f)
        } },
        modifier = Modifier.fillMaxWidth(),
        update = { view ->
            view.setTextColor(colors.ink.toArgb())
            view.setLinkTextColor(colors.green.toArgb())
            if (view.tag !== content) {
                renderer.setParsedMarkdown(view, content)
                view.tag = content
            }
        }
    )
}
