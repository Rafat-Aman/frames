// Final pass. Mirrors the physical chain of a film camera:
//   lens     -> chromatic aberration, softness, vignette
//   negative -> halation (red glow from light bouncing off the film base), bloom
//   print    -> the look LUT
//   grain    -> luminance-dependent, slightly coloured, organic grain
in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uBlurA;       // blurred highlights, tight (halation)
uniform sampler2D uBlurB;       // blurred highlights, wide (bloom)
uniform sampler3D uLut;
uniform float uLutSize;
uniform float uLutStrength;     // 0..1

uniform vec2 uFrameSize;        // output size in pixels
uniform float uAspect;          // frame width / height
uniform float uHalation;        // 0..1
uniform vec3 uHalationTint;     // linear RGB
uniform float uBloom;           // 0..1
uniform float uVignette;        // 0..1
uniform float uSoftness;        // 0..1
uniform vec2 uSoftStep;         // softness tap offset, frame units
uniform float uAberration;      // 0..1
uniform float uGrain;           // 0..1
uniform float uGrainCell;       // grain cell size in output pixels (>= 1)
uniform float uGrainGain;       // < 1 when real grain would be finer than a pixel
uniform float uGrainChroma;     // 0 = monochrome grain, 1 = fully independent per channel
uniform uint uSeed;

const float HALATION_GAIN = 4.0;
const float BLOOM_GAIN = 1.1;
const float VIGNETTE_MAX = 0.8;
const float ABERRATION_MAX = 0.004;
const float GRAIN_AMP = 0.17;

uvec3 pcg3d(uvec3 v) {
    v = v * 1664525u + 1013904223u;
    v.x += v.y * v.z; v.y += v.z * v.x; v.z += v.x * v.y;
    v ^= v >> 16u;
    v.x += v.y * v.z; v.y += v.z * v.x; v.z += v.x * v.y;
    return v;
}

vec3 hash3(ivec2 p, uint s) {
    return vec3(pcg3d(uvec3(uvec2(p), s))) * (1.0 / 4294967295.0);
}

// Smooth value noise with three independent channels, roughly in [-1, 1].
vec3 valueNoise(vec2 p, uint s) {
    vec2 i = floor(p);
    vec2 f = p - i;
    vec2 u = f * f * (3.0 - 2.0 * f);
    ivec2 ip = ivec2(i);
    vec3 a = hash3(ip, s);
    vec3 b = hash3(ip + ivec2(1, 0), s);
    vec3 c = hash3(ip + ivec2(0, 1), s);
    vec3 d = hash3(ip + ivec2(1, 1), s);
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y) * 2.0 - 1.0;
}

void main() {
    vec2 f = vUv;
    vec2 d = f - 0.5;

    // ---- lens ----
    vec3 c;
    if (uAberration > 0.0) {
        float k = uAberration * ABERRATION_MAX;
        c.r = sampleInput(0.5 + d * (1.0 + k)).r;
        c.g = sampleInput(f).g;
        c.b = sampleInput(0.5 + d * (1.0 - k)).b;
    } else {
        c = sampleInput(f);
    }
    if (uSoftness > 0.0) {
        vec3 b = sampleInput(f + vec2( uSoftStep.x,  uSoftStep.y))
               + sampleInput(f + vec2(-uSoftStep.x,  uSoftStep.y))
               + sampleInput(f + vec2( uSoftStep.x, -uSoftStep.y))
               + sampleInput(f + vec2(-uSoftStep.x, -uSoftStep.y));
        c = mix(c, b * 0.25, uSoftness);
    }
    vec3 lin = srgbToLinear(c);

    // Elliptical falloff that follows the frame: wide frames darken mostly at the sides.
    vec2 q = d * vec2(uAspect, 1.0) / (0.5 * length(vec2(uAspect, 1.0)));
    float r2 = dot(q, q);  // 0 at the centre, 1 in the corners
    lin *= 1.0 - uVignette * VIGNETTE_MAX * pow(r2, 1.25);

    // ---- negative ----
    vec3 hA = texture(uBlurA, f).rgb;
    vec3 hB = texture(uBlurB, f).rgb;
    float halo = dot(mix(hA, hB, 0.3), LUMA);
    lin += uHalationTint * (halo * uHalation * HALATION_GAIN);
    lin += mix(hA, hB, 0.75) * (uBloom * BLOOM_GAIN);

    // ---- print ----
    vec3 g = linearToSrgb(min(lin, vec3(1.0)));
    vec3 lc = g * ((uLutSize - 1.0) / uLutSize) + 0.5 / uLutSize;
    g = mix(g, texture(uLut, lc).rgb, uLutStrength);

    // ---- grain ----
    if (uGrain > 0.0) {
        vec2 p = f * uFrameSize / uGrainCell;
        vec3 n = valueNoise(p, uSeed) * 0.75 + valueNoise(p * 0.5 + 31.7, uSeed + 101u) * 0.45;
        float l = dot(g, LUMA);
        // strongest in the mid-tones, calmer in deep shadow, nearly gone in clipped whites
        float resp = mix(0.3, 1.0, smoothstep(0.0, 0.3, l)) * (1.0 - 0.75 * smoothstep(0.6, 1.0, l));
        vec3 gn = mix(vec3(n.g), n, uGrainChroma);
        g += gn * (uGrain * GRAIN_AMP * uGrainGain * resp);
    }

    fragColor = vec4(clamp(g, 0.0, 1.0), 1.0);
}
