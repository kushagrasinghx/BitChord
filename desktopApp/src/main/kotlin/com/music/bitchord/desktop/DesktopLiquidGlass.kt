// The rim profile is adapted from BitChord v1.9.1's Android backdrop lens.
// Original lens copyright 2025 Kyant0, licensed under Apache-2.0.
package com.music.bitchord.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlin.math.ceil
import kotlin.math.roundToInt
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder

internal fun liquidGlassSecondary(dark: Boolean): Color =
    if (dark) Color(0xFFE9E9EF) else Color(0xFF2D3138)

internal fun liquidGlassSelectedIcon(dark: Boolean): Color =
    if (dark) Color(0xFFFFCED9) else Color(0xFF811837)

@Composable
internal fun Modifier.desktopLiquidGlass(
    haze: HazeState,
    shape: Shape,
    backdrop: Color,
    tint: Color,
    tintAmount: Float = 0.35f,
    dark: Boolean = DesktopTheme.isDark,
): Modifier {
    val layer = rememberGraphicsLayer()
    var position by remember { mutableStateOf(Offset.Unspecified) }
    return onGloballyPositioned { position = it.positionInWindow() }
        .drawWithCache {
            // Record room around the lens so its rim can sample pixels outside the panel.
            val padding = ceil((GLASS_REFRACTION_DP + 2f) * density)
            val layerSize = IntSize(
                ceil(size.width + padding * 2).toInt(),
                ceil(size.height + padding * 2).toInt(),
            )
            val outline = shape.createOutline(size, layoutDirection, this)
            val radius = (outline as? Outline.Rounded)
                ?.roundRect?.topLeftCornerRadius?.x ?: 0f
            layer.renderEffect = makeLiquidGlassFilter(
                size.width, size.height, padding, radius, density, tintAmount, tint, dark,
            )?.asComposeRenderEffect()
            onDrawWithContent {
                if (position.isSpecified && layer.renderEffect != null) {
                    val origin = Offset(padding, padding) - position
                    // The source layers are also used by Haze. Draw references to them so a
                    // moving page or animated artwork can update without copying pixels to the CPU.
                    layer.record(size = layerSize) {
                        clipRect(right = layerSize.width.toFloat(), bottom = layerSize.height.toFloat()) {
                            drawRect(backdrop)
                            for (area in haze.areas.sortedBy { it.zIndex }) {
                                val source = area.contentLayer ?: continue
                                val sourcePosition = area.positionOnScreen
                                if (source.isReleased || !sourcePosition.isSpecified) continue
                                val offset = origin + sourcePosition
                                translate(offset.x, offset.y) { drawLayer(source) }
                            }
                        }
                    }
                    translate(-padding, -padding) { drawLayer(layer) }
                } else {
                    drawOutline(outline, backdrop)
                }
                drawContent()
            }
        }
}

@Composable
internal fun DesktopLiquidGlassSetting() {
    val amount by DesktopAppearanceSettings.liquidGlassTint.collectAsState()
    val enabled = DesktopAppearanceSettings.blurEnabled(DesktopBlurArea.FLOATING_PLAYER)
    val haze = remember { HazeState() }
    val shape = RoundedCornerShape(50)
    val palette = DesktopTheme.palette
    val title = DesktopStrings["d_liquid_glass", "Liquid Glass"]
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text("$amount%", color = DesktopSecondary, style = MaterialTheme.typography.bodySmall)
        }
        Box(
            Modifier.fillMaxWidth().padding(top = 8.dp).height(84.dp).clip(RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.matchParentSize().hazeSource(haze).background(
                    Brush.horizontalGradient(
                        listOf(Color(0xFF173964), Color(0xFF669EB8), Color(0xFF5648B8), Color(0xFFE09C69)),
                    ),
                ),
            )
            Box(
                Modifier.width(220.dp).height(42.dp).then(
                    if (enabled) {
                        Modifier.desktopLiquidGlass(haze, shape, palette.chromeSurface, palette.barGlass, amount / 100f)
                    } else {
                        Modifier.background(palette.floatingPlayerSurface, shape)
                    },
                ),
            )
        }
        DesktopBareSlider(
            value = amount.toFloat(),
            onValueChange = { DesktopAppearanceSettings.previewLiquidGlassTint(it.roundToInt()) },
            onValueChangeFinished = DesktopAppearanceSettings::saveLiquidGlassTint,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = title },
            valueRange = 0f..100f,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(DesktopStrings["d_liquid_glass_clear", "Clear"], color = DesktopSecondary, style = MaterialTheme.typography.bodySmall)
            Text(DesktopStrings["d_liquid_glass_tinted", "Tinted"], color = DesktopSecondary, style = MaterialTheme.typography.bodySmall)
        }
        if (!enabled) {
            Text(
                DesktopStrings["d_liquid_glass_blur_off", "Reduce dynamic blur is enabled."],
                modifier = Modifier.padding(top = 6.dp),
                color = DesktopSecondary,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

private val lensEffect by lazy { runCatching { RuntimeEffect.makeForShader(liquidGlassShader) }.getOrNull() }
private const val GLASS_REFRACTION_DP = 46f

internal fun makeLiquidGlassFilter(
    width: Float,
    height: Float,
    padding: Float,
    radius: Float,
    scale: Float,
    tintAmount: Float = 0.35f,
    tint: Color = Color(0xFF171717),
    dark: Boolean = true,
): ImageFilter? {
    val effect = lensEffect ?: return null
    return RuntimeShaderBuilder(effect).use { shader ->
        shader.uniform("halfSize", width / 2f, height / 2f)
        shader.uniform("padding", padding)
        shader.uniform("radius", radius)
        val tintLevel = tintAmount.coerceIn(0f, 1f)
        shader.uniform("rimWidth", minOf(35f * scale, minOf(width, height) * 0.49f))
        shader.uniform("refraction", GLASS_REFRACTION_DP * scale)
        shader.uniform("tintRgb", tint.red, tint.green, tint.blue)
        shader.uniform("tintAmount", tintLevel)
        shader.uniform("darkMode", if (dark) 1f else 0f)
        shader.uniform("pixelStep", scale)
        ImageFilter.makeRuntimeShader(shader, "backdrop", null)
    }
}

private const val liquidGlassShader = """
uniform shader backdrop;
uniform float2 halfSize;
uniform float padding;
uniform float radius;
uniform float rimWidth;
uniform float refraction;
uniform float3 tintRgb;
uniform float tintAmount;
uniform float darkMode;
uniform float pixelStep;

float signedDistance(float2 center) {
    float2 corner = abs(center) - (halfSize - float2(radius));
    return length(max(corner, 0.0)) + min(max(corner.x, corner.y), 0.0) - radius;
}

float3 linearize(float3 srgb) {
    return mix(srgb / 12.92, pow((srgb + 0.055) / 1.055, float3(2.4)), step(float3(0.04045), srgb));
}

float3 encode(float3 linear) {
    return mix(linear * 12.92, 1.055 * pow(linear, float3(1.0 / 2.4)) - 0.055, step(float3(0.0031308), linear));
}

half4 main(float2 coord) {
    float2 center = coord - float2(padding) - halfSize;
    float distance = signedDistance(center);
    // Mask after sampling so the underlying image remains available beyond the pane.
    float coverage = 1.0 - smoothstep(-0.5, 0.5, distance);
    if (coverage <= 0.0) return half4(0.0);
    float2 sampleAt = coord;
    if (distance > -rimWidth && distance <= 1.0) {
        float rim = clamp(1.0 + distance / rimWidth, 0.0, 1.0);
        float bend = rim * rim * (0.72 + 0.28 * rim);
        // Measure the surface normal along the rounded rectangle. The central
        // difference keeps the lens continuous where the nearest side changes.
        float2 dx = float2(1.0, 0.0);
        float2 dy = float2(0.0, 1.0);
        float2 gradient = float2(
            signedDistance(center + dx) - signedDistance(center - dx),
            signedDistance(center + dy) - signedDistance(center - dy)
        );
        float2 normal = gradient / max(length(gradient), 1.0);
        sampleAt += normal * refraction * bend;
    }
    // A half-dp blur around the displaced point with no softening on the controls.
    float2 px = float2(pixelStep, 0.0);
    float2 py = px.yx;
    half4 sampleColor = backdrop.eval(sampleAt) * 0.5
        + (backdrop.eval(sampleAt - px) + backdrop.eval(sampleAt + px)
           + backdrop.eval(sampleAt - py) + backdrop.eval(sampleAt + py)) * 0.125;
    half3 transmitted = sampleColor.rgb;
    float3 luma = float3(0.2126, 0.7152, 0.0722);
    float contrast = abs(dot(float3(transmitted) - tintRgb, luma));
    float tintMix = min(0.88, 0.12 + tintAmount * 0.67 + contrast * 0.12);
    // Keep light or dark artwork from approaching the labels' luminance. The
    // rolloff preserves differences between colors without flattening the lens.
    float3 glass = linearize(float3(mix(transmitted, half3(tintRgb), half(tintMix)) * half(0.90)));
    float luminance = dot(glass, luma);
    if (darkMode > 0.5 && luminance > 0.09) {
        float target = 0.09 + 0.047 * (1.0 - exp(-(luminance - 0.09) / 0.047));
        glass *= target / luminance;
    } else if (darkMode <= 0.5 && luminance < 0.48) {
        float target = 0.48 - 0.14 * (1.0 - exp(-(0.48 - luminance) / 0.14));
        glass = mix(glass, float3(1.0), (target - luminance) / (1.0 - luminance));
    }
    return half4(half3(encode(glass)), sampleColor.a) * half(coverage);
}
"""
