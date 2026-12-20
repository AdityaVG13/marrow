// Real macOS Apple Silicon OpenGL 4.1 Core shader validator & GPU microbenchmark.
// Compiles & links .vsh/.fsh (with Iris/OptiFine GLSL 410 Core shim if requested),
// and optionally runs a fullscreen offscreen draw timing GPU duration with GL_TIME_ELAPSED.
#define GL_SILENCE_DEPRECATION
#include <Cocoa/Cocoa.h>
#include <OpenGL/gl3.h>
#include <OpenGL/OpenGL.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <mach/mach_time.h>

static char *read_file(const char *path, size_t *out_len) {
    FILE *f = fopen(path, "rb");
    if (!f) return NULL;
    fseek(f, 0, SEEK_END);
    long sz = ftell(f);
    fseek(f, 0, SEEK_SET);
    char *buf = (char *)malloc((size_t)sz + 1);
    if (!buf) { fclose(f); return NULL; }
    size_t n = fread(buf, 1, (size_t)sz, f);
    buf[n] = '\0';
    fclose(f);
    if (out_len) *out_len = n;
    return buf;
}

static GLuint compile_shader(GLenum type, const char *src, const char *label) {
    GLuint s = glCreateShader(type);
    glShaderSource(s, 1, &src, NULL);
    glCompileShader(s);
    GLint ok = 0;
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        GLint len = 0;
        glGetShaderiv(s, GL_INFO_LOG_LENGTH, &len);
        char *log = (char *)calloc((size_t)(len + 1), 1);
        glGetShaderInfoLog(s, len, NULL, log);
        fprintf(stderr, "COMPILE FAIL [%s]:\n%s\n", label, log);
        free(log);
        glDeleteShader(s);
        return 0;
    }
    return s;
}

static const char *DEFAULT_FS_VS =
    "#version 410 core\n"
    "out vec2 texcoord;\n"
    "void main() {\n"
    "  vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);\n"
    "  texcoord = p;\n"
    "  gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);\n"
    "}\n";

int main(int argc, char **argv) {
    if (argc < 2) {
        fprintf(stderr, "usage: %s [--info] | [--compile <vsh> <fsh>] | [--bench <vsh|-> <fsh> <w> <h> <iters>]\n", argv[0]);
        return 2;
    }
    CGLPixelFormatAttribute attrs[] = {
        kCGLPFAOpenGLProfile, (CGLPixelFormatAttribute)kCGLOGLPVersion_3_2_Core,
        kCGLPFAAccelerated,
        kCGLPFAColorSize, (CGLPixelFormatAttribute)24,
        kCGLPFAAlphaSize, (CGLPixelFormatAttribute)8,
        kCGLPFADepthSize, (CGLPixelFormatAttribute)24,
        0
    };
    CGLPixelFormatObj pix = NULL;
    GLint npix = 0;
    CGLError err = CGLChoosePixelFormat(attrs, &pix, &npix);
    if (err != kCGLNoError || !pix) {
        fprintf(stderr, "CGLChoosePixelFormat failed: %d\n", err);
        return 1;
    }
    CGLContextObj ctx = NULL;
    err = CGLCreateContext(pix, NULL, &ctx);
    CGLDestroyPixelFormat(pix);
    if (err != kCGLNoError || !ctx) {
        fprintf(stderr, "CGLCreateContext failed: %d\n", err);
        return 1;
    }
    CGLSetCurrentContext(ctx);

    if (strcmp(argv[1], "--info") == 0) {
        printf("GL_VENDOR=%s\n", glGetString(GL_VENDOR));
        printf("GL_RENDERER=%s\n", glGetString(GL_RENDERER));
        printf("GL_VERSION=%s\n", glGetString(GL_VERSION));
        printf("GL_SHADING_LANGUAGE_VERSION=%s\n", glGetString(GL_SHADING_LANGUAGE_VERSION));
        CGLDestroyContext(ctx);
        return 0;
    }

    int is_bench = (strcmp(argv[1], "--bench") == 0);
    if ((strcmp(argv[1], "--compile") != 0 && !is_bench) || argc < (is_bench ? 7 : 4)) {
        fprintf(stderr, "bad args\n");
        return 2;
    }
    const char *vpath = argv[2];
    const char *fpath = argv[3];
    char *vsrc_owned = NULL;
    const char *vsrc = DEFAULT_FS_VS;
    if (strcmp(vpath, "-") != 0) {
        vsrc_owned = read_file(vpath, NULL);
        if (!vsrc_owned) { fprintf(stderr, "cannot read %s\n", vpath); return 1; }
        vsrc = vsrc_owned;
    }
    char *fsrc = read_file(fpath, NULL);
    if (!fsrc) { fprintf(stderr, "cannot read %s\n", fpath); free(vsrc_owned); return 1; }

    GLuint vs = compile_shader(GL_VERTEX_SHADER, vsrc, vpath);
    GLuint fs = compile_shader(GL_FRAGMENT_SHADER, fsrc, fpath);
    free(vsrc_owned);
    free(fsrc);
    if (!vs || !fs) {
        if (vs) glDeleteShader(vs);
        if (fs) glDeleteShader(fs);
        CGLDestroyContext(ctx);
        return 1;
    }
    GLuint prog = glCreateProgram();
    glAttachShader(prog, vs);
    glAttachShader(prog, fs);
    glLinkProgram(prog);
    glDeleteShader(vs);
    glDeleteShader(fs);
    GLint ok = 0;
    glGetProgramiv(prog, GL_LINK_STATUS, &ok);
    if (!ok) {
        GLint len = 0;
        glGetProgramiv(prog, GL_INFO_LOG_LENGTH, &len);
        char *log = (char *)calloc((size_t)(len + 1), 1);
        glGetProgramInfoLog(prog, len, NULL, log);
        fprintf(stderr, "LINK FAIL [%s + %s]:\n%s\n", vpath, fpath, log);
        free(log);
        glDeleteProgram(prog);
        CGLDestroyContext(ctx);
        return 1;
    }

    if (!is_bench) {
        printf("OK %s + %s\n", vpath, fpath);
        glDeleteProgram(prog);
        CGLDestroyContext(ctx);
        return 0;
    }

    int w = atoi(argv[4]);
    int h = atoi(argv[5]);
    int iters = atoi(argv[6]);
    GLuint fbo = 0, out_tex = 0, in_tex = 0, depth_tex = 0, vao = 0;
    glGenFramebuffers(1, &fbo);
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    glGenTextures(1, &out_tex);
    glBindTexture(GL_TEXTURE_2D, out_tex);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA16F, w, h, 0, GL_RGBA, GL_HALF_FLOAT, NULL);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, out_tex, 0);

    glGenTextures(1, &in_tex);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, in_tex);
    unsigned char *dummy = (unsigned char *)calloc((size_t)w * (size_t)h * 4, 1);
    for (int i = 0; i < w * h; i++) {
        dummy[i*4+0] = (unsigned char)((i * 13) & 255);
        dummy[i*4+1] = (unsigned char)((i * 29) & 255);
        dummy[i*4+2] = (unsigned char)((i * 53) & 255);
        dummy[i*4+3] = 255;
    }
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, dummy);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    free(dummy);

    glGenTextures(1, &depth_tex);
    glActiveTexture(GL_TEXTURE1);
    glBindTexture(GL_TEXTURE_2D, depth_tex);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_R32F, w, h, 0, GL_RED, GL_FLOAT, NULL);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);

    glGenVertexArrays(1, &vao);
    glBindVertexArray(vao);
    glUseProgram(prog);
    GLint loc;
    if ((loc = glGetUniformLocation(prog, "colortex0")) >= 0) glUniform1i(loc, 0);
    if ((loc = glGetUniformLocation(prog, "depthtex0")) >= 0) glUniform1i(loc, 1);
    if ((loc = glGetUniformLocation(prog, "viewWidth")) >= 0) glUniform1f(loc, (float)w);
    if ((loc = glGetUniformLocation(prog, "viewHeight")) >= 0) glUniform1f(loc, (float)h);
    if ((loc = glGetUniformLocation(prog, "frameTimeCounter")) >= 0) glUniform1f(loc, 1.5f);
    if ((loc = glGetUniformLocation(prog, "sunAngle")) >= 0) glUniform1f(loc, 0.25f);
    if ((loc = glGetUniformLocation(prog, "worldTime")) >= 0) glUniform1i(loc, 6000);
    if ((loc = glGetUniformLocation(prog, "near")) >= 0) glUniform1f(loc, 0.05f);
    if ((loc = glGetUniformLocation(prog, "far")) >= 0) glUniform1f(loc, 192.0f);
    glViewport(0, 0, w, h);

    // Warmup
    for (int i = 0; i < 10; i++) glDrawArrays(GL_TRIANGLES, 0, 3);
    glFinish();

    GLuint q = 0;
    glGenQueries(1, &q);
    glBeginQuery(GL_TIME_ELAPSED, q);
    for (int i = 0; i < iters; i++) glDrawArrays(GL_TRIANGLES, 0, 3);
    glEndQuery(GL_TIME_ELAPSED);
    glFinish();
    GLuint64 ns = 0;
    glGetQueryObjectui64v(q, GL_QUERY_RESULT, &ns);
    double ms_per_frame = ((double)ns / 1e6) / (double)iters;
    printf("BENCH %s %dx%d iters=%d gpu_ms=%.4f est_fps=%.1f\n", fpath, w, h, iters, ms_per_frame, 1000.0 / ms_per_frame);

    glDeleteQueries(1, &q);
    glDeleteVertexArrays(1, &vao);
    glDeleteTextures(1, &out_tex);
    glDeleteTextures(1, &in_tex);
    glDeleteTextures(1, &depth_tex);
    glDeleteFramebuffers(1, &fbo);
    glDeleteProgram(prog);
    CGLDestroyContext(ctx);
    return 0;
}