// render_slides.m — pixel-sharp 3440x1440 CoreGraphics/AppKit slide compositor for the
// Bloodstream handover film. Reads a JSON spec of slides (each a list of drawing ops)
// and writes one PNG per slide.
//
// Build:
//   clang -O2 -fobjc-arc -framework Foundation -framework AppKit -framework CoreGraphics \
//         -framework ImageIO -framework UniformTypeIdentifiers tools/render_slides.m -o tools/render_slides
// Run:
//   tools/render_slides spec.json [output-substring-filter]
//
// Ops: rect, radial, line, image, text, pill, flow, clipBegin, clipEnd, debug.
// Coordinates are top-left origin (y grows downward).

#import <Foundation/Foundation.h>
#import <AppKit/AppKit.h>
#import <CoreGraphics/CoreGraphics.h>
#import <ImageIO/ImageIO.h>
#import <UniformTypeIdentifiers/UniformTypeIdentifiers.h>
#import <math.h>

static CGColorSpaceRef gCS = NULL;
static NSMutableDictionary *gImgCache = nil;
static NSMutableArray *gImgOrder = nil;
static NSMutableDictionary *gTinyCache = nil;
static NSMutableArray *gTinyOrder = nil;
static NSInteger gMissing = 0;
static NSInteger gWarnings = 0;

#pragma mark - Basic helpers

static inline BOOL isNum(id v) { return v && [v isKindOfClass:[NSNumber class]]; }
static inline CGFloat num(id v, CGFloat def) { return isNum(v) ? [v doubleValue] : def; }
static inline BOOL flag(id v) { return isNum(v) ? [v boolValue] : (v == (id)kCFBooleanTrue); }
static inline NSString *str(id v) { return (v && [v isKindOfClass:[NSString class]]) ? v : nil; }

static NSColor *parseColor(id v) {
    if ([v isKindOfClass:[NSString class]]) {
        NSString *s = [(NSString *)v stringByReplacingOccurrencesOfString:@"#" withString:@""];
        unsigned int r = 255, g = 255, b = 255, a = 255;
        if (s.length == 8) sscanf(s.UTF8String, "%02x%02x%02x%02x", &r, &g, &b, &a);
        else if (s.length == 6) sscanf(s.UTF8String, "%02x%02x%02x", &r, &g, &b);
        else if (s.length == 3) {
            char buf[7]; const char *c = s.UTF8String;
            snprintf(buf, sizeof buf, "%c%c%c%c%c%c", c[0], c[0], c[1], c[1], c[2], c[2]);
            sscanf(buf, "%02x%02x%02x", &r, &g, &b);
        }
        return [NSColor colorWithSRGBRed:r / 255.0 green:g / 255.0 blue:b / 255.0 alpha:a / 255.0];
    } else if ([v isKindOfClass:[NSArray class]]) {
        NSArray *arr = (NSArray *)v;
        CGFloat r = arr.count > 0 ? [arr[0] doubleValue] : 1;
        CGFloat g = arr.count > 1 ? [arr[1] doubleValue] : r;
        CGFloat b = arr.count > 2 ? [arr[2] doubleValue] : r;
        CGFloat a = arr.count > 3 ? [arr[3] doubleValue] : 1;
        return [NSColor colorWithSRGBRed:r green:g blue:b alpha:a];
    }
    return [NSColor whiteColor];
}

static NSTextAlignment parseAlign(NSString *a) {
    if ([a isEqualToString:@"center"]) return NSTextAlignmentCenter;
    if ([a isEqualToString:@"right"]) return NSTextAlignmentRight;
    return NSTextAlignmentLeft;
}

static NSFontWeight parseWeight(NSString *w) {
    static NSDictionary *map = nil;
    if (!map) map = @{@"ultralight": @(NSFontWeightUltraLight), @"thin": @(NSFontWeightThin),
                      @"light": @(NSFontWeightLight), @"regular": @(NSFontWeightRegular),
                      @"medium": @(NSFontWeightMedium), @"semibold": @(NSFontWeightSemibold),
                      @"bold": @(NSFontWeightBold), @"heavy": @(NSFontWeightHeavy),
                      @"black": @(NSFontWeightBlack)};
    NSNumber *v = w ? map[w.lowercaseString] : nil;
    return v ? (NSFontWeight)v.doubleValue : NSFontWeightRegular;
}

static NSFont *makeFont(NSString *kind, CGFloat size, NSString *weight) {
    NSFontWeight wt = parseWeight(weight);
    if ([kind isEqualToString:@"mono"]) {
        return [NSFont monospacedSystemFontOfSize:size weight:wt];
    }
    NSFont *f = [NSFont systemFontOfSize:size weight:wt];
    if ([kind isEqualToString:@"rounded"]) {
        NSFontDescriptor *d = [[f fontDescriptor] fontDescriptorWithDesign:NSFontDescriptorSystemDesignRounded];
        if (d) {
            NSFont *rf = [NSFont fontWithDescriptor:d size:size];
            if (rf) return rf;
        }
    }
    return f;
}

#pragma mark - Paths & shapes

static CGPathRef createRoundedPath(CGRect r, CGFloat tl, CGFloat tr, CGFloat br, CGFloat bl) {
    CGMutablePathRef p = CGPathCreateMutable();
    CGFloat minX = CGRectGetMinX(r), maxX = CGRectGetMaxX(r);
    CGFloat minY = CGRectGetMinY(r), maxY = CGRectGetMaxY(r);
    if (tl <= 0.01 && tr <= 0.01 && br <= 0.01 && bl <= 0.01) {
        CGPathAddRect(p, NULL, r);
        return p;
    }
    CGPathMoveToPoint(p, NULL, minX + tl, minY);
    CGPathAddLineToPoint(p, NULL, maxX - tr, minY);
    if (tr > 0.01) CGPathAddArcToPoint(p, NULL, maxX, minY, maxX, minY + tr, tr);
    CGPathAddLineToPoint(p, NULL, maxX, maxY - br);
    if (br > 0.01) CGPathAddArcToPoint(p, NULL, maxX, maxY, maxX - br, maxY, br);
    CGPathAddLineToPoint(p, NULL, minX + bl, maxY);
    if (bl > 0.01) CGPathAddArcToPoint(p, NULL, minX, maxY, minX, maxY - bl, bl);
    CGPathAddLineToPoint(p, NULL, minX, minY + tl);
    if (tl > 0.01) CGPathAddArcToPoint(p, NULL, minX, minY, minX + tl, minY, tl);
    CGPathCloseSubpath(p);
    return p;
}

static void getRadii(id spec, CGRect r, CGFloat out[4]) {
    CGFloat maxR = MIN(r.size.width, r.size.height) / 2.0;
    out[0] = out[1] = out[2] = out[3] = 0;
    if (isNum(spec)) {
        CGFloat v = MIN(MAX(0, [spec doubleValue]), maxR);
        out[0] = out[1] = out[2] = out[3] = v;
    } else if ([spec isKindOfClass:[NSArray class]] && [(NSArray *)spec count] == 4) {
        for (int i = 0; i < 4; i++) out[i] = MIN(MAX(0, [spec[i] doubleValue]), maxR);
    }
}

static CGGradientRef makeGradientFromStops(id stopsSpec) {
    if (![stopsSpec isKindOfClass:[NSArray class]] || [(NSArray *)stopsSpec count] < 2) return NULL;
    NSArray *stops = (NSArray *)stopsSpec;
    NSUInteger n = stops.count;
    CGFloat *locs = calloc(n, sizeof(CGFloat));
    NSMutableArray *cols = [NSMutableArray arrayWithCapacity:n];
    NSMutableArray *keep = [NSMutableArray arrayWithCapacity:n];
    for (NSUInteger i = 0; i < n; i++) {
        NSArray *pair = stops[i];
        locs[i] = [pair[0] doubleValue];
        NSColor *c = parseColor(pair[1]);
        [keep addObject:c];
        [cols addObject:(__bridge id)c.CGColor];
    }
    CGGradientRef g = CGGradientCreateWithColors(gCS, (__bridge CFArrayRef)cols, locs);
    free(locs);
    return g;
}

static void setShadowFromSpec(CGContextRef ctx, id spec) {
    if (![spec isKindOfClass:[NSDictionary class]]) return;
    NSDictionary *s = (NSDictionary *)spec;
    CGFloat blur = num(s[@"blur"], 24);
    CGFloat dx = num(s[@"dx"], 0);
    CGFloat dy = num(s[@"dy"], 10);
    NSColor *c = parseColor(s[@"color"] ?: @"#000000A0");
    CGContextSetShadowWithColor(ctx, CGSizeMake(dx, dy), blur, c.CGColor);
}

static void fillShape(CGContextRef ctx, CGPathRef path, NSDictionary *op, CGRect r) {
    CGContextSaveGState(ctx);
    CGContextAddPath(ctx, path);
    if (op[@"gradient"]) {
        CGContextClip(ctx);
        NSDictionary *g = (NSDictionary *)op[@"gradient"];
        CGGradientRef grad = makeGradientFromStops(g[@"stops"]);
        if (grad) {
            NSString *dir = str(g[@"dir"]) ?: @"v";
            CGPoint p0, p1;
            if ([dir isEqualToString:@"h"]) {
                p0 = CGPointMake(CGRectGetMinX(r), CGRectGetMidY(r));
                p1 = CGPointMake(CGRectGetMaxX(r), CGRectGetMidY(r));
            } else if ([dir isEqualToString:@"diag"]) {
                p0 = CGPointMake(CGRectGetMinX(r), CGRectGetMinY(r));
                p1 = CGPointMake(CGRectGetMaxX(r), CGRectGetMaxY(r));
            } else if ([dir isEqualToString:@"diag2"]) {
                p0 = CGPointMake(CGRectGetMaxX(r), CGRectGetMinY(r));
                p1 = CGPointMake(CGRectGetMinX(r), CGRectGetMaxY(r));
            } else {
                p0 = CGPointMake(CGRectGetMidX(r), CGRectGetMinY(r));
                p1 = CGPointMake(CGRectGetMidX(r), CGRectGetMaxY(r));
            }
            CGContextDrawLinearGradient(ctx, grad, p0, p1,
                kCGGradientDrawsBeforeStartLocation | kCGGradientDrawsAfterEndLocation);
            CGGradientRelease(grad);
        }
    } else {
        NSColor *c = parseColor(op[@"fill"] ?: @"#FFFFFF");
        CGContextSetFillColorWithColor(ctx, c.CGColor);
        CGContextFillPath(ctx);
    }
    CGContextRestoreGState(ctx);
}

static void strokeInside(CGContextRef ctx, CGRect r, CGFloat rad[4], id strokeColor, CGFloat lw) {
    if (!strokeColor || lw <= 0) return;
    CGFloat h = lw / 2.0;
    CGRect in = CGRectInset(r, h, h);
    if (in.size.width <= 0 || in.size.height <= 0) return;
    CGFloat rr[4];
    for (int i = 0; i < 4; i++) rr[i] = MAX(0, rad[i] - h);
    CGPathRef p = createRoundedPath(in, rr[0], rr[1], rr[2], rr[3]);
    NSColor *c = parseColor(strokeColor);
    CGContextSaveGState(ctx);
    CGContextAddPath(ctx, p);
    CGContextSetStrokeColorWithColor(ctx, c.CGColor);
    CGContextSetLineWidth(ctx, lw);
    CGContextSetLineJoin(ctx, kCGLineJoinRound);
    CGContextStrokePath(ctx);
    CGContextRestoreGState(ctx);
    CGPathRelease(p);
}

static void drawRectOp(CGContextRef ctx, NSDictionary *op) {
    if (flag(op[@"hide"])) return;
    CGRect r = CGRectMake(num(op[@"x"], 0), num(op[@"y"], 0), num(op[@"w"], 0), num(op[@"h"], 0));
    if (r.size.width <= 0 || r.size.height <= 0) return;
    CGFloat rad[4];
    getRadii(op[@"radius"], r, rad);
    CGPathRef path = createRoundedPath(r, rad[0], rad[1], rad[2], rad[3]);
    CGFloat alpha = num(op[@"alpha"], 1.0);
    BOOL wrapped = NO;
    if (alpha < 1.0) {
        CGContextSaveGState(ctx);
        CGContextSetAlpha(ctx, alpha);
        wrapped = YES;
    }
    if (op[@"shadow"]) {
        CGContextSaveGState(ctx);
        setShadowFromSpec(ctx, op[@"shadow"]);
        fillShape(ctx, path, op, r);
        CGContextRestoreGState(ctx);
    } else {
        fillShape(ctx, path, op, r);
    }
    strokeInside(ctx, r, rad, op[@"stroke"], num(op[@"strokeWidth"], 1.5));
    if (wrapped) CGContextRestoreGState(ctx);
    CGPathRelease(path);
}

static void drawRadialOp(CGContextRef ctx, NSDictionary *op) {
    if (flag(op[@"hide"])) return;
    CGRect r = CGRectMake(num(op[@"x"], 0), num(op[@"y"], 0), num(op[@"w"], 0), num(op[@"h"], 0));
    if (r.size.width <= 0 || r.size.height <= 0) return;
    CGGradientRef grad = makeGradientFromStops(op[@"stops"]);
    if (!grad) return;
    CGContextSaveGState(ctx);
    CGContextAddRect(ctx, r);
    CGContextClip(ctx);
    CGFloat cx = CGRectGetMidX(r), cy = CGRectGetMidY(r);
    CGFloat rx = r.size.width / 2.0;
    CGContextTranslateCTM(ctx, cx, cy);
    CGContextScaleCTM(ctx, 1.0, r.size.height / r.size.width);
    CGContextDrawRadialGradient(ctx, grad, CGPointZero, 0, CGPointZero, rx,
        kCGGradientDrawsBeforeStartLocation | kCGGradientDrawsAfterEndLocation);
    CGContextRestoreGState(ctx);
    CGGradientRelease(grad);
}

static void drawLineOp(CGContextRef ctx, NSDictionary *op) {
    if (flag(op[@"hide"])) return;
    CGPoint a = CGPointMake(num(op[@"x1"], 0), num(op[@"y1"], 0));
    CGPoint b = CGPointMake(num(op[@"x2"], 0), num(op[@"y2"], 0));
    CGFloat lw = num(op[@"width"], 2);
    NSColor *c = parseColor(op[@"color"] ?: @"#FFFFFF33");
    CGContextSaveGState(ctx);
    if (op[@"shadow"]) setShadowFromSpec(ctx, op[@"shadow"]);
    CGContextSetStrokeColorWithColor(ctx, c.CGColor);
    CGContextSetLineWidth(ctx, lw);
    CGContextSetLineCap(ctx, kCGLineCapRound);
    NSArray *dash = op[@"dash"];
    if ([dash isKindOfClass:[NSArray class]] && dash.count > 0) {
        CGFloat d[dash.count];
        for (NSUInteger i = 0; i < dash.count; i++) d[i] = [dash[i] doubleValue];
        CGContextSetLineDash(ctx, num(op[@"dashPhase"], 0), d, dash.count);
    }
    CGContextMoveToPoint(ctx, a.x, a.y);
    CGContextAddLineToPoint(ctx, b.x, b.y);
    CGContextStrokePath(ctx);
    CGContextRestoreGState(ctx);
}

#pragma mark - Image loading (RGB-only, ignores source alpha)

static CGImageRef loadOpaqueImage(NSString *path) {
    if (!path) return NULL;
    id cached = gImgCache[path];
    if (cached) {
        [gImgOrder removeObject:path];
        [gImgOrder addObject:path];
        return (__bridge CGImageRef)cached;
    }
    CGImageSourceRef src = CGImageSourceCreateWithURL((__bridge CFURLRef)[NSURL fileURLWithPath:path], NULL);
    if (!src) {
        fprintf(stderr, "MISSING_IMAGE %s\n", path.UTF8String);
        gMissing++;
        return NULL;
    }
    CGImageRef img = CGImageSourceCreateImageAtIndex(src, 0, NULL);
    CFRelease(src);
    if (!img) {
        fprintf(stderr, "MISSING_IMAGE(decode) %s\n", path.UTF8String);
        gMissing++;
        return NULL;
    }
    size_t w = CGImageGetWidth(img), h = CGImageGetHeight(img);
    // Render into an opaque RGBX buffer with copy blend -> RGB channels only, alpha ignored.
    CGContextRef c = CGBitmapContextCreate(NULL, w, h, 8, w * 4, gCS,
        kCGImageAlphaNoneSkipLast | kCGBitmapByteOrder32Big);
    if (!c) { CGImageRelease(img); return NULL; }
    CGContextSetBlendMode(c, kCGBlendModeCopy);
    CGContextSetInterpolationQuality(c, kCGInterpolationNone);
    CGContextDrawImage(c, CGRectMake(0, 0, w, h), img);
    CGImageRef opaque = CGBitmapContextCreateImage(c);
    CGContextRelease(c);
    CGImageRelease(img);
    if (!opaque) return NULL;
    gImgCache[path] = (__bridge id)opaque;
    [gImgOrder addObject:path];
    CGImageRelease(opaque);
    while (gImgOrder.count > 14) {
        NSString *old = gImgOrder.firstObject;
        [gImgOrder removeObjectAtIndex:0];
        [gImgCache removeObjectForKey:old];
    }
    return (__bridge CGImageRef)gImgCache[path];
}

static CGImageRef loadTinyImage(NSString *path, int tw) {
    if (!path) return NULL;
    NSString *key = [NSString stringWithFormat:@"%@#%d", path, tw];
    id cached = gTinyCache[key];
    if (cached) {
        [gTinyOrder removeObject:key];
        [gTinyOrder addObject:key];
        return (__bridge CGImageRef)cached;
    }
    CGImageRef base = loadOpaqueImage(path);
    if (!base) return NULL;
    int th = MAX(1, (int)lround((double)CGImageGetHeight(base) * tw / (double)CGImageGetWidth(base)));
    CGContextRef c = CGBitmapContextCreate(NULL, tw, th, 8, tw * 4, gCS,
        kCGImageAlphaNoneSkipLast | kCGBitmapByteOrder32Big);
    CGContextSetInterpolationQuality(c, kCGInterpolationHigh);
    CGContextSetBlendMode(c, kCGBlendModeCopy);
    CGContextDrawImage(c, CGRectMake(0, 0, tw, th), base);
    CGImageRef tiny = CGBitmapContextCreateImage(c);
    CGContextRelease(c);
    if (!tiny) return NULL;
    gTinyCache[key] = (__bridge id)tiny;
    [gTinyOrder addObject:key];
    CGImageRelease(tiny);
    while (gTinyOrder.count > 24) {
        NSString *old = gTinyOrder.firstObject;
        [gTinyOrder removeObjectAtIndex:0];
        [gTinyCache removeObjectForKey:old];
    }
    return (__bridge CGImageRef)gTinyCache[key];
}

static void drawImageOp(CGContextRef ctx, NSDictionary *op) {
    if (flag(op[@"hide"])) return;
    NSString *path = str(op[@"path"]);
    CGRect dst = CGRectMake(num(op[@"x"], 0), num(op[@"y"], 0), num(op[@"w"], 0), num(op[@"h"], 0));
    if (!path || dst.size.width <= 0 || dst.size.height <= 0) return;
    NSString *mode = str(op[@"mode"]) ?: @"fill";
    CGFloat rad[4];
    getRadii(op[@"radius"], dst, rad);
    CGPathRef clip = createRoundedPath(dst, rad[0], rad[1], rad[2], rad[3]);
    CGFloat alpha = num(op[@"alpha"], 1.0);

    if (op[@"shadow"]) {
        CGContextSaveGState(ctx);
        setShadowFromSpec(ctx, op[@"shadow"]);
        CGContextAddPath(ctx, clip);
        CGContextSetFillColorWithColor(ctx, [NSColor blackColor].CGColor);
        CGContextFillPath(ctx);
        CGContextRestoreGState(ctx);
    }

    if ([mode isEqualToString:@"backdrop"]) {
        CGImageRef tiny = loadTinyImage(path, (int)num(op[@"tiny"], 44));
        if (!tiny) { CGPathRelease(clip); return; }
        CGContextSaveGState(ctx);
        CGContextAddPath(ctx, clip);
        CGContextClip(ctx);
        CGContextTranslateCTM(ctx, CGRectGetMinX(dst), CGRectGetMaxY(dst));
        CGContextScaleCTM(ctx, 1, -1);
        CGContextSetInterpolationQuality(ctx, kCGInterpolationHigh);
        CGContextSetBlendMode(ctx, kCGBlendModeCopy);
        CGContextDrawImage(ctx, CGRectMake(0, 0, dst.size.width, dst.size.height), tiny);
        CGContextRestoreGState(ctx);
        CGPathRelease(clip);
        return;
    }

    CGImageRef img = loadOpaqueImage(path);
    if (!img) {
        CGContextSaveGState(ctx);
        CGContextAddPath(ctx, clip);
        CGContextClip(ctx);
        CGContextSetFillColorWithColor(ctx, [NSColor colorWithSRGBRed:0.22 green:0.03 blue:0.08 alpha:1].CGColor);
        CGContextFillRect(ctx, dst);
        CGContextRestoreGState(ctx);
        CGPathRelease(clip);
        return;
    }
    size_t sw = CGImageGetWidth(img), sh = CGImageGetHeight(img);

    if ([mode isEqualToString:@"fit"]) {
        double srcAspect = (double)sw / (double)sh, dstAspect = dst.size.width / dst.size.height;
        double w = dst.size.width, h = dst.size.height;
        if (srcAspect > dstAspect) h = w / dstAspect; else w = h * srcAspect;
        if (srcAspect > dstAspect) { h = w / srcAspect; } else { w = h * srcAspect; }
        CGRect rr = CGRectMake(CGRectGetMidX(dst) - w / 2.0, CGRectGetMidY(dst) - h / 2.0, w, h);
        CGContextSaveGState(ctx);
        CGContextAddPath(ctx, clip);
        CGContextClip(ctx);
        CGContextTranslateCTM(ctx, CGRectGetMinX(rr), CGRectGetMaxY(rr));
        CGContextScaleCTM(ctx, 1, -1);
        CGContextSetInterpolationQuality(ctx, kCGInterpolationHigh);
        CGContextDrawImage(ctx, CGRectMake(0, 0, w, h), img);
        CGContextRestoreGState(ctx);
    } else {
        CGFloat zoom = num(op[@"zoom"], 1.0);
        if (zoom <= 0) zoom = 1.0;
        CGFloat fx = 0.5, fy = 0.5;
        NSArray *focus = op[@"focus"];
        if ([focus isKindOfClass:[NSArray class]] && focus.count >= 2) {
            fx = [focus[0] doubleValue];
            fy = [focus[1] doubleValue];
        }
        double srcAspect = (double)sw / (double)sh, dstAspect = dst.size.width / dst.size.height;
        double cw, ch;
        if (srcAspect > dstAspect) { ch = (double)sh / zoom; cw = ch * dstAspect; }
        else { cw = (double)sw / zoom; ch = cw / dstAspect; }
        if (cw > sw) cw = sw;
        if (ch > sh) ch = sh;
        double x0 = ((double)sw - cw) * fx, y0 = ((double)sh - ch) * fy;
        CGRect crop = CGRectMake(floor(x0), floor(y0), floor(cw), floor(ch));
        if (crop.origin.x < 0) crop.origin.x = 0;
        if (crop.origin.y < 0) crop.origin.y = 0;
        if (crop.origin.x + crop.size.width > sw) crop.origin.x = sw - crop.size.width;
        if (crop.origin.y + crop.size.height > sh) crop.origin.y = sh - crop.size.height;
        CGImageRef sub = CGImageCreateWithImageInRect(img, crop);
        if (!sub) sub = CGImageRetain(img);
        CGContextSaveGState(ctx);
        if (alpha < 1.0) CGContextSetAlpha(ctx, alpha);
        CGContextAddPath(ctx, clip);
        CGContextClip(ctx);
        CGContextTranslateCTM(ctx, CGRectGetMinX(dst), CGRectGetMaxY(dst));
        CGContextScaleCTM(ctx, 1, -1);
        CGContextSetInterpolationQuality(ctx, kCGInterpolationHigh);
        CGContextDrawImage(ctx, CGRectMake(0, 0, dst.size.width, dst.size.height), sub);
        CGContextRestoreGState(ctx);
        CGImageRelease(sub);
    }
    if (op[@"border"]) strokeInside(ctx, dst, rad, op[@"border"], num(op[@"borderWidth"], 2));
    CGPathRelease(clip);
}

#pragma mark - Text

static NSString *textStringOf(NSDictionary *d) {
    NSString *s = str(d[@"s"]);
    if (s) return s;
    NSArray *runs = d[@"runs"];
    if ([runs isKindOfClass:[NSArray class]]) {
        NSMutableString *ms = [NSMutableString string];
        for (NSDictionary *r in runs) { NSString *rs = str(r[@"s"]); if (rs) [ms appendString:rs]; }
        return ms;
    }
    return @"";
}

static NSAttributedString *buildAttr(NSDictionary *d, NSTextAlignment align, BOOL forceWhite) {
    NSString *fontKind = str(d[@"font"]) ?: @"sans";
    CGFloat baseSize = num(d[@"size"], 32);
    NSString *baseWeight = str(d[@"weight"]) ?: @"regular";
    NSColor *baseColor = forceWhite ? [NSColor whiteColor] : parseColor(d[@"color"] ?: @"#FFFFFF");
    CGFloat baseTrack = num(d[@"tracking"], 0);
    NSString *raw = textStringOf(d);
    BOOL wrap = flag(d[@"wrap"]) || [raw rangeOfString:@"\n"].location != NSNotFound;
    NSMutableParagraphStyle *ps = [[NSMutableParagraphStyle alloc] init];
    ps.alignment = align;
    if (wrap) {
        ps.lineBreakMode = flag(d[@"truncate"]) ? NSLineBreakByTruncatingTail : NSLineBreakByWordWrapping;
    } else {
        ps.lineBreakMode = flag(d[@"truncate"]) ? NSLineBreakByTruncatingTail : NSLineBreakByClipping;
    }
    ps.lineSpacing = num(d[@"lineGap"], 0);
    if (d[@"lineHeight"]) {
        ps.minimumLineHeight = num(d[@"lineHeight"], 0);
        ps.maximumLineHeight = num(d[@"lineHeight"], 0);
    }
    NSMutableDictionary *base = [@{
        NSFontAttributeName: makeFont(fontKind, baseSize, baseWeight),
        NSForegroundColorAttributeName: baseColor,
        NSParagraphStyleAttributeName: ps,
        NSKernAttributeName: @(baseTrack)
    } mutableCopy];

    NSArray *runs = d[@"runs"];
    if (![runs isKindOfClass:[NSArray class]]) {
        return [[NSAttributedString alloc] initWithString:(str(d[@"s"]) ?: @"") attributes:base];
    }
    NSMutableAttributedString *ms = [[NSMutableAttributedString alloc] init];
    for (NSDictionary *r in runs) {
        NSMutableDictionary *a = [base mutableCopy];
        if (!forceWhite && r[@"color"]) a[NSForegroundColorAttributeName] = parseColor(r[@"color"]);
        NSString *rk = str(r[@"font"]) ?: fontKind;
        CGFloat rs = r[@"size"] ? num(r[@"size"], baseSize) : baseSize;
        NSString *rw = str(r[@"weight"]) ?: baseWeight;
        if (r[@"size"] || r[@"weight"] || r[@"font"]) a[NSFontAttributeName] = makeFont(rk, rs, rw);
        if (r[@"tracking"]) a[NSKernAttributeName] = @(num(r[@"tracking"], 0));
        if (r[@"baselineOffset"]) a[NSBaselineOffsetAttributeName] = @(num(r[@"baselineOffset"], 0));
        if (r[@"lineGap"]) {
            NSMutableParagraphStyle *p2 = [ps mutableCopy];
            p2.lineSpacing = num(r[@"lineGap"], 0);
            a[NSParagraphStyleAttributeName] = p2;
        }
        [ms appendAttributedString:[[NSAttributedString alloc] initWithString:(str(r[@"s"]) ?: @"") attributes:a]];
    }
    return ms;
}

static NSSize measureWrap(NSAttributedString *attr, CGFloat maxW) {
    if (maxW <= 0) maxW = 1e6;
    NSRect r = [attr boundingRectWithSize:NSMakeSize(maxW, 1e7)
                                  options:NSStringDrawingUsesLineFragmentOrigin | NSStringDrawingUsesFontLeading
                                  context:nil];
    return NSMakeSize(ceil(r.size.width), ceil(r.size.height));
}

// Draws a text block inside box using d's align / valign / wrap / gradient settings.
static void drawTextBlock(CGContextRef ctx, NSDictionary *d, CGRect box) {
    NSTextAlignment align = parseAlign(str(d[@"align"]) ?: @"left");
    NSString *raw = textStringOf(d);
    BOOL wrap = flag(d[@"wrap"]) || [raw rangeOfString:@"\n"].location != NSNotFound;
    NSString *va = str(d[@"valign"]) ?: @"top";
    CGFloat boxW = box.size.width > 0 ? box.size.width : 10000;

    if (d[@"gradient"]) {
        NSAttributedString *attr = buildAttr(d, align, YES);
        NSSize sz = wrap ? measureWrap(attr, boxW) : [attr size];
        CGFloat y = box.origin.y;
        if ([va isEqualToString:@"center"] || [va isEqualToString:@"middle"]) y = box.origin.y + (box.size.height - sz.height) / 2.0;
        else if ([va isEqualToString:@"bottom"]) y = box.origin.y + box.size.height - sz.height;
        y = round(y);
        NSRect r = NSMakeRect(box.origin.x, y, boxW, sz.height + (wrap ? 8 : 2));
        NSStringDrawingOptions opts = NSStringDrawingUsesLineFragmentOrigin | NSStringDrawingUsesFontLeading;
        if (!wrap && flag(d[@"truncate"])) opts |= NSStringDrawingTruncatesLastVisibleLine;
        CGContextSaveGState(ctx);
        CGContextBeginTransparencyLayer(ctx, NULL);
        [attr drawWithRect:r options:opts context:nil];
        CGContextSetBlendMode(ctx, kCGBlendModeSourceIn);
        NSDictionary *g = (NSDictionary *)d[@"gradient"];
        CGGradientRef grad = makeGradientFromStops(g[@"stops"]);
        if (grad) {
            NSString *dir = str(g[@"dir"]) ?: @"v";
            CGRect gr = CGRectMake(box.origin.x, y, boxW, sz.height);
            CGPoint p0, p1;
            if ([dir isEqualToString:@"h"]) {
                p0 = CGPointMake(CGRectGetMinX(gr), CGRectGetMidY(gr));
                p1 = CGPointMake(CGRectGetMaxX(gr), CGRectGetMidY(gr));
            } else if ([dir isEqualToString:@"diag"]) {
                p0 = CGPointMake(CGRectGetMinX(gr), CGRectGetMinY(gr));
                p1 = CGPointMake(CGRectGetMaxX(gr), CGRectGetMaxY(gr));
            } else {
                p0 = CGPointMake(CGRectGetMidX(gr), CGRectGetMinY(gr));
                p1 = CGPointMake(CGRectGetMidX(gr), CGRectGetMaxY(gr));
            }
            CGContextDrawLinearGradient(ctx, grad, p0, p1,
                kCGGradientDrawsBeforeStartLocation | kCGGradientDrawsAfterEndLocation);
            CGGradientRelease(grad);
        }
        CGContextEndTransparencyLayer(ctx);
        CGContextRestoreGState(ctx);
        return;
    }

    NSAttributedString *attr = buildAttr(d, align, NO);
    NSSize sz = wrap ? measureWrap(attr, boxW) : [attr size];
    CGFloat y = box.origin.y;
    if ([va isEqualToString:@"center"] || [va isEqualToString:@"middle"]) y = box.origin.y + (box.size.height - sz.height) / 2.0;
    else if ([va isEqualToString:@"bottom"]) y = box.origin.y + box.size.height - sz.height;
    if (!flag(d[@"noyround"])) y = round(y);
    NSRect r = NSMakeRect(box.origin.x, y, boxW, sz.height + (wrap ? 8 : 2));
    NSStringDrawingOptions opts = NSStringDrawingUsesLineFragmentOrigin | NSStringDrawingUsesFontLeading;
    if (!wrap && flag(d[@"truncate"])) opts |= NSStringDrawingTruncatesLastVisibleLine;
    [attr drawWithRect:r options:opts context:nil];
}

static void drawTextOp(CGContextRef ctx, NSDictionary *op) {
    if (flag(op[@"hide"])) return;
    CGRect box = CGRectMake(num(op[@"x"], 0), num(op[@"y"], 0), num(op[@"w"], 10000), num(op[@"h"], 0));
    CGFloat alpha = num(op[@"alpha"], 1.0);
    BOOL shadowed = op[@"shadow"] && !op[@"gradient"];
    if (alpha < 1.0 || shadowed) {
        CGContextSaveGState(ctx);
        if (alpha < 1.0) CGContextSetAlpha(ctx, alpha);
        if (shadowed) setShadowFromSpec(ctx, op[@"shadow"]);
    }
    drawTextBlock(ctx, op, box);
    if (alpha < 1.0 || shadowed) CGContextRestoreGState(ctx);
}

#pragma mark - Pills & flow

typedef struct { CGFloat w, h; } PillMetrics;

static NSDictionary *pillLineMerged(NSDictionary *op, NSDictionary *line) {
    NSMutableDictionary *m = [op mutableCopy];
    [m removeObjectForKey:@"lines"];
    [m removeObjectForKey:@"shadow"];
    [m removeObjectForKey:@"gradient"];
    [m removeObjectForKey:@"fill"];
    [m removeObjectForKey:@"bgGradient"];
    [m removeObjectForKey:@"border"];
    [m removeObjectForKey:@"stroke"];
    [m removeObjectForKey:@"radius"];
    [m removeObjectForKey:@"w"];
    [m removeObjectForKey:@"h"];
    [m removeObjectForKey:@"anchor"];
    [m removeObjectForKey:@"icon"];
    [m removeObjectForKey:@"iconColor"];
    [m removeObjectForKey:@"iconSize"];
    [m removeObjectForKey:@"iconGlyph"];
    [m removeObjectForKey:@"iconGap"];
    [m removeObjectForKey:@"padX"];
    [m removeObjectForKey:@"padY"];
    [m removeObjectForKey:@"align"];
    if (line[@"text"] && !line[@"s"] && !line[@"runs"]) m[@"s"] = line[@"text"];
    [m addEntriesFromDictionary:line];
    return m;
}

static NSArray *pillLines(NSDictionary *op) {
    if ([op[@"lines"] isKindOfClass:[NSArray class]]) return (NSArray *)op[@"lines"];
    return @[op];
}

static PillMetrics measurePill(NSDictionary *op) {
    NSArray *lines = pillLines(op);
    CGFloat maxW = 0, sumH = 0;
    CGFloat lineGap = num(op[@"lineGap"], 6);
    for (NSDictionary *ln in lines) {
        NSDictionary *d = pillLineMerged(op, ln);
        NSAttributedString *a = buildAttr(d, NSTextAlignmentLeft, NO);
        NSSize sz = [a size];
        if (sz.width > maxW) maxW = sz.width;
        sumH += sz.height;
    }
    sumH += lineGap * MAX(0, (CGFloat)lines.count - 1);
    NSString *icon = str(op[@"icon"]);
    CGFloat iconW = 0;
    if (icon) {
        CGFloat isz = num(op[@"iconSize"], num(op[@"size"], 32) * 0.5);
        iconW = isz + num(op[@"iconGap"], 14);
    }
    CGFloat padX = num(op[@"padX"], 26), padY = num(op[@"padY"], 15);
    PillMetrics m;
    m.w = op[@"w"] ? num(op[@"w"], 0) : ceil(maxW + iconW + 2 * padX);
    m.h = op[@"h"] ? num(op[@"h"], 0) : ceil(sumH + 2 * padY);
    return m;
}

static void drawPillAt(CGContextRef ctx, NSDictionary *op, CGFloat x0, CGFloat y0, CGFloat w, CGFloat h) {
    // Background card
    NSMutableDictionary *bg = [NSMutableDictionary dictionary];
    bg[@"x"] = @(x0); bg[@"y"] = @(y0); bg[@"w"] = @(w); bg[@"h"] = @(h);
    bg[@"fill"] = op[@"fill"] ?: @"#0B0B14E0";
    if (op[@"bgGradient"]) bg[@"gradient"] = op[@"bgGradient"];
    if (op[@"border"]) { bg[@"stroke"] = op[@"border"]; bg[@"strokeWidth"] = op[@"strokeWidth"] ?: @(1.5); }
    bg[@"radius"] = op[@"radius"] ?: @(MIN(h, w) / 2.0);
    if (op[@"shadow"]) bg[@"shadow"] = op[@"shadow"];
    if (op[@"alpha"]) bg[@"alpha"] = op[@"alpha"];
    drawRectOp(ctx, bg);

    NSArray *lines = pillLines(op);
    CGFloat lineGap = num(op[@"lineGap"], 6);
    CGFloat padX = num(op[@"padX"], 26);
    NSMutableArray *attrs = [NSMutableArray arrayWithCapacity:lines.count];
    CGFloat maxW = 0, contentH = 0;
    CGFloat firstLineH = 0;
    NSTextAlignment defaultAlign = parseAlign(str(op[@"align"]) ?: @"left");
    for (NSUInteger i = 0; i < lines.count; i++) {
        NSDictionary *d = pillLineMerged(op, lines[i]);
        BOOL hasAlign = lines[i][@"align"] != nil || op[@"align"] != nil;
        NSTextAlignment al = hasAlign ? parseAlign(str(lines[i][@"align"]) ?: str(op[@"align"]) ?: @"left") : defaultAlign;
        NSAttributedString *a = buildAttr(d, al, NO);
        NSSize sz = [a size];
        [attrs addObject:@[a, d, @(sz.width), @(sz.height)]];
        if (sz.width > maxW) maxW = sz.width;
        if (i == 0) firstLineH = sz.height;
        contentH += sz.height;
    }
    contentH += lineGap * MAX(0, (CGFloat)lines.count - 1);

    NSString *icon = str(op[@"icon"]);
    CGFloat isz = num(op[@"iconSize"], num(op[@"size"], 32) * 0.5);
    CGFloat iconW = icon ? isz + num(op[@"iconGap"], 14) : 0;
    CGFloat cursorY = y0 + (h - contentH) / 2.0;
    CGFloat contentX = x0 + padX;
    CGFloat availW = w - 2 * padX;

    if (icon) {
        NSColor *ic = parseColor(op[@"iconColor"] ?: @"#FF375F");
        CGFloat cx = contentX + isz / 2.0;
        CGFloat cy = cursorY + firstLineH / 2.0;
        if ([icon isEqualToString:@"dot"]) {
            CGRect halo = CGRectMake(cx - isz / 2.0, cy - isz / 2.0, isz, isz);
            NSColor *haloCol = [ic colorWithAlphaComponent:0.30];
            CGContextSetFillColorWithColor(ctx, haloCol.CGColor);
            CGContextFillEllipseInRect(ctx, halo);
            CGFloat d2 = isz * 0.52;
            CGContextSetFillColorWithColor(ctx, ic.CGColor);
            CGContextFillEllipseInRect(ctx, CGRectMake(cx - d2 / 2.0, cy - d2 / 2.0, d2, d2));
        } else if ([icon isEqualToString:@"bar"]) {
            CGRect bar = CGRectMake(cx - isz * 0.14, cy - isz / 2.0, isz * 0.28, isz);
            CGPathRef bp = createRoundedPath(bar, isz * 0.14, isz * 0.14, isz * 0.14, isz * 0.14);
            CGContextAddPath(ctx, bp);
            CGContextSetFillColorWithColor(ctx, ic.CGColor);
            CGContextFillPath(ctx);
            CGPathRelease(bp);
        } else if ([icon isEqualToString:@"badge"]) {
            CGContextSetFillColorWithColor(ctx, ic.CGColor);
            CGContextFillEllipseInRect(ctx, CGRectMake(cx - isz / 2.0, cy - isz / 2.0, isz, isz));
            NSDictionary *gd = @{@"s": (op[@"iconGlyph"] ?: @"!"), @"size": @(isz * 0.68), @"weight": @"heavy",
                                 @"color": (op[@"iconGlyphColor"] ?: @"#0B0B12"), @"align": @"center", @"font": @"sans"};
            drawTextBlock(ctx, gd, CGRectMake(cx - isz / 2.0, cy - isz / 2.0, isz, isz));
        }
        contentX += iconW;
        availW = w - 2 * padX - iconW;
    }
    if (availW < 10) availW = 10;
    for (NSArray *e in attrs) {
        NSAttributedString *a = e[0];
        NSDictionary *d = e[1];
        CGFloat lh = [e[3] doubleValue];
        NSTextAlignment al = a.length ? [(NSParagraphStyle *)[a attribute:NSParagraphStyleAttributeName atIndex:0 effectiveRange:NULL] alignment] : NSTextAlignmentLeft;
        NSRect r = NSMakeRect(contentX, round(cursorY), availW, lh + 4);
        BOOL wrap = flag(d[@"wrap"]);
        if (wrap) {
            NSSize sz = measureWrap(a, availW);
            r.size.height = sz.height + 8;
            [a drawWithRect:r options:NSStringDrawingUsesLineFragmentOrigin | NSStringDrawingUsesFontLeading context:nil];
        } else {
            [a drawWithRect:r options:NSStringDrawingUsesLineFragmentOrigin | NSStringDrawingUsesFontLeading | NSStringDrawingTruncatesLastVisibleLine context:nil];
        }
        (void)al;
        cursorY += lh + lineGap;
    }
}

static void drawPillOp(CGContextRef ctx, NSDictionary *op) {
    if (flag(op[@"hide"])) return;
    PillMetrics m = measurePill(op);
    NSString *anchor = str(op[@"anchor"]) ?: @"tl";
    CGFloat x = num(op[@"x"], 0), y = num(op[@"y"], 0);
    char v = [anchor characterAtIndex:0];
    char h = anchor.length > 1 ? [anchor characterAtIndex:1] : 'l';
    CGFloat x0 = x, y0 = y;
    if (v == 't') y0 = y;
    else if (v == 'm') y0 = y - m.h / 2.0;
    else if (v == 'b') y0 = y - m.h;
    if (h == 'l') x0 = x;
    else if (h == 'c') x0 = x - m.w / 2.0;
    else if (h == 'r') x0 = x - m.w;
    drawPillAt(ctx, op, round(x0), round(y0), m.w, m.h);
}

static void drawFlowOp(CGContextRef ctx, NSDictionary *op) {
    if (flag(op[@"hide"])) return;
    NSArray *items = op[@"items"];
    if (![items isKindOfClass:[NSArray class]] || items.count == 0) return;
    CGFloat x = num(op[@"x"], 0), y = num(op[@"y"], 0);
    CGFloat w = num(op[@"w"], 100000), h = num(op[@"h"], 0);
    CGFloat gap = num(op[@"gap"], 16), rowGap = num(op[@"rowGap"], gap);
    BOOL wrap = flag(op[@"wrap"]);
    NSString *align = str(op[@"align"]) ?: @"left";

    NSMutableArray *rows = [NSMutableArray array];
    NSMutableArray *cur = [NSMutableArray array];
    CGFloat curW = 0, curH = 0;
    for (NSDictionary *it in items) {
        if (flag(it[@"hide"])) continue;
        PillMetrics m = measurePill(it);
        if (wrap && cur.count > 0 && curW + gap + m.w > w + 0.5) {
            [rows addObject:@{@"items": cur, @"w": @(curW), @"h": @(curH)}];
            cur = [NSMutableArray array]; curW = 0; curH = 0;
        }
        curW += (cur.count > 0 ? gap : 0) + m.w;
        if (m.h > curH) curH = m.h;
        [cur addObject:@{@"op": it, @"w": @(m.w), @"h": @(m.h)}];
    }
    if (cur.count) [rows addObject:@{@"items": cur, @"w": @(curW), @"h": @(curH)}];

    CGFloat totalH = 0;
    for (NSDictionary *r in rows) totalH += [r[@"h"] doubleValue];
    totalH += rowGap * MAX(0, (CGFloat)rows.count - 1);
    CGFloat cy = y;
    if (!wrap && h > 0) cy = y + (h - totalH) / 2.0;
    if (wrap && h > 0 && flag(op[@"vcenter"])) cy = y + (h - totalH) / 2.0;

    for (NSDictionary *row in rows) {
        CGFloat rw = [row[@"w"] doubleValue], rh = [row[@"h"] doubleValue];
        NSArray *its = row[@"items"];
        NSUInteger n = its.count;
        CGFloat cx = x;
        if ([align isEqualToString:@"center"]) cx = x + (w - rw) / 2.0;
        else if ([align isEqualToString:@"right"]) cx = x + w - rw;
        for (NSUInteger i = 0; i < n; i++) {
            NSDictionary *e = its[i];
            CGFloat iw = [e[@"w"] doubleValue], ih = [e[@"h"] doubleValue];
            CGFloat ix = cx;
            if ([align isEqualToString:@"between"] && n > 1) {
                ix = x + ((w - rw) / (CGFloat)(n - 1)) * (CGFloat)i + (cx - x);
            }
            drawPillAt(ctx, e[@"op"], round(ix), round(cy + (rh - ih) / 2.0), iw, ih);
            cx += iw + gap;
        }
        cy += rh + rowGap;
    }
}

#pragma mark - Dispatcher

typedef struct { int depth; } ClipFrame;

static void renderOp(CGContextRef ctx, NSDictionary *op, ClipFrame *stack, int *sp) {
    if (![op isKindOfClass:[NSDictionary class]]) return;
    NSString *kind = str(op[@"op"]);
    if (!kind) return;
    if ([kind isEqualToString:@"rect"]) drawRectOp(ctx, op);
    else if ([kind isEqualToString:@"radial"]) drawRadialOp(ctx, op);
    else if ([kind isEqualToString:@"line"]) drawLineOp(ctx, op);
    else if ([kind isEqualToString:@"image"]) drawImageOp(ctx, op);
    else if ([kind isEqualToString:@"text"]) drawTextOp(ctx, op);
    else if ([kind isEqualToString:@"pill"]) drawPillOp(ctx, op);
    else if ([kind isEqualToString:@"flow"]) drawFlowOp(ctx, op);
    else if ([kind isEqualToString:@"clipBegin"]) {
        CGContextSaveGState(ctx);
        CGRect r = CGRectMake(num(op[@"x"], 0), num(op[@"y"], 0), num(op[@"w"], 0), num(op[@"h"], 0));
        CGFloat rad[4];
        getRadii(op[@"radius"], r, rad);
        CGPathRef p = createRoundedPath(r, rad[0], rad[1], rad[2], rad[3]);
        CGContextAddPath(ctx, p);
        CGContextClip(ctx);
        CGPathRelease(p);
        if (op[@"alpha"]) CGContextSetAlpha(ctx, num(op[@"alpha"], 1.0));
        if (*sp < 64) stack[(*sp)++] = (ClipFrame){1};
    } else if ([kind isEqualToString:@"clipEnd"]) {
        if (*sp > 0) { (*sp)--; CGContextRestoreGState(ctx); }
    } else if ([kind isEqualToString:@"debug"]) {
        fprintf(stderr, "DEBUG %s\n", [[op description] UTF8String]);
    } else {
        fprintf(stderr, "UNKNOWN_OP %s\n", kind.UTF8String);
        gWarnings++;
    }
}

static BOOL renderSlide(NSDictionary *slide, NSString *outPath) {
    CGFloat W = num(slide[@"w"], 3440), H = num(slide[@"h"], 1440);
    int iw = (int)lround(W), ih = (int)lround(H);
    CGContextRef ctx = CGBitmapContextCreate(NULL, iw, ih, 8, (size_t)iw * 4, gCS,
        kCGImageAlphaPremultipliedLast | kCGBitmapByteOrder32Big);
    if (!ctx) { fprintf(stderr, "FAIL context %s\n", outPath.UTF8String); return NO; }
    CGContextSetShouldAntialias(ctx, true);
    CGContextSetAllowsAntialiasing(ctx, true);
    CGContextSetInterpolationQuality(ctx, kCGInterpolationHigh);
    if (flag(slide[@"transparent"])) {
        CGContextClearRect(ctx, CGRectMake(0, 0, iw, ih));
    } else {
        CGContextSetRGBFillColor(ctx, 0, 0, 0, 1);
        CGContextFillRect(ctx, CGRectMake(0, 0, iw, ih));
    }

    // Flip to top-left origin
    CGContextTranslateCTM(ctx, 0, H);
    CGContextScaleCTM(ctx, 1, -1);

    NSGraphicsContext *ns = [NSGraphicsContext graphicsContextWithCGContext:ctx flipped:YES];
    [NSGraphicsContext saveGraphicsState];
    [NSGraphicsContext setCurrentContext:ns];

    if (slide[@"bg"]) {
        NSColor *c = parseColor(slide[@"bg"]);
        CGContextSetFillColorWithColor(ctx, c.CGColor);
        CGContextFillRect(ctx, CGRectMake(0, 0, W, H));
    }

    ClipFrame stack[64];
    int sp = 0;
    NSArray *ops = slide[@"ops"];
    if ([ops isKindOfClass:[NSArray class]]) {
        for (NSDictionary *op in ops) renderOp(ctx, op, stack, &sp);
    }
    while (sp > 0) { sp--; CGContextRestoreGState(ctx); }

    [NSGraphicsContext restoreGraphicsState];

    CGImageRef outImg = CGBitmapContextCreateImage(ctx);
    CGContextRelease(ctx);
    if (!outImg) { fprintf(stderr, "FAIL image %s\n", outPath.UTF8String); return NO; }

    NSURL *url = [NSURL fileURLWithPath:outPath];
    CGImageDestinationRef dest = CGImageDestinationCreateWithURL((__bridge CFURLRef)url,
        (__bridge CFStringRef)UTTypePNG.identifier, 1, NULL);
    if (!dest) { CGImageRelease(outImg); fprintf(stderr, "FAIL dest %s\n", outPath.UTF8String); return NO; }
    CGImageDestinationAddImage(dest, outImg, NULL);
    BOOL ok = CGImageDestinationFinalize(dest);
    CFRelease(dest);
    CGImageRelease(outImg);
    if (!ok) fprintf(stderr, "FAIL write %s\n", outPath.UTF8String);
    return ok;
}

int main(int argc, char **argv) {
    @autoreleasepool {
        if (argc < 2) {
            fprintf(stderr, "usage: render_slides spec.json [out-substring-filter]\n");
            return 2;
        }
        gCS = CGColorSpaceCreateWithName(kCGColorSpaceSRGB);
        gImgCache = [NSMutableDictionary dictionary];
        gImgOrder = [NSMutableArray array];
        gTinyCache = [NSMutableDictionary dictionary];
        gTinyOrder = [NSMutableArray array];

        NSString *specPath = [NSString stringWithUTF8String:argv[1]];
        NSString *filter = argc >= 3 ? [NSString stringWithUTF8String:argv[2]] : nil;
        NSData *data = [NSData dataWithContentsOfFile:specPath];
        if (!data) { fprintf(stderr, "cannot read spec %s\n", argv[1]); return 2; }
        NSError *err = nil;
        id root = [NSJSONSerialization JSONObjectWithData:data options:0 error:&err];
        if (!root) { fprintf(stderr, "bad JSON: %s\n", err.description.UTF8String); return 2; }
        NSArray *slides = [root isKindOfClass:[NSArray class]] ? (NSArray *)root : root[@"slides"];
        if (![slides isKindOfClass:[NSArray class]]) { fprintf(stderr, "spec has no slides\n"); return 2; }

        NSUInteger count = 0;
        NSDate *t0 = [NSDate date];
        for (NSDictionary *slide in slides) {
            @autoreleasepool {
                NSString *out = str(slide[@"out"]);
                if (!out) continue;
                if (filter && [out rangeOfString:filter].location == NSNotFound) continue;
                NSString *dir = [out stringByDeletingLastPathComponent];
                [[NSFileManager defaultManager] createDirectoryAtPath:dir withIntermediateDirectories:YES attributes:nil error:nil];
                NSDate *s0 = [NSDate date];
                BOOL ok = renderSlide(slide, out);
                if (ok) {
                    count++;
                    fprintf(stdout, "[%3lu/%3lu] %-40s %5.2fs\n", (unsigned long)count, (unsigned long)slides.count,
                            out.lastPathComponent.UTF8String, [[NSDate date] timeIntervalSinceDate:s0]);
                    fflush(stdout);
                }
            }
        }
        fprintf(stderr, "DONE rendered=%lu missing_images=%ld warnings=%ld total=%.1fs\n",
                (unsigned long)count, (long)gMissing, (long)gWarnings, [[NSDate date] timeIntervalSinceDate:t0]);
        return (gMissing > 0 || count == 0) ? 1 : 0;
    }
}
