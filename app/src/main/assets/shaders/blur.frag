// Separable Gaussian blur (run once horizontally, once vertically).
in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uTex;
uniform vec2 uTexel;    // (1/width, 0) or (0, 1/height)
uniform float uSigma;   // in texels

void main() {
    float s2 = 2.0 * uSigma * uSigma;
    int radius = int(ceil(uSigma * 3.0));
    vec3 sum = texture(uTex, vUv).rgb;
    float wsum = 1.0;
    for (int i = 1; i <= 32; i++) {
        if (i > radius) break;
        float x = float(i);
        float w = exp(-x * x / s2);
        sum += (texture(uTex, vUv + uTexel * x).rgb + texture(uTex, vUv - uTexel * x).rgb) * w;
        wsum += 2.0 * w;
    }
    fragColor = vec4(sum / wsum, 1.0);
}
