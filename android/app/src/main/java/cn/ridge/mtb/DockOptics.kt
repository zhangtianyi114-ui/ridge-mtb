/*
 * Lens mathematics and spectral weights adapted from Kyant0/AndroidLiquidGlass
 * (backdrop/internal/Shaders.kt, 28df770f7a7b4e5aec58b3a27e4e242c72739625).
 * Copyright 2025 Kyant. Licensed under Apache License 2.0, see assets/Apache-2.0.txt.
 * Changed for RIDGE: capsule distance field, bounded scene luminance, dynamic
 * press depth, one-pass chromatic edge and occlusion, opaque input.
 */
package cn.ridge.mtb

import android.graphics.RenderEffect as AndroidEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.unit.IntSize

// Distance to the centre segment of a capsule, with a circular optical cross-section.
private const val CAPSULE = """
    uniform shader scene;
    uniform float2 extent;
    float2 axisDelta(float2 point, float2 h) {
        float run = max(0.0, h.x - h.y);
        return float2(point.x - clamp(point.x, -run, run), point.y);
    }
    float bend(float inside, float band) {
        float t = clamp(1.0 - inside / band, 0.0, 1.0);
        return 1.0 - sqrt(max(0.0, 1.0 - t * t));
    }
"""

private const val BASE_OPTIC = CAPSULE + """
    uniform float bevel;
    uniform float daylight;
    half4 main(float2 p) {
        float2 h = extent * 0.5;
        float2 delta = axisDelta(p - h, h);
        float len = length(delta);
        float shift = bevel * bend(h.y - len, bevel);
        float3 c = scene.eval(p - delta * (shift / max(len, 1.0))).rgb;
        float luma = dot(c, float3(0.213, 0.715, 0.072));
        // Preserve color at the refractive edge. Suppress saturated reflections
        // behind the icons, especially the bright route trace and list actions.
        float inside = smoothstep(0.0, bevel * 0.55, h.y - len);
        float3 tint = mix(float3(luma), c, 1.0 - 0.62 * inside);
        float3 dark = tint / (1.0 + (0.36 + 1.17 * inside) * luma);
        float3 light = tint + (1.0 - tint) * 0.61 * inside;
        return half4(clamp(mix(dark, light, daylight), 0.0, 1.0), 1.0);
    }
"""

private const val LENS_OPTIC = CAPSULE + """
    uniform float power;
    uniform float px;
    half4 main(float2 p) {
        float2 h = extent * 0.5;
        float2 at = p - h;
        float2 delta = axisDelta(at, h);
        float len = length(delta);
        float depth = h.y - len;
        if (depth >= 10.0 * px) return scene.eval(p);

        float2 direction = normalize(delta / max(1.0, len) + at / max(1.0, length(at)));
        float offset = -14.0 * px * power * bend(depth, 10.0 * px * max(power, 0.001));
        float2 focus = p + offset * direction;
        float2 uv = at / h;
        float2 stepUV = direction * (offset / 3.0) * (0.12 + 0.31 * abs(uv.x * uv.y));
        float3 rgb = scene.eval(focus).rgb;
        if (abs(offset) > 0.3) {
            float3 a = scene.eval(focus + stepUV * 3.0).rgb;
            float3 b = scene.eval(focus + stepUV * 2.0).rgb;
            float3 c = scene.eval(focus + stepUV).rgb;
            float3 e = scene.eval(focus - stepUV).rgb;
            float3 f = scene.eval(focus - stepUV * 2.0).rgb;
            float3 g = scene.eval(focus - stepUV * 3.0).rgb;
            rgb = float3((a.r + b.r + c.r + 0.5 * g.r) / 3.5,
                         (0.5 * b.g + c.g + rgb.g + e.g) / 3.5,
                         (e.b + f.b + g.b) / 3.0);
        }
        float edge = 1.0 - smoothstep(0.0, 8.0 * px, depth);
        return half4(rgb * (1.0 - 0.15 * edge * power), 1.0);
    }
"""

@RequiresApi(31)
internal fun dockFrost(density:Float, size:IntSize, daylight:Boolean):RenderEffect {
    val radius=8f*density
    val blur=AndroidEffect.createBlurEffect(radius,radius,Shader.TileMode.CLAMP)
    if(Build.VERSION.SDK_INT>=33) {
        runCatching {
            val shader=RuntimeShader(BASE_OPTIC)
            shader.setFloatUniform("extent",size.width.toFloat(),size.height.toFloat())
            shader.setFloatUniform("bevel",20f*density)
            shader.setFloatUniform("daylight",if(daylight)1f else 0f)
            return AndroidEffect.createChainEffect(
                AndroidEffect.createRuntimeShaderEffect(shader,"scene"),blur
            ).asComposeRenderEffect()
        }.onFailure{ Log.w("RidgeDock","Base refraction unavailable",it) }
    }
    return blur.asComposeRenderEffect()
}

// A single compiled program per dock. Reuse the same filter throughout a steady drag.
internal fun interface DockLensEffect {
    fun filter(size:IntSize, pressure:Float):RenderEffect
}

@RequiresApi(33)
internal fun dockLensEffect(density:Float):DockLensEffect {
    val shader=RuntimeShader(LENS_OPTIC)
    shader.setFloatUniform("px",density)
    var last=IntSize.Zero
    var level=-1f
    var filter:RenderEffect?=null
    return DockLensEffect { size,pressure ->
        if(last!=size || level!=pressure) {
            shader.setFloatUniform("extent",size.width.toFloat(),size.height.toFloat())
            shader.setFloatUniform("power",pressure)
            filter=AndroidEffect.createRuntimeShaderEffect(shader,"scene").asComposeRenderEffect()
            last=size
            level=pressure
        }
        checkNotNull(filter)
    }
}
