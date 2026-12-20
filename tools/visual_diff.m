#include <Foundation/Foundation.h>
#include <CoreGraphics/CoreGraphics.h>
#include <ImageIO/ImageIO.h>
#include <UniformTypeIdentifiers/UniformTypeIdentifiers.h>
#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define LUMA_BINS 2551 /* 0.0 .. 255.0 in 0.1 increments */
#define HIST_BINS 64   /* 0 .. 255 quantized by >> 2 */

static inline double luma_of(uint8_t r, uint8_t g, uint8_t b) {
    return 0.2126 * (double)r + 0.7152 * (double)g + 0.0722 * (double)b;
}

static inline int luma_bin(double l) {
    int idx = (int)(l * 10.0 + 0.5);
    if (idx < 0) return 0;
    if (idx >= LUMA_BINS) return LUMA_BINS - 1;
    return idx;
}

static inline double sat_of(uint8_t r, uint8_t g, uint8_t b) {
    int mx = r > g ? (r > b ? r : b) : (g > b ? g : b);
    int mn = r < g ? (r < b ? r : b) : (g < b ? g : b);
    return mx == 0 ? 0.0 : (double)(mx - mn) / (double)mx;
}

static inline double clamp_d(double v, double lo, double hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

/* Load an image as 8-bit RGBA (R,G,B,255) while strictly ignoring the source
 * alpha channel so PNGs whose alpha=0 (e.g. raw Iris captures for Bliss, SDV,
 * Hysteria, Potato) preserve their RGB bytes instead of compositing to black.
 */
static uint8_t *load_rgba(const char *path, int targetW, int targetH,
                          int *outW, int *outH, int *outOrigW, int *outOrigH) {
    NSString *ns = [NSString stringWithUTF8String:path];
    if (!ns) return NULL;
    NSURL *url = [NSURL fileURLWithPath:ns];
    CGImageSourceRef src = CGImageSourceCreateWithURL((__bridge CFURLRef)url, NULL);
    if (!src) return NULL;
    CGImageRef img = CGImageSourceCreateImageAtIndex(src, 0, NULL);
    CFRelease(src);
    if (!img) return NULL;

    int w = (int)CGImageGetWidth(img);
    int h = (int)CGImageGetHeight(img);
    if (w <= 0 || h <= 0) {
        CGImageRelease(img);
        return NULL;
    }
    if (outOrigW) *outOrigW = w;
    if (outOrigH) *outOrigH = h;

    /* CGContextDrawImage composites straight alpha (kCGImageAlphaLast/First)
     * over the destination even when the context uses kCGImageAlphaNoneSkipLast.
     * Re-wrap the decoded pixel buffer with NoneSkipLast/NoneSkipFirst first so
     * CoreGraphics treats the RGB channels as opaque.
     */
    CGImageRef drawImg = img;
    CGImageRef wrappedImg = NULL;
    CGBitmapInfo bi = CGImageGetBitmapInfo(img);
    CGImageAlphaInfo ai = (CGImageAlphaInfo)(bi & kCGBitmapAlphaInfoMask);
    size_t bpc = CGImageGetBitsPerComponent(img);
    size_t bpp = CGImageGetBitsPerPixel(img);
    size_t bpr = CGImageGetBytesPerRow(img);
    if ((ai == kCGImageAlphaLast || ai == kCGImageAlphaFirst) &&
        bpc > 0 && bpp == bpc * 4) {
        CGDataProviderRef origProv = CGImageGetDataProvider(img);
        CFDataRef raw = origProv ? CGDataProviderCopyData(origProv) : NULL;
        if (raw) {
            CGImageAlphaInfo skipAi = (ai == kCGImageAlphaLast)
                                          ? kCGImageAlphaNoneSkipLast
                                          : kCGImageAlphaNoneSkipFirst;
            CGBitmapInfo newBi = (bi & ~kCGBitmapAlphaInfoMask) | skipAi;
            CGDataProviderRef prov = CGDataProviderCreateWithCFData(raw);
            CGColorSpaceRef srcCs = CGImageGetColorSpace(img);
            CGColorSpaceRef fallbackCs = NULL;
            if (!srcCs) {
                fallbackCs = CGColorSpaceCreateWithName(kCGColorSpaceSRGB);
                if (!fallbackCs) fallbackCs = CGColorSpaceCreateDeviceRGB();
                srcCs = fallbackCs;
            }
            wrappedImg = CGImageCreate((size_t)w, (size_t)h, bpc, bpp, bpr, srcCs,
                                       newBi, prov, CGImageGetDecode(img),
                                       CGImageGetShouldInterpolate(img),
                                       CGImageGetRenderingIntent(img));
            if (fallbackCs) CGColorSpaceRelease(fallbackCs);
            CGDataProviderRelease(prov);
            CFRelease(raw);
            if (wrappedImg) drawImg = wrappedImg;
        }
    }

    int dw = (targetW > 0) ? targetW : w;
    int dh = (targetH > 0) ? targetH : h;
    uint8_t *buf = (uint8_t *)calloc((size_t)dw * (size_t)dh * 4, 1);
    if (!buf) {
        if (wrappedImg) CGImageRelease(wrappedImg);
        CGImageRelease(img);
        return NULL;
    }

    CGColorSpaceRef cs = CGColorSpaceCreateWithName(kCGColorSpaceSRGB);
    if (!cs) cs = CGColorSpaceCreateDeviceRGB();
    CGContextRef ctx = CGBitmapContextCreate(
        buf, (size_t)dw, (size_t)dh, 8, (size_t)dw * 4, cs,
        kCGImageAlphaNoneSkipLast | kCGBitmapByteOrder32Big);
    CGColorSpaceRelease(cs);
    if (!ctx) {
        free(buf);
        if (wrappedImg) CGImageRelease(wrappedImg);
        CGImageRelease(img);
        return NULL;
    }

    CGContextSetBlendMode(ctx, kCGBlendModeCopy);
    CGContextSetInterpolationQuality(
        ctx, (dw == w && dh == h) ? kCGInterpolationNone : kCGInterpolationHigh);
    CGContextDrawImage(ctx, CGRectMake(0, 0, dw, dh), drawImg);
    CGContextRelease(ctx);
    if (wrappedImg) CGImageRelease(wrappedImg);
    CGImageRelease(img);

    *outW = dw;
    *outH = dh;
    return buf;
}

static int save_png(const char *path, const uint8_t *rgba, int w, int h) {
    CGColorSpaceRef cs = CGColorSpaceCreateWithName(kCGColorSpaceSRGB);
    if (!cs) cs = CGColorSpaceCreateDeviceRGB();
    CGDataProviderRef prov = CGDataProviderCreateWithData(
        NULL, rgba, (size_t)w * (size_t)h * 4, NULL);
    CGImageRef img = CGImageCreate(
        (size_t)w, (size_t)h, 8, 32, (size_t)w * 4, cs,
        kCGImageAlphaNoneSkipLast | kCGBitmapByteOrder32Big,
        prov, NULL, false, kCGRenderingIntentDefault);
    NSString *ns = [NSString stringWithUTF8String:path];
    NSURL *url = [NSURL fileURLWithPath:ns];
    CGImageDestinationRef dst = CGImageDestinationCreateWithURL(
        (__bridge CFURLRef)url, (__bridge CFStringRef)UTTypePNG.identifier, 1, NULL);
    int ok = 0;
    if (dst && img) {
        CGImageDestinationAddImage(dst, img, NULL);
        ok = CGImageDestinationFinalize(dst) ? 1 : 0;
    }
    if (dst) CFRelease(dst);
    if (img) CGImageRelease(img);
    if (prov) CGDataProviderRelease(prov);
    if (cs) CGColorSpaceRelease(cs);
    return ok;
}

static double percentile_from_hist(const uint64_t *hist, uint64_t total, double q) {
    if (total == 0) return 0.0;
    if (q <= 0.0) {
        for (int i = 0; i < LUMA_BINS; i++) {
            if (hist[i] > 0) return (double)i / 10.0;
        }
        return 0.0;
    }
    if (q >= 1.0) {
        for (int i = LUMA_BINS - 1; i >= 0; i--) {
            if (hist[i] > 0) return (double)i / 10.0;
        }
        return 255.0;
    }
    double target = q * (double)(total - 1);
    uint64_t idxLo = (uint64_t)floor(target);
    uint64_t idxHi = (uint64_t)ceil(target);
    double frac = target - (double)idxLo;
    uint64_t cum = 0;
    int binLo = -1, binHi = -1;
    for (int i = 0; i < LUMA_BINS; i++) {
        cum += hist[i];
        if (binLo < 0 && cum > idxLo) binLo = i;
        if (cum > idxHi) {
            binHi = i;
            break;
        }
    }
    if (binLo < 0) binLo = LUMA_BINS - 1;
    if (binHi < 0) binHi = binLo;
    return ((double)binLo * (1.0 - frac) + (double)binHi * frac) / 10.0;
}

static double pearson_corr(const uint64_t *a, const uint64_t *b, int n) {
    double ma = 0.0, mb = 0.0;
    for (int i = 0; i < n; i++) {
        ma += (double)a[i];
        mb += (double)b[i];
    }
    ma /= (double)n;
    mb /= (double)n;
    double num = 0.0, va = 0.0, vb = 0.0;
    for (int i = 0; i < n; i++) {
        double da = (double)a[i] - ma;
        double db = (double)b[i] - mb;
        num += da * db;
        va += da * da;
        vb += db * db;
    }
    if (va <= 1e-12 && vb <= 1e-12) return 1.0;
    if (va <= 1e-12 || vb <= 1e-12) return 0.0;
    return clamp_d(num / sqrt(va * vb), -1.0, 1.0);
}

static double compute_ssim(const uint8_t *a, const uint8_t *b, int stride,
                           int x0, int y0, int x1, int y1) {
    const double C1 = (0.01 * 255.0) * (0.01 * 255.0);
    const double C2 = (0.03 * 255.0) * (0.03 * 255.0);
    int rw = x1 - x0;
    int rh = y1 - y0;
    if (rw <= 0 || rh <= 0) return 0.0;

    if (rw < 8 || rh < 8) {
        double n = (double)rw * (double)rh;
        double ma = 0.0, mb = 0.0;
        for (int y = y0; y < y1; y++) {
            const uint8_t *pa = a + ((size_t)y * stride + x0) * 4;
            const uint8_t *pb = b + ((size_t)y * stride + x0) * 4;
            for (int x = 0; x < rw; x++) {
                ma += luma_of(pa[x * 4], pa[x * 4 + 1], pa[x * 4 + 2]);
                mb += luma_of(pb[x * 4], pb[x * 4 + 1], pb[x * 4 + 2]);
            }
        }
        ma /= n;
        mb /= n;
        double va = 0.0, vb = 0.0, cov = 0.0;
        for (int y = y0; y < y1; y++) {
            const uint8_t *pa = a + ((size_t)y * stride + x0) * 4;
            const uint8_t *pb = b + ((size_t)y * stride + x0) * 4;
            for (int x = 0; x < rw; x++) {
                double da = luma_of(pa[x * 4], pa[x * 4 + 1], pa[x * 4 + 2]) - ma;
                double db = luma_of(pb[x * 4], pb[x * 4 + 1], pb[x * 4 + 2]) - mb;
                va += da * da;
                vb += db * db;
                cov += da * db;
            }
        }
        double den = n > 1.0 ? (n - 1.0) : 1.0;
        va /= den;
        vb /= den;
        cov /= den;
        return ((2.0 * ma * mb + C1) * (2.0 * cov + C2)) /
               ((ma * ma + mb * mb + C1) * (va + vb + C2));
    }

    double sum = 0.0;
    uint64_t blocks = 0;
    for (int y = y0; y + 8 <= y1; y += 8) {
        for (int x = x0; x + 8 <= x1; x += 8) {
            double la[64], lb[64];
            double ma = 0.0, mb = 0.0;
            int k = 0;
            for (int dy = 0; dy < 8; dy++) {
                const uint8_t *pa = a + ((size_t)(y + dy) * stride + x) * 4;
                const uint8_t *pb = b + ((size_t)(y + dy) * stride + x) * 4;
                for (int dx = 0; dx < 8; dx++) {
                    double va0 = luma_of(pa[dx * 4], pa[dx * 4 + 1], pa[dx * 4 + 2]);
                    double vb0 = luma_of(pb[dx * 4], pb[dx * 4 + 1], pb[dx * 4 + 2]);
                    la[k] = va0;
                    lb[k] = vb0;
                    ma += va0;
                    mb += vb0;
                    k++;
                }
            }
            ma /= 64.0;
            mb /= 64.0;
            double va = 0.0, vb = 0.0, cov = 0.0;
            for (int i = 0; i < 64; i++) {
                double da = la[i] - ma;
                double db = lb[i] - mb;
                va += da * da;
                vb += db * db;
                cov += da * db;
            }
            va /= 63.0;
            vb /= 63.0;
            cov /= 63.0;
            sum += ((2.0 * ma * mb + C1) * (2.0 * cov + C2)) /
                   ((ma * ma + mb * mb + C1) * (va + vb + C2));
            blocks++;
        }
    }
    return blocks > 0 ? sum / (double)blocks : 0.0;
}

typedef struct {
    double u, v;
    double p995, p50, maxLuma;
    double spread; /* RMS UV distance of top-0.5% pixels from centroid */
    double topFrac;
} SunStats;

static SunStats analyze_sun(const uint8_t *img, int w, int h) {
    SunStats s;
    memset(&s, 0, sizeof(s));
    int y0 = (int)(h * 0.02);
    int y1 = (int)(h * 0.35);
    if (y0 < 0) y0 = 0;
    if (y1 > h) y1 = h;
    if (y1 <= y0) {
        y0 = 0;
        y1 = h;
    }

    uint64_t *hist = (uint64_t *)calloc(LUMA_BINS, sizeof(uint64_t));
    uint64_t total = 0;
    for (int y = y0; y < y1; y++) {
        const uint8_t *row = img + (size_t)y * w * 4;
        for (int x = 0; x < w; x++) {
            double l = luma_of(row[x * 4], row[x * 4 + 1], row[x * 4 + 2]);
            hist[luma_bin(l)]++;
            if (l > s.maxLuma) s.maxLuma = l;
            total++;
        }
    }
    if (total == 0) {
        free(hist);
        return s;
    }

    s.p995 = percentile_from_hist(hist, total, 0.995);
    s.p50 = percentile_from_hist(hist, total, 0.50);
    int threshBin = luma_bin(s.p995);
    free(hist);

    double sumU = 0.0, sumV = 0.0, sumU2 = 0.0, sumV2 = 0.0;
    uint64_t cnt = 0;
    double invW = 1.0 / (double)w;
    double invH = 1.0 / (double)h;
    for (int y = y0; y < y1; y++) {
        const uint8_t *row = img + (size_t)y * w * 4;
        double v = ((double)y + 0.5) * invH;
        for (int x = 0; x < w; x++) {
            double l = luma_of(row[x * 4], row[x * 4 + 1], row[x * 4 + 2]);
            if (luma_bin(l) >= threshBin) {
                double u = ((double)x + 0.5) * invW;
                sumU += u;
                sumV += v;
                sumU2 += u * u;
                sumV2 += v * v;
                cnt++;
            }
        }
    }
    if (cnt > 0) {
        double dc = (double)cnt;
        s.u = sumU / dc;
        s.v = sumV / dc;
        double varU = fmax(0.0, sumU2 / dc - s.u * s.u);
        double varV = fmax(0.0, sumV2 / dc - s.v * s.v);
        s.spread = sqrt(varU + varV);
        s.topFrac = dc / (double)total;
    }
    return s;
}

typedef struct {
    double meanR, meanG, meanB;
    double luma, sat, lumaStd;
    double p10, p15, p25, p50, p85, p99;
    uint64_t count;
} RegionSide;

typedef struct {
    RegionSide ref;
    RegionSide test;
    double mae;
    double dLuma;
} RegionStats;

static RegionStats analyze_region(const uint8_t *ref, const uint8_t *test, int w, int h,
                                  double fx0, double fx1, double fy0, double fy1) {
    RegionStats rs;
    memset(&rs, 0, sizeof(rs));
    int x0 = (int)(w * fx0), x1 = (int)(w * fx1);
    int y0 = (int)(h * fy0), y1 = (int)(h * fy1);
    if (x0 < 0) x0 = 0;
    if (x1 > w) x1 = w;
    if (y0 < 0) y0 = 0;
    if (y1 > h) y1 = h;
    if (x1 <= x0 || y1 <= y0) return rs;

    uint64_t *hRef = (uint64_t *)calloc(LUMA_BINS, sizeof(uint64_t));
    uint64_t *hTest = (uint64_t *)calloc(LUMA_BINS, sizeof(uint64_t));
    double rR = 0, rG = 0, rB = 0, rL = 0, rL2 = 0, rS = 0;
    double tR = 0, tG = 0, tB = 0, tL = 0, tL2 = 0, tS = 0;
    double sumAbs = 0;
    uint64_t cnt = 0;

    for (int y = y0; y < y1; y++) {
        const uint8_t *pr = ref + ((size_t)y * w + x0) * 4;
        const uint8_t *pt = test + ((size_t)y * w + x0) * 4;
        int len = x1 - x0;
        for (int i = 0; i < len; i++) {
            uint8_t rr = pr[i * 4], rg = pr[i * 4 + 1], rb = pr[i * 4 + 2];
            uint8_t tr = pt[i * 4], tg = pt[i * 4 + 1], tb = pt[i * 4 + 2];
            double rl = luma_of(rr, rg, rb);
            double tl = luma_of(tr, tg, tb);
            rR += rr; rG += rg; rB += rb; rL += rl; rL2 += rl * rl; rS += sat_of(rr, rg, rb);
            tR += tr; tG += tg; tB += tb; tL += tl; tL2 += tl * tl; tS += sat_of(tr, tg, tb);
            sumAbs += fabs((double)tr - rr) + fabs((double)tg - rg) + fabs((double)tb - rb);
            hRef[luma_bin(rl)]++;
            hTest[luma_bin(tl)]++;
            cnt++;
        }
    }

    if (cnt > 0) {
        double n = (double)cnt;
        rs.ref.meanR = rR / n; rs.ref.meanG = rG / n; rs.ref.meanB = rB / n;
        rs.ref.luma = rL / n; rs.ref.sat = rS / n;
        rs.ref.lumaStd = sqrt(fmax(0.0, rL2 / n - rs.ref.luma * rs.ref.luma));
        rs.ref.p10 = percentile_from_hist(hRef, cnt, 0.10);
        rs.ref.p15 = percentile_from_hist(hRef, cnt, 0.15);
        rs.ref.p25 = percentile_from_hist(hRef, cnt, 0.25);
        rs.ref.p50 = percentile_from_hist(hRef, cnt, 0.50);
        rs.ref.p85 = percentile_from_hist(hRef, cnt, 0.85);
        rs.ref.p99 = percentile_from_hist(hRef, cnt, 0.99);
        rs.ref.count = cnt;

        rs.test.meanR = tR / n; rs.test.meanG = tG / n; rs.test.meanB = tB / n;
        rs.test.luma = tL / n; rs.test.sat = tS / n;
        rs.test.lumaStd = sqrt(fmax(0.0, tL2 / n - rs.test.luma * rs.test.luma));
        rs.test.p10 = percentile_from_hist(hTest, cnt, 0.10);
        rs.test.p15 = percentile_from_hist(hTest, cnt, 0.15);
        rs.test.p25 = percentile_from_hist(hTest, cnt, 0.25);
        rs.test.p50 = percentile_from_hist(hTest, cnt, 0.50);
        rs.test.p85 = percentile_from_hist(hTest, cnt, 0.85);
        rs.test.p99 = percentile_from_hist(hTest, cnt, 0.99);
        rs.test.count = cnt;

        rs.mae = sumAbs / (3.0 * n);
        rs.dLuma = rs.test.luma - rs.ref.luma;
    }

    free(hRef);
    free(hTest);
    return rs;
}

static void write_json_string(FILE *f, const char *s) {
    fputc('"', f);
    if (s) {
        for (const unsigned char *p = (const unsigned char *)s; *p; p++) {
            switch (*p) {
                case '"':  fputs("\\\"", f); break;
                case '\\': fputs("\\\\", f); break;
                case '\b': fputs("\\b", f); break;
                case '\f': fputs("\\f", f); break;
                case '\n': fputs("\\n", f); break;
                case '\r': fputs("\\r", f); break;
                case '\t': fputs("\\t", f); break;
                default:
                    if (*p < 0x20) fprintf(f, "\\u%04x", *p);
                    else fputc(*p, f);
                    break;
            }
        }
    }
    fputc('"', f);
}

typedef struct {
    const char *items[32];
    int count;
} FlagList;

static void add_flag(FlagList *fl, const char *flag) {
    if (fl->count < 32) {
        for (int i = 0; i < fl->count; i++) {
            if (strcmp(fl->items[i], flag) == 0) return;
        }
        fl->items[fl->count++] = flag;
    }
}

static void usage(const char *prog) {
    fprintf(stderr,
            "usage: %s <ref.png> <test.png> [--json out.json] [--heatmap out.png] "
            "[--vanilla vanilla.png] [--label name]\n",
            prog);
}

int main(int argc, char **argv) {
    @autoreleasepool {
        const char *refPath = NULL;
        const char *testPath = NULL;
        const char *jsonPath = NULL;
        const char *heatPath = NULL;
        const char *vanillaPath = NULL;
        const char *label = NULL;

        for (int i = 1; i < argc; i++) {
            if (strcmp(argv[i], "--json") == 0) {
                if (i + 1 >= argc) { usage(argv[0]); return 2; }
                jsonPath = argv[++i];
            } else if (strcmp(argv[i], "--heatmap") == 0) {
                if (i + 1 >= argc) { usage(argv[0]); return 2; }
                heatPath = argv[++i];
            } else if (strcmp(argv[i], "--vanilla") == 0) {
                if (i + 1 >= argc) { usage(argv[0]); return 2; }
                vanillaPath = argv[++i];
            } else if (strcmp(argv[i], "--label") == 0) {
                if (i + 1 >= argc) { usage(argv[0]); return 2; }
                label = argv[++i];
            } else if (strcmp(argv[i], "-h") == 0 || strcmp(argv[i], "--help") == 0) {
                usage(argv[0]);
                return 0;
            } else if (argv[i][0] == '-') {
                fprintf(stderr, "error: unknown option: %s\n", argv[i]);
                usage(argv[0]);
                return 2;
            } else if (!refPath) {
                refPath = argv[i];
            } else if (!testPath) {
                testPath = argv[i];
            } else {
                fprintf(stderr, "error: unexpected positional argument: %s\n", argv[i]);
                usage(argv[0]);
                return 2;
            }
        }

        if (!refPath || !testPath) {
            usage(argv[0]);
            return 2;
        }

        int w = 0, h = 0, tw = 0, th = 0, origTW = 0, origTH = 0;
        uint8_t *ref = load_rgba(refPath, 0, 0, &w, &h, NULL, NULL);
        if (!ref) {
            fprintf(stderr, "error: failed to load ref PNG: %s\n", refPath);
            return 1;
        }
        uint8_t *test = load_rgba(testPath, w, h, &tw, &th, &origTW, &origTH);
        if (!test) {
            fprintf(stderr, "error: failed to load test PNG: %s\n", testPath);
            free(ref);
            return 1;
        }
        int resizedTest = (origTW != w || origTH != h);

        uint8_t *vanilla = NULL;
        int vw = 0, vh = 0;
        if (vanillaPath) {
            vanilla = load_rgba(vanillaPath, w, h, &vw, &vh, NULL, NULL);
            if (!vanilla) {
                fprintf(stderr, "error: failed to load vanilla PNG: %s\n", vanillaPath);
                free(ref);
                free(test);
                return 1;
            }
        }

        /* Global ROI excludes top window/FPS pill (3%) and bottom hotbar (6%). */
        int yStart = (int)(h * 0.03);
        int yEnd = (int)(h * 0.94);
        if (yEnd <= yStart) {
            yStart = 0;
            yEnd = h;
        }

        uint8_t *heat = heatPath ? (uint8_t *)malloc((size_t)w * (size_t)h * 4) : NULL;
        uint64_t *lHistRef = (uint64_t *)calloc(LUMA_BINS, sizeof(uint64_t));
        uint64_t *lHistTest = (uint64_t *)calloc(LUMA_BINS, sizeof(uint64_t));
        uint64_t hLRef[HIST_BINS] = {0}, hLTest[HIST_BINS] = {0};
        uint64_t hRRef[HIST_BINS] = {0}, hRTest[HIST_BINS] = {0};
        uint64_t hGRef[HIST_BINS] = {0}, hGTest[HIST_BINS] = {0};
        uint64_t hBRef[HIST_BINS] = {0}, hBTest[HIST_BINS] = {0};

        double sumAbs = 0.0, sumSq = 0.0;
        double sumDR = 0.0, sumDG = 0.0, sumDB = 0.0, sumDL = 0.0;
        double sumRefL = 0.0, sumTestL = 0.0;
        double sumRefS = 0.0, sumTestS = 0.0;
        double sumVanillaAbs = 0.0;
        uint64_t globalCnt = 0;

        for (int y = 0; y < h; y++) {
            const uint8_t *prRow = ref + (size_t)y * w * 4;
            const uint8_t *ptRow = test + (size_t)y * w * 4;
            const uint8_t *pvRow = vanilla ? (vanilla + (size_t)y * w * 4) : NULL;
            uint8_t *phRow = heat ? (heat + (size_t)y * w * 4) : NULL;
            int inGlobal = (y >= yStart && y < yEnd);

            for (int x = 0; x < w; x++) {
                uint8_t rr = prRow[x * 4], rg = prRow[x * 4 + 1], rb = prRow[x * 4 + 2];
                uint8_t tr = ptRow[x * 4], tg = ptRow[x * 4 + 1], tb = ptRow[x * 4 + 2];

                if (inGlobal) {
                    double dr = (double)tr - (double)rr;
                    double dg = (double)tg - (double)rg;
                    double db = (double)tb - (double)rb;
                    double rl = luma_of(rr, rg, rb);
                    double tl = luma_of(tr, tg, tb);

                    sumAbs += fabs(dr) + fabs(dg) + fabs(db);
                    sumSq += dr * dr + dg * dg + db * db;
                    sumDR += dr;
                    sumDG += dg;
                    sumDB += db;
                    sumDL += (tl - rl);
                    sumRefL += rl;
                    sumTestL += tl;
                    sumRefS += sat_of(rr, rg, rb);
                    sumTestS += sat_of(tr, tg, tb);

                    lHistRef[luma_bin(rl)]++;
                    lHistTest[luma_bin(tl)]++;

                    int rli = (int)(rl + 0.5);
                    if (rli < 0) rli = 0; else if (rli > 255) rli = 255;
                    int tli = (int)(tl + 0.5);
                    if (tli < 0) tli = 0; else if (tli > 255) tli = 255;
                    hLRef[rli >> 2]++;
                    hLTest[tli >> 2]++;
                    hRRef[rr >> 2]++; hRTest[tr >> 2]++;
                    hGRef[rg >> 2]++; hGTest[tg >> 2]++;
                    hBRef[rb >> 2]++; hBTest[tb >> 2]++;

                    if (pvRow) {
                        uint8_t vr = pvRow[x * 4], vg = pvRow[x * 4 + 1], vb = pvRow[x * 4 + 2];
                        sumVanillaAbs += fabs((double)vr - rr) +
                                         fabs((double)vg - rg) +
                                         fabs((double)vb - rb);
                    }
                    globalCnt++;
                }

                if (phRow) {
                    int d = (abs((int)tr - rr) + abs((int)tg - rg) + abs((int)tb - rb)) / 3;
                    int v = d * 3;
                    if (v > 255) v = 255;
                    phRow[x * 4 + 0] = (uint8_t)(v < 128 ? v * 2 : 255);
                    phRow[x * 4 + 1] = (uint8_t)(v < 128 ? v * 2 : (255 - v) * 2);
                    phRow[x * 4 + 2] = (uint8_t)(v < 64 ? 64 + v * 2 : (v < 160 ? (160 - v) * 2 : 0));
                    phRow[x * 4 + 3] = 255;
                }
            }
        }

        double gn = globalCnt > 0 ? (double)globalCnt : 1.0;
        double mae = sumAbs / (3.0 * gn);
        double mse = sumSq / (3.0 * gn);
        double rmse = sqrt(mse);
        double psnr = mse > 1e-9 ? 10.0 * log10((255.0 * 255.0) / mse) : 99.0;
        double ssim = compute_ssim(ref, test, w, 0, yStart, w, yEnd);
        double dR = sumDR / gn;
        double dG = sumDG / gn;
        double dB = sumDB / gn;
        double dLuma = sumDL / gn;
        double refLuma = sumRefL / gn;
        double testLuma = sumTestL / gn;
        double refSat = sumRefS / gn;
        double testSat = sumTestS / gn;

        double p05Ref = percentile_from_hist(lHistRef, globalCnt, 0.05);
        double p95Ref = percentile_from_hist(lHistRef, globalCnt, 0.95);
        double p99Ref = percentile_from_hist(lHistRef, globalCnt, 0.99);
        double p05Test = percentile_from_hist(lHistTest, globalCnt, 0.05);
        double p95Test = percentile_from_hist(lHistTest, globalCnt, 0.95);
        double p99Test = percentile_from_hist(lHistTest, globalCnt, 0.99);

        double histCorrLuma = pearson_corr(hLRef, hLTest, HIST_BINS);
        double histCorrRGB = (pearson_corr(hRRef, hRTest, HIST_BINS) +
                              pearson_corr(hGRef, hGTest, HIST_BINS) +
                              pearson_corr(hBRef, hBTest, HIST_BINS)) / 3.0;

        free(lHistRef);
        free(lHistTest);

        double vanillaMae = 0.0, maeReductionPct = 0.0;
        if (vanilla) {
            vanillaMae = sumVanillaAbs / (3.0 * gn);
            maeReductionPct = vanillaMae > 1e-9
                                  ? 100.0 * (vanillaMae - mae) / vanillaMae
                                  : 0.0;
        }

        SunStats sunRef = analyze_sun(ref, w, h);
        SunStats sunTest = analyze_sun(test, w, h);
        double sunDU = sunTest.u - sunRef.u;
        double sunDV = sunTest.v - sunRef.v;
        double sunDist = sqrt(sunDU * sunDU + sunDV * sunDV);

        RegionStats skyUpper = analyze_region(ref, test, w, h, 0.00, 1.00, 0.03, 0.28);
        RegionStats waterSun = analyze_region(ref, test, w, h, 0.45, 0.95, 0.48, 0.72);
        RegionStats terrain = analyze_region(ref, test, w, h, 0.00, 0.48, 0.50, 0.92);

        double waterRefRange = waterSun.ref.p99 - waterSun.ref.p10;
        double waterTestRange = waterSun.test.p99 - waterSun.test.p10;
        double terrainRefContrast = terrain.ref.p85 / fmax(terrain.ref.p15, 1.0);
        double terrainTestContrast = terrain.test.p85 / fmax(terrain.test.p15, 1.0);

        /* Auto-detected semantic visual defect flags. */
        FlagList flags = {{0}, 0};

        /* 1. Sun: only assert when ref actually exhibits a visible bright sun peak. */
        double refSunLift = sunRef.p995 - sunRef.p50;
        double testSunLift = sunTest.p995 - sunTest.p50;
        int refHasSun = (sunRef.p995 >= 215.0 && refSunLift >= 18.0 && sunRef.spread <= 0.16);
        if (refHasSun) {
            int misplaced = (sunDist > 0.12);
            int dimPeak = (sunTest.p995 < sunRef.p995 - 18.0) || (testSunLift < refSunLift * 0.45);
            int washedOut = (sunTest.spread > fmax(sunRef.spread * 2.2, 0.18));
            if (misplaced || dimPeak || washedOut) {
                add_flag(&flags, "MISSING_OR_MISPLACED_SUN");
            }
        } else if (sunRef.p995 >= 200.0 && sunDist > 0.20) {
            add_flag(&flags, "MISSING_OR_MISPLACED_SUN");
        }

        /* 2. Flat clouds / missing upper-sky contrast. */
        if (skyUpper.ref.lumaStd >= 14.0 &&
            (skyUpper.test.lumaStd < skyUpper.ref.lumaStd * 0.65 ||
             skyUpper.ref.lumaStd - skyUpper.test.lumaStd >= 12.0)) {
            add_flag(&flags, "FLAT_CLOUDS");
        }

        /* 3. Water sun reflection glint (missing peak or collapsed dynamic range).
         * Also check p99 - p25 so dark shoreline foliage at the left edge of the
         * ROI cannot mask a flat/milky water reflection. */
        double waterRefRange25 = waterSun.ref.p99 - waterSun.ref.p25;
        double waterTestRange25 = waterSun.test.p99 - waterSun.test.p25;
        if ((waterRefRange >= 55.0 && waterTestRange < waterRefRange * 0.60) ||
            (waterRefRange25 >= 75.0 && waterTestRange25 < waterRefRange25 * 0.55) ||
            (waterSun.ref.p99 >= 220.0 && waterSun.test.p99 < waterSun.ref.p99 - 22.0)) {
            add_flag(&flags, "MISSING_WATER_GLINT");
        }

        /* 4. Milky / lifted dark ocean troughs (check both p10 and p25 to ignore
         * small shoreline overlap while staying inside the water_sun ROI). */
        if (waterSun.test.p10 > waterSun.ref.p10 + 25.0 ||
            waterSun.test.p25 > waterSun.ref.p25 + 28.0 ||
            (waterSun.ref.luma < 175.0 && waterSun.test.luma > waterSun.ref.luma + 30.0)) {
            add_flag(&flags, "MILKY_WATER");
        }

        /* 5. Low terrain shadow-to-sunlit contrast. */
        if (terrainRefContrast >= 1.8 &&
            terrainTestContrast < terrainRefContrast * 0.72) {
            add_flag(&flags, "LOW_TERRAIN_CONTRAST");
        }

        /* 6. Global exposure. */
        if (dLuma > 18.0 || (p95Test > p95Ref + 20.0 && dLuma > 10.0) ||
            (p95Test >= 248.0 && p95Ref < 232.0)) {
            add_flag(&flags, "OVEREXPOSED");
        } else if (dLuma < -20.0) {
            add_flag(&flags, "UNDEREXPOSED");
        }

        /* 7. Color cast (dominant channel shifted relative to both others). */
        double blueBias = dB - 0.5 * (dR + dG);
        double greenBias = dG - 0.5 * (dR + dB);
        double redBias = dR - 0.5 * (dG + dB);
        if (blueBias > 12.0 && dB > 10.0 && dB > dR + 6.0 && dB > dG + 6.0) {
            add_flag(&flags, "TOO_BLUE");
        }
        if (greenBias > 10.0 && dG > 8.0 && dG > dR + 6.0 && dG > dB + 6.0) {
            add_flag(&flags, "TOO_GREEN");
        }
        if (redBias > 14.0 && dR > 12.0 && dR > dG + 6.0 && dR > dB + 6.0) {
            add_flag(&flags, "TOO_RED");
        }

        /* 8. Worse than vanilla (when --vanilla supplied). */
        if (vanilla && vanillaMae > 1e-9 && mae > vanillaMae) {
            add_flag(&flags, "WORSE_THAN_VANILLA");
        }

        if (heat) {
            if (!save_png(heatPath, heat, w, h)) {
                fprintf(stderr, "error: failed to write heatmap PNG: %s\n", heatPath);
                free(heat);
                free(ref);
                free(test);
                if (vanilla) free(vanilla);
                return 1;
            }
            free(heat);
        }

        FILE *out = jsonPath ? fopen(jsonPath, "w") : stdout;
        if (!out) {
            fprintf(stderr, "error: failed to open JSON output: %s\n", jsonPath);
            free(ref);
            free(test);
            if (vanilla) free(vanilla);
            return 1;
        }

        fprintf(out, "{\n");
        if (label) {
            fprintf(out, "  \"label\": ");
            write_json_string(out, label);
            fprintf(out, ",\n");
        }
        fprintf(out, "  \"ref\": "); write_json_string(out, refPath); fprintf(out, ",\n");
        fprintf(out, "  \"test\": "); write_json_string(out, testPath); fprintf(out, ",\n");
        fprintf(out, "  \"width\": %d,\n  \"height\": %d,\n", w, h);
        if (resizedTest) {
            fprintf(out, "  \"resizedTest\": true,\n  \"testOrigWidth\": %d,\n  \"testOrigHeight\": %d,\n",
                    origTW, origTH);
        }
        fprintf(out, "  \"mae\": %.3f,\n", mae);
        fprintf(out, "  \"rmse\": %.3f,\n", rmse);
        fprintf(out, "  \"psnr\": %.3f,\n", psnr);
        fprintf(out, "  \"ssim\": %.5f,\n", ssim);
        fprintf(out, "  \"dR\": %.2f,\n", dR);
        fprintf(out, "  \"dG\": %.2f,\n", dG);
        fprintf(out, "  \"dB\": %.2f,\n", dB);
        fprintf(out, "  \"dLuma\": %.2f,\n", dLuma);
        fprintf(out, "  \"refLuma\": %.2f,\n", refLuma);
        fprintf(out, "  \"testLuma\": %.2f,\n", testLuma);
        fprintf(out, "  \"refSat\": %.4f,\n", refSat);
        fprintf(out, "  \"testSat\": %.4f,\n", testSat);
        fprintf(out, "  \"p05Ref\": %.1f,\n", p05Ref);
        fprintf(out, "  \"p95Ref\": %.1f,\n", p95Ref);
        fprintf(out, "  \"p99Ref\": %.1f,\n", p99Ref);
        fprintf(out, "  \"p05Test\": %.1f,\n", p05Test);
        fprintf(out, "  \"p95Test\": %.1f,\n", p95Test);
        fprintf(out, "  \"p99Test\": %.1f,\n", p99Test);
        fprintf(out, "  \"histCorrLuma\": %.5f,\n", histCorrLuma);
        fprintf(out, "  \"histCorrRGB\": %.5f,\n", histCorrRGB);
        if (vanilla) {
            fprintf(out, "  \"vanilla\": "); write_json_string(out, vanillaPath); fprintf(out, ",\n");
            fprintf(out, "  \"vanillaMae\": %.3f,\n", vanillaMae);
            fprintf(out, "  \"maeReductionPct\": %.2f,\n", maeReductionPct);
        }

        fprintf(out, "  \"sun\": {\n");
        fprintf(out, "    \"ref\": {\"u\": %.4f, \"v\": %.4f, \"p995\": %.1f, \"p50\": %.1f, \"spread\": %.4f},\n",
                sunRef.u, sunRef.v, sunRef.p995, sunRef.p50, sunRef.spread);
        fprintf(out, "    \"test\": {\"u\": %.4f, \"v\": %.4f, \"p995\": %.1f, \"p50\": %.1f, \"spread\": %.4f},\n",
                sunTest.u, sunTest.v, sunTest.p995, sunTest.p50, sunTest.spread);
        fprintf(out, "    \"sunDist\": %.4f,\n", sunDist);
        fprintf(out, "    \"refSunPeak\": %.1f,\n", sunRef.p995);
        fprintf(out, "    \"testSunPeak\": %.1f\n", sunTest.p995);
        fprintf(out, "  },\n");

        fprintf(out, "  \"sky_upper\": {\n");
        fprintf(out, "    \"ref\": {\"meanR\": %.2f, \"meanG\": %.2f, \"meanB\": %.2f, \"luma\": %.2f, \"sat\": %.4f, \"lumaStd\": %.2f},\n",
                skyUpper.ref.meanR, skyUpper.ref.meanG, skyUpper.ref.meanB,
                skyUpper.ref.luma, skyUpper.ref.sat, skyUpper.ref.lumaStd);
        fprintf(out, "    \"test\": {\"meanR\": %.2f, \"meanG\": %.2f, \"meanB\": %.2f, \"luma\": %.2f, \"sat\": %.4f, \"lumaStd\": %.2f},\n",
                skyUpper.test.meanR, skyUpper.test.meanG, skyUpper.test.meanB,
                skyUpper.test.luma, skyUpper.test.sat, skyUpper.test.lumaStd);
        fprintf(out, "    \"mae\": %.3f,\n    \"dLuma\": %.2f\n", skyUpper.mae, skyUpper.dLuma);
        fprintf(out, "  },\n");

        fprintf(out, "  \"water_sun\": {\n");
        fprintf(out, "    \"ref\": {\"meanR\": %.2f, \"meanG\": %.2f, \"meanB\": %.2f, \"luma\": %.2f, \"p10\": %.1f, \"p25\": %.1f, \"p99\": %.1f, \"range\": %.1f},\n",
                waterSun.ref.meanR, waterSun.ref.meanG, waterSun.ref.meanB,
                waterSun.ref.luma, waterSun.ref.p10, waterSun.ref.p25, waterSun.ref.p99, waterRefRange);
        fprintf(out, "    \"test\": {\"meanR\": %.2f, \"meanG\": %.2f, \"meanB\": %.2f, \"luma\": %.2f, \"p10\": %.1f, \"p25\": %.1f, \"p99\": %.1f, \"range\": %.1f},\n",
                waterSun.test.meanR, waterSun.test.meanG, waterSun.test.meanB,
                waterSun.test.luma, waterSun.test.p10, waterSun.test.p25, waterSun.test.p99, waterTestRange);
        fprintf(out, "    \"mae\": %.3f,\n    \"dLuma\": %.2f\n", waterSun.mae, waterSun.dLuma);
        fprintf(out, "  },\n");

        fprintf(out, "  \"terrain\": {\n");
        fprintf(out, "    \"ref\": {\"meanR\": %.2f, \"meanG\": %.2f, \"meanB\": %.2f, \"luma\": %.2f, \"sat\": %.4f, \"p15\": %.1f, \"p85\": %.1f, \"contrast\": %.3f},\n",
                terrain.ref.meanR, terrain.ref.meanG, terrain.ref.meanB,
                terrain.ref.luma, terrain.ref.sat, terrain.ref.p15, terrain.ref.p85, terrainRefContrast);
        fprintf(out, "    \"test\": {\"meanR\": %.2f, \"meanG\": %.2f, \"meanB\": %.2f, \"luma\": %.2f, \"sat\": %.4f, \"p15\": %.1f, \"p85\": %.1f, \"contrast\": %.3f},\n",
                terrain.test.meanR, terrain.test.meanG, terrain.test.meanB,
                terrain.test.luma, terrain.test.sat, terrain.test.p15, terrain.test.p85, terrainTestContrast);
        fprintf(out, "    \"mae\": %.3f,\n    \"dLuma\": %.2f\n", terrain.mae, terrain.dLuma);
        fprintf(out, "  },\n");

        fprintf(out, "  \"flags\": [");
        for (int i = 0; i < flags.count; i++) {
            if (i > 0) fprintf(out, ", ");
            write_json_string(out, flags.items[i]);
        }
        fprintf(out, "]\n}\n");

        if (jsonPath) fclose(out);
        free(ref);
        free(test);
        if (vanilla) free(vanilla);
        return 0;
    }
}