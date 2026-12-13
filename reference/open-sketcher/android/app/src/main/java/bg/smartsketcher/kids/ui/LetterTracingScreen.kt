package bg.smartsketcher.kids.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import bg.smartsketcher.kids.drawing.DrawingActivity
import bg.smartsketcher.kids.drawing.LetterTraceStyle
import bg.smartsketcher.kids.drawing.LetterTracingRenderer
import bg.smartsketcher.kids.drawing.LetterTracingSpec
import bg.smartsketcher.kids.drawing.TracingBorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LetterTracingScreen(
    language: AppLanguage,
    strings: AppStrings,
    onBack: () -> Unit,
    onOpenTracing: (DrawingActivity) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var activeTab by remember { mutableIntStateOf(0) } // 0 = Write My Name, 1 = АБВ / ABC / 123
    var nameInput by remember { mutableStateOf(if (language == AppLanguage.BG) "МАЯ" else "MAYA") }
    var selectedBorder by remember { mutableStateOf(TracingBorder.CROWN) }
    var selectedStyle by remember { mutableStateOf(LetterTraceStyle.DOTTED) }
    var alphabetSubTab by remember { mutableIntStateOf(if (language == AppLanguage.BG) 0 else 1) } // 0=А-Я, 1=A-Z, 2=123

    val sanitizedPreview = remember(nameInput) { LetterTracingSpec.sanitizeText(nameInput) }
    val previewBitmap by produceState<android.graphics.Bitmap?>(
        initialValue = null,
        key1 = sanitizedPreview,
        key2 = selectedBorder,
        key3 = selectedStyle,
    ) {
        value = if (sanitizedPreview.isEmpty()) {
            null
        } else {
            withContext(Dispatchers.Default) {
                LetterTracingRenderer.createTracingActivity(
                    rawText = sanitizedPreview,
                    border = selectedBorder,
                    style = selectedStyle,
                )?.steps?.lastOrNull()?.bitmap
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(strings.lettersTitle, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = strings.btnBack)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFFE0F2F1),
                    titleContentColor = Color(0xFF004D40),
                ),
            )
        },
        containerColor = Color(0xFFFFFBF5),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Mode selector tabs
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = activeTab == 0,
                    onClick = { activeTab = 0 },
                    label = { Text(strings.lettersTabName, fontWeight = FontWeight.Bold, fontSize = 14.sp) },
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = activeTab == 1,
                    onClick = { activeTab = 1 },
                    label = { Text(strings.lettersTabAbc, fontWeight = FontWeight.Bold, fontSize = 14.sp) },
                    modifier = Modifier.weight(1f),
                )
            }

            // Shared Border & Trace Style pickers
            Text(strings.lettersBorderLabel, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = Color(0xFF00695C))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (border in TracingBorder.entries) {
                    val label = if (language == AppLanguage.BG) border.labelBg else border.labelEn
                    FilterChip(
                        selected = selectedBorder == border,
                        onClick = { selectedBorder = border },
                        label = { Text("${border.emoji} $label", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(strings.lettersStyleLabel, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = Color(0xFF00695C))
                for (style in LetterTraceStyle.entries) {
                    val label = if (language == AppLanguage.BG) style.labelBg else style.labelEn
                    FilterChip(
                        selected = selectedStyle == style,
                        onClick = { selectedStyle = style },
                        label = { Text(label, fontSize = 13.sp) },
                    )
                }
            }

            if (activeTab == 0) {
                // TAB 1: WRITE MY NAME
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { if (it.length <= 12) nameInput = it },
                        label = { Text(strings.lettersNameLabel) },
                        placeholder = { Text(strings.lettersNamePlaceholder) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    // Quick-tap preset words
                    Text(strings.lettersQuickWordsLabel, fontSize = 12.sp, color = Color(0xFF5D4037))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val presets = if (language == AppLanguage.BG) {
                            LetterTracingSpec.PRESET_WORDS_BG
                        } else {
                            LetterTracingSpec.PRESET_WORDS_EN
                        }
                        for (word in presets) {
                            FilterChip(
                                selected = sanitizedPreview == word,
                                onClick = { nameInput = word },
                                label = { Text(word, fontWeight = FontWeight.Bold) },
                            )
                        }
                    }

                    // Live 160x128 projector preview card
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(2.dp, Color(0xFF80CBC4)),
                        colors = CardDefaults.cardColors(containerColor = Color.White),
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(160f / 128f),
                    ) {
                        Box(
                            modifier = Modifier.fillMaxSize().padding(8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            val bmp = previewBitmap
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = sanitizedPreview,
                                    contentScale = ContentScale.Fit,
                                    filterQuality = FilterQuality.None,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                Text(
                                    strings.lettersNamePlaceholder,
                                    color = Color.Gray,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }

                    Button(
                        enabled = sanitizedPreview.isNotEmpty(),
                        onClick = {
                            scope.launch {
                                val activity = withContext(Dispatchers.Default) {
                                    LetterTracingRenderer.createTracingActivity(
                                        rawText = sanitizedPreview,
                                        border = selectedBorder,
                                        style = selectedStyle,
                                    )
                                }
                                if (activity != null) onOpenTracing(activity)
                            }
                        },
                        shape = RoundedCornerShape(18.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00897B)),
                        modifier = Modifier.fillMaxWidth().height(58.dp),
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(26.dp))
                        Spacer(Modifier.size(8.dp))
                        Text(strings.lettersProjectBtn, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    }
                }
            } else {
                // TAB 2: АБВ / ABC / 123 QUICK-TAP GRID
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = alphabetSubTab == 0,
                        onClick = { alphabetSubTab = 0 },
                        label = { Text("🇧🇬 А–Я", fontWeight = FontWeight.Bold) },
                    )
                    FilterChip(
                        selected = alphabetSubTab == 1,
                        onClick = { alphabetSubTab = 1 },
                        label = { Text("🇬🇧 A–Z", fontWeight = FontWeight.Bold) },
                    )
                    FilterChip(
                        selected = alphabetSubTab == 2,
                        onClick = { alphabetSubTab = 2 },
                        label = { Text("🔢 1–0", fontWeight = FontWeight.Bold) },
                    )
                }

                Text(strings.lettersTapHint, fontSize = 13.sp, color = Color(0xFF5D4037))

                val glyphs = when (alphabetSubTab) {
                    0 -> LetterTracingSpec.CYRILLIC_ALPHABET
                    1 -> LetterTracingSpec.LATIN_ALPHABET
                    else -> LetterTracingSpec.DIGITS
                }

                val tileColors = listOf(
                    Color(0xFFFFEBEE),
                    Color(0xFFE3F2FD),
                    Color(0xFFE8F5E9),
                    Color(0xFFFFF8E1),
                    Color(0xFFF3E5F5),
                    Color(0xFFE0F7FA),
                )

                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 68.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    items(glyphs, key = { it }) { glyph ->
                        val bgColor = tileColors[glyph.hashCode().and(0x7fffffff) % tileColors.size]
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = bgColor),
                            border = BorderStroke(1.5.dp, Color(0xFF80CBC4)),
                            modifier = Modifier
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(16.dp))
                                .clickable {
                                    scope.launch {
                                        val act = withContext(Dispatchers.Default) {
                                            LetterTracingRenderer.createTracingActivity(
                                                rawText = glyph,
                                                border = selectedBorder,
                                                style = selectedStyle,
                                            )
                                        }
                                        if (act != null) onOpenTracing(act)
                                    }
                                },
                        ) {
                            Box(modifier = Modifier.fillMaxSize().background(bgColor), contentAlignment = Alignment.Center) {
                                Text(
                                    text = glyph,
                                    fontSize = 30.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = Color(0xFF004D40),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
