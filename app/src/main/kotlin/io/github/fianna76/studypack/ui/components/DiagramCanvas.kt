package io.github.fianna76.studypack.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.fianna76.studypack.R
import io.github.fianna76.studypack.quiz.Diagram
import io.github.fianna76.studypack.quiz.DiagramColor
import io.github.fianna76.studypack.quiz.DiagramScene
import io.github.fianna76.studypack.quiz.Diagrams
import io.github.fianna76.studypack.quiz.Emphasis
import io.github.fianna76.studypack.quiz.Pt

/** The palette names mapped to colours that read on a light or dark background. */
private class DiagramPalette(val ink: Color, val background: Color, val dark: Boolean) {
    fun of(c: DiagramColor): Color = when (c) {
        DiagramColor.INK -> ink
        DiagramColor.BLUE -> if (dark) Color(0xFF63B3ED) else Color(0xFF2B6CB0)
        DiagramColor.RED -> if (dark) Color(0xFFFC8181) else Color(0xFFC53030)
        DiagramColor.GREEN -> if (dark) Color(0xFF68D391) else Color(0xFF2F855A)
        DiagramColor.ORANGE -> if (dark) Color(0xFFF6AD55) else Color(0xFFC05621)
        DiagramColor.PURPLE -> if (dark) Color(0xFFB794F4) else Color(0xFF6B46C1)
        DiagramColor.GREY -> if (dark) Color(0xFFA0AEC0) else Color(0xFF718096)
        DiagramColor.AXIS -> ink.copy(alpha = 0.45f)
        DiagramColor.TICK -> ink.copy(alpha = 0.7f)
        DiagramColor.GRID -> ink.copy(alpha = 0.12f)
        DiagramColor.BACKGROUND -> background
    }

    /** A highlighter-pen glow behind highlighted elements. */
    val highlight: Color = if (dark) Color(0x80F6E05E) else Color(0x80F6C343)
}

private const val DIM_ALPHA = 0.4f
private const val TINT_ALPHA = 0.15f

/**
 * Draws [diagram] keeping its proportions: as large as [modifier] allows (add `fillMaxWidth()` to fill the width). Colours follow the
 * theme; [background] is what it sits on (label halos and hollow markers use it). Screen readers
 * read [description], the diagram's alt text by default.
 */
@Composable
fun DiagramCanvas(
    diagram: Diagram,
    modifier: Modifier = Modifier,
    background: Color = MaterialTheme.colorScheme.surface,
    description: String? = diagram.alt,
) {
    val scene = remember(diagram) { DiagramScene.layout(diagram) }
    val images = remember(scene) { decodeImages(scene) }
    val ink = MaterialTheme.colorScheme.onSurface
    val palette = remember(ink, background) { DiagramPalette(ink, background, dark = background.luminance() < 0.4f) }
    val measurer = rememberTextMeasurer(cacheSize = 64)
    val label = description?.let { stringResource(R.string.diagram_description, it) }
    Canvas(
        modifier
            .aspectRatio((scene.width / scene.height).toFloat().coerceIn(0.25f, 6f))
            .semantics {
                if (label != null) contentDescription = label
                role = Role.Image
            },
    ) {
        drawScene(scene, palette, measurer, images)
    }
}

/** The scene's embedded pictures, decoded once per data URI. One that can't be decoded is left out. */
private fun decodeImages(scene: DiagramScene): Map<String, ImageBitmap> =
    scene.shapes.filterIsInstance<DiagramScene.Image>().map { it.src }.distinct().mapNotNull { src ->
        val bytes = Diagrams.imageBytes(src) ?: return@mapNotNull null
        runCatching { android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
            .getOrNull()?.let { src to it }
    }.toMap()

private fun DrawScope.drawScene(
    scene: DiagramScene,
    palette: DiagramPalette,
    measurer: TextMeasurer,
    images: Map<String, ImageBitmap> = emptyMap(),
) {
    val k = (size.width / scene.width).toFloat()
    fun o(p: Pt) = Offset((p.x * k).toFloat(), (p.y * k).toFloat())
    val plot = scene.plot
    for (shape in scene.shapes) {
        if (shape.clipped && plot != null) {
            clipRect(
                left = (plot.left * k).toFloat(),
                top = (plot.top * k).toFloat(),
                right = ((plot.left + plot.width) * k).toFloat(),
                bottom = ((plot.top + plot.height) * k).toFloat(),
            ) { drawShape(shape, palette, measurer, k, ::o, images) }
        } else {
            drawShape(shape, palette, measurer, k, ::o, images)
        }
    }
}

private fun DrawScope.drawShape(
    shape: DiagramScene.Shape,
    palette: DiagramPalette,
    measurer: TextMeasurer,
    k: Float,
    o: (Pt) -> Offset,
    images: Map<String, ImageBitmap>,
) {
    val alpha = if (shape.emphasis == Emphasis.DIM) DIM_ALPHA else 1f
    val lit = shape.emphasis == Emphasis.HIGHLIGHT
    fun stroke(width: Double, dash: Boolean, extra: Float = 0f) = Stroke(
        width = (width * k).toFloat() * (if (lit) 1.8f else 1f) + extra,
        join = StrokeJoin.Round,
        pathEffect = if (dash) PathEffect.dashPathEffect(floatArrayOf(5 * k, 3 * k)) else null,
    )
    fun fillColor(c: DiagramColor, solid: Boolean) = palette.of(c).let { if (solid) it else it.copy(alpha = it.alpha * if (lit) 0.3f else TINT_ALPHA) }
    val glow = 7.dp.toPx()

    when (shape) {
        is DiagramScene.Poly -> {
            val path = Path().apply {
                shape.points.forEachIndexed { i, p -> o(p).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } }
                if (shape.closed) close()
            }
            if (lit) drawPath(path, palette.highlight, style = if (shape.stroke != null) stroke(shape.width, false, glow) else Stroke(glow, join = StrokeJoin.Round))
            shape.fill?.let { drawPath(path, fillColor(it, shape.solid), alpha = alpha, style = Fill) }
            shape.stroke?.let { drawPath(path, palette.of(it), alpha = alpha, style = stroke(shape.width, shape.dash)) }
        }
        is DiagramScene.Circle -> {
            val c = o(shape.center)
            val r = (shape.r * k).toFloat()
            if (lit) drawCircle(palette.highlight, r, c, style = Stroke(glow + (shape.width * k).toFloat()))
            shape.fill?.let { drawCircle(fillColor(it, shape.solid), r, c, alpha = alpha) }
            shape.stroke?.let { drawCircle(palette.of(it), r, c, alpha = alpha, style = stroke(shape.width, shape.dash)) }
        }
        is DiagramScene.Box -> {
            val topLeft = Offset((shape.rect.left * k).toFloat(), (shape.rect.top * k).toFloat())
            val size = Size((shape.rect.width * k).toFloat(), (shape.rect.height * k).toFloat())
            val corner = CornerRadius((shape.cornerRadius * k).toFloat())
            if (lit) drawRoundRect(palette.highlight, topLeft, size, corner, style = Stroke(glow + (shape.width * k).toFloat()))
            shape.fill?.let { drawRoundRect(fillColor(it, shape.solid), topLeft, size, corner, alpha = alpha) }
            drawRoundRect(palette.of(shape.stroke), topLeft, size, corner, alpha = alpha, style = stroke(shape.width, shape.dash))
        }
        is DiagramScene.Image -> {
            val topLeft = Offset((shape.rect.left * k).toFloat(), (shape.rect.top * k).toFloat())
            val box = Size((shape.rect.width * k).toFloat(), (shape.rect.height * k).toFloat())
            val image = images[shape.src]
            if (lit) drawRect(palette.highlight, topLeft, box, style = Stroke(glow))
            if (image == null) {
                drawRect(palette.of(DiagramColor.GREY), topLeft, box, alpha = alpha, style = stroke(1.0, true))
            } else {
                drawImage(
                    image,
                    dstOffset = androidx.compose.ui.unit.IntOffset(topLeft.x.toInt(), topLeft.y.toInt()),
                    dstSize = androidx.compose.ui.unit.IntSize(box.width.toInt(), box.height.toInt()),
                    alpha = alpha,
                    filterQuality = FilterQuality.Medium,
                )
            }
        }
        is DiagramScene.Label -> {
            val style = TextStyle(
                fontSize = (shape.fontSize * k).toFloat().toSp(),
                fontStyle = if (shape.italic) FontStyle.Italic else FontStyle.Normal,
                fontWeight = if (lit) FontWeight.Bold else FontWeight.Normal,
            )
            val layout = measurer.measure(shape.text, style, softWrap = false)
            val w = layout.size.width
            val h = layout.size.height
            val at = o(shape.at)
            val x = when (shape.anchor) {
                DiagramScene.Anchor.START -> at.x
                DiagramScene.Anchor.MIDDLE -> at.x - w / 2f
                DiagramScene.Anchor.END -> at.x - w
            }
            val y = when (shape.baseline) {
                DiagramScene.Baseline.MIDDLE -> at.y - h / 2f
                DiagramScene.Baseline.BOTTOM -> at.y - h
            }
            val topLeft = Offset(x, y)
            if (lit) {
                drawRoundRect(palette.highlight, Offset(x - 2.dp.toPx(), y), Size(w + 4.dp.toPx(), h.toFloat()), CornerRadius(3.dp.toPx()))
            } else {
                // A halo in the background colour keeps labels readable over lines.
                drawText(layout, palette.background, topLeft, alpha = alpha, drawStyle = Stroke(width = 3 * k, join = StrokeJoin.Round))
            }
            // Fill must be explicit: a layout keeps the draw style of its last drawText call.
            drawText(layout, palette.of(shape.color), topLeft, alpha = alpha, drawStyle = Fill)
        }
    }
}

/** A diagram in a quiz: drawn full width with its title (if [showTitle]) under it and a button to open it full screen. */
@Composable
fun QuizDiagram(diagram: Diagram, modifier: Modifier = Modifier, showTitle: Boolean = true) {
    var expanded by remember { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = MaterialTheme.shapes.medium,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 4.dp)) {
            DiagramCanvas(
                diagram,
                background = MaterialTheme.colorScheme.surfaceContainerLowest,
                modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (showTitle) diagram.title else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                )
                IconButton(onClick = { expanded = true }) {
                    Icon(painterResource(R.drawable.ic_open_in_full), contentDescription = stringResource(R.string.diagram_enlarge))
                }
            }
        }
    }
    if (expanded) DiagramDialog(diagram, showTitle, onDismiss = { expanded = false })
}

/** Full screen: pinch to zoom and drag to pan, double-tap to reset. */
@Composable
fun DiagramDialog(diagram: Diagram, showTitle: Boolean, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, end = 4.dp)) {
                    Text(
                        if (showTitle) diagram.title else "",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.close))
                    }
                }
                var scale by remember { mutableFloatStateOf(1f) }
                var offset by remember { mutableStateOf(Offset.Zero) }
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                scale = (scale * zoom).coerceIn(1f, 6f)
                                offset = if (scale == 1f) Offset.Zero else offset + pan
                            }
                        }
                        .pointerInput(Unit) {
                            detectTapGestures(onDoubleTap = {
                                scale = 1f
                                offset = Offset.Zero
                            })
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    DiagramCanvas(
                        diagram,
                        modifier = Modifier
                            .padding(12.dp)
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = offset.x
                                translationY = offset.y
                            },
                    )
                }
                Column(
                    Modifier
                        .padding(16.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        stringResource(R.string.diagram_zoom_hint),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
