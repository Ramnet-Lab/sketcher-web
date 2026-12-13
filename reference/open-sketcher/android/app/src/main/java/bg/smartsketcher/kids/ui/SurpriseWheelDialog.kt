package bg.smartsketcher.kids.ui

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import bg.smartsketcher.kids.drawing.CatalogItem
import bg.smartsketcher.kids.drawing.CustomDrawingStore
import bg.smartsketcher.kids.drawing.DrawingActivity
import bg.smartsketcher.kids.drawing.PastelkiSvgRenderer
import bg.smartsketcher.kids.drawing.SurprisePicker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

@Composable
fun SurpriseWheelDialog(
    language: AppLanguage,
    strings: AppStrings,
    categoryItems: List<CatalogItem>,
    allItems: List<CatalogItem>,
    bundledMap: Map<String, DrawingActivity>,
    customStore: CustomDrawingStore,
    soundFeedback: SoundFeedback,
    onDismiss: () -> Unit,
    onPickWinner: (CatalogItem) -> Unit,
) {
    val context = LocalContext.current
    val rotation = remember { Animatable(0f) }
    var spinTrigger by remember { mutableIntStateOf(1) }
    var isSpinning by remember { mutableStateOf(true) }
    var winner by remember { mutableStateOf<CatalogItem?>(null) }

    LaunchedEffect(spinTrigger) {
        isSpinning = true
        val chosen = SurprisePicker.pickNext(
            categoryPool = categoryItems,
            allPool = allItems,
            lastPickedId = winner?.id,
            idOf = { it.id },
        )
        val extraTurns = 4 + Random.nextInt(3)
        val targetAngle = rotation.value + extraTurns * 360f + Random.nextFloat() * 360f

        // Gentle decelerating tick sound effects while spinning
        val tickJob = launch {
            val delays = listOf(110L, 120L, 140L, 170L, 210L, 260L, 320L, 380L)
            for (d in delays) {
                soundFeedback.playWheelTick()
                delay(d)
            }
        }

        rotation.animateTo(
            targetValue = targetAngle,
            animationSpec = tween(durationMillis = 1950, easing = FastOutSlowInEasing),
        )
        tickJob.cancel()
        winner = chosen
        isSpinning = false
        if (chosen != null) {
            soundFeedback.playCelebration()
        }
    }

    val winnerBmp by produceState<Bitmap?>(initialValue = null, key1 = winner?.id) {
        val item = winner
        value = if (item == null) {
            null
        } else {
            withContext(Dispatchers.IO) {
                when (item.kind) {
                    CatalogItem.Kind.BUNDLED_VECTOR -> bundledMap[item.id]?.colorGuideBitmap ?: bundledMap[item.id]?.thumbnail
                    CatalogItem.Kind.PASTELKI_SVG -> {
                        val path = item.assetPath
                        val svg = path?.let {
                            runCatching { context.assets.open(it).bufferedReader(Charsets.UTF_8).use { r -> r.readText() } }.getOrNull()
                        }
                        if (svg != null) {
                            PastelkiSvgRenderer.renderColorGuideFromSvg(svg)
                        } else {
                            PastelkiSvgRenderer.getOrRenderThumbnail(context, item)
                        }
                    }
                    CatalogItem.Kind.CUSTOM_LOCAL -> item.customDirId?.let { customStore.loadThumbnail(it) }
                }
            }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            shape = RoundedCornerShape(26.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFBF5)),
            border = BorderStroke(3.dp, Color(0xFFFFB300)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    strings.surpriseTitle,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color(0xFFE65100),
                    textAlign = TextAlign.Center,
                )

                if (isSpinning || winner == null) {
                    // Animated 8-slice rainbow wheel + top pointer triangle
                    Box(
                        modifier = Modifier.size(210.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        val sliceColors = remember {
                            listOf(
                                Color(0xFFEF5350),
                                Color(0xFFFFA726),
                                Color(0xFFFFEE58),
                                Color(0xFF66BB6A),
                                Color(0xFF26C6DA),
                                Color(0xFF42A5F5),
                                Color(0xFFAB47BC),
                                Color(0xFFEC407A),
                            )
                        }
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val diameter = size.minDimension - 18.dp.toPx()
                            val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f + 6.dp.toPx())
                            val arcSize = Size(diameter, diameter)
                            val sweep = 360f / sliceColors.size
                            val wheelCenter = Offset(topLeft.x + diameter / 2f, topLeft.y + diameter / 2f)

                            rotate(degrees = rotation.value, pivot = wheelCenter) {
                                for (i in sliceColors.indices) {
                                    drawArc(
                                        color = sliceColors[i],
                                        startAngle = i * sweep,
                                        sweepAngle = sweep,
                                        useCenter = true,
                                        topLeft = topLeft,
                                        size = arcSize,
                                    )
                                }
                                drawCircle(
                                    color = Color.White,
                                    radius = diameter * 0.14f,
                                    center = wheelCenter,
                                )
                                drawCircle(
                                    color = Color(0xFFFFB300),
                                    radius = diameter * 0.08f,
                                    center = wheelCenter,
                                )
                            }

                            // Top pointer triangle
                            val ptrW = 14.dp.toPx()
                            val ptrH = 22.dp.toPx()
                            val ptrPath = Path().apply {
                                moveTo(size.width / 2f, ptrH)
                                lineTo(size.width / 2f - ptrW, 2.dp.toPx())
                                lineTo(size.width / 2f + ptrW, 2.dp.toPx())
                                close()
                            }
                            drawPath(ptrPath, color = Color(0xFF4A148C))
                        }
                    }

                    Text(
                        strings.surpriseSpinning,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF6A1B9A),
                    )
                } else {
                    val item = winner!!
                    Text(
                        strings.surpriseWinnerPrefix,
                        fontSize = 14.sp,
                        color = Color(0xFF6D4C41),
                    )
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(2.dp, Color(0xFFFFCC80)),
                        colors = CardDefaults.cardColors(containerColor = Color.White),
                        modifier = Modifier
                            .fillMaxWidth(0.85f)
                            .aspectRatio(160f / 128f),
                    ) {
                        Box(
                            modifier = Modifier.fillMaxSize().padding(8.dp).background(Color.White),
                            contentAlignment = Alignment.Center,
                        ) {
                            winnerBmp?.let { bmp ->
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = item.displayTitle(language),
                                    contentScale = ContentScale.Fit,
                                    filterQuality = FilterQuality.None,
                                    modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)),
                                )
                            }
                        }
                    }
                    Text(
                        item.displayTitle(language),
                        fontSize = 22.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color(0xFF4A148C),
                        textAlign = TextAlign.Center,
                    )
                    Button(
                        onClick = { onPickWinner(item) },
                        shape = RoundedCornerShape(18.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF66BB6A)),
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                    ) {
                        Text(strings.surpriseDrawBtn, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(strings.btnClose)
                    }
                    Button(
                        enabled = !isSpinning,
                        onClick = { spinTrigger++ },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF8F00)),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(strings.surpriseSpinAgainBtn, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
