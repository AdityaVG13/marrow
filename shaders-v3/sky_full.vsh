#version 410 core
// ============================================================================
// Bloodstream v3 - sky_full.vsh
// Far-plane fullscreen triangle (z = 0.999999) for GL_LEQUAL early-Z rejection.
// ============================================================================
out vec2 vUv;

void main() {
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    vUv = p;
    gl_Position = vec4(p * 2.0 - 1.0, 0.999999, 1.0);
}
