#version 410 core
// ============================================================================
// Bloodstream v2 - fullscreen.vsh
//   Attribute-less fullscreen triangle (gl_VertexID only, zero vertex buffers).
//   Covers the whole viewport with one triangle: vUv spans [0,1]^2.
// ============================================================================
out vec2 vUv;

void main() {
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    vUv = p;
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}
