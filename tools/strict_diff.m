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
#define ERR_SUM_BINS 766 /* |dR| + |dG| + |dB| in 0 .. 765 (exact) */

static inline double luma_of(uint8_t r, uint8_t g, uint8_t b) {
    return 0.2126 * (double)r + 0.7152 * (double)g + 0.0722 * (double)b;
}

static inline int luma_bin(double l) {
    int idx = (int)(l * 10.0 + 0.5);
    if (idx < 0) return 0;
    if (idx >= LUMA_BINS) return LUMA_BINS - 1;
    return idx;
}

static inline uint8_t clamp_u8(int v) {
    if (v < 0) return 0;
    if (v > 255) return 255;
    return (uint8_t)v;
}

/* Load an image as 8-bit RGBA while strictly ignoring the source alpha channel
 * so PNGs whose alpha=0 preserve their RGB bytes instead of compositing black.
 * Matches tools/visual_diff.m loading conventions.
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

static CGImageRef wrap_rgba_image(const uint8_t *rgba, int w, int h, CGColorSpaceRef cs) {
    CGDataProviderRef prov = CGDataProviderCreateWithData(
        NULL, rgba, (size_t)w * (size_t)h * 4, NULL);
    if (!prov) return NULL;
    CGImageRef img = CGImageCreate(
        (size_t)w, (size_t)h, 8, 32, (size_t)w * 4, cs,
        kCGImageAlphaNoneSkipLast | kCGBitmapByteOrder32Big,
        prov, NULL, false, kCGRenderingIntentDefault);
    CGDataProviderRelease(prov);
    return img;
}

static int save_png(const char *path, const uint8_t *rgba, int w, int h) {
    CGColorSpaceRef cs = CGColorSpaceCreateWithName(kCGColorSpaceSRGB);
    if (!cs) cs = CGColorSpaceCreateDeviceRGB();
    CGImageRef img = wrap_rgba_image(rgba, w, h, cs);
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
    if (cs) CGColorSpaceRelease(cs);
    return ok;
}

static double percentile_from_hist(const uint64_t *hist, int nBins, uint64_t total,
                                   double q, double scale) {
    if (total == 0) return 0.0;
    if (q <= 0.0) {
        for (int i = 0; i < nBins; i++) {
            if (hist[i] > 0) return (double)i * scale;
        }
        return 0.0;
    }
    if (q >= 1.0) {
        for (int i = nBins - 1; i >= 0; i--) {
            if (hist[i] > 0) return (double)i * scale;
        }
        return (double)(nBins - 1) * scale;
    }
    double target = q * (double)(total - 1);
    uint64_t idxLo = (uint64_t)floor(target);
    uint64_t idxHi = (uint64_t)ceil(target);
    double frac = target - (double)idxLo;
    uint64_t cum = 0;
    int binLo = -1, binHi = -1;
    for (int i = 0; i < nBins; i++) {
        cum += hist[i];
        if (binLo < 0 && cum > idxLo) binLo = i;
        if (cum > idxHi) {
            binHi = i;
            break;
        }
    }
    if (binLo < 0) binLo = nBins - 1;
    if (binHi < 0) binHi = binLo;
    return ((double)binLo * (1.0 - frac) + (double)binHi * frac) * scale;
}

/* Full-resolution stride-1 8x8 windowed luminance SSIM via separable ring buffers
 * (drift-free 8-element horizontal sums + 8-row vertical sums in double precision).
 */
static double compute_ssim_8x8(const uint8_t *a, const uint8_t *b, int w, int h) {
    const double C1 = (0.01 * 255.0) * (0.01 * 255.0);
    const double C2 = (0.03 * 255.0) * (0.03 * 255.0);
    if (w <= 0 || h <= 0) return 0.0;

    if (w < 8 || h < 8) {
        double n = (double)w * (double)h;
        double sa = 0, sb = 0, saa = 0, sbb = 0, sab = 0;
        for (int y = 0; y < h; y++) {
            const uint8_t *pa = a + (size_t)y * w * 4;
            const uint8_t *pb = b + (size_t)y * w * 4;
            for (int x = 0; x < w; x++) {
                double la = luma_of(pa[x * 4], pa[x * 4 + 1], pa[x * 4 + 2]);
                double lb = luma_of(pb[x * 4], pb[x * 4 + 1], pb[x * 4 + 2]);
                sa += la; sb += lb; saa += la * la; sbb += lb * lb; sab += la * lb;
            }
        }
        double ma = sa / n, mb = sb / n;
        double den = n > 1.0 ? (n - 1.0) : 1.0;
        double va = fmax(0.0, (saa - sa * ma) / den);
        double vb = fmax(0.0, (sbb - sb * mb) / den);
        double cov = (sab - sa * mb) / den;
        return ((2.0 * ma * mb + C1) * (2.0 * cov + C2)) /
               ((ma * ma + mb * mb + C1) * (va + vb + C2));
    }

    int outW = w - 7;
    size_t ringStride = (size_t)outW;
    double *ringA = (double *)malloc(8 * ringStride * sizeof(double));
    double *ringB = (double *)malloc(8 * ringStride * sizeof(double));
    double *ringAA = (double *)malloc(8 * ringStride * sizeof(double));
    double *ringBB = (double *)malloc(8 * ringStride * sizeof(double));
    double *ringAB = (double *)malloc(8 * ringStride * sizeof(double));
    double *rowLA = (double *)malloc((size_t)w * sizeof(double));
    double *rowLB = (double *)malloc((size_t)w * sizeof(double));
    if (!ringA || !ringB || !ringAA || !ringBB || !ringAB || !rowLA || !rowLB) {
        free(ringA); free(ringB); free(ringAA); free(ringBB); free(ringAB);
        free(rowLA); free(rowLB);
        return 0.0;
    }

    double ssimSum = 0.0;
    uint64_t count = 0;

    for (int y = 0; y < h; y++) {
        const uint8_t *pa = a + (size_t)y * w * 4;
        const uint8_t *pb = b + (size_t)y * w * 4;
        for (int x = 0; x < w; x++) {
            rowLA[x] = 0.2126 * (double)pa[x * 4] + 0.7152 * (double)pa[x * 4 + 1] + 0.0722 * (double)pa[x * 4 + 2];
            rowLB[x] = 0.2126 * (double)pb[x * 4] + 0.7152 * (double)pb[x * 4 + 1] + 0.0722 * (double)pb[x * 4 + 2];
        }

        size_t slot = (size_t)(y & 7) * ringStride;
        double *hA = ringA + slot;
        double *hB = ringB + slot;
        double *hAA = ringAA + slot;
        double *hBB = ringBB + slot;
        double *hAB = ringAB + slot;

        for (int x = 0; x < outW; x++) {
            double sa = 0, sb = 0, saa = 0, sbb = 0, sab = 0;
            for (int k = 0; k < 8; k++) {
                double la = rowLA[x + k];
                double lb = rowLB[x + k];
                sa += la;
                sb += lb;
                saa += la * la;
                sbb += lb * lb;
                sab += la * lb;
            }
            hA[x] = sa;
            hB[x] = sb;
            hAA[x] = saa;
            hBB[x] = sbb;
            hAB[x] = sab;
        }

        if (y >= 7) {
            const double inv64 = 1.0 / 64.0;
            const double inv63 = 1.0 / 63.0;
            const double *rA0 = ringA, *rA1 = ringA + ringStride, *rA2 = ringA + 2 * ringStride, *rA3 = ringA + 3 * ringStride;
            const double *rA4 = ringA + 4 * ringStride, *rA5 = ringA + 5 * ringStride, *rA6 = ringA + 6 * ringStride, *rA7 = ringA + 7 * ringStride;
            const double *rB0 = ringB, *rB1 = ringB + ringStride, *rB2 = ringB + 2 * ringStride, *rB3 = ringB + 3 * ringStride;
            const double *rB4 = ringB + 4 * ringStride, *rB5 = ringB + 5 * ringStride, *rB6 = ringB + 6 * ringStride, *rB7 = ringB + 7 * ringStride;
            const double *rAA0 = ringAA, *rAA1 = ringAA + ringStride, *rAA2 = ringAA + 2 * ringStride, *rAA3 = ringAA + 3 * ringStride;
            const double *rAA4 = ringAA + 4 * ringStride, *rAA5 = ringAA + 5 * ringStride, *rAA6 = ringAA + 6 * ringStride, *rAA7 = ringAA + 7 * ringStride;
            const double *rBB0 = ringBB, *rBB1 = ringBB + ringStride, *rBB2 = ringBB + 2 * ringStride, *rBB3 = ringBB + 3 * ringStride;
            const double *rBB4 = ringBB + 4 * ringStride, *rBB5 = ringBB + 5 * ringStride, *rBB6 = ringBB + 6 * ringStride, *rBB7 = ringBB + 7 * ringStride;
            const double *rAB0 = ringAB, *rAB1 = ringAB + ringStride, *rAB2 = ringAB + 2 * ringStride, *rAB3 = ringAB + 3 * ringStride;
            const double *rAB4 = ringAB + 4 * ringStride, *rAB5 = ringAB + 5 * ringStride, *rAB6 = ringAB + 6 * ringStride, *rAB7 = ringAB + 7 * ringStride;

            double rowSum = 0.0;
            for (int x = 0; x < outW; x++) {
                double sa = rA0[x] + rA1[x] + rA2[x] + rA3[x] + rA4[x] + rA5[x] + rA6[x] + rA7[x];
                double sb = rB0[x] + rB1[x] + rB2[x] + rB3[x] + rB4[x] + rB5[x] + rB6[x] + rB7[x];
                double saa = rAA0[x] + rAA1[x] + rAA2[x] + rAA3[x] + rAA4[x] + rAA5[x] + rAA6[x] + rAA7[x];
                double sbb = rBB0[x] + rBB1[x] + rBB2[x] + rBB3[x] + rBB4[x] + rBB5[x] + rBB6[x] + rBB7[x];
                double sab = rAB0[x] + rAB1[x] + rAB2[x] + rAB3[x] + rAB4[x] + rAB5[x] + rAB6[x] + rAB7[x];

                double ma = sa * inv64;
                double mb = sb * inv64;
                double va = (saa - sa * ma) * inv63;
                double vb = (sbb - sb * mb) * inv63;
                if (va < 0.0) va = 0.0;
                if (vb < 0.0) vb = 0.0;
                double cov = (sab - sa * mb) * inv63;
                rowSum += ((2.0 * ma * mb + C1) * (2.0 * cov + C2)) /
                          ((ma * ma + mb * mb + C1) * (va + vb + C2));
            }
            ssimSum += rowSum;
            count += (uint64_t)outW;
        }
    }

    free(ringA); free(ringB); free(ringAA); free(ringBB); free(ringAB);
    free(rowLA); free(rowLB);
    return count > 0 ? ssimSum / (double)count : 0.0;
}

typedef struct {
    const char *name;
    double x0, y0, x1, y1;
} RegionDef;

typedef struct {
    double mae, maePct;
    double dR, dG, dB;
    double refRGB[3];
    double testRGB[3];
    double pctOver12;
    uint64_t count;
} RegionMetrics;

static RegionMetrics eval_region(const uint8_t *ref, const uint8_t *test, int w, int h,
                                 double fx0, double fy0, double fx1, double fy1) {
    RegionMetrics m;
    memset(&m, 0, sizeof(m));
    int x0 = (int)(w * fx0);
    int y0 = (int)(h * fy0);
    int x1 = (int)(w * fx1);
    int y1 = (int)(h * fy1);
    if (x0 < 0) x0 = 0;
    if (y0 < 0) y0 = 0;
    if (x1 > w) x1 = w;
    if (y1 > h) y1 = h;
    if (x1 <= x0 || y1 <= y0) return m;

    uint64_t sumAbs = 0;
    int64_t sumDR = 0, sumDG = 0, sumDB = 0;
    uint64_t sumRR = 0, sumRG = 0, sumRB = 0;
    uint64_t sumTR = 0, sumTG = 0, sumTB = 0;
    uint64_t over12 = 0;
    uint64_t cnt = 0;

    for (int y = y0; y < y1; y++) {
        const uint8_t *pr = ref + ((size_t)y * w + x0) * 4;
        const uint8_t *pt = test + ((size_t)y * w + x0) * 4;
        int len = x1 - x0;
        for (int i = 0; i < len; i++) {
            int rr = pr[i * 4], rg = pr[i * 4 + 1], rb = pr[i * 4 + 2];
            int tr = pt[i * 4], tg = pt[i * 4 + 1], tb = pt[i * 4 + 2];
            int dr = tr - rr, dg = tg - rg, db = tb - rb;
            int s = abs(dr) + abs(dg) + abs(db);
            sumAbs += (uint64_t)s;
            sumDR += dr; sumDG += dg; sumDB += db;
            sumRR += (uint64_t)rr; sumRG += (uint64_t)rg; sumRB += (uint64_t)rb;
            sumTR += (uint64_t)tr; sumTG += (uint64_t)tg; sumTB += (uint64_t)tb;
            /* err > 12.75 <=> (|dR|+|dG|+|dB|)/3 > 12.75 <=> s > 38.25 <=> s >= 39 */
            if (s >= 39) over12++;
            cnt++;
        }
    }

    if (cnt > 0) {
        double n = (double)cnt;
        m.mae = (double)sumAbs / (3.0 * n);
        m.maePct = m.mae / 2.55;
        m.dR = (double)sumDR / n;
        m.dG = (double)sumDG / n;
        m.dB = (double)sumDB / n;
        m.refRGB[0] = (double)sumRR / n;
        m.refRGB[1] = (double)sumRG / n;
        m.refRGB[2] = (double)sumRB / n;
        m.testRGB[0] = (double)sumTR / n;
        m.testRGB[1] = (double)sumTG / n;
        m.testRGB[2] = (double)sumTB / n;
        m.pctOver12 = 100.0 * (double)over12 / n;
        m.count = cnt;
    }
    return m;
}

/* Locate brightest peak centroid inside sun_zone so the 1:1 crop centers on the sun. */
static void find_sun_center(const uint8_t *ref, int w, int h,
                            double fx0, double fy0, double fx1, double fy1,
                            int *outCX, int *outCY) {
    int x0 = (int)(w * fx0), y0 = (int)(h * fy0);
    int x1 = (int)(w * fx1), y1 = (int)(h * fy1);
    if (x0 < 0) x0 = 0;
    if (y0 < 0) y0 = 0;
    if (x1 > w) x1 = w;
    if (y1 > h) y1 = h;
    *outCX = (x0 + x1) / 2;
    *outCY = (y0 + y1) / 2;
    if (x1 <= x0 || y1 <= y0) return;

    double maxL = -1.0, sumL = 0.0;
    uint64_t total = 0;
    for (int y = y0; y < y1; y++) {
        const uint8_t *pr = ref + ((size_t)y * w + x0) * 4;
        for (int x = x0; x < x1; x++) {
            int i = x - x0;
            double l = luma_of(pr[i * 4], pr[i * 4 + 1], pr[i * 4 + 2]);
            if (l > maxL) maxL = l;
            sumL += l;
            total++;
        }
    }
    if (total == 0) return;
    double meanL = sumL / (double)total;
    if (maxL < meanL + 15.0) return;

    double thresh = fmax(maxL - 6.0, meanL + 0.85 * (maxL - meanL));
    double sx = 0.0, sy = 0.0;
    uint64_t cnt = 0;
    for (int y = y0; y < y1; y++) {
        const uint8_t *pr = ref + ((size_t)y * w + x0) * 4;
        for (int x = x0; x < x1; x++) {
            int i = x - x0;
            double l = luma_of(pr[i * 4], pr[i * 4 + 1], pr[i * 4 + 2]);
            if (l >= thresh) {
                sx += (double)x;
                sy += (double)y;
                cnt++;
            }
        }
    }
    if (cnt > 0) {
        *outCX = (int)(sx / (double)cnt + 0.5);
        *outCY = (int)(sy / (double)cnt + 0.5);
    }
}

/* Minimal 5x7 uppercase ASCII bitmap font (rows stored MSB=left in bits 4..0). */
static const uint8_t *glyph_5x7(char c) {
    if (c >= 'a' && c <= 'z') c = (char)(c - 'a' + 'A');
    static const uint8_t g_space[7] = {0x00,0x00,0x00,0x00,0x00,0x00,0x00};
    static const uint8_t g_0[7] = {0x0E,0x11,0x13,0x15,0x19,0x11,0x0E};
    static const uint8_t g_1[7] = {0x04,0x0C,0x04,0x04,0x04,0x04,0x0E};
    static const uint8_t g_2[7] = {0x0E,0x11,0x01,0x06,0x08,0x10,0x1F};
    static const uint8_t g_3[7] = {0x1F,0x02,0x04,0x06,0x01,0x11,0x0E};
    static const uint8_t g_4[7] = {0x02,0x06,0x0A,0x12,0x1F,0x02,0x02};
    static const uint8_t g_5[7] = {0x1F,0x10,0x1E,0x01,0x01,0x11,0x0E};
    static const uint8_t g_6[7] = {0x06,0x08,0x10,0x1E,0x11,0x11,0x0E};
    static const uint8_t g_7[7] = {0x1F,0x01,0x02,0x04,0x08,0x08,0x08};
    static const uint8_t g_8[7] = {0x0E,0x11,0x11,0x0E,0x11,0x11,0x0E};
    static const uint8_t g_9[7] = {0x0E,0x11,0x11,0x0F,0x01,0x02,0x0C};
    static const uint8_t g_A[7] = {0x0E,0x11,0x11,0x1F,0x11,0x11,0x11};
    static const uint8_t g_B[7] = {0x1E,0x11,0x11,0x1E,0x11,0x11,0x1E};
    static const uint8_t g_C[7] = {0x0E,0x11,0x10,0x10,0x10,0x11,0x0E};
    static const uint8_t g_D[7] = {0x1E,0x11,0x11,0x11,0x11,0x11,0x1E};
    static const uint8_t g_E[7] = {0x1F,0x10,0x10,0x1E,0x10,0x10,0x1F};
    static const uint8_t g_F[7] = {0x1F,0x10,0x10,0x1E,0x10,0x10,0x10};
    static const uint8_t g_G[7] = {0x0E,0x11,0x10,0x17,0x11,0x11,0x0F};
    static const uint8_t g_H[7] = {0x11,0x11,0x11,0x1F,0x11,0x11,0x11};
    static const uint8_t g_I[7] = {0x0E,0x04,0x04,0x04,0x04,0x04,0x0E};
    static const uint8_t g_J[7] = {0x07,0x02,0x02,0x02,0x02,0x12,0x0C};
    static const uint8_t g_K[7] = {0x11,0x12,0x14,0x18,0x14,0x12,0x11};
    static const uint8_t g_L[7] = {0x10,0x10,0x10,0x10,0x10,0x10,0x1F};
    static const uint8_t g_M[7] = {0x11,0x1B,0x15,0x15,0x11,0x11,0x11};
    static const uint8_t g_N[7] = {0x11,0x11,0x19,0x15,0x13,0x11,0x11};
    static const uint8_t g_O[7] = {0x0E,0x11,0x11,0x11,0x11,0x11,0x0E};
    static const uint8_t g_P[7] = {0x1E,0x11,0x11,0x1E,0x10,0x10,0x10};
    static const uint8_t g_Q[7] = {0x0E,0x11,0x11,0x11,0x15,0x12,0x0D};
    static const uint8_t g_R[7] = {0x1E,0x11,0x11,0x1E,0x14,0x12,0x11};
    static const uint8_t g_S[7] = {0x0F,0x10,0x10,0x0E,0x01,0x01,0x1E};
    static const uint8_t g_T[7] = {0x1F,0x04,0x04,0x04,0x04,0x04,0x04};
    static const uint8_t g_U[7] = {0x11,0x11,0x11,0x11,0x11,0x11,0x0E};
    static const uint8_t g_V[7] = {0x11,0x11,0x11,0x11,0x11,0x0A,0x04};
    static const uint8_t g_W[7] = {0x11,0x11,0x11,0x15,0x15,0x1B,0x11};
    static const uint8_t g_X[7] = {0x11,0x11,0x0A,0x04,0x0A,0x11,0x11};
    static const uint8_t g_Y[7] = {0x11,0x11,0x0A,0x04,0x04,0x04,0x04};
    static const uint8_t g_Z[7] = {0x1F,0x01,0x02,0x04,0x08,0x10,0x1F};
    static const uint8_t g_dot[7] = {0x00,0x00,0x00,0x00,0x00,0x0C,0x0C};
    static const uint8_t g_comma[7] = {0x00,0x00,0x00,0x00,0x04,0x04,0x08};
    static const uint8_t g_colon[7] = {0x00,0x0C,0x0C,0x00,0x0C,0x0C,0x00};
    static const uint8_t g_slash[7] = {0x01,0x02,0x02,0x04,0x08,0x08,0x10};
    static const uint8_t g_minus[7] = {0x00,0x00,0x00,0x1F,0x00,0x00,0x00};
    static const uint8_t g_under[7] = {0x00,0x00,0x00,0x00,0x00,0x00,0x1F};
    static const uint8_t g_plus[7] = {0x00,0x04,0x04,0x1F,0x04,0x04,0x00};
    static const uint8_t g_eq[7] = {0x00,0x00,0x1F,0x00,0x1F,0x00,0x00};
    static const uint8_t g_pct[7] = {0x18,0x19,0x02,0x04,0x08,0x13,0x03};
    static const uint8_t g_lp[7] = {0x02,0x04,0x08,0x08,0x08,0x04,0x02};
    static const uint8_t g_rp[7] = {0x08,0x04,0x02,0x02,0x02,0x04,0x08};
    static const uint8_t g_gt[7] = {0x10,0x08,0x04,0x02,0x04,0x08,0x10};
    static const uint8_t g_pipe[7] = {0x04,0x04,0x04,0x04,0x04,0x04,0x04};
    switch (c) {
        case '0': return g_0; case '1': return g_1; case '2': return g_2;
        case '3': return g_3; case '4': return g_4; case '5': return g_5;
        case '6': return g_6; case '7': return g_7; case '8': return g_8;
        case '9': return g_9; case 'A': return g_A; case 'B': return g_B;
        case 'C': return g_C; case 'D': return g_D; case 'E': return g_E;
        case 'F': return g_F; case 'G': return g_G; case 'H': return g_H;
        case 'I': return g_I; case 'J': return g_J; case 'K': return g_K;
        case 'L': return g_L; case 'M': return g_M; case 'N': return g_N;
        case 'O': return g_O; case 'P': return g_P; case 'Q': return g_Q;
        case 'R': return g_R; case 'S': return g_S; case 'T': return g_T;
        case 'U': return g_U; case 'V': return g_V; case 'W': return g_W;
        case 'X': return g_X; case 'Y': return g_Y; case 'Z': return g_Z;
        case '.': return g_dot; case ',': return g_comma; case ':': return g_colon;
        case '/': return g_slash; case '-': return g_minus; case '_': return g_under;
        case '+': return g_plus; case '=': return g_eq; case '%': return g_pct;
        case '(': return g_lp; case ')': return g_rp; case '>': return g_gt;
        case '|': return g_pipe;
        default: return g_space;
    }
}

static void fill_rect_alpha(uint8_t *buf, int bw, int bh,
                            int x0, int y0, int rw, int rh,
                            uint8_t r, uint8_t g, uint8_t b, double alpha) {
    int x1 = x0 + rw, y1 = y0 + rh;
    if (x0 < 0) x0 = 0;
    if (y0 < 0) y0 = 0;
    if (x1 > bw) x1 = bw;
    if (y1 > bh) y1 = bh;
    double inv = 1.0 - alpha;
    for (int y = y0; y < y1; y++) {
        uint8_t *row = buf + (size_t)y * bw * 4;
        for (int x = x0; x < x1; x++) {
            uint8_t *p = row + x * 4;
            p[0] = (uint8_t)(p[0] * inv + r * alpha + 0.5);
            p[1] = (uint8_t)(p[1] * inv + g * alpha + 0.5);
            p[2] = (uint8_t)(p[2] * inv + b * alpha + 0.5);
            p[3] = 255;
        }
    }
}

static void draw_badge(uint8_t *buf, int bw, int bh, int x, int y,
                       const char *text, int scale) {
    size_t len = strlen(text);
    if (len == 0) return;
    int padX = 6 * scale / 2 + 4;
    int padY = 4 * scale / 2 + 2;
    int textW = (int)len * 6 * scale - scale;
    int textH = 7 * scale;
    fill_rect_alpha(buf, bw, bh, x, y, textW + padX * 2, textH + padY * 2, 10, 10, 14, 0.72);

    int cx = x + padX;
    int cy = y + padY;
    for (size_t i = 0; i < len; i++) {
        const uint8_t *g = glyph_5x7(text[i]);
        for (int gy = 0; gy < 7; gy++) {
            uint8_t bits = g[gy];
            for (int gx = 0; gx < 5; gx++) {
                if ((bits >> (4 - gx)) & 1) {
                    int px0 = cx + gx * scale;
                    int py0 = cy + gy * scale;
                    for (int sy = 0; sy < scale; sy++) {
                        int py = py0 + sy;
                        if (py < 0 || py >= bh) continue;
                        uint8_t *row = buf + (size_t)py * bw * 4;
                        for (int sx = 0; sx < scale; sx++) {
                            int px = px0 + sx;
                            if (px < 0 || px >= bw) continue;
                            row[px * 4 + 0] = 245;
                            row[px * 4 + 1] = 245;
                            row[px * 4 + 2] = 245;
                            row[px * 4 + 3] = 255;
                        }
                    }
                }
            }
        }
        cx += 6 * scale;
    }
}

static void draw_hline(uint8_t *buf, int bw, int bh, int x0, int x1, int y,
                       int thick, uint8_t r, uint8_t g, uint8_t b) {
    fill_rect_alpha(buf, bw, bh, x0, y, x1 - x0, thick, r, g, b, 1.0);
}

static void draw_vline(uint8_t *buf, int bw, int bh, int x, int y0, int y1,
                       int thick, uint8_t r, uint8_t g, uint8_t b) {
    fill_rect_alpha(buf, bw, bh, x, y0, thick, y1 - y0, r, g, b, 1.0);
}

/* Blit a native 1:1 crop centered at (cx, cy) from src into dst at (dx, dy, cw, ch). */
static void blit_crop_1to1(const uint8_t *src, int sw, int sh,
                           int cx, int cy,
                           uint8_t *dst, int dw, int dh,
                           int dx, int dy, int cw, int ch) {
    int sx0 = cx - cw / 2;
    int sy0 = cy - ch / 2;
    if (sx0 + cw > sw) sx0 = sw - cw;
    if (sy0 + ch > sh) sy0 = sh - ch;
    if (sx0 < 0) sx0 = 0;
    if (sy0 < 0) sy0 = 0;

    for (int y = 0; y < ch; y++) {
        int ty = dy + y;
        if (ty < 0 || ty >= dh) continue;
        uint8_t *drow = dst + ((size_t)ty * dw + dx) * 4;
        int sy = sy0 + y;
        if (sy < 0 || sy >= sh) {
            for (int x = 0; x < cw; x++) {
                drow[x * 4 + 0] = 24; drow[x * 4 + 1] = 24;
                drow[x * 4 + 2] = 28; drow[x * 4 + 3] = 255;
            }
            continue;
        }
        const uint8_t *srow = src + (size_t)sy * sw * 4;
        for (int x = 0; x < cw; x++) {
            int sx = sx0 + x;
            if (sx < 0 || sx >= sw) {
                drow[x * 4 + 0] = 24; drow[x * 4 + 1] = 24;
                drow[x * 4 + 2] = 28; drow[x * 4 + 3] = 255;
            } else {
                drow[x * 4 + 0] = srow[sx * 4 + 0];
                drow[x * 4 + 1] = srow[sx * 4 + 1];
                drow[x * 4 + 2] = srow[sx * 4 + 2];
                drow[x * 4 + 3] = 255;
            }
        }
    }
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

static int build_audit_grid(const char *gridPath,
                            const uint8_t *ref, const uint8_t *test,
                            const uint8_t *diff5x, const uint8_t *biasMap,
                            int w, int h, const char *label,
                            double mae, double maePct, double nonCloudMae, double ssim) {
    const int GW = 2560;
    const int GH = 1600;
    uint8_t *grid = (uint8_t *)calloc((size_t)GW * (size_t)GH * 4, 1);
    if (!grid) return 0;

    CGColorSpaceRef cs = CGColorSpaceCreateWithName(kCGColorSpaceSRGB);
    if (!cs) cs = CGColorSpaceCreateDeviceRGB();
    CGContextRef ctx = CGBitmapContextCreate(
        grid, (size_t)GW, (size_t)GH, 8, (size_t)GW * 4, cs,
        kCGImageAlphaNoneSkipLast | kCGBitmapByteOrder32Big);
    if (!ctx) {
        CGColorSpaceRelease(cs);
        free(grid);
        return 0;
    }

    CGContextSetBlendMode(ctx, kCGBlendModeCopy);
    CGContextSetInterpolationQuality(ctx, kCGInterpolationHigh);

    CGImageRef refImg = wrap_rgba_image(ref, w, h, cs);
    CGImageRef testImg = wrap_rgba_image(test, w, h, cs);
    CGImageRef diffImg = wrap_rgba_image(diff5x, w, h, cs);
    CGImageRef biasImg = wrap_rgba_image(biasMap, w, h, cs);

    /* CG origin is bottom-left: top-left rect (dx, dy, rw, rh) -> (dx, GH - dy - rh, rw, rh). */
    if (refImg)  CGContextDrawImage(ctx, CGRectMake(0,    GH - 720,  1280, 720), refImg);
    if (testImg) CGContextDrawImage(ctx, CGRectMake(1280, GH - 720,  1280, 720), testImg);
    if (diffImg) CGContextDrawImage(ctx, CGRectMake(0,    0,         1280, 400), diffImg);
    if (biasImg) CGContextDrawImage(ctx, CGRectMake(1280, 0,         1280, 400), biasImg);

    CGContextRelease(ctx);
    if (refImg) CGImageRelease(refImg);
    if (testImg) CGImageRelease(testImg);
    if (diffImg) CGImageRelease(diffImg);
    if (biasImg) CGImageRelease(biasImg);
    CGColorSpaceRelease(cs);

    /* Middle row: 4 native 1:1 zoomed pairs (each pair = 320x480 REF | 320x480 TEST). */
    int sunCX = 0, sunCY = 0;
    find_sun_center(ref, w, h, 0.50, 0.0, 0.90, 0.38, &sunCX, &sunCY);

    struct {
        const char *title;
        int cx, cy;
    } crops[4] = {
        { "SKY/CLOUDS",   (int)(w * 0.30),  (int)(h * 0.22) },
        { "SUN",          sunCX,            sunCY },
        { "WATER",        (int)(w * 0.72),  (int)(h * 0.62) },
        { "FOLIAGE/SAND", (int)(w * 0.52),  (int)(h * 0.79) },
    };

    const int midY = 720;
    const int cropW = 320;
    const int cropH = 480;
    for (int i = 0; i < 4; i++) {
        int pairX = i * (cropW * 2);
        blit_crop_1to1(ref,  w, h, crops[i].cx, crops[i].cy, grid, GW, GH, pairX,         midY, cropW, cropH);
        blit_crop_1to1(test, w, h, crops[i].cx, crops[i].cy, grid, GW, GH, pairX + cropW, midY, cropW, cropH);
    }

    /* Crisp panel dividers. */
    draw_hline(grid, GW, GH, 0, GW, 719, 3, 20, 20, 24);
    draw_hline(grid, GW, GH, 0, GW, 1199, 3, 20, 20, 24);
    draw_vline(grid, GW, GH, 1279, 0, 720, 3, 20, 20, 24);
    draw_vline(grid, GW, GH, 1279, 1200, GH, 3, 20, 20, 24);
    for (int i = 0; i < 4; i++) {
        int pairX = i * (cropW * 2);
        draw_vline(grid, GW, GH, pairX + cropW, midY, midY + cropH, 2, 200, 200, 210);
        if (i > 0) {
            draw_vline(grid, GW, GH, pairX - 1, midY, midY + cropH, 4, 16, 16, 20);
        }
    }

    /* Labels. */
    char buf[256];
    snprintf(buf, sizeof(buf), "REF  %s (%dx%d)", label, w, h);
    draw_badge(grid, GW, GH, 14, 14, buf, 2);
    snprintf(buf, sizeof(buf), "TEST  %s", label);
    draw_badge(grid, GW, GH, 1280 + 14, 14, buf, 2);

    for (int i = 0; i < 4; i++) {
        int pairX = i * (cropW * 2);
        snprintf(buf, sizeof(buf), "%s REF 1:1", crops[i].title);
        draw_badge(grid, GW, GH, pairX + 8, midY + 10, buf, 2);
        draw_badge(grid, GW, GH, pairX + cropW + 8, midY + 10, "TEST 1:1", 2);
    }

    snprintf(buf, sizeof(buf), "DIFF 5X  MAE %.2f (%.2f%%)  NONCLOUD %.2f  SSIM %.4f",
             mae, maePct, nonCloudMae, ssim);
    draw_badge(grid, GW, GH, 14, 1200 + 12, buf, 2);
    draw_badge(grid, GW, GH, 1280 + 14, 1200 + 12, "BIAS 5X  R=TOO BRIGHT  B=TOO DARK", 2);

    int ok = save_png(gridPath, grid, GW, GH);
    free(grid);
    return ok;
}

static void usage(const char *prog) {
    fprintf(stderr, "usage: %s <ref.png> <test.png> <out_dir> <label>\n", prog);
}

int main(int argc, char **argv) {
    @autoreleasepool {
        if (argc != 5) {
            usage(argv[0]);
            return 2;
        }
        const char *refPath = argv[1];
        const char *testPath = argv[2];
        const char *outDir = argv[3];
        const char *label = argv[4];

        NSString *outDirNS = [NSString stringWithUTF8String:outDir];
        NSError *dirErr = nil;
        if (![[NSFileManager defaultManager] createDirectoryAtPath:outDirNS
                                       withIntermediateDirectories:YES
                                                        attributes:nil
                                                             error:&dirErr]) {
            fprintf(stderr, "error: failed to create out_dir %s: %s\n",
                    outDir, dirErr.localizedDescription.UTF8String);
            return 1;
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
        if (resizedTest) {
            fprintf(stderr, "warning: test image %dx%d differs from ref %dx%d; scaled to ref\n",
                    origTW, origTH, w, h);
        }

        size_t nPix = (size_t)w * (size_t)h;
        uint8_t *diff5x = (uint8_t *)malloc(nPix * 4);
        uint8_t *biasMap = (uint8_t *)malloc(nPix * 4);
        uint64_t *lHistRef = (uint64_t *)calloc(LUMA_BINS, sizeof(uint64_t));
        uint64_t *lHistTest = (uint64_t *)calloc(LUMA_BINS, sizeof(uint64_t));
        uint64_t errHist[ERR_SUM_BINS] = {0};
        if (!diff5x || !biasMap || !lHistRef || !lHistTest) {
            fprintf(stderr, "error: out of memory\n");
            free(ref); free(test); free(diff5x); free(biasMap);
            free(lHistRef); free(lHistTest);
            return 1;
        }

        uint64_t sumAbs = 0;
        double sumSq = 0.0;
        int64_t sumDR = 0, sumDG = 0, sumDB = 0;
        uint64_t sumRR = 0, sumRG = 0, sumRB = 0;
        uint64_t sumTR = 0, sumTG = 0, sumTB = 0;
        uint64_t over3 = 0, over5 = 0, over12 = 0, over25 = 0;
        int maxErrSum = 0;

        for (size_t i = 0; i < nPix; i++) {
            size_t o = i * 4;
            int rr = ref[o], rg = ref[o + 1], rb = ref[o + 2];
            int tr = test[o], tg = test[o + 1], tb = test[o + 2];
            int dr = tr - rr, dg = tg - rg, db = tb - rb;
            int ar = abs(dr), ag = abs(dg), ab = abs(db);
            int s = ar + ag + ab;

            sumAbs += (uint64_t)s;
            sumSq += (double)(dr * dr + dg * dg + db * db);
            sumDR += dr; sumDG += dg; sumDB += db;
            sumRR += (uint64_t)rr; sumRG += (uint64_t)rg; sumRB += (uint64_t)rb;
            sumTR += (uint64_t)tr; sumTG += (uint64_t)tg; sumTB += (uint64_t)tb;

            errHist[s]++;
            if (s > maxErrSum) maxErrSum = s;
            if (s >= 10) over3++;   /* s/3 > 3.0 */
            if (s >= 16) over5++;   /* s/3 > 5.0 */
            if (s >= 39) over12++;  /* s/3 > 12.75 */
            if (s >= 77) over25++;  /* s/3 > 25.5 */

            double rl = luma_of((uint8_t)rr, (uint8_t)rg, (uint8_t)rb);
            double tl = luma_of((uint8_t)tr, (uint8_t)tg, (uint8_t)tb);
            lHistRef[luma_bin(rl)]++;
            lHistTest[luma_bin(tl)]++;

            diff5x[o + 0] = clamp_u8(ar * 5);
            diff5x[o + 1] = clamp_u8(ag * 5);
            diff5x[o + 2] = clamp_u8(ab * 5);
            diff5x[o + 3] = 255;

            int dl5 = (int)llround((tl - rl) * 5.0);
            if (dl5 > 0) {
                biasMap[o + 0] = clamp_u8(dl5);
                biasMap[o + 1] = 0;
                biasMap[o + 2] = 0;
            } else if (dl5 < 0) {
                biasMap[o + 0] = 0;
                biasMap[o + 1] = 0;
                biasMap[o + 2] = clamp_u8(-dl5);
            } else {
                biasMap[o + 0] = 0;
                biasMap[o + 1] = 0;
                biasMap[o + 2] = 0;
            }
            biasMap[o + 3] = 255;
        }

        double n = (double)nPix;
        double mae = (double)sumAbs / (3.0 * n);
        double maePct = mae / 2.55;
        double mse = sumSq / (3.0 * n);
        double rmse = sqrt(mse);
        double psnr = mse > 1e-9 ? 10.0 * log10((255.0 * 255.0) / mse) : 99.0;
        double ssim = compute_ssim_8x8(ref, test, w, h);

        double p90Err = percentile_from_hist(errHist, ERR_SUM_BINS, (uint64_t)nPix, 0.90, 1.0 / 3.0);
        double p95Err = percentile_from_hist(errHist, ERR_SUM_BINS, (uint64_t)nPix, 0.95, 1.0 / 3.0);
        double p99Err = percentile_from_hist(errHist, ERR_SUM_BINS, (uint64_t)nPix, 0.99, 1.0 / 3.0);
        double maxErr = (double)maxErrSum / 3.0;

        double pctOver3 = 100.0 * (double)over3 / n;
        double pctOver5 = 100.0 * (double)over5 / n;
        double pctOver12 = 100.0 * (double)over12 / n;
        double pctOver25 = 100.0 * (double)over25 / n;

        double dR = (double)sumDR / n;
        double dG = (double)sumDG / n;
        double dB = (double)sumDB / n;
        double refMeanRGB[3] = { (double)sumRR / n, (double)sumRG / n, (double)sumRB / n };
        double testMeanRGB[3] = { (double)sumTR / n, (double)sumTG / n, (double)sumTB / n };

        double p05Ref = percentile_from_hist(lHistRef, LUMA_BINS, (uint64_t)nPix, 0.05, 0.1);
        double p50Ref = percentile_from_hist(lHistRef, LUMA_BINS, (uint64_t)nPix, 0.50, 0.1);
        double p95Ref = percentile_from_hist(lHistRef, LUMA_BINS, (uint64_t)nPix, 0.95, 0.1);
        double p05Test = percentile_from_hist(lHistTest, LUMA_BINS, (uint64_t)nPix, 0.05, 0.1);
        double p50Test = percentile_from_hist(lHistTest, LUMA_BINS, (uint64_t)nPix, 0.50, 0.1);
        double p95Test = percentile_from_hist(lHistTest, LUMA_BINS, (uint64_t)nPix, 0.95, 0.1);

        free(lHistRef);
        free(lHistTest);

        static const RegionDef kRegions[6] = {
            { "sky_top",   0.00, 0.00, 0.55, 0.32 },
            { "sun_zone",  0.50, 0.00, 0.90, 0.38 },
            { "horizon",   0.00, 0.32, 1.00, 0.52 },
            { "water",     0.56, 0.52, 0.98, 0.92 },
            { "foliage",   0.02, 0.52, 0.54, 0.92 },
            { "sand_path", 0.52, 0.72, 0.78, 0.98 },
        };
        RegionMetrics reg[6];
        for (int i = 0; i < 6; i++) {
            reg[i] = eval_region(ref, test, w, h,
                                 kRegions[i].x0, kRegions[i].y0,
                                 kRegions[i].x1, kRegions[i].y1);
        }
        RegionMetrics nonCloud = eval_region(ref, test, w, h, 0.0, 0.52, 1.0, 1.0);

        NSString *labelNS = [NSString stringWithUTF8String:label];
        NSString *jsonPathNS = [outDirNS stringByAppendingPathComponent:
                                [NSString stringWithFormat:@"%@.json", labelNS]];
        NSString *diffPathNS = [outDirNS stringByAppendingPathComponent:
                                [NSString stringWithFormat:@"%@_diff5x.png", labelNS]];
        NSString *gridPathNS = [outDirNS stringByAppendingPathComponent:
                                [NSString stringWithFormat:@"%@_grid.png", labelNS]];

        if (!save_png(diffPathNS.UTF8String, diff5x, w, h)) {
            fprintf(stderr, "error: failed to write %s\n", diffPathNS.UTF8String);
            free(ref); free(test); free(diff5x); free(biasMap);
            return 1;
        }
        if (!build_audit_grid(gridPathNS.UTF8String, ref, test, diff5x, biasMap,
                              w, h, label, mae, maePct, nonCloud.mae, ssim)) {
            fprintf(stderr, "error: failed to write %s\n", gridPathNS.UTF8String);
            free(ref); free(test); free(diff5x); free(biasMap);
            return 1;
        }

        FILE *f = fopen(jsonPathNS.UTF8String, "w");
        if (!f) {
            fprintf(stderr, "error: failed to write %s\n", jsonPathNS.UTF8String);
            free(ref); free(test); free(diff5x); free(biasMap);
            return 1;
        }

        fprintf(f, "{\n");
        fprintf(f, "  \"label\": "); write_json_string(f, label); fprintf(f, ",\n");
        fprintf(f, "  \"ref\": "); write_json_string(f, refPath); fprintf(f, ",\n");
        fprintf(f, "  \"test\": "); write_json_string(f, testPath); fprintf(f, ",\n");
        fprintf(f, "  \"width\": %d,\n  \"height\": %d,\n", w, h);
        if (resizedTest) {
            fprintf(f, "  \"resizedTest\": true,\n  \"testOrigWidth\": %d,\n  \"testOrigHeight\": %d,\n",
                    origTW, origTH);
        }
        fprintf(f, "  \"mae\": %.3f,\n", mae);
        fprintf(f, "  \"maePct\": %.3f,\n", maePct);
        fprintf(f, "  \"rmse\": %.3f,\n", rmse);
        fprintf(f, "  \"psnr\": %.3f,\n", psnr);
        fprintf(f, "  \"ssim\": %.5f,\n", ssim);
        fprintf(f, "  \"p90Err\": %.3f,\n", p90Err);
        fprintf(f, "  \"p95Err\": %.3f,\n", p95Err);
        fprintf(f, "  \"p99Err\": %.3f,\n", p99Err);
        fprintf(f, "  \"maxErr\": %.3f,\n", maxErr);
        fprintf(f, "  \"pctOver3\": %.3f,\n", pctOver3);
        fprintf(f, "  \"pctOver5\": %.3f,\n", pctOver5);
        fprintf(f, "  \"pctOver12\": %.3f,\n", pctOver12);
        fprintf(f, "  \"pctOver25\": %.3f,\n", pctOver25);
        fprintf(f, "  \"dR\": %.3f,\n", dR);
        fprintf(f, "  \"dG\": %.3f,\n", dG);
        fprintf(f, "  \"dB\": %.3f,\n", dB);
        fprintf(f, "  \"refMeanRGB\": [%.2f, %.2f, %.2f],\n",
                refMeanRGB[0], refMeanRGB[1], refMeanRGB[2]);
        fprintf(f, "  \"testMeanRGB\": [%.2f, %.2f, %.2f],\n",
                testMeanRGB[0], testMeanRGB[1], testMeanRGB[2]);
        fprintf(f, "  \"p05Ref\": %.1f,\n", p05Ref);
        fprintf(f, "  \"p50Ref\": %.1f,\n", p50Ref);
        fprintf(f, "  \"p95Ref\": %.1f,\n", p95Ref);
        fprintf(f, "  \"p05Test\": %.1f,\n", p05Test);
        fprintf(f, "  \"p50Test\": %.1f,\n", p50Test);
        fprintf(f, "  \"p95Test\": %.1f,\n", p95Test);
        fprintf(f, "  \"non_cloud_mae\": %.3f,\n", nonCloud.mae);
        fprintf(f, "  \"non_cloud_maePct\": %.3f,\n", nonCloud.maePct);
        fprintf(f, "  \"regions\": {\n");
        for (int i = 0; i < 6; i++) {
            fprintf(f, "    \"%s\": {\n", kRegions[i].name);
            fprintf(f, "      \"box\": [%.2f, %.2f, %.2f, %.2f],\n",
                    kRegions[i].x0, kRegions[i].y0, kRegions[i].x1, kRegions[i].y1);
            fprintf(f, "      \"mae\": %.3f,\n", reg[i].mae);
            fprintf(f, "      \"maePct\": %.3f,\n", reg[i].maePct);
            fprintf(f, "      \"dR\": %.3f,\n", reg[i].dR);
            fprintf(f, "      \"dG\": %.3f,\n", reg[i].dG);
            fprintf(f, "      \"dB\": %.3f,\n", reg[i].dB);
            fprintf(f, "      \"refRGB\": [%.2f, %.2f, %.2f],\n",
                    reg[i].refRGB[0], reg[i].refRGB[1], reg[i].refRGB[2]);
            fprintf(f, "      \"testRGB\": [%.2f, %.2f, %.2f],\n",
                    reg[i].testRGB[0], reg[i].testRGB[1], reg[i].testRGB[2]);
            fprintf(f, "      \"pctOver12\": %.3f\n", reg[i].pctOver12);
            fprintf(f, "    }%s\n", (i < 5) ? "," : "");
        }
        fprintf(f, "  }\n");
        fprintf(f, "}\n");
        fclose(f);

        printf("[%s] %dx%d MAE=%.2f (%.2f%%) nonCloud=%.2f (%.2f%%) RMSE=%.2f PSNR=%.2f SSIM=%.4f "
               "p90/95/99/max=%.1f/%.1f/%.1f/%.1f >3/5/12/25=%.1f/%.1f/%.1f/%.1f%% "
               "dRGB=(%+.2f,%+.2f,%+.2f) p05/50/95 ref=%.0f/%.0f/%.0f test=%.0f/%.0f/%.0f\n",
               label, w, h, mae, maePct, nonCloud.mae, nonCloud.maePct, rmse, psnr, ssim,
               p90Err, p95Err, p99Err, maxErr,
               pctOver3, pctOver5, pctOver12, pctOver25,
               dR, dG, dB,
               p05Ref, p50Ref, p95Ref, p05Test, p50Test, p95Test);
        printf("%-10s %6s %7s %7s %7s %7s  %-19s  %-19s  %6s\n",
               "zone", "MAE", "MAE%", "dR", "dG", "dB", "refRGB", "testRGB", ">12%");
        for (int i = 0; i < 6; i++) {
            char rbuf[32], tbuf[32];
            snprintf(rbuf, sizeof(rbuf), "(%5.1f,%5.1f,%5.1f)",
                     reg[i].refRGB[0], reg[i].refRGB[1], reg[i].refRGB[2]);
            snprintf(tbuf, sizeof(tbuf), "(%5.1f,%5.1f,%5.1f)",
                     reg[i].testRGB[0], reg[i].testRGB[1], reg[i].testRGB[2]);
            printf("%-10s %6.2f %6.2f%% %+7.2f %+7.2f %+7.2f  %-19s  %-19s  %5.1f%%\n",
                   kRegions[i].name, reg[i].mae, reg[i].maePct,
                   reg[i].dR, reg[i].dG, reg[i].dB, rbuf, tbuf, reg[i].pctOver12);
        }

        free(ref);
        free(test);
        free(diff5x);
        free(biasMap);
        return 0;
    }
}