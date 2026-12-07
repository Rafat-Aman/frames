// Full-frame quad. vUv runs 0..1 across the output, y up.
// uFlipY = -1 renders upside down so glReadPixels yields top-to-bottom rows.
layout(location = 0) in vec2 aPos;
uniform float uFlipY;
out vec2 vUv;

void main() {
    vUv = aPos * 0.5 + 0.5;
    gl_Position = vec4(aPos.x, aPos.y * uFlipY, 0.0, 1.0);
}
