#include <Foundation/Foundation.h>
#include <CoreGraphics/CoreGraphics.h>
#include <ImageIO/ImageIO.h>
#include <UniformTypeIdentifiers/UniformTypeIdentifiers.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static uint8_t *load_rgba(const char *path, int *outW, int *outH) {
    NSString *ns = [NSString stringWithUTF8String:path];
    NSURL *url = [NSURL fileURLWithPath:ns];
    CGImageSourceRef src = CGImageSourceCreateWithURL((__bridge CFURLRef)url, NULL);
    if (!src) return NULL;
    CGImageRef img = CGImageSourceCreateImageAtIndex(src, 0, NULL);
    CFRelease(src);
    if (!img) return NULL;
    int w = (int)CGImageGetWidth(img);
    int h = (int)CGImageGetHeight(img);
    uint8_t *buf = (uint8_t *)calloc((size_t)w * (size_t)h * 4, 1);
    CGColorSpaceRef cs = CGColorSpaceCreateDeviceRGB();
    CGContextRef ctx = CGBitmapContextCreate(buf, (size_t)w, (size_t)h, 8, (size_t)w * 4, cs,
                                             kCGImageAlphaNoneSkipLast | kCGBitmapByteOrder32Big);
    CGColorSpaceRelease(cs);
    CGContextDrawImage(ctx, CGRectMake(0, 0, w, h), img);
    CGContextRelease(ctx);
    CGImageRelease(img);
    *outW = w; *outH = h;
    return buf;
}

static int save_png(const char *path, const uint8_t *rgba, int w, int h) {
    CGColorSpaceRef cs = CGColorSpaceCreateDeviceRGB();
    CGDataProviderRef prov = CGDataProviderCreateWithData(NULL, rgba, (size_t)w * (size_t)h * 4, NULL);
    CGImageRef img = CGImageCreate((size_t)w, (size_t)h, 8, 32, (size_t)w * 4, cs,
                                   kCGImageAlphaNoneSkipLast | kCGBitmapByteOrder32Big, prov, NULL, false, kCGRenderingIntentDefault);
    NSString *ns = [NSString stringWithUTF8String:path];
    NSURL *url = [NSURL fileURLWithPath:ns];
    CGImageDestinationRef dst = CGImageDestinationCreateWithURL((__bridge CFURLRef)url, (__bridge CFStringRef)UTTypePNG.identifier, 1, NULL);
    int ok = 0;
    if (dst) {
        CGImageDestinationAddImage(dst, img, NULL);
        ok = CGImageDestinationFinalize(dst) ? 1 : 0;
        CFRelease(dst);
    }
    CGImageRelease(img);
    CGDataProviderRelease(prov);
    CGColorSpaceRelease(cs);
    return ok;
}

static inline double luma(uint8_t r, uint8_t g, uint8_t b) {
    return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

static inline double sat_of(uint8_t r, uint8_t g, uint8_t b) {
    int mx = r > g ? (r > b ? r : b) : (g > b ? g : b);
    int mn = r < g ? (r < b ? r : b) : (g < b ? g : b);
    return mx == 0 ? 0.0 : (double)(mx - mn) / (double)mx;
}

typedef struct {
    double sumAbs, sumSq, sumDR, sumDG, sumDB, sumDL, sumRefL, sumTestL, sumRefS, sumTestS;
    double refBlack, testBlack, refWhite, testWhite, refCyan, testCyan;
    long count;
} Stats;

static void accum(Stats *s, uint8_t rr, uint8_t rg, uint8_t rb, uint8_t tr, uint8_t tg, uint8_t tb) {
    double dr = (double)tr - (double)rr;
    double dg = (double)tg - (double)rg;
    double db = (double)tb - (double)rb;
    double rl = luma(rr, rg, rb), tl = luma(tr, tg, tb);
    double rs = sat_of(rr, rg, rb), ts = sat_of(tr, tg, tb);
    s->sumAbs += fabs(dr) + fabs(dg) + fabs(db);
    s->sumSq += dr*dr + dg*dg + db*db;
    s->sumDR += dr; s->sumDG += dg; s->sumDB += db; s->sumDL += (tl - rl);
    s->sumRefL += rl; s->sumTestL += tl;
    s->sumRefS += rs; s->sumTestS += ts;
    if (rl < 14.0) s->refBlack += 1;
    if (tl < 14.0) s->testBlack += 1;
    if (rl > 246.0) s->refWhite += 1;
    if (tl > 246.0) s->testWhite += 1;
    if (rg > 170 && rb > 190 && rr < 155) s->refCyan += 1;
    if (tg > 170 && tb > 190 && tr < 155) s->testCyan += 1;
    s->count++;
}

static double compute_ssim(const uint8_t *a, const uint8_t *b, int rw, int tw, int w, int y0, int y1) {
    const double C1 = (0.01 * 255.0) * (0.01 * 255.0);
    const double C2 = (0.03 * 255.0) * (0.03 * 255.0);
    double sum = 0.0;
    long blocks = 0;
    for (int y = y0; y + 8 <= y1; y += 8) {
        for (int x = 0; x + 8 <= w; x += 8) {
            double ma = 0, mb = 0;
            for (int dy = 0; dy < 8; dy++) {
                const uint8_t *pa = a + ((size_t)(y + dy) * rw + x) * 4;
                const uint8_t *pb = b + ((size_t)(y + dy) * tw + x) * 4;
                for (int dx = 0; dx < 8; dx++) {
                    ma += luma(pa[dx*4], pa[dx*4+1], pa[dx*4+2]);
                    mb += luma(pb[dx*4], pb[dx*4+1], pb[dx*4+2]);
                }
            }
            ma /= 64.0; mb /= 64.0;
            double va = 0, vb = 0, cov = 0;
            for (int dy = 0; dy < 8; dy++) {
                const uint8_t *pa = a + ((size_t)(y + dy) * rw + x) * 4;
                const uint8_t *pb = b + ((size_t)(y + dy) * tw + x) * 4;
                for (int dx = 0; dx < 8; dx++) {
                    double da = luma(pa[dx*4], pa[dx*4+1], pa[dx*4+2]) - ma;
                    double db = luma(pb[dx*4], pb[dx*4+1], pb[dx*4+2]) - mb;
                    va += da*da; vb += db*db; cov += da*db;
                }
            }
            va /= 63.0; vb /= 63.0; cov /= 63.0;
            sum += ((2*ma*mb + C1) * (2*cov + C2)) / ((ma*ma + mb*mb + C1) * (va + vb + C2));
            blocks++;
        }
    }
    return blocks > 0 ? sum / blocks : 0.0;
}

static void print_region(FILE *f, const char *name, const Stats *s, double ssim, int comma) {
    double n = (double)(s->count > 0 ? s->count : 1);
    double mae = s->sumAbs / (3.0 * n);
    double mse = s->sumSq / (3.0 * n);
    double rmse = sqrt(mse);
    double psnr = mse > 1e-9 ? 10.0 * log10((255.0 * 255.0) / mse) : 99.0;
    fprintf(f,
        "\"%s\":{\"mae\":%.2f,\"rmse\":%.2f,\"psnr\":%.2f,\"ssim\":%.4f,"
        "\"dR\":%.1f,\"dG\":%.1f,\"dB\":%.1f,\"dLuma\":%.1f,"
        "\"refLuma\":%.1f,\"testLuma\":%.1f,\"refSat\":%.3f,\"testSat\":%.3f,"
        "\"refBlackPct\":%.2f,\"testBlackPct\":%.2f,\"refWhitePct\":%.2f,\"testWhitePct\":%.2f,"
        "\"refCyanPct\":%.2f,\"testCyanPct\":%.2f}%s",
        name, mae, rmse, psnr, ssim,
        s->sumDR/n, s->sumDG/n, s->sumDB/n, s->sumDL/n,
        s->sumRefL/n, s->sumTestL/n, s->sumRefS/n, s->sumTestS/n,
        100.0*s->refBlack/n, 100.0*s->testBlack/n, 100.0*s->refWhite/n, 100.0*s->testWhite/n,
        100.0*s->refCyan/n, 100.0*s->testCyan/n, comma ? "," : "");
}

int main(int argc, char **argv) {
    @autoreleasepool {
        if (argc < 3) {
            fprintf(stderr, "usage: %s <ref.png> <test.png> [--heatmap out.png] [--json out.json] [--label name]\n", argv[0]);
            return 2;
        }
        const char *refPath = argv[1], *testPath = argv[2];
        const char *heatPath = NULL, *jsonPath = NULL, *label = "diff";
        for (int i = 3; i < argc - 1; i++) {
            if (strcmp(argv[i], "--heatmap") == 0) heatPath = argv[++i];
            else if (strcmp(argv[i], "--json") == 0) jsonPath = argv[++i];
            else if (strcmp(argv[i], "--label") == 0) label = argv[++i];
        }
        int rw, rh, tw, th;
        uint8_t *ref = load_rgba(refPath, &rw, &rh);
        uint8_t *test = load_rgba(testPath, &tw, &th);
        if (!ref || !test) { fprintf(stderr, "failed to load PNG\n"); return 1; }
        int w = rw < tw ? rw : tw;
        int h = rh < th ? rh : th;
        Stats all = {0}, sky = {0}, mid = {0}, bot = {0};
        uint8_t *heat = heatPath ? (uint8_t *)malloc((size_t)w * (size_t)h * 4) : NULL;
        int yStart = (int)(h * 0.03), yEnd = (int)(h * 0.94);
        int ySky = (int)(h * 0.44), yMid = (int)(h * 0.70);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                const uint8_t *pr = ref + ((size_t)y * rw + x) * 4;
                const uint8_t *pt = test + ((size_t)y * tw + x) * 4;
                if (y >= yStart && y < yEnd) {
                    accum(&all, pr[0], pr[1], pr[2], pt[0], pt[1], pt[2]);
                    if (y < ySky) accum(&sky, pr[0], pr[1], pr[2], pt[0], pt[1], pt[2]);
                    else if (y < yMid) accum(&mid, pr[0], pr[1], pr[2], pt[0], pt[1], pt[2]);
                    else accum(&bot, pr[0], pr[1], pr[2], pt[0], pt[1], pt[2]);
                }
                if (heat) {
                    int d = (abs((int)pt[0]-pr[0]) + abs((int)pt[1]-pr[1]) + abs((int)pt[2]-pr[2])) / 3;
                    int v = d * 3; if (v > 255) v = 255;
                    uint8_t *ph = heat + ((size_t)y * w + x) * 4;
                    ph[0] = (uint8_t)(v < 128 ? v * 2 : 255);
                    ph[1] = (uint8_t)(v < 128 ? v * 2 : (255 - v) * 2);
                    ph[2] = (uint8_t)(v < 64 ? 64 + v * 2 : (v < 160 ? (160 - v) * 2 : 0));
                    ph[3] = 255;
                }
            }
        }
        double ssimAll = compute_ssim(ref, test, rw, tw, w, yStart, yEnd);
        double ssimSky = compute_ssim(ref, test, rw, tw, w, yStart, ySky);
        double ssimMid = compute_ssim(ref, test, rw, tw, w, ySky, yMid);
        double ssimBot = compute_ssim(ref, test, rw, tw, w, yMid, yEnd);
        if (heat) { save_png(heatPath, heat, w, h); free(heat); }
        FILE *out = jsonPath ? fopen(jsonPath, "w") : stdout;
        fprintf(out, "{\"label\":\"%s\",\"width\":%d,\"height\":%d,", label, w, h);
        print_region(out, "all", &all, ssimAll, 1);
        print_region(out, "sky", &sky, ssimSky, 1);
        print_region(out, "mid_water", &mid, ssimMid, 1);
        print_region(out, "terrain", &bot, ssimBot, 0);
        fprintf(out, "}\n");
        if (jsonPath) fclose(out);
        free(ref); free(test);
        return 0;
    }
}