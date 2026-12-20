// Real Apple Silicon Metal 4 offscreen shader compiler & GPU microbenchmark.
//
// Modes:
//   --info                                    Print Metal device capabilities.
//   --compile <file.metal>                    Compile MSL; prints "OK <file> funcs=<N>".
//   --bench <file.metal> <frag_fn> <w> <h> <iters>
//                                             Compile, build an offscreen pipeline, run
//                                             10 warmup frames + <iters> GPU-timed frames.
//
// Fragment shader ABI for --bench (built-in fullscreen triangle vertex shader):
//   vertex output:   float4 position [[position]]; float2 uv [[user(locn0)]]; (uv = 0..1)
//   fragment buffer: index 0 = 256-byte zeroed uniform buffer
//   fragment textures:
//     index 0 = color (RGBA16Float, 256x256, zeroed)
//     index 1 = depth (Depth32Float, 256x256, zeroed)
//     index 2 = lut   (RGBA16Float, 256x1, zeroed)
//   fragment sampler: index 0 = linear, clamp-to-edge
//   color attachment: index 0 = RGBA16Float render target (w x h, private storage)
//
// Output line for --bench:
//   BENCH <file> <w>x<h> iters=<iters> gpu_ms=<x.xxxx> est_fps=<y.y>
//
// Optional environment variable METAL_BENCH_PIXEL=1 copies the center pixel back
// after timing and prints it to stderr as "PIXEL r=.. g=.. b=.. a=..".

#import <Foundation/Foundation.h>
#import <Metal/Metal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>

// Built-in fullscreen triangle vertex shader. Uses vertex_id only, so no
// vertex buffer is required: positions (-1,-1), (3,-1), (-1,3) cover the viewport.
static NSString *const kFullscreenVertexSource =
    @"#include <metal_stdlib>\n"
     "using namespace metal;\n"
     "struct MBVertexOut {\n"
     "    float4 position [[position]];\n"
     "    float2 uv [[user(locn0)]];\n"
     "};\n"
     "vertex MBVertexOut mb_fullscreen_vs(uint vid [[vertex_id]]) {\n"
     "    float2 p = float2(float((vid << 1) & 2u), float(vid & 2u));\n"
     "    MBVertexOut o;\n"
     "    o.position = float4(p * 2.0 - 1.0, 0.0, 1.0);\n"
     "    o.uv = p;\n"
     "    return o;\n"
     "}\n";

static const char *kFullscreenVertexName = "mb_fullscreen_vs";

static void usage(FILE *f, const char *argv0) {
    fprintf(f,
            "usage: %s --info\n"
            "       %s --compile <file.metal>\n"
            "       %s --bench <file.metal> <frag_fn> <w> <h> <iters>\n",
            argv0, argv0, argv0);
}

static id<MTLDevice> get_device(void) {
    id<MTLDevice> dev = MTLCreateSystemDefaultDevice();
    if (!dev) {
        dev = MTLCopyAllDevices().firstObject;
    }
    return dev;
}

static MTLCompileOptions *make_compile_options(void) {
    MTLCompileOptions *opts = [[MTLCompileOptions alloc] init];
    if (@available(macOS 27.0, *)) {
        opts.languageVersion = MTLLanguageVersion4_1;
    } else if (@available(macOS 26.0, *)) {
        opts.languageVersion = MTLLanguageVersion4_0;
    } else if (@available(macOS 15.0, *)) {
        opts.languageVersion = MTLLanguageVersion3_2;
    } else {
        opts.languageVersion = MTLLanguageVersion3_1;
    }
    return opts;
}

static void print_metal_error(NSError *err) {
    if (!err) {
        fprintf(stderr, "Metal error: unknown error\n");
        return;
    }
    NSString *desc = err.localizedDescription;
    fprintf(stderr, "%s\n", desc ? desc.UTF8String : "Metal error");
    NSError *under = err.userInfo[NSUnderlyingErrorKey];
    if ([under isKindOfClass:[NSError class]] && under != err) {
        NSString *ud = under.localizedDescription;
        if (ud && ![ud isEqualToString:desc]) {
            fprintf(stderr, "%s\n", ud.UTF8String);
        }
    }
}

static NSString *read_source(const char *path, NSString **errOut) {
    NSString *p = [[NSFileManager defaultManager]
        stringWithFileSystemRepresentation:path
                                    length:(NSUInteger)strlen(path)];
    if (!p) {
        if (errOut) *errOut = [NSString stringWithFormat:@"ERROR: invalid path: %s", path];
        return nil;
    }
    NSError *err = nil;
    NSData *data = [NSData dataWithContentsOfFile:p options:0 error:&err];
    if (!data) {
        if (errOut) {
            *errOut = [NSString stringWithFormat:@"ERROR: cannot read %s: %@",
                                                 path,
                                                 err.localizedDescription ?: @"unknown error"];
        }
        return nil;
    }
    NSString *src = [[NSString alloc] initWithData:data encoding:NSUTF8StringEncoding];
    if (!src) {
        if (errOut) *errOut = [NSString stringWithFormat:@"ERROR: %s is not valid UTF-8", path];
        return nil;
    }
    return src;
}

static int parse_ul(const char *s, unsigned long *out) {
    if (!s || !*s) return 0;
    for (const char *p = s; *p; p++) {
        if (*p < '0' || *p > '9') return 0;
    }
    errno = 0;
    char *end = NULL;
    unsigned long v = strtoul(s, &end, 10);
    if (errno != 0 || !end || *end != '\0') return 0;
    *out = v;
    return 1;
}

#pragma mark - --info

static int cmd_info(void) {
    @autoreleasepool {
        id<MTLDevice> dev = get_device();
        if (!dev) {
            fprintf(stderr, "ERROR: no Metal device available\n");
            return 1;
        }

        // Highest supported Apple GPU family (Apple1..Apple11).
        NSString *gpuFamily = @"unknown";
        for (NSInteger n = 11; n >= 1; n--) {
            if ([dev supportsFamily:(MTLGPUFamily)(1000 + n)]) {
                gpuFamily = [NSString stringWithFormat:@"Apple%ld", (long)n];
                break;
            }
        }
        BOOL supportsMetal3 = [dev supportsFamily:MTLGPUFamilyMetal3];
        BOOL supportsMetal4 = [dev supportsFamily:MTLGPUFamilyMetal4];
        MTLSize tg = dev.maxThreadsPerThreadgroup;

        printf("device_name=%s\n", dev.name ? dev.name.UTF8String : "(unknown)");
        printf("gpu_family=%s\n", gpuFamily.UTF8String);
        printf("supportsMetal3=%s\n", supportsMetal3 ? "YES" : "NO");
        printf("supportsMetal4=%s\n", supportsMetal4 ? "YES" : "NO");
        printf("hasUnifiedMemory=%s\n", dev.hasUnifiedMemory ? "YES" : "NO");
        printf("recommendedMaxWorkingSetSize=%llu\n",
               (unsigned long long)dev.recommendedMaxWorkingSetSize);
        printf("maxThreadsPerThreadgroup=%lux%lux%lu\n",
               (unsigned long)tg.width, (unsigned long)tg.height, (unsigned long)tg.depth);
        printf("maxBufferLength=%llu\n", (unsigned long long)dev.maxBufferLength);
    }
    return 0;
}

#pragma mark - --compile

static int cmd_compile(const char *path) {
    @autoreleasepool {
        NSString *readErr = nil;
        NSString *src = read_source(path, &readErr);
        if (!src) {
            fprintf(stderr, "%s\n", readErr.UTF8String);
            return 1;
        }

        id<MTLDevice> dev = get_device();
        if (!dev) {
            fprintf(stderr, "ERROR: no Metal device available\n");
            return 1;
        }

        NSError *err = nil;
        id<MTLLibrary> lib = [dev newLibraryWithSource:src
                                               options:make_compile_options()
                                                 error:&err];
        if (!lib) {
            print_metal_error(err);
            return 1;
        }
        NSArray<NSString *> *funcs = lib.functionNames;
        printf("OK %s funcs=%lu\n", path, (unsigned long)funcs.count);
    }
    return 0;
}

#pragma mark - --bench

static id<MTLTexture> make_zero_texture(id<MTLDevice> dev,
                                        MTLPixelFormat format,
                                        NSUInteger width,
                                        NSUInteger height,
                                        NSUInteger bytesPerPixel) {
    MTLTextureDescriptor *desc =
        [MTLTextureDescriptor texture2DDescriptorWithPixelFormat:format
                                                           width:width
                                                          height:height
                                                       mipmapped:NO];
    desc.usage = MTLTextureUsageShaderRead;
    desc.storageMode = MTLStorageModeShared;
    id<MTLTexture> tex = [dev newTextureWithDescriptor:desc];
    if (!tex) return nil;

    NSUInteger bytesPerRow = width * bytesPerPixel;
    NSUInteger total = bytesPerRow * height;
    uint8_t *zeros = (uint8_t *)calloc(1, total);
    if (zeros) {
        [tex replaceRegion:MTLRegionMake2D(0, 0, width, height)
               mipmapLevel:0
                 withBytes:zeros
               bytesPerRow:bytesPerRow];
        free(zeros);
    }
    return tex;
}

static float half_to_float(uint16_t h) {
    uint32_t sign = (uint32_t)(h & 0x8000u) << 16;
    uint32_t exp = (uint32_t)((h >> 10) & 0x1fu);
    uint32_t mant = (uint32_t)(h & 0x3ffu);
    uint32_t bits;
    if (exp == 0) {
        if (mant == 0) {
            bits = sign;
        } else {
            exp = 1;
            while ((mant & 0x400u) == 0) {
                mant <<= 1;
                exp--;
            }
            mant &= 0x3ffu;
            bits = sign | ((exp + (127 - 15)) << 23) | (mant << 13);
        }
    } else if (exp == 31) {
        bits = sign | 0x7f800000u | (mant << 13);
    } else {
        bits = sign | ((exp + (127 - 15)) << 23) | (mant << 13);
    }
    float f = 0.0f;
    memcpy(&f, &bits, sizeof(f));
    return f;
}

static MTLRenderPassDescriptor *make_render_pass(id<MTLTexture> target) {
    MTLRenderPassDescriptor *rpd = [MTLRenderPassDescriptor renderPassDescriptor];
    rpd.colorAttachments[0].texture = target;
    rpd.colorAttachments[0].loadAction = MTLLoadActionClear;
    rpd.colorAttachments[0].storeAction = MTLStoreActionStore;
    rpd.colorAttachments[0].clearColor = MTLClearColorMake(0.0, 0.0, 0.0, 1.0);
    return rpd;
}

static void encode_fullscreen_frame(id<MTLRenderCommandEncoder> enc,
                                    id<MTLRenderPipelineState> pso,
                                    id<MTLBuffer> ubuf,
                                    id<MTLTexture> colorTex,
                                    id<MTLTexture> depthTex,
                                    id<MTLTexture> lutTex,
                                    id<MTLSamplerState> sampler) {
    [enc setRenderPipelineState:pso];
    [enc setFragmentBuffer:ubuf offset:0 atIndex:0];
    [enc setFragmentTexture:colorTex atIndex:0];
    [enc setFragmentTexture:depthTex atIndex:1];
    [enc setFragmentTexture:lutTex atIndex:2];
    [enc setFragmentSamplerState:sampler atIndex:0];
    [enc drawPrimitives:MTLPrimitiveTypeTriangle vertexStart:0 vertexCount:3];
}

static int bench_fail_cb(id<MTLCommandBuffer> cb, const char *what) {
    if (cb.status == MTLCommandBufferStatusCompleted) return 0;
    fprintf(stderr, "ERROR: %s command buffer failed (status=%ld)\n",
            what, (long)cb.status);
    print_metal_error(cb.error);
    return 1;
}

static int readback_pixel(id<MTLDevice> dev,
                          id<MTLCommandQueue> queue,
                          id<MTLTexture> target,
                          NSUInteger w,
                          NSUInteger h,
                          float outPixel[4]) {
    id<MTLBuffer> buf = [dev newBufferWithLength:256 options:MTLResourceStorageModeShared];
    if (!buf) return 0;
    id<MTLCommandBuffer> cb = [queue commandBuffer];
    id<MTLBlitCommandEncoder> blit = [cb blitCommandEncoder];
    [blit copyFromTexture:target
              sourceSlice:0
              sourceLevel:0
             sourceOrigin:MTLOriginMake(w / 2, h / 2, 0)
               sourceSize:MTLSizeMake(1, 1, 1)
                 toBuffer:buf
        destinationOffset:0
   destinationBytesPerRow:256
 destinationBytesPerImage:256];
    [blit endEncoding];
    [cb commit];
    [cb waitUntilCompleted];
    if (cb.status != MTLCommandBufferStatusCompleted) return 0;
    const uint16_t *half = (const uint16_t *)buf.contents;
    for (int i = 0; i < 4; i++) {
        outPixel[i] = half_to_float(half[i]);
    }
    return 1;
}

static int cmd_bench(const char *path,
                     const char *fragName,
                     NSUInteger width,
                     NSUInteger height,
                     NSUInteger iters) {
    @autoreleasepool {
        NSString *readErr = nil;
        NSString *src = read_source(path, &readErr);
        if (!src) {
            fprintf(stderr, "%s\n", readErr.UTF8String);
            return 1;
        }

        id<MTLDevice> dev = get_device();
        if (!dev) {
            fprintf(stderr, "ERROR: no Metal device available\n");
            return 1;
        }

        MTLCompileOptions *opts = make_compile_options();
        NSError *err = nil;
        id<MTLLibrary> userLib = [dev newLibraryWithSource:src options:opts error:&err];
        if (!userLib) {
            print_metal_error(err);
            return 1;
        }

        NSString *fragNSName = [NSString stringWithUTF8String:fragName];
        id<MTLFunction> fragFn = fragNSName ? [userLib newFunctionWithName:fragNSName] : nil;
        if (!fragFn) {
            NSArray<NSString *> *funcs = userLib.functionNames;
            fprintf(stderr, "ERROR: fragment function '%s' not found in %s (available: %s)\n",
                    fragName, path,
                    funcs.count ? [[funcs componentsJoinedByString:@", "] UTF8String] : "(none)");
            return 1;
        }

        err = nil;
        id<MTLLibrary> vsLib = [dev newLibraryWithSource:kFullscreenVertexSource
                                                 options:opts
                                                   error:&err];
        if (!vsLib) {
            fprintf(stderr, "ERROR: failed to compile built-in fullscreen vertex shader\n");
            print_metal_error(err);
            return 1;
        }
        id<MTLFunction> vertFn = [vsLib newFunctionWithName:@(kFullscreenVertexName)];
        if (!vertFn) {
            fprintf(stderr, "ERROR: built-in vertex function missing\n");
            return 1;
        }

        MTLRenderPipelineDescriptor *pdesc = [[MTLRenderPipelineDescriptor alloc] init];
        pdesc.label = @"metal_bench.fullscreen";
        pdesc.vertexFunction = vertFn;
        pdesc.fragmentFunction = fragFn;
        pdesc.colorAttachments[0].pixelFormat = MTLPixelFormatRGBA16Float;

        err = nil;
        id<MTLRenderPipelineState> pso =
            [dev newRenderPipelineStateWithDescriptor:pdesc error:&err];
        if (!pso) {
            print_metal_error(err);
            return 1;
        }

        id<MTLCommandQueue> queue = [dev newCommandQueue];
        if (!queue) {
            fprintf(stderr, "ERROR: failed to create Metal command queue\n");
            return 1;
        }

        // Offscreen RGBA16Float render target.
        MTLTextureDescriptor *tgtDesc =
            [MTLTextureDescriptor texture2DDescriptorWithPixelFormat:MTLPixelFormatRGBA16Float
                                                               width:width
                                                              height:height
                                                           mipmapped:NO];
        tgtDesc.usage = MTLTextureUsageRenderTarget | MTLTextureUsageShaderRead;
        tgtDesc.storageMode = MTLStorageModePrivate;
        id<MTLTexture> target = [dev newTextureWithDescriptor:tgtDesc];
        if (!target) {
            fprintf(stderr, "ERROR: failed to create %lux%lu RGBA16Float render target\n",
                    (unsigned long)width, (unsigned long)height);
            return 1;
        }

        // Dummy sampled textures: color, depth, lut.
        id<MTLTexture> colorTex = make_zero_texture(dev, MTLPixelFormatRGBA16Float, 256, 256, 8);
        id<MTLTexture> depthTex = make_zero_texture(dev, MTLPixelFormatDepth32Float, 256, 256, 4);
        id<MTLTexture> lutTex = make_zero_texture(dev, MTLPixelFormatRGBA16Float, 256, 1, 8);
        if (!colorTex || !depthTex || !lutTex) {
            fprintf(stderr, "ERROR: failed to create dummy color/depth/lut textures\n");
            return 1;
        }

        // 256-byte zeroed uniform buffer.
        id<MTLBuffer> ubuf = [dev newBufferWithLength:256 options:MTLResourceStorageModeShared];
        if (!ubuf) {
            fprintf(stderr, "ERROR: failed to create 256-byte uniform buffer\n");
            return 1;
        }
        memset(ubuf.contents, 0, 256);

        MTLSamplerDescriptor *sdesc = [[MTLSamplerDescriptor alloc] init];
        sdesc.minFilter = MTLSamplerMinMagFilterLinear;
        sdesc.magFilter = MTLSamplerMinMagFilterLinear;
        sdesc.mipFilter = MTLSamplerMipFilterNotMipmapped;
        sdesc.sAddressMode = MTLSamplerAddressModeClampToEdge;
        sdesc.tAddressMode = MTLSamplerAddressModeClampToEdge;
        id<MTLSamplerState> sampler = [dev newSamplerStateWithDescriptor:sdesc];
        if (!sampler) {
            fprintf(stderr, "ERROR: failed to create default sampler\n");
            return 1;
        }

        // 10 warmup frames.
        for (int i = 0; i < 10; i++) {
            @autoreleasepool {
                id<MTLCommandBuffer> cb = [queue commandBuffer];
                MTLRenderPassDescriptor *rpd = make_render_pass(target);
                id<MTLRenderCommandEncoder> enc = [cb renderCommandEncoderWithDescriptor:rpd];
                encode_fullscreen_frame(enc, pso, ubuf, colorTex, depthTex, lutTex, sampler);
                [enc endEncoding];
                [cb commit];
                [cb waitUntilCompleted];
                if (bench_fail_cb(cb, "warmup")) return 1;
            }
        }

        // Timed frames: sum per-command-buffer GPU execution time.
        CFTimeInterval totalGPU = 0.0;
        NSUInteger counted = 0;
        for (NSUInteger i = 0; i < iters; i++) {
            @autoreleasepool {
                id<MTLCommandBuffer> cb = [queue commandBuffer];
                MTLRenderPassDescriptor *rpd = make_render_pass(target);
                id<MTLRenderCommandEncoder> enc = [cb renderCommandEncoderWithDescriptor:rpd];
                encode_fullscreen_frame(enc, pso, ubuf, colorTex, depthTex, lutTex, sampler);
                [enc endEncoding];
                [cb commit];
                [cb waitUntilCompleted];
                if (bench_fail_cb(cb, "timed")) return 1;

                CFTimeInterval start = cb.GPUStartTime;
                CFTimeInterval end = cb.GPUEndTime;
                if (end > start && start > 0.0) {
                    totalGPU += (end - start);
                    counted++;
                }
            }
        }

        if (counted == 0 || totalGPU <= 0.0) {
            fprintf(stderr, "ERROR: GPU timestamps unavailable (GPUStartTime/GPUEndTime returned no data)\n");
            return 1;
        }

        const char *wantPixel = getenv("METAL_BENCH_PIXEL");
        if (wantPixel && wantPixel[0] && strcmp(wantPixel, "0") != 0) {
            @autoreleasepool {
                float px[4] = {0.0f, 0.0f, 0.0f, 0.0f};
                if (readback_pixel(dev, queue, target, width, height, px)) {
                    fprintf(stderr, "PIXEL r=%.4f g=%.4f b=%.4f a=%.4f\n", px[0], px[1], px[2], px[3]);
                } else {
                    fprintf(stderr, "PIXEL readback failed\n");
                }
            }
        }

        double avgSec = totalGPU / (double)counted;
        double gpuMs = avgSec * 1000.0;
        double estFps = 1.0 / avgSec;

        printf("BENCH %s %lux%lu iters=%lu gpu_ms=%.4f est_fps=%.1f\n",
               path,
               (unsigned long)width,
               (unsigned long)height,
               (unsigned long)iters,
               gpuMs,
               estFps);
    }
    return 0;
}

#pragma mark - main

int main(int argc, const char *argv[]) {
    @autoreleasepool {
        if (argc < 2) {
            usage(stderr, argv[0]);
            return 2;
        }
        if (strcmp(argv[1], "--info") == 0) {
            if (argc != 2) {
                usage(stderr, argv[0]);
                return 2;
            }
            return cmd_info();
        }
        if (strcmp(argv[1], "--compile") == 0) {
            if (argc != 3) {
                usage(stderr, argv[0]);
                return 2;
            }
            return cmd_compile(argv[2]);
        }
        if (strcmp(argv[1], "--bench") == 0) {
            if (argc != 7) {
                usage(stderr, argv[0]);
                return 2;
            }
            unsigned long w = 0, h = 0, iters = 0;
            if (!parse_ul(argv[4], &w) || !parse_ul(argv[5], &h) || !parse_ul(argv[6], &iters)) {
                fprintf(stderr, "ERROR: w, h and iters must be positive integers\n");
                return 2;
            }
            if (w == 0 || h == 0 || iters == 0) {
                fprintf(stderr, "ERROR: w, h and iters must be greater than zero\n");
                return 2;
            }
            if (w > 16384 || h > 16384) {
                fprintf(stderr, "ERROR: w and h must be <= 16384\n");
                return 2;
            }
            if (iters > 10000000UL) {
                fprintf(stderr, "ERROR: iters must be <= 10000000\n");
                return 2;
            }
            return cmd_bench(argv[2], argv[3], (NSUInteger)w, (NSUInteger)h, (NSUInteger)iters);
        }
        if (strcmp(argv[1], "--help") == 0 || strcmp(argv[1], "-h") == 0) {
            usage(stdout, argv[0]);
            return 0;
        }
        usage(stderr, argv[0]);
        return 2;
    }
}
