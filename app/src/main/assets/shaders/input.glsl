// Source image access. The loader declares the sampler "uInput" right before this
// file: the camera's external texture for the live preview, a plain 2D texture for
// captured photos. (Declared by the loader, not with preprocessor conditionals:
// some GL translators look for the external sampler type in the raw text.)
//
// uTexMatrix maps "frame" coordinates (0..1 across the cinema frame, y up)
// to texture coordinates of the source. It folds in the crop to the chosen
// aspect ratio, the rotation that makes the image upright, and the source's
// own texture transform -- so effects are always defined in upright frame space.
uniform mat3 uTexMatrix;

vec3 sampleInput(vec2 f) {
    vec2 uv = (uTexMatrix * vec3(f, 1.0)).xy;
    return texture(uInput, uv).rgb;
}
