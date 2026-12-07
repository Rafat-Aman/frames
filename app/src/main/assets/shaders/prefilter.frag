// Pass 1: extract highlights from the source and shrink them to the small
// working texture used for halation and bloom.
//
// The threshold is applied per tap *before* averaging so that small, bright
// sources (street lights, candles, specular glints) keep their energy instead
// of being averaged away -- they are exactly the things that halate on film.
in vec2 vUv;
out vec4 fragColor;

uniform vec2 uDstTexel;     // size of one destination texel in frame units
uniform float uThreshold;   // display-referred luma where highlights begin

void main() {
    vec3 acc = vec3(0.0);
    for (int j = 0; j < 4; j++) {
        for (int i = 0; i < 4; i++) {
            vec2 o = (vec2(float(i), float(j)) - 1.5) * 0.25 * uDstTexel;
            vec3 c = sampleInput(vUv + o);
            float w = smoothstep(uThreshold, 1.0, dot(c, LUMA));
            acc += srgbToLinear(c) * (w * w);
        }
    }
    fragColor = vec4(acc * (1.0 / 16.0), 1.0);
}
