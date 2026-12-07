package com.saki.videocut.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.FirstPage
import androidx.compose.material.icons.automirrored.rounded.LastPage
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.saki.videocut.LocalFile
import com.saki.videocut.R
import com.saki.videocut.media.EditSpec
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * 剪辑页工具分组：图标 + 标题，底部工具栏与工具面板共用同一份定义。
 * 只负责 UI 展示与参数编辑，导出仍然交给 ViewModel 的 Media3 Transformer 链路。
 */
enum class EditorTool(@StringRes val titleRes: Int, val icon: ImageVector) {
  CLIP(R.string.editor_section_clip, Icons.Rounded.ContentCut),
  PICTURE(R.string.editor_section_picture, Icons.Rounded.Crop),
  COLOR(R.string.editor_section_color, Icons.Rounded.Tune),
  SPEED_AUDIO(R.string.editor_section_speed_audio, Icons.Rounded.Speed),
  WATERMARK(R.string.editor_section_watermark, Icons.Rounded.TextFields),
  CONCAT(R.string.editor_section_concat, Icons.AutoMirrored.Rounded.PlaylistAdd)
}

/** 该分组里有没有被改过的参数：工具栏打点、面板标题显示「重置本组」都用它。 */
fun EditorTool.isModified(spec: EditSpec, concatCount: Int): Boolean = when (this) {
  EditorTool.CLIP -> spec.startMs >= 0L || spec.endMs >= 0L
  EditorTool.PICTURE -> spec.cropAspect > 0f ||
    ((spec.rotateDegrees % 360) + 360) % 360 != 0 ||
    spec.flipHorizontal ||
    spec.targetHeight > 0
  EditorTool.COLOR -> spec.brightness != 0f || spec.contrast != 1f || spec.saturation != 1f
  EditorTool.SPEED_AUDIO -> spec.speed != 1f || spec.volume != 1f || spec.mute
  EditorTool.WATERMARK -> spec.watermarkText.isNotEmpty()
  EditorTool.CONCAT -> concatCount > 0
}

/** 把某个分组的参数恢复到默认值。 */
private fun EditSpec.resetFor(tool: EditorTool): EditSpec = when (tool) {
  EditorTool.CLIP -> copy(startMs = -1L, endMs = -1L)
  EditorTool.PICTURE -> copy(cropAspect = 0f, rotateDegrees = 0, flipHorizontal = false, targetHeight = 0)
  EditorTool.COLOR -> copy(brightness = 0f, contrast = 1f, saturation = 1f)
  EditorTool.SPEED_AUDIO -> copy(speed = 1f, volume = 1f, mute = false)
  EditorTool.WATERMARK -> copy(watermarkText = "")
  EditorTool.CONCAT -> this
}

/**
 * 长按连续触发：按下立刻触发一次，按住期间间隔从 [maxDelayMillis] 逐步缩短到 [minDelayMillis]。
 * 思路来自 devhyper/open-video-editor 的 repeatingClickable，这里改成 Composable 扩展，
 * 用 rememberUpdatedState 固定最新回调，避免每次重组都重启手势。
 */
@Composable
fun Modifier.repeatingClickable(
  enabled: Boolean = true,
  maxDelayMillis: Long = 400L,
  minDelayMillis: Long = 40L,
  delayDecayFactor: Float = 0.75f,
  onClick: () -> Unit
): Modifier {
  val current by rememberUpdatedState(onClick)
  return this.pointerInput(enabled) {
    if (!enabled) return@pointerInput
    awaitEachGesture {
      awaitFirstDown(requireUnconsumed = false)
      current()
      var interval = maxDelayMillis
      while (true) {
        // 等手指抬起或取消；超时说明还按着，继续触发一次
        var released = false
        withTimeoutOrNull(interval) {
          waitForUpOrCancellation()
          released = true
        }
        if (released) break
        current()
        interval = (interval * delayDecayFactor).toLong().coerceAtLeast(minDelayMillis)
      }
    }
  }
}

/**
 * 一级工具栏：六个分组入口（图标 + 文字胶囊），选中用主题提示色；有改动的分组打一个小圆点。
 * 时间轴常驻页面，不再需要独立入口；放得下就居中，放不下就横向滚动。
 */
@Composable
fun EditorToolBar(
    selected: EditorTool?,
    modified: Set<EditorTool>,
    onSelect: (EditorTool) -> Unit,
    modifier: Modifier = Modifier
) {
    val tools = EditorTool.values()
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .background(LocalBarColor.current)
            .padding(vertical = 6.dp)
    ) {
        val fits = 108.dp * tools.size <= maxWidth
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (fits) Modifier else Modifier.horizontalScroll(rememberScrollState()))
                .padding(horizontal = 8.dp),
            horizontalArrangement = if (fits) Arrangement.Center else Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically
        ) {
            tools.forEach { t ->
                ToolTab(
                    icon = t.icon,
                    label = stringResource(t.titleRes),
                    selected = t == selected,
                    modified = t in modified,
                    onClick = { onSelect(t) }
                )
            }
        }
    }
}

/**
 * 二级工具栏（剪辑）：返回 / 设为起点 / 设为终点 / 重置选区 / 微调。
 * 只在选中「剪辑」分组时出现，替代原来时间轴下方的三颗胶囊。
 */
@Composable
fun EditorClipBar(
    hasRange: Boolean,
    onSetStart: () -> Unit,
    onSetEnd: () -> Unit,
    onResetRange: () -> Unit,
    onFineTune: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(LocalBarColor.current)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically
    ) {
        ToolTab(
            icon = Icons.Rounded.KeyboardArrowDown,
            label = stringResource(R.string.editor_collapse_panel),
            selected = false,
            modified = false,
            onClick = onBack
        )
        ToolTab(
            icon = Icons.Rounded.FirstPage,
            label = stringResource(R.string.editor_set_start),
            selected = false,
            modified = false,
            onClick = onSetStart
        )
        ToolTab(
            icon = Icons.AutoMirrored.Rounded.LastPage,
            label = stringResource(R.string.editor_set_end),
            selected = false,
            modified = false,
            onClick = onSetEnd
        )
        ToolTab(
            icon = Icons.Rounded.RestartAlt,
            label = stringResource(R.string.editor_reset),
            selected = false,
            modified = false,
            enabled = hasRange,
            onClick = onResetRange
        )
        ToolTab(
            icon = Icons.Rounded.Tune,
            label = stringResource(R.string.editor_fine_tune_short),
            selected = false,
            modified = false,
            onClick = onFineTune
        )
    }
}

@Composable
private fun ToolTab(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    modified: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(50)
    val accent = LocalHintColor.current
    val bg = if (selected) accent else Color.Transparent
    val fgBase = if (selected) onAccentColor(accent) else LocalOnBar.current.copy(alpha = 0.72f)
    val fg = if (enabled) fgBase else fgBase.copy(alpha = 0.35f)
    Row(
        modifier = Modifier
            .padding(horizontal = 4.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, if (selected) Color.Transparent else LocalOnBar.current.copy(alpha = 0.22f), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
        Text(
            text = label,
            color = fg,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            softWrap = false
        )
        if (modified) {
            Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(fg))
        }
    }
}

/**
 * 工具面板：一个大圆角容器 + 标题行（图标 / 标题 / 重置本组）+ 当前分组的内容。
 * 高度由内容决定，超出上限时由外层滚动。
 */
@Composable
fun EditorToolPanel(
  tool: EditorTool,
  spec: EditSpec,
  maxMs: Long,
  positionMs: Long,
  candidates: List<LocalFile>,
  concat: List<File>,
  onSpecChange: (EditSpec) -> Unit,
  onConcatChange: (List<File>) -> Unit,
  onCollapse: () -> Unit,
  modifier: Modifier = Modifier
) {
  val accent = LocalHintColor.current
  val modified = tool.isModified(spec, concat.size)
  Column(
    modifier = modifier
      .fillMaxWidth()
      .padding(horizontal = 12.dp, vertical = 4.dp)
      .clip(RoundedCornerShape(28.dp))
      .background(MaterialTheme.colorScheme.surface.copy(alpha = LocalCardAlpha.current))
      .padding(horizontal = 14.dp, vertical = 10.dp)
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically
    ) {
      Icon(tool.icon, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
      Spacer(modifier = Modifier.width(6.dp))
      Text(
        text = stringResource(tool.titleRes),
        style = MaterialTheme.typography.titleSmall,
        maxLines = 1,
        modifier = Modifier.weight(1f)
      )
      if (modified && tool != EditorTool.CONCAT) {
        ResetPill(onClick = { onSpecChange(spec.resetFor(tool)) })
      }
            CollapseButton(onClick = onCollapse)
    }
    Spacer(modifier = Modifier.height(8.dp))
    when (tool) {
      EditorTool.CLIP -> ClipPanel(spec, maxMs, onSpecChange)
      EditorTool.PICTURE -> PicturePanel(spec, onSpecChange)
      EditorTool.COLOR -> ColorPanel(spec, onSpecChange)
      EditorTool.SPEED_AUDIO -> SpeedAudioPanel(spec, onSpecChange)
      EditorTool.WATERMARK -> WatermarkPanel(spec, onSpecChange)
      EditorTool.CONCAT -> ConcatPanel(candidates, concat, onConcatChange)
    }
  }
}

@Composable
private fun ResetPill(onClick: () -> Unit) {
  val accent = LocalHintColor.current
  Row(
    modifier = Modifier
      .clip(CircleShape)
      .clickable(onClick = onClick)
      .padding(horizontal = 8.dp, vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(4.dp)
  ) {
    Icon(Icons.Rounded.RestartAlt, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
    Text(
      text = stringResource(R.string.editor_reset_group),
      style = MaterialTheme.typography.labelMedium,
      color = accent,
      maxLines = 1
    )
  }
}
@Composable
private fun CollapseButton(onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowDown,
            contentDescription = stringResource(R.string.editor_collapse_panel),
            tint = LocalOnBackground.current.copy(alpha = 0.6f),
            modifier = Modifier.size(20.dp)
        )
    }
}


/** 带默认值的滑杆：改动过才显示数值高亮与单项复位按钮。 */
@Composable
fun TuneSlider(
  label: String,
  value: Float,
  range: ClosedFloatingPointRange<Float>,
  defaultValue: Float,
  valueText: String,
  onChange: (Float) -> Unit,
  modifier: Modifier = Modifier
) {
  val accent = LocalHintColor.current
  val changed = value != defaultValue
  Column(modifier = modifier.fillMaxWidth()) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically
    ) {
      Text(
        text = label,
        style = MaterialTheme.typography.bodyMedium,
        maxLines = 1,
        modifier = Modifier.weight(1f)
      )
      if (changed) {
        Box(
          modifier = Modifier
            .size(24.dp)
            .clip(CircleShape)
            .clickable { onChange(defaultValue) },
          contentAlignment = Alignment.Center
        ) {
          Icon(
            imageVector = Icons.Rounded.RestartAlt,
            contentDescription = stringResource(R.string.editor_reset),
            tint = accent,
            modifier = Modifier.size(15.dp)
          )
        }
      }
      Text(
        text = valueText,
        style = MaterialTheme.typography.labelLarge,
        color = if (changed) accent else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1
      )
    }
    Slider(
      value = value,
      onValueChange = onChange,
      valueRange = range,
      colors = SliderDefaults.colors(
        thumbColor = accent,
        activeTrackColor = accent,
        activeTickColor = onAccentColor(accent),
        inactiveTrackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f),
        inactiveTickColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
      )
    )
  }
}

/** 单选胶囊：选中用提示色底 + 提示色上的可读文字。 */
@Composable
private fun ChoicePill(label: String, selected: Boolean, onClick: () -> Unit) {
  val accent = LocalHintColor.current
  val bg = if (selected) accent else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
  val fg = if (selected) onAccentColor(accent) else MaterialTheme.colorScheme.onSurface
  Box(
    modifier = Modifier
      .clip(RoundedCornerShape(12.dp))
      .background(bg)
      .clickable(onClick = onClick)
      .padding(horizontal = 12.dp, vertical = 7.dp)
  ) {
    Text(
      text = label,
      color = fg,
      style = MaterialTheme.typography.labelLarge,
      maxLines = 1,
      softWrap = false
    )
  }
}

@Composable
private fun PanelLabel(text: String) {
  Text(
    text = text,
    style = MaterialTheme.typography.labelMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    maxLines = 1
  )
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.bodyMedium,
      maxLines = 1,
      modifier = Modifier.weight(1f)
    )
    Switch(checked = checked, onCheckedChange = onChange)
  }
}

// ---------- 剪辑：只做精确微调，起点/终点的粗调交给时间轴 ----------

private const val CLIP_STEP_MS = 100L
private const val CLIP_MIN_GAP_MS = 200L

@Composable
private fun ClipPanel(spec: EditSpec, maxMs: Long, onSpecChange: (EditSpec) -> Unit) {
  val start = spec.startMs.coerceIn(0L, maxMs)
  val end = if (spec.endMs < 0L) maxMs else spec.endMs.coerceIn(0L, maxMs)
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    TimeStepper(
      label = stringResource(R.string.editor_label_start),
      valueText = formatDuration(start),
      minusEnabled = start > 0L,
      plusEnabled = start + CLIP_MIN_GAP_MS < end,
      onMinus = {
        val ms = (start - CLIP_STEP_MS).coerceAtLeast(0L)
        onSpecChange(spec.copy(startMs = if (ms <= 0L) -1L else ms))
      },
      onPlus = {
        onSpecChange(spec.copy(startMs = (start + CLIP_STEP_MS).coerceAtMost(end - CLIP_MIN_GAP_MS)))
      }
    )
    TimeStepper(
      label = stringResource(R.string.editor_label_end),
      valueText = formatDuration(end),
      minusEnabled = end - CLIP_MIN_GAP_MS > start,
      plusEnabled = end < maxMs,
      onMinus = {
        onSpecChange(spec.copy(endMs = (end - CLIP_STEP_MS).coerceAtLeast(start + CLIP_MIN_GAP_MS)))
      },
      onPlus = {
        val ms = (end + CLIP_STEP_MS).coerceAtMost(maxMs)
        onSpecChange(spec.copy(endMs = if (ms >= maxMs) -1L else ms))
      }
    )
    Text(
      text = stringResource(R.string.editor_selection_duration, formatDuration(end - start)),
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Text(
      text = stringResource(R.string.editor_fine_tune),
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
    )
  }
}

@Composable
private fun TimeStepper(
  label: String,
  valueText: String,
  minusEnabled: Boolean,
  plusEnabled: Boolean,
  onMinus: () -> Unit,
  onPlus: () -> Unit
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.bodyMedium,
      maxLines = 1,
      modifier = Modifier.weight(1f)
    )
    StepButton(icon = Icons.Rounded.Remove, enabled = minusEnabled, onClick = onMinus)
    Text(
      text = valueText,
      style = MaterialTheme.typography.labelLarge,
      textAlign = TextAlign.Center,
      maxLines = 1,
      modifier = Modifier.width(72.dp)
    )
    StepButton(icon = Icons.Rounded.Add, enabled = plusEnabled, onClick = onPlus)
  }
}

@Composable
private fun StepButton(icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
  val accent = LocalHintColor.current
  val fg = if (enabled) accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
  Box(
    modifier = Modifier
      .size(34.dp)
      .clip(CircleShape)
      .border(1.dp, fg.copy(alpha = 0.5f), CircleShape)
      .repeatingClickable(enabled = enabled, onClick = onClick),
    contentAlignment = Alignment.Center
  ) {
    Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
  }
}

// ---------- 画面 ----------

@Composable
private fun PicturePanel(spec: EditSpec, onSpecChange: (EditSpec) -> Unit) {
  val ratios = listOf(
    0f to stringResource(R.string.editor_original),
    16f / 9f to "16:9",
    9f / 16f to "9:16",
    1f to "1:1",
    4f / 3f to "4:3"
  )
  val heights = listOf(
    0 to stringResource(R.string.editor_original),
    1080 to "1080p",
    720 to "720p",
    480 to "480p"
  )
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    PanelLabel(stringResource(R.string.editor_crop_ratio))
    Row(
      modifier = Modifier.horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      ratios.forEach { pair ->
        ChoicePill(pair.second, spec.cropAspect == pair.first) {
          onSpecChange(spec.copy(cropAspect = pair.first))
        }
      }
    }
    PanelLabel(stringResource(R.string.editor_rotate))
    Row(
      modifier = Modifier.horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      listOf(0, 90, 180, 270).forEach { deg ->
        ChoicePill(deg.toString() + "°", spec.rotateDegrees == deg) {
          onSpecChange(spec.copy(rotateDegrees = deg))
        }
      }
    }
    PanelLabel(stringResource(R.string.editor_output_resolution))
    Row(
      modifier = Modifier.horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      heights.forEach { pair ->
        ChoicePill(pair.second, spec.targetHeight == pair.first) {
          onSpecChange(spec.copy(targetHeight = pair.first))
        }
      }
    }
    SwitchRow(stringResource(R.string.editor_mirror_horizontal), spec.flipHorizontal) {
      onSpecChange(spec.copy(flipHorizontal = it))
    }
  }
}

// ---------- 调色 ----------

@Composable
private fun ColorPanel(spec: EditSpec, onSpecChange: (EditSpec) -> Unit) {
  var selectedKey by remember { mutableStateOf(KEY_BRIGHTNESS) }
  val items = listOf(
    ParamItem(KEY_BRIGHTNESS, stringResource(R.string.editor_brightness), spec.brightness, -1f..1f, 0f, formatFloat(spec.brightness)),
    ParamItem(KEY_CONTRAST, stringResource(R.string.editor_contrast), spec.contrast, 0f..2f, 1f, formatFloat(spec.contrast)),
    ParamItem(KEY_SATURATION, stringResource(R.string.editor_saturation), spec.saturation, 0f..2f, 1f, formatFloat(spec.saturation))
  )
  ParamStrip(
    items = items,
    selectedKey = selectedKey,
    onSelect = { selectedKey = it }
  ) { key, value ->
    onSpecChange(
      when (key) {
        KEY_BRIGHTNESS -> spec.copy(brightness = value)
        KEY_CONTRAST -> spec.copy(contrast = value)
        else -> spec.copy(saturation = value)
      }
    )
  }
}

// ---------- 速度与音频 ----------

@Composable
private fun SpeedAudioPanel(spec: EditSpec, onSpecChange: (EditSpec) -> Unit) {
  var selectedKey by remember { mutableStateOf(KEY_SPEED) }
  val items = listOf(
    ParamItem(KEY_SPEED, stringResource(R.string.editor_playback_speed), spec.speed, 0.25f..4f, 1f, formatFloat(spec.speed) + "x"),
    ParamItem(KEY_VOLUME, stringResource(R.string.editor_volume), spec.volume, 0f..2f, 1f, formatFloat(spec.volume))
  )
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    ParamStrip(
      items = items,
      selectedKey = selectedKey,
      onSelect = { selectedKey = it }
    ) { key, value ->
      onSpecChange(if (key == KEY_SPEED) spec.copy(speed = value) else spec.copy(volume = value))
    }
    SwitchRow(stringResource(R.string.editor_mute), spec.mute) { onSpecChange(spec.copy(mute = it)) }
  }
}

// ---------- 水印 ----------

@Composable
private fun WatermarkPanel(spec: EditSpec, onSpecChange: (EditSpec) -> Unit) {
  OutlinedTextField(
    value = spec.watermarkText,
    onValueChange = { onSpecChange(spec.copy(watermarkText = it)) },
    label = { Text(stringResource(R.string.editor_watermark_text), maxLines = 1) },
    placeholder = { Text(stringResource(R.string.editor_watermark_placeholder)) },
    singleLine = true,
    modifier = Modifier.fillMaxWidth()
  )
}

// ---------- 拼接 ----------

@Composable
private fun ConcatPanel(
  candidates: List<LocalFile>,
  concat: List<File>,
  onConcatChange: (List<File>) -> Unit
) {
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    if (candidates.isEmpty()) {
      Text(
        text = stringResource(R.string.editor_no_concat_files),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
      )
    } else {
      PanelLabel(stringResource(R.string.editor_concat_add))
      Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        candidates.forEach { f ->
          val selected = concat.any { it.absolutePath == f.file.absolutePath }
          ChoicePill(f.name.take(14), selected) {
            onConcatChange(
              if (selected) concat.filterNot { it.absolutePath == f.file.absolutePath }
              else concat + f.file
            )
          }
        }
      }
    }
    if (concat.isNotEmpty()) {
      PanelLabel(stringResource(R.string.editor_concat_order, concat.size))
      concat.forEachIndexed { index, f ->
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .padding(horizontal = 8.dp, vertical = 4.dp),
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text(
            text = (index + 1).toString(),
            style = MaterialTheme.typography.labelLarge,
            color = LocalHintColor.current,
            modifier = Modifier.width(22.dp)
          )
          Text(
            text = f.name,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
          )
          OrderButton(Icons.Rounded.KeyboardArrowUp, index > 0, stringResource(R.string.editor_move_up)) {
            val next = concat.toMutableList()
            next.add(index - 1, next.removeAt(index))
            onConcatChange(next)
          }
          OrderButton(Icons.Rounded.KeyboardArrowDown, index < concat.lastIndex, stringResource(R.string.editor_move_down)) {
            val next = concat.toMutableList()
            next.add(index + 1, next.removeAt(index))
            onConcatChange(next)
          }
          OrderButton(Icons.Rounded.Close, true, stringResource(R.string.editor_remove)) {
            onConcatChange(concat.filterNot { it.absolutePath == f.absolutePath })
          }
        }
      }
    }
  }
}

// ---------- 参数条：横向参数标签 + 单滑杆 ----------

private const val KEY_BRIGHTNESS = "brightness"
private const val KEY_CONTRAST = "contrast"
private const val KEY_SATURATION = "saturation"
private const val KEY_SPEED = "speed"
private const val KEY_VOLUME = "volume"

/** 参数条里的一个可调参数。 */
private data class ParamItem(
  val key: String,
  val label: String,
  val value: Float,
  val range: ClosedFloatingPointRange<Float>,
  val defaultValue: Float,
  val valueText: String
)

/**
 * 参数条面板：横向参数标签 + 当前参数一条滑杆 + 数值 + 复位。
 * 已修改的参数在标签上带圆点标记。
 */
@Composable
private fun ParamStrip(
  items: List<ParamItem>,
  selectedKey: String,
  onSelect: (String) -> Unit,
  onChange: (String, Float) -> Unit
) {
  val current = items.firstOrNull { it.key == selectedKey } ?: items.first()
  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Row(
      modifier = Modifier.horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      items.forEach { item ->
        ParamTab(item, selected = item.key == current.key) { onSelect(item.key) }
      }
    }
    TuneSlider(
      label = current.label,
      value = current.value,
      range = current.range,
      defaultValue = current.defaultValue,
      valueText = current.valueText,
      onChange = { onChange(current.key, it) }
    )
  }
}

@Composable
private fun ParamTab(item: ParamItem, selected: Boolean, onClick: () -> Unit) {
  val accent = LocalHintColor.current
  val onAccent = onAccentColor(accent)
  val changed = item.value != item.defaultValue
  Row(
    modifier = Modifier
      .clip(RoundedCornerShape(12.dp))
      .background(if (selected) accent else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
      .clickable(onClick = onClick)
      .padding(horizontal = 12.dp, vertical = 7.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(5.dp)
  ) {
    Text(
      text = item.label,
      style = MaterialTheme.typography.labelLarge,
      color = if (selected) onAccent else MaterialTheme.colorScheme.onSurface,
      maxLines = 1
    )
    if (changed) {
      Box(
        modifier = Modifier
          .size(6.dp)
          .clip(CircleShape)
          .background(if (selected) onAccent else accent)
      )
    }
  }
}

/** 拼接顺序行里的排序/移除小按钮。 */
@Composable
private fun OrderButton(icon: ImageVector, enabled: Boolean, contentDescription: String, onClick: () -> Unit) {
  val accent = LocalHintColor.current
  val fg = if (enabled) accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
  Box(
    modifier = Modifier
      .size(30.dp)
      .clip(CircleShape)
      .clickable(enabled = enabled, onClick = onClick),
    contentAlignment = Alignment.Center
  ) {
    Icon(icon, contentDescription = contentDescription, tint = fg, modifier = Modifier.size(18.dp))
  }
}
