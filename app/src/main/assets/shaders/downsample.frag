// 4x box downsample: four bilinear taps cover a 4x4 block of source texels.
in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uTex;
uniform vec2 uSrcTexel;  // 1 / source size

void main() {
    vec3 c = texture(uTex, vUv + uSrcTexel * vec2(-1.0, -1.0)).rgb
           + texture(uTex, vUv + uSrcTexel * vec2( 1.0, -1.0)).rgb
           + texture(uTex, vUv + uSrcTexel * vec2(-1.0,  1.0)).rgb
           + texture(uTex, vUv + uSrcTexel * vec2( 1.0,  1.0)).rgb;
    fragColor = vec4(c * 0.25, 1.0);
}
