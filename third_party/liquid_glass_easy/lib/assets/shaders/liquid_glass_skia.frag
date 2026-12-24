// -----------------------------------------------------------------------------
// Liquid Glass — Skia / web entry.
//
// Identical to liquid_glass.frag, but defining LIQUID_GLASS_SKIA before the
// include selects the ANALYTIC gradient (GLASS_GRAD_METHOD 1) instead of the
// hardware derivative — SkSL has no dFdx(float), so the derivative path must
// never be compiled here or the whole program fails to load. The Dart side
// loads this file on the Skia capture path and liquid_glass.frag on Impeller.
// (LIQUID_GLASS_FORCE_5TAP overrides both backends to the 5-tap.)
// -----------------------------------------------------------------------------
#define LIQUID_GLASS_SKIA
// -----------------------------------------------------------------------------
// Copyright © 2025 Ahmed Gamil
//
// Free to use in any project.
// If you find this useful, a small credit would be appreciated.
// -----------------------------------------------------------------------------

#include <flutter/runtime_effect.glsl>
// Shape-gradient method, chosen BEFORE common.glsl applies it: derivative on
// Impeller (this entry), analytic on Skia (liquid_glass_skia.frag) — or 5-tap on
// both when LIQUID_GLASS_FORCE_5TAP is set. See liquid_glass_grad_select.glsl.
// -----------------------------------------------------------------------------
// Gradient-method selector for the SINGLE-LENS shaders (liquid_glass + border).
// #include this BEFORE liquid_glass_common.glsl, which applies GLASS_GRAD_METHOD.
// -----------------------------------------------------------------------------
#ifndef LIQUID_GLASS_GRAD_SELECT_GLSL
#define LIQUID_GLASS_GRAD_SELECT_GLSL

// Internal flag. 1 = BOTH backends use the 5-tap central difference (exact for
// every corner style, ~5x SDF cost). 0 = each backend picks its cheapest method.
#ifndef LIQUID_GLASS_FORCE_5TAP
#define LIQUID_GLASS_FORCE_5TAP 0
#endif

// Raw values (the named GLASS_GRAD_* constants live in common.glsl, not yet
// included): 0 = derivative (Impeller), 1 = analytic (Skia), 2 = 5-tap.
#ifndef GLASS_GRAD_METHOD
#if LIQUID_GLASS_FORCE_5TAP
#define GLASS_GRAD_METHOD 2
// SKIA_GRAPHICS_BACKEND is set by impellerc for the SkSL target: force analytic
// so the Impeller entries stay valid SkSL (3.44+ validates at build time).
#elif defined(LIQUID_GLASS_SKIA) || defined(SKIA_GRAPHICS_BACKEND)
#define GLASS_GRAD_METHOD 1
// Desktop (Impeller on GLES): derivatives read back as zero, which drops
// refraction, so take the analytic path as Skia does.
#elif defined(LIQUID_GLASS_DESKTOP)
#define GLASS_GRAD_METHOD 1
#else
#define GLASS_GRAD_METHOD 0
#endif
#endif

#endif

// -----------------------------------------------------------------------------
// Copyright © 2025 Ahmed Gamil
//
// Free to use in any project.
// If you find this useful, a small credit would be appreciated.
// -----------------------------------------------------------------------------

#ifndef LIQUID_GLASS_HELPER_GLSL
#define LIQUID_GLASS_HELPER_GLSL


#ifndef GLASS_FLOAT_PRECISION
#define GLASS_FLOAT_PRECISION highp
#endif
precision GLASS_FLOAT_PRECISION float;
#define PI 3.14159265

// How far the bent ray travels, in logical px; the same for every lens size.
#define REFRACTION_DEPTH_LOGICAL_PX 70.0

// Below this many logical px the fringe is invisible: one read, no split.
#define DISPERSION_MIN_LOGICAL_PX 0.66

// Dispersion's UV offset: `shift` is in logical px, so every pass size fringes the same.
vec2 dispersionOffsetUv(float shift, float luma, vec2 texSizePx, float pxPerLogical) {
    return vec2(shift * luma * pxPerLogical) / max(texSizePx, vec2(1.0));
}

/* ===========================
   CONSTS / SMALL HELPERS
   =========================== */
const float EPS   = 1e-6;
const float EPS_T = 1e-3;

vec2  safe2(vec2 v){ return max(v, vec2(EPS)); }
float safe1(float v){ return max(v, EPS); }

float fastPow(float x, float n){ return exp2(n * log2(x)); }

/* ===========================
   SHAPE DATA
   =========================== */
struct ShapeData {
    float sdf;
    vec2  grad;
    vec2  normal;
    float orthoDist;
};

/* ===========================
   SHAPE-SDF GRADIENT METHOD (lens-anywhere-v4)
   ---------------------------------------------------
   How evaluateShape / evaluateSquircleRRect / evaluateContinuousRoundedRect
   turn an SDF sample into the surface normal (drives refraction) and orthoDist
   (edge AA). Choose ONE via GLASS_GRAD_METHOD — flip this single line to switch:

     GLASS_GRAD_DERIVATIVE  hardware dFdx/dFdy on the SDF value. 1 SDF eval,
                            cheapest, quad-quantised normal. *** IMPELLER ONLY ***
                            Skia's SkSL has no dFdx(float) → the program is
                            invalid SkSL and FAILS TO LOAD on Skia/web (the whole
                            lens then frosts).
     GLASS_GRAD_ANALYTIC    analytic gradient from rounded-rect geometry. 1 SDF
                            eval, NO derivatives → valid on BOTH backends. Exact
                            normal for circular corners; squircle/continuous
                            reuse the circular-corner normal direction (their SDF
                            VALUE stays exact) — visually very close.
     GLASS_GRAD_5TAP        5-tap central difference (center + 4 neighbours).
                            Exact for EVERY corner style on BOTH backends, at
                            ~5x the SDF cost.

   To compare: on Impeller flip DERIVATIVE <-> ANALYTIC; on Skia flip
   5TAP <-> ANALYTIC (DERIVATIVE won't load there). Default ANALYTIC keeps the
   single-lens shaders valid on every backend out of the box.

   NB: the metaball shader's MERGED smooth-union field uses the derivative 1-tap
   (shapeFrom1Tap) on Impeller; on Skia it propagates an ANALYTIC gradient
   (the h-weighted blend of the per-lens gradients) — see metaball_glass.frag.
   =========================== */
#define GLASS_GRAD_DERIVATIVE 0
#define GLASS_GRAD_ANALYTIC   1
#define GLASS_GRAD_5TAP       2

#ifndef GLASS_GRAD_METHOD
#define GLASS_GRAD_METHOD GLASS_GRAD_ANALYTIC
#endif

// Metaball merged-field gradient (separate from the single-lens method above).
// 1 = derivative 1-tap; 0 = the field's own 5-tap. Only metaball uses this.
// The metaball entry files pre-define it per backend (Impeller=1, Skia=0), so
// only set a default when nobody did.
#ifndef SHAPE_GRAD_1TAP
#define SHAPE_GRAD_1TAP 1
#endif

// Derivative-based gradient (dFdx/dFdy on the float SDF value). Skia's SkSL has
// no dFdx(float), and spirv-cross emits EVERY declared function whether or not
// it's called — so this is only COMPILED when actually needed: under the
// DERIVATIVE method, or when the metaball opts in via GLASS_USE_DERIVATIVE_GRAD.
//
// The hardware derivatives live in FRAMEBUFFER space, y-flipped on the GLES
// backend — mirror dFdy back so this normal matches the 5-tap one.
// Never compiled for the SkSL target (SKIA_GRAPHICS_BACKEND): dFdx(float) is
// invalid SkSL and Flutter 3.44+ rejects it at build time.
#if ((GLASS_GRAD_METHOD == GLASS_GRAD_DERIVATIVE) || defined(GLASS_USE_DERIVATIVE_GRAD)) && !defined(SKIA_GRAPHICS_BACKEND)
ShapeData shapeFrom1Tap(float fC){
    vec2 grad = vec2(dFdx(fC), dFdy(fC));
    // GLES derivative Y-flip — only on engines BEFORE the OpenGLES coordinate
    // unification (post-3.44.0 sets IMPELLER_OPENGLES_UNFLIPPED_DEPRECATED).
    #ifdef IMPELLER_TARGET_OPENGLES
    #ifndef IMPELLER_OPENGLES_UNFLIPPED_DEPRECATED
    grad.y = -grad.y;
    #endif
    #endif
    float gL  = max(length(grad), EPS);
    ShapeData d;
    d.sdf       = fC;
    d.grad      = grad;
    d.normal    = grad / gL;
    d.orthoDist = fC / gL;
    return d;
}
#endif

// Analytic gradient (no derivatives → Skia-safe). One SDF evaluation, passed in
// as `sdfValue`; the normal is computed from rounded-rect geometry. Exact for
// the circular rounded rect; the squircle/continuous evaluators pass their own
// SDF value but reuse this rounded-rect normal direction at the corners.
//   corner region (q.x>0 && q.y>0): normal = sign(rel) · normalize(q)
//   edge region:                    normal = the dominant axis
ShapeData shapeFrom1TapAnalytic(vec2 p, vec2 c, vec2 hsz, float r, float sdfValue){
    vec2 rel = p - c;
    vec2 sg  = sign(rel);
    vec2 q   = abs(rel) - hsz + r;
    vec2 grad;
    if (q.x > 0.0 && q.y > 0.0) {
        grad = sg * normalize(max(q, vec2(EPS)));   // rounded corner
    } else if (q.x > q.y) {
        grad = vec2(sg.x, 0.0);                      // left / right edge
    } else {
        grad = vec2(0.0, sg.y);                      // top / bottom edge
    }
    float gL = max(length(grad), EPS);
    ShapeData o;
    o.sdf       = sdfValue;
    o.grad      = grad;
    o.normal    = grad / gL;
    o.orthoDist = sdfValue / gL;
    return o;
}

/* ===========================
   ROUNDED RECTANGLE SDF
   =========================== */
float roundedRectangleShape(vec2 p, vec2 c, vec2 h, float r){
    vec2 q = abs(p - c) - h + r;
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
}

/* ===========================
   SQUIRCLE ROUNDED RECTANGLE (Ln-norm continuous corners)
   ---------------------------------------------------
   Same construction as the rounded rect, but the corner occupies a
   WIDER zone than the visual radius (Apple's continuous corners run
   ~1.528 × r along each edge) and uses an Ln-norm profile instead of
   the circular L2. `zone` is the corner-zone size in px and `n` the
   Ln exponent; both are derived ONCE per fragment from (radius,
   smoothing) by the caller — see the .frag shape branches. When
   zone == r and n == 2 this reduces exactly to the circular rounded
   rect, which is also the automatic full-radius (capsule) limit.

   NOTE: this is the "squircle" smoothing. The caller (the .frag shape
   branch) now passes a fixed smoothing of 1.0 for the squircle style.
   It is distinct from the `continuousRoundedRect*` family below, which
   is the Apple capsule-style (circular belly + tuned G2 shoulder) curve.
   =========================== */
float squircleShape(vec2 p, vec2 c, vec2 h, float zone, float n){
    vec2 q = abs(p - c) - h + zone;
    vec2 m = max(q, vec2(EPS));
    float corner = fastPow(fastPow(m.x, n) + fastPow(m.y, n), 1.0 / n) - zone;
    return min(max(q.x, q.y), 0.0) + corner;
}

/* ===========================
   SHARED: Evaluate SDF + gradient (rounded rectangle)
   =========================== */
ShapeData evaluateShape(
    vec2 fragPx,
    vec2 centerPx,
    vec2 halfSizePx,
    float radius
){
#if GLASS_GRAD_METHOD == GLASS_GRAD_DERIVATIVE
    return shapeFrom1Tap(
        roundedRectangleShape(fragPx, centerPx, halfSizePx, radius));
#elif GLASS_GRAD_METHOD == GLASS_GRAD_ANALYTIC
    return shapeFrom1TapAnalytic(fragPx, centerPx, halfSizePx, radius,
        roundedRectangleShape(fragPx, centerPx, halfSizePx, radius));
#else
    float h = 1.0;

    float fC  = roundedRectangleShape(fragPx,                  centerPx, halfSizePx, radius);
    float fXp = roundedRectangleShape(fragPx + vec2(h,0.0),    centerPx, halfSizePx, radius);
    float fXm = roundedRectangleShape(fragPx - vec2(h,0.0),    centerPx, halfSizePx, radius);
    float fYp = roundedRectangleShape(fragPx + vec2(0.0,h),    centerPx, halfSizePx, radius);
    float fYm = roundedRectangleShape(fragPx - vec2(0.0,h),    centerPx, halfSizePx, radius);

    vec2 grad = 0.5 * vec2(fXp - fXm, fYp - fYm);
    float gL  = max(length(grad), EPS);

    ShapeData d;
    d.sdf       = fC;
    d.grad      = grad;
    d.normal    = grad / gL;
    d.orthoDist = fC / gL;

    return d;
#endif
}

/* ===========================
   REST-SPACE SHAPE -> SCREEN SPACE
   ---------------------------------------------------
   The flex resizes a lens instead of transforming it, so a stretched
   circle would keep its pixel radius and grow flat runs — a stadium, not
   an ellipse. The fix is to evaluate the shape at its REST size in a
   domain divided by `scale` (deformed / rest); the anisotropy then falls
   out of the mapping and every corner style stretches correctly.

   That leaves the SDF in rest units, while the AA ramp, the refraction
   band and the rim are all measured in screen px. This maps it back:
   d_screen = f / |grad_screen| with grad_screen = grad_rest / scale,
   which is first-order exact — all those consumers need is the local
   gradient.

   The derivative method is already screen-space: dFdx/dFdy differentiate
   w.r.t. the real fragment position however the SDF was parameterised, so
   its gradient (and therefore orthoDist) needs no correction.
   =========================== */
ShapeData shapeToScreen(ShapeData d, vec2 scale){
#if GLASS_GRAD_METHOD == GLASS_GRAD_DERIVATIVE
    return d;
#else
    vec2  g  = d.grad / scale;
    float gL = max(length(g), EPS);
    d.orthoDist *= max(length(d.grad), EPS) / gL;
    d.grad   = g;
    d.normal = g / gL;
    return d;
#endif
}

/* ===========================
   Continuous-corner zone + exponent from (radius, smoothing).
   ---------------------------------------------------
   smoothing 0 → zone = r, n = 2 (plain circular corner).
   smoothing 1 → zone = 1.528 r (Apple's continuous-corner extension),
   n ≈ 3.26 chosen so the curve passes through the SAME apex point as
   the circular corner of radius r — the perceived radius stays r.
   The zone is clamped to the shorter half-side, so as the radius
   approaches full (capsule) the zone collapses back to r and n → 2:
   a smooth degradation to a circular cap, exactly like iOS/Figma.
   Returns vec2(zone, n).
   =========================== */
vec2 squircleCornerParams(float r, float smoothing, float maxCorner){
    // Corner zone, clamped by the shorter half-side. As the radius
    // approaches the maximum the zone collapses back to r and the
    // exponent below lands exactly on n = 2 — the smoothing fades out
    // and the shape returns to the PLAIN rounded rectangle (a clean
    // capsule at full radius), matching iOS/Figma behavior.
    float zone  = min(r * (1.0 + 0.528 * smoothing), maxCorner);
    // Solve  1 - 2^(-1/n) = (1 - 1/sqrt(2)) * r / zone  for n, so the
    // Ln corner's 45° apex coincides with the circular corner's apex.
    float base  = 1.0 - 0.29289322 * (r / max(zone, EPS));
    float n     = -1.0 / log2(clamp(base, 0.5, 1.0 - EPS));
    return vec2(zone, n);
}

/* ===========================
   Evaluate SDF + gradient for the SQUIRCLE ROUNDED RECT.
   Same 5-tap central-difference scheme as evaluateShape; kept
   separate because it needs both the zone size AND the exponent.
   =========================== */
ShapeData evaluateSquircleRRect(
    vec2 fragPx,
    vec2 centerPx,
    vec2 halfSizePx,
    float zone,
    float n
){
#if GLASS_GRAD_METHOD == GLASS_GRAD_DERIVATIVE
    return shapeFrom1Tap(
        squircleShape(fragPx, centerPx, halfSizePx, zone, n));
#elif GLASS_GRAD_METHOD == GLASS_GRAD_ANALYTIC
    return shapeFrom1TapAnalytic(fragPx, centerPx, halfSizePx, zone,
        squircleShape(fragPx, centerPx, halfSizePx, zone, n));
#else
    float h = 1.0;
    float fC  = squircleShape(fragPx,               centerPx, halfSizePx, zone, n);
    float fXp = squircleShape(fragPx + vec2(h,0.0), centerPx, halfSizePx, zone, n);
    float fXm = squircleShape(fragPx - vec2(h,0.0), centerPx, halfSizePx, zone, n);
    float fYp = squircleShape(fragPx + vec2(0.0,h), centerPx, halfSizePx, zone, n);
    float fYm = squircleShape(fragPx - vec2(0.0,h), centerPx, halfSizePx, zone, n);

    vec2 grad = 0.5 * vec2(fXp - fXm, fYp - fYm);
    float gL  = max(length(grad), EPS);

    ShapeData d;
    d.sdf       = fC;
    d.grad      = grad;
    d.normal    = grad / gL;
    d.orthoDist = fC / gL;
    return d;
#endif
}

/* ===========================
   CONTINUOUS ROUNDED RECTANGLE (capsule-style corners)
   ---------------------------------------------------
   A distinct continuous-corner model from the squircle above. Each
   corner is a p-norm ball whose box is STRETCHED along whichever edge
   has room, and whose exponent on each axis rises with that same room.
   The stretch is the whole trick: the curve leaves the edge at
   r·(1 + CRR_REACH) with zero tangent AND curvature, instead of turning
   in at r. It matches `liquidGlassContinuousRoundedRectPath` in Dart, so
   the refraction follows the same outline the clip cuts.

   t is an edge's slack, clamp((half − r) / r, 0, 1). At t = 0 the model
   collapses to reach r and exponent 2 — a circle — so a square at full
   radius is a clean capsule end. Per-AXIS is what carries capsules: an
   end cap has no room, so it stays circular while the long flank keeps
   the smoothing.

   The value is a p-norm magnitude MINUS a radius, which is what keeps
   the corner and the straight edges on speaking terms: set either
   offset to zero and the p-norm collapses to the other one, landing on
   exactly what the box formula says there. A normalized value does not
   do that, and the disagreement shows up as a seam across the corner
   box.
   =========================== */
const float CRR_REACH    = 0.2893;  // corner reach past r, at full room
const float CRR_EXP_RISE = 0.7198;  // exponent above 2, at full room
const float CRR_ROOM_SHAPE = 0.6;   // how fast the reach gives up its room
const float CRR_EPS      = 1e-6;
const float CRR_DEGEN    = 1e-20;   // both offsets vanish: no radius to pick

// Per-edge corner reach (px) PAST the radius, ramped by the room on that
// edge. reach.x runs onto the horizontal (top/bottom) edges, reach.y onto
// the vertical ones. halfSize = the lens half-extents.
//
// t is that edge's slack. Shaping it holds more of the corner where an edge
// is short of room — a capsule only gets its full reach once it is twice as
// long as it is tall, and linear slack makes everything below that read as a
// plain rounded rectangle. At t^0.6 a 1.2:1 capsule keeps 6.6 px of reach
// instead of 3.5, and the outline is still within 0.42% of the reference.
//
// The min() is the guard the shaping needs: t^0.6 > t below t = 0.045, so
// without it a nearly-round edge would ask for more reach than it has room
// for and the two corners sharing that edge would overlap.
vec2 continuousRoundedRectReach(float rr, vec2 halfSize){
    vec2 t = clamp((halfSize - vec2(rr)) / max(rr, CRR_EPS), 0.0, 1.0);
    return rr * min(CRR_REACH * pow(t, vec2(CRR_ROOM_SHAPE)), t);
}

// SDF of the capsule-style continuous rounded rectangle. `reach` comes
// from continuousRoundedRectReach(); the exponent is derived from it, so
// a caller that shortens the reach softens the corner along with it.
float continuousRoundedRectShape(vec2 p, vec2 c, vec2 hsz, float rr, vec2 reach){
    vec2 a = abs(p - c);
    vec2 e = a - hsz;
    float box = min(max(e.x, e.y), 0.0) + length(max(e, vec2(0.0)));

    vec2 R = min(vec2(rr) + reach, hsz);   // the corner box
    vec2 q = a - (hsz - R);                // where we are inside it
    if (min(q.x, q.y) <= 0.0) return box;  // straight edge, or interior

    vec2  n = vec2(2.0) + CRR_EXP_RISE * reach / max(CRR_REACH * rr, CRR_EPS);
    vec2  t = pow(q / R, n);               // each axis' share of the p-norm
    float S = t.x + t.y;                   // 1 exactly on the surface
    // The box's inner corner: both shares vanish, there is no radius to
    // subtract, and the straight edges are the nearest surface anyway.
    if (S <= CRR_DEGEN) return box;

    // Radius and exponent both follow whichever axis carries the value, so on
    // either edge of the box this collapses to that axis alone and lands on
    // q - R — exactly what the box formula says there. A square box (a
    // circular corner) keeps length(q) - R, exact at any depth.
    vec2  w = t / S;
    float corner = dot(R, w) * (pow(S, 1.0 / dot(n, w)) - 1.0);

    // Inside a corner the nearest surface can be a straight edge rather than
    // the arc. Whichever is nearer wins — and on the box's edges the two
    // agree, so the branch above is seamless.
    return max(corner, box);
}

/* ===========================
   Evaluate SDF + gradient for the CONTINUOUS (capsule) ROUNDED RECT.
   Same 5-tap central-difference scheme; needs the radius and the
   per-edge shoulder reach.
   =========================== */
ShapeData evaluateContinuousRoundedRect(
    vec2 fragPx,
    vec2 centerPx,
    vec2 halfSizePx,
    float rr,
    vec2 reach
){
#if GLASS_GRAD_METHOD == GLASS_GRAD_DERIVATIVE
    return shapeFrom1Tap(
        continuousRoundedRectShape(fragPx, centerPx, halfSizePx, rr, reach));
#elif GLASS_GRAD_METHOD == GLASS_GRAD_ANALYTIC
    return shapeFrom1TapAnalytic(fragPx, centerPx, halfSizePx, rr,
        continuousRoundedRectShape(fragPx, centerPx, halfSizePx, rr, reach));
#else
    float h = 1.0;
    float fC  = continuousRoundedRectShape(fragPx,               centerPx, halfSizePx, rr, reach);
    float fXp = continuousRoundedRectShape(fragPx + vec2(h,0.0), centerPx, halfSizePx, rr, reach);
    float fXm = continuousRoundedRectShape(fragPx - vec2(h,0.0), centerPx, halfSizePx, rr, reach);
    float fYp = continuousRoundedRectShape(fragPx + vec2(0.0,h), centerPx, halfSizePx, rr, reach);
    float fYm = continuousRoundedRectShape(fragPx - vec2(0.0,h), centerPx, halfSizePx, rr, reach);

    vec2 grad = 0.5 * vec2(fXp - fXm, fYp - fYm);
    float gL  = max(length(grad), EPS);

    ShapeData d;
    d.sdf       = fC;
    d.grad      = grad;
    d.normal    = grad / gL;
    d.orthoDist = fC / gL;
    return d;
#endif
}

/* ===========================
   REFRACTION (Snell's law via a 3D surface normal)
   ---------------------------------------------------------
   Lifts the 2D SDF gradient into a 3D normal that faces the viewer
   deep inside the glass and tilts outward at the edge, then bends the
   incident ray with refract() and displaces the sample by its
   screen-space part.

   Two controls:
     • refractiveIndex — how hard the ray bends. 1.0 is no bending; the
       bend saturates, so small steps above 1.0 already move a lot.
     • thickness       — the WIDTH of the beveled edge band (the `h` ramp).
     • depth           — how far the bent ray travels: a fixed
       REFRACTION_DEPTH_LOGICAL_PX logical px.
   =========================== */

vec2 computeRefractedPosition(
    vec2 fragPx,
    vec2 normal2D,
    float sdf,
    float thickness,
    float refractiveIndex,
    float depth,
    float zoneT
){
    // 2D gradient -> 3D surface normal.
    float h     = clamp(-sdf / max(thickness, EPS), 0.0, 1.0);
    float bulge = sqrt(max(1.0 - h * h, 0.0));
    vec3  normal3D = normalize(vec3(normal2D * bulge, h));

    // Incident ray straight into the screen.
    vec3  I   = vec3(0.0, 0.0, -1.0);
    float eta = 1.0 / max(refractiveIndex, 1.0);

    vec3 refr = refract(I, normal3D, eta);

    // Displace by the refracted ray's screen-space (xy) component, fading to
    // nothing at the band's inner end.
    float travel = depth * zoneT;
    return fragPx + refr.xy * travel;
}

vec2 applyLensMagnification(
    vec2 fragPx,
    vec2 lensCenterPx,
    float magnification
){
    float m = max(magnification, 0.001);
    return lensCenterPx + (fragPx - lensCenterPx) / m;
}

/* ===========================
   TINT
   =========================== */
vec3 applyLensTint(vec3 base, float mask, vec4 color, float borderAlpha){
    // Wenku8 2026-10-16: base already contains silhouette coverage. Tint in
    // that same premultiplied space; using mask again as the mix factor adds
    // a*mask*(1-mask)*backdrop and produces a white halo on light papers.
    return (color.a > 0.001 && mask > 0.001)
        ? mix(base, color.rgb * mask, color.a * borderAlpha)
        : base;
}

#endif

// -----------------------------------------------------------------------------
// Copyright © 2025 Ahmed Gamil
//
// Free to use in any project.
// If you find this useful, a small credit would be appreciated.
// -----------------------------------------------------------------------------

#ifndef LIQUID_GLASS_BORDER_GLSL
#define LIQUID_GLASS_BORDER_GLSL
#define PI 3.14159265
// mediump perf test: inherit the shared toggle from liquid_glass_common.glsl
// (always #included first). Falls back to mediump if compiled standalone.
#ifndef GLASS_FLOAT_PRECISION
#define GLASS_FLOAT_PRECISION mediump
#endif
precision GLASS_FLOAT_PRECISION float;

// =======================================================
//  Luma weights (Rec. 709)
// =======================================================
const vec3 BORDER_LUMA = vec3(0.2126, 0.7152, 0.0722);

// =======================================================
//  Rim lift
//  sRGB is already spaced for the eye, so lightness is added
//  straight to luma: equal visible steps on any backdrop.
// =======================================================
// Chroma units per sRGB unit of colour offset.
const float RIM_CHROMA_SCALE = 0.00724;
// Colour offset per chroma unit on a neutral: warm, not pink.
const vec3 RIM_NEUTRAL_WARM = vec3(0.0026, -0.0002, -0.006);

// Adds `addL` lightness (0..100 scale, capped at `ceilL`) and `addC` chroma;
// the colour offset only grows in length, so hue holds.
vec3 rimLift(vec3 rgb, float addL, float addC, float ceilL) {
    float luma = dot(rgb, BORDER_LUMA);
    vec3 offset = rgb - luma;
    float offsetLen = length(offset);
    offset = offsetLen > 1e-3
        ? offset * ((offsetLen + addC * RIM_CHROMA_SCALE) / offsetLen)
        : addC * RIM_NEUTRAL_WARM;
    return clamp(min(luma + addL * 0.01, ceilL * 0.01) + offset, 0.0, 1.0);
}

// =======================================================
//  Rim ramp — 1 on the outline, 0 at `depthPx` inside.
//  A fifth power: a hard core with a long, soft inward tail.
// =======================================================
float rimRamp(float sdPx, float depthPx) {
    float t = max(1.0 + sdPx / max(depthPx, 1e-3), 0.0);
    float t2 = t * t;
    return clamp(t2 * t2 * t, 0.0, 1.0);
}

// =======================================================
//  THE BORDER: a specular rim over a soft side glow.
//  Both layers brighten the edge, keeping hue.
// =======================================================

// How the public values read inside the rim (thickness is the band depth
// in px as given): intensity 1 and sharpness 0.5 give the rest look.
const float RIM_INTENSITY_SCALE = 0.1;   // intensity 1 -> 0.1
const float RIM_SHIFT_AT_ZERO   = -0.6;  // sharpness 0..1 -> shift -0.6..0.4
// The silhouette's AA ramp is centred this far inside the outline (in AA
// bands); the rim is measured from there so its core lands on it.
const float RIM_OUTLINE_INSET   = 0.167;

// Fixed shaping values with no uniform of their own.
const float RIM_WEIGHT_GAIN        = 6.0;       // weight scale of both layers
const float RIM_GLOW_SHIFT         = 0.0;       // shift on the glow's ramp
// Share of the tint's alpha the rim colours take; the body mixes the tint
// at full alpha, so the rim stays lighter than the body.
const float RIM_TINT_SHARE = 0.625;

// A light's arc power: spread 0 focuses the arcs on the light's axis; 1
// flattens the power so they wrap the perimeter.
float rimArcPower(float spread) {
    return 0.1 + (1.0 - clamp(spread, 0.0, 1.0)) * 2.0;
}

// One specular layer: `base` lifted up to +150 L and +30 C by angle x depth.
// Returns (colour, weight).
vec4 rimSpecular(float sd, vec2 normal, vec3 base, float depthPx,
                 float shift, vec3 light, vec4 lightColor, float opposite
#ifdef LIQUID_GLASS_RIM_WRAP
                 , float wrap
#endif
){
    float ramp = rimRamp(sd + shift * depthPx, depthPx);
    if (ramp <= 0.0) return vec4(0.0);
    float rad = radians(light.x);
    float ndl = dot(normal, vec2(cos(rad), sin(rad)));
    // Two opposing arcs on the light's axis, dark at 90 degrees to it.
    float facing = ndl * ndl;
#ifdef LIQUID_GLASS_RIM_WRAP
    // A merged blob's concave neck faces sideways; wrap keeps it lit.
    facing = mix(facing, ndl * 0.5 + 0.5, clamp(wrap, 0.0, 1.0));
#endif
    // The far arc's strength, relative to the near one.
    float backGain = ndl < 0.0 ? opposite : 1.0;
    // The pow() base is floored: an exact zero base is undefined.
    float arc = clamp(
        pow(max(facing * 1.2 * backGain * light.z * RIM_INTENSITY_SCALE, 1e-6),
            rimArcPower(light.y)),
        0.0, 1.0);
    float strength = arc * ramp;
    float own = clamp(lightColor.a, 0.0, 1.0);
    vec3 color = vec3(0.0);
    // The light's own colour replaces the lifted backdrop by its alpha.
    if (own < 1.0) {
        color = rimLift(base, 150.0 * strength,
                        30.0 * strength, 120.0);
    }
    color = mix(color, lightColor.rgb, own);
    return vec4(color, clamp(strength * RIM_WEIGHT_GAIN, 0.0, 1.0));
}

// The rim body: the glow, the specular over it and the second specular on
// top. `specular`, `specular2` and `glow` are (angleDeg, spread, intensity).
// A light colour's alpha is how much of it replaces the picked-up colour.
vec4 getBorder(
    float signedEdgeOrthoDistPx,
    vec2 gradDistPx,
    vec4 tint,
    float borderAlpha,
    vec3 backdropColor,
    float specularThicknessPx, float sharpness,
    vec3 specular, vec4 specularLight,
    float glowThicknessPx,
    vec3 glow, vec4 glowLight,
    vec4 specular2Shape, // (thicknessPx, sharpness, angleDeg, spread)
    float specular2Intensity, vec4 specular2Light,
    vec3 opposite,    // far-arc strength: (specular, glow, second specular)
    float aaPx        // the silhouette's AA band width, in fragment px
#ifdef LIQUID_GLASS_RIM_WRAP
    , float wrap   // half-Lambert blend amount; only compiled for the metaball
#endif
){
    // Outside the outline the silhouette's own coverage ends the rim.
    // Each layer is live only with a thickness (the glow also needs an
    // intensity); a layer that is off costs nothing below.
    bool specularOn = specularThicknessPx > 0.0;
    bool specular2On = specular2Shape.x > 0.0;
    bool glowOn = glowThicknessPx > 0.0 && glow.z > 0.0;
    if ((!specularOn && !specular2On && !glowOn) || borderAlpha <= 0.0) {
        return vec4(0.0);
    }

    // Distance from where the silhouette actually sits, not the outline.
    float sd = signedEdgeOrthoDistPx + RIM_OUTLINE_INSET * max(aaPx, 1.0);

    // Each ramp's depth IS its light's thickness; sharpness shifts a
    // specular's, read from its 0..1 range.
    float specularDepthPx = specularThicknessPx;
    float specularShift = RIM_SHIFT_AT_ZERO + clamp(sharpness, 0.0, 1.0);
    float specular2DepthPx = specular2Shape.x;
    float specular2Shift =
        RIM_SHIFT_AT_ZERO + clamp(specular2Shape.y, 0.0, 1.0);
    float glowDepthPx = glowThicknessPx;

    // Past every live ramp's end the rim is exactly zero: skip the pow work.
    float reachPx = specularOn ? (1.0 + specularShift) * specularDepthPx : 0.0;
    if (specular2On) {
        reachPx = max(reachPx, (1.0 + specular2Shift) * specular2DepthPx);
    }
    if (glowOn) {
        reachPx = max(reachPx, (1.0 + RIM_GLOW_SHIFT) * glowDepthPx);
    }
    if (sd <= -reachPx) return vec4(0.0);

    // Surface normal: the shape's gradient.
    vec2 normal = normalize(gradDistPx);

    float tintShare = clamp(tint.a, 0.0, 1.0) * RIM_TINT_SHARE;
    // Every layer's picked-up colour: the backdrop at the tint's rim share.
    vec3 base = mix(backdropColor, tint.rgb, tintShare);

    // Glow: the same two-arc response on its own axis and spread, driven by
    // its intensity on the specular's intensity scale, in the specular's
    // colour.
    vec3 glowColor = vec3(0.0);
    float glowWeight = 0.0;
    float glowRamp = glowOn
        ? rimRamp(sd + RIM_GLOW_SHIFT * glowDepthPx, glowDepthPx) : 0.0;
    if (glowRamp > 0.0) {
        float glowRad = radians(glow.x);
        float ndlGlow = dot(normal, vec2(cos(glowRad), sin(glowRad)));
        float glowFacing = ndlGlow * ndlGlow;
#ifdef LIQUID_GLASS_RIM_WRAP
        glowFacing = mix(glowFacing, ndlGlow * 0.5 + 0.5, clamp(wrap, 0.0, 1.0));
#endif
        float glowBack = ndlGlow < 0.0 ? opposite.y : 1.0;
        float glowArc = clamp(
            pow(max(glowFacing * 1.2 * glowBack * glow.z * RIM_INTENSITY_SCALE,
                    1e-6),
                rimArcPower(glow.y)),
            0.0, 1.0);
        float glowStrength = glowArc * glowRamp;
        float glowOwn = clamp(glowLight.a, 0.0, 1.0);
        if (glowOwn < 1.0) {
            glowColor = rimLift(base, 150.0 * glowStrength,
                                30.0 * glowStrength, 120.0);
        }
        glowColor = mix(glowColor, glowLight.rgb, glowOwn);
        glowWeight = clamp(glowStrength * 0.7 * RIM_WEIGHT_GAIN, 0.0, 1.0);
    }

    vec4 specularLayer = specularOn
        ? rimSpecular(sd, normal, base, specularDepthPx,
                      specularShift, specular, specularLight, opposite.x
#ifdef LIQUID_GLASS_RIM_WRAP
                      , wrap
#endif
                      )
        : vec4(0.0);
    vec4 specular2Layer = specular2On
        ? rimSpecular(sd, normal, base, specular2DepthPx,
                      specular2Shift,
                      vec3(specular2Shape.z, specular2Shape.w,
                           specular2Intensity),
                      specular2Light, opposite.z
#ifdef LIQUID_GLASS_RIM_WRAP
                      , wrap
#endif
                      )
        : vec4(0.0);

    // Glow first, the specular over it, the second specular on top.
    float s1 = specularLayer.a;
    float s2 = specular2Layer.a;
    float rimWeight = 1.0 - (1.0 - glowWeight) * (1.0 - s1) * (1.0 - s2);
    if (rimWeight <= 0.001) return vec4(0.0);
    vec3 rimPremul = (glowColor * glowWeight * (1.0 - s1)
                      + specularLayer.rgb * s1) * (1.0 - s2)
                   + specular2Layer.rgb * s2;

    return vec4(rimPremul * borderAlpha, rimWeight * borderAlpha);
}

// =======================================================
//  Compositing: the rim mixes into the glass under it by its
//  own weight and leaves the glass's coverage alone.
// =======================================================
vec4 overlayPremul(vec4 base, vec4 over){
    float baseA = base.a;
    float strength = clamp(over.a, 0.0, 1.0);
    if (baseA <= 1e-4 || strength <= 1e-4) {
        return base;
    }

    vec3 baseColor = base.rgb / max(baseA, 1e-4);
    vec3 rimColor = over.rgb / max(over.a, 1e-4);
    vec3 mixedColor = mix(baseColor, rimColor, strength);
    return vec4(mixedColor * baseA, baseA);
}
#endif

#define PI 3.14159265

// mediump perf test: inherit the shared toggle from liquid_glass_common.glsl.
precision GLASS_FLOAT_PRECISION float;

// =====================================================
// Uniforms
// =====================================================
uniform vec2  u_resolution;
uniform vec2  u_touch;
uniform sampler2D u_texture_input;

// --- Packed scalar uniforms (Metal [[buffer(N)]] limit fix) ----------------
// iOS 26 Impeller binds each runtime-effect uniform to its own Metal buffer
// and caps at ~30. To stay under the limit, several scalars are merged into
// vec4s below; the #define block right after restores the original scalar
// names. The float-offset order is IDENTICAL to the old per-scalar layout, so
// the Dart-side packing code (packLiquidGlassUniforms, the painters) is
// unchanged.

// x=lensWidth  y=lensHeight  z=cornerRadius  w=cornerStyle
//   cornerStyle selects the corner SDF (see the shape branch in main):
//   0 = circular rounded rect, 1 = squircle (Ln-norm, full smoothing),
//   2 = continuous (Apple capsule-style) corners.
uniform vec4 u_lensGeom;
// x=magnification  y=refractionIndex  z=refractionWidthPx
// w=dispersion
uniform vec4 u_warp;

// Border
// The specular's thickness, in fragment px.
uniform float u_borderWidth;
uniform float u_borderAlpha;
// Each light's own colour, straight alpha: alpha 0 keeps the picked-up
// colour, 1 draws the light in this colour as given.
uniform vec4  u_specularColor;
uniform vec4  u_glowColor;
uniform vec4 u_lensColor;
// x=specularIntensity  y=saturation  z=glowIntensity  w=glowThickness
uniform vec4 u_packA;
// x=specularAngle  y=specularSpread  z=borderSharpness  w=glowAngle
uniform vec4 u_packB;
// x=glowSpread  y=specular2Intensity  zw unused
uniform vec4 u_packC;
// The second specular: x=thicknessPx  y=sharpness  z=angle  w=spread.
// A zero thickness turns it off.
uniform vec4 u_specular2;
// The second specular's own colour, as u_specularColor.
uniform vec4 u_specular2Color;
// Far-arc strength per light: x=specular  y=glow  z=second specular.
uniform vec4 u_lightOpposite;

// Restore the original scalar names. These are plain float aliases (a single
// component access, no swizzle chaining), so the shader body and every helper
// function below compile unchanged.
#define u_lensWidth                    u_lensGeom.x
#define u_lensHeight                   u_lensGeom.y
#define u_cornerRadius                 u_lensGeom.z
#define u_cornerStyle                  u_lensGeom.w
#define u_magnification                u_warp.x
#define u_refractionIndex              u_warp.y
#define u_refractionWidthPx            u_warp.z
#define u_dispersion                   u_warp.w
#define u_specularIntensity            u_packA.x
#define u_saturation                   u_packA.y
#define u_glowIntensity                u_packA.z
#define u_glowThickness                u_packA.w
#define u_specularAngle                u_packB.x
#define u_specularSpread               u_packB.y
#define u_borderSharpness              u_packB.z
#define u_glowAngle                    u_packB.w
#define u_glowSpread                   u_packC.x
#define u_specular2Intensity           u_packC.y
// Each light as the border reads it: (angle in degrees, spread, intensity).
#define u_specular vec3(u_specularAngle, u_specularSpread, u_specularIntensity)
#define u_glow     vec3(u_glowAngle, u_glowSpread, u_glowIntensity)

// Capture-region mapping. The bound texture (u_texture_input) covers the
// parent-space rectangle [u_imageOffset, u_imageOffset + u_imageSize] in
// the SAME pixel space as FlutterFragCoord / u_resolution. For a normal
// full-frame capture this is offset (0,0) and size u_resolution, which
// reproduces the old `refrPx / u_resolution` mapping exactly. For a
// region capture it is the captured sub-rect, so a smaller texture can be
// bound without recompositing it back to full size.
uniform vec2 u_imageOffset;
uniform vec2 u_imageSize;

// 1.0 = fold the sampled backdrop's alpha into coverage (Skia capture:
// the bound snapshot carries meaningful authored transparency — e.g. the
// slider/toggle capture a mostly-transparent track). 0.0 = ignore it and
// treat the backdrop as opaque (Impeller live backdrop: its alpha is not
// a transparency signal and reads 0 over dark regions, which would
// otherwise zero the body coverage and drop the optical rim).
uniform float u_honorBackdropAlpha;

// Edge-AA band width in FRAGMENT pixels (one logical pixel): 1.0 on the Skia
// (logical-px) shader space, devicePixelRatio on the Impeller (physical-px)
// space. Lets the centered shape-coverage ramp be the same ~1 logical px wide
// on both backends — without it, Impeller's 1-physical-px band undersamples
// and the corners alias. Must be the LAST uniform (see packLiquidGlassUniforms).
uniform float u_shapeAaPx;

// Deformed size / rest size, from the flex. (1,1) = undeformed, and the
// whole rest-space path below then collapses to the original math.
uniform vec2 u_shapeScale;

// Lens→shader affine map for ancestor transforms (scale/rotation):
// shader = [[x,y],[z,w]]·lens + off. Identity when untransformed.
uniform vec4 u_xformRow;
uniform vec2 u_xformOff;


out vec4 frag_color;

// ===================================================


#define PIXEL_TO_NORM(px) ((px) / u_resolution.y)

vec3 applyDispersion(vec2 uv, float shift, vec2 texSizePx) {
    // Compute offsets based on luma
    vec3 color = texture(u_texture_input, uv).rgb;
#ifdef LIQUID_GLASS_UNLIT_ROUNDED_RECT
    // Selected only for exactly zero dispersion. Keep the same first sample,
    // without compiling the unused chromatic samples into this GPU program.
    return color;
#else
    if(shift < DISPERSION_MIN_LOGICAL_PX) return color;
    // Luma calculation (Rec. 709)
    float luma = dot(color, vec3(0.2126, 0.7152, 0.0722));

    // Offset depends on brightness
    vec2 offset = dispersionOffsetUv(shift, luma, texSizePx, max(u_shapeAaPx, 1.0));

    float r = texture(u_texture_input, uv + offset).r;
    float g = texture(u_texture_input, uv).g;
    float b = texture(u_texture_input, uv - offset).b;

    return vec3(r, g, b);
#endif
}

vec3 applySaturation(vec3 color, float saturation) {

    float luminance = dot(color, vec3(0.299, 0.587, 0.114));
    return mix(vec3(luminance), color, saturation);
}
// Engine-blur pass: u_imageOffset/u_imageSize hold the pass clip, size negated.
// The input texture is then u_resolution (the engine writes its size there).
bool composePass() { return u_imageSize.x < 0.0; }

// Where FlutterFragCoord counts from. Engines that crop the input to the clip
// hand a texture smaller than the clip's far corner; newer ones keep the pass.
vec2 fragOrigin() {
    if (!composePass()) return vec2(0.0);
    vec2 clipFar = u_imageOffset - u_imageSize;
    bool clipLocal = u_resolution.x < clipFar.x - 1.0 ||
                     u_resolution.y < clipFar.y - 1.0;
    return clipLocal ? u_imageOffset : vec2(0.0);
}

// ===================================================
// Final texture sampling after refraction
// ===================================================


vec4 finalSample(
    vec2 refractedPx,
    float shapeMask,
    float dispersionShift,
    bool xformed,
    out vec3 preTintColor
){
    vec3 refrColor;

    // Geometry ran in LENS space; the backdrop lives in shader space —
    // map the refracted position back through the forward transform.
    if (xformed) {
        refractedPx = mat2(u_xformRow.x, u_xformRow.z,
                           u_xformRow.y, u_xformRow.w)
                      * refractedPx + u_xformOff;
    }

    // Map the refracted PARENT-pixel position into the bound texture's
    // [u_imageOffset, u_imageOffset + u_imageSize] rect. Full-frame =
    // (refractedPx - 0) / u_resolution, identical to the old behavior.
    vec2 imageOffset = composePass() ? fragOrigin() : u_imageOffset;
    vec2 imageSize = composePass() ? u_resolution : u_imageSize;
    vec2 sampleUV = clamp((refractedPx - imageOffset) / imageSize,
                          vec2(0.001), vec2(0.999));
    // GLES sampler Y-flip — only on engines BEFORE the OpenGLES coordinate
    // unification (post-3.44.0 sets IMPELLER_OPENGLES_UNFLIPPED_DEPRECATED).
    #ifdef IMPELLER_TARGET_OPENGLES
    #ifndef IMPELLER_OPENGLES_UNFLIPPED_DEPRECATED
    sampleUV.y = 1.0 - sampleUV.y;
    #endif
    #endif
    // Dispersion is confined to the distortion band (dispersionShift),
    // not applied across the whole lens body. The caller passes 0 outside
    // the band and a zoneT-ramped shift inside it, so the colour fringing
    // appears only where the glass actually bends light — at the edge.
    refrColor = applyDispersion(sampleUV, dispersionShift, imageSize);
    // Apply saturation BEFORE tinting
    refrColor = applySaturation(refrColor,u_saturation);
    preTintColor = refrColor; // capture before tint for optical border

    // Coverage = shape mask, optionally modulated by the sampled
    // backdrop's alpha (see u_honorBackdropAlpha). Skia capture honors it
    // so an authored-transparent snapshot (slider/toggle track) shows the
    // real screen through; Impeller ignores it (its live-backdrop alpha
    // reads 0 over dark regions and would otherwise drop the lens/rim —
    // the "border missing on a black background" bug).
    float texA = (u_honorBackdropAlpha > 0.5)
        ? texture(u_texture_input, sampleUV).a
        : 1.0;
    float coverage = shapeMask * texA;

    vec4 base = vec4(refrColor * shapeMask, coverage);
    // Then apply lens tint
    base.rgb = applyLensTint(base.rgb, shapeMask, u_lensColor, u_borderAlpha);
    return base;
}


float computeShapeMask(float shapeDistPx) {
    // Centered signed-distance coverage. `shapeDistPx` (orthoDist =
    // fC / length(grad)) is a first-order Euclidean distance measured in
    // FRAGMENT pixels, so a fixed 1px band CENTERED on the outline is the
    // correct antialiasing in the shader's own raster space — for circular,
    // squircle AND continuous corners alike. This makes the edge self-AA so
    // the silhouette no longer depends on a wrapping drawRRect for coverage.
    //
    // (The previous version was `1 - smoothstep(0, aa, sd)` times
    // `step(sd, 0)`, which pushed the whole ramp OUTSIDE the shape and then
    // deleted it with step() — i.e. a hard edge with no shader AA. The AA
    // came entirely from the canvas drawRRect; drawing a plain rect aliased.)
    //
    // Don't use fwidth()/dFdx(): SkSL's transpiler chokes on the float form.
    // The band width comes from u_shapeAaPx (= one logical pixel) so the ramp
    // is the same physical width on Skia and Impeller; the max() floor keeps a
    // safe 1px fallback if the uniform is ever unset.
    float aa = max(u_shapeAaPx, 1.0);
    // Two thirds of the band sit inside the outline: the outline itself is
    // 74% faded, so over a dark backdrop the lighter glass shows a thin dark
    // hairline at its very edge. The optical rim measures from that centre.
    return 1.0 - smoothstep(-0.667 * aa, 0.333 * aa, shapeDistPx);
}


// =====================================================
// Main entry
// =====================================================
vec4 renderLiquidGlass() {
    // ===============================
    // Fragment coordinate setup
    // ===============================
    vec2 fragPx   = FlutterFragCoord().xy + fragOrigin();
    // Wenku8 2026-10-15: a runtime backdrop filter can evaluate the whole
    // input texture even for a small clipped lens. Bound expensive SDF,
    // normal, refraction, border and texture work to its actual output.
    // Keep derivative quads well outside every visible antialiased edge.
    float outputGuard = 4.0 * max(u_shapeAaPx, 1.0);

    // Under an ancestor transform the geometry runs in LENS space and
    // the refracted sample maps back out (finalSample).
    bool xformed = any(notEqual(u_xformRow, vec4(1.0, 0.0, 0.0, 1.0))) ||
                   any(notEqual(u_xformOff, vec2(0.0)));
    if (xformed) {
        float det = u_xformRow.x * u_xformRow.w - u_xformRow.y * u_xformRow.z;
        if (abs(det) < 1e-6) xformed = false;
    #ifndef LIQUID_GLASS_SKIA
        // Impeller's fragments arrive in screen space, so map them in.
        // Skia draws the lens locally: they are lens space already.
        if (xformed) {
            outputGuard *= max(1.0,
                max(abs(u_xformRow.w) + abs(u_xformRow.y),
                    abs(u_xformRow.z) + abs(u_xformRow.x)) / abs(det));
            fragPx = mat2(u_xformRow.w, -u_xformRow.z,
                          -u_xformRow.y, u_xformRow.x)
                     * (fragPx - u_xformOff) / det;
        }
    #endif
    }

    vec2 outputDistance = abs(fragPx - u_touch
        - vec2(u_lensWidth, u_lensHeight) * 0.5)
        - vec2(u_lensWidth, u_lensHeight) * 0.5;
    if (any(greaterThan(outputDistance, vec2(outputGuard)))) {
        return vec4(0.0);
    }

    float invResY = 1.0 / u_resolution.y;
    vec2 uvNorm   = fragPx * invResY;

    // ===============================
    // Lens geometry
    // ===============================
    vec2 lensHalfSizePx = 0.5 * vec2(u_lensWidth, u_lensHeight);
    vec2 lensCenterPx   = u_touch + lensHalfSizePx;
    vec2 lensCenterNorm = lensCenterPx * invResY;

    // ===============================
    // Shape distance (SDF)
    // ===============================
    float shapeDistPx;
    float shapeMask;
    ShapeData shapeData;

    // Evaluate at REST size in a domain divided by the deformation, so a
    // stretched circle becomes an ellipse instead of growing flat runs.
    // Pass the geometry through UNTOUCHED when there is no deformation.
    // (p - c)/1 + c is not guaranteed to round-trip to p, so mapping anyway
    // would shift every undeformed lens by an ulp for no effect. A zero
    // uniform (never set) reads as undeformed rather than as a huge scale.
    bool deformed = u_shapeScale.x > 0.0 && u_shapeScale.y > 0.0 &&
                    (u_shapeScale.x != 1.0 || u_shapeScale.y != 1.0);
    vec2 shapeScale = deformed ? max(u_shapeScale, vec2(1e-4)) : vec2(1.0);
    vec2 restHalfPx = deformed ? lensHalfSizePx / shapeScale : lensHalfSizePx;
    vec2 fragRestPx =
        deformed ? lensCenterPx + (fragPx - lensCenterPx) / shapeScale : fragPx;

    // Rounded rectangle. u_cornerStyle selects the corner SDF:
    //   2 = continuous (Apple capsule-style), 1 = squircle, 0 = circular.
    float maxCorner      = min(restHalfPx.x, restHalfPx.y);
    float cornerRadiusPx = min(u_cornerRadius, maxCorner);

#ifndef LIQUID_GLASS_UNLIT_ROUNDED_RECT
    if (u_cornerStyle > 1.5 && cornerRadiusPx > 0.5) {
        // Continuous (capsule-style) corners.
        vec2 reach = continuousRoundedRectReach(cornerRadiusPx, restHalfPx);
        shapeData = evaluateContinuousRoundedRect(
            fragRestPx, lensCenterPx, restHalfPx, cornerRadiusPx, reach);
    } else if (u_cornerStyle > 0.5 && cornerRadiusPx > 0.5) {
        // Squircle (Ln-norm) corners — smoothing fixed at full (1.0).
        vec2 zn = squircleCornerParams(cornerRadiusPx, 1.0, maxCorner);
        shapeData = evaluateSquircleRRect(
            fragRestPx, lensCenterPx, restHalfPx, zn.x, zn.y);
    } else {
#endif
        shapeData = evaluateShape(
            fragRestPx,
            lensCenterPx,
            restHalfPx,
            cornerRadiusPx
        );
#ifndef LIQUID_GLASS_UNLIT_ROUNDED_RECT
    }
#endif

    // Back to screen px — the AA ramp, the band and the rim all measure there.
    shapeData   = shapeToScreen(shapeData, shapeScale);
    shapeDistPx = shapeData.orthoDist;

    // Refraction's depth, in the same px as the thickness it divides by. Raw
    // `sdf` is REST px when deformed, so the backdrop zooms with the pull.
    // Undeformed keeps `sdf` verbatim: orthoDist divides by a length that is
    // only approximately 1, and unused must stay bit-identical.
    float refrDistPx = deformed ? shapeData.orthoDist : shapeData.sdf;

    // --- Shared antialiasing + mask ---
    shapeMask = computeShapeMask(shapeDistPx);

    // ===============================
    // Distortion band setup
    // ===============================
    float distAbsPx = abs(shapeDistPx);
    float zoneLimit = u_refractionWidthPx;
    float zoneMask  = step(distAbsPx, zoneLimit);

    // ===============================
    // Apply uniform magnification to entire lens
    // ===============================

    vec2 magPx = applyLensMagnification(
        fragPx,
        lensCenterPx,
        u_magnification
    );

    // The rim's tint: the lens colour, so the rim lifts from the
    // tinted glass rather than the bare backdrop (a black backdrop under a
    // light tint would otherwise lift to a grey darker than the body).
    vec4 rimTint = u_lensColor;

#ifdef LIQUID_GLASS_UNLIT_ROUNDED_RECT
    // This is the ordinary refraction path with statically absent lights.
    // Keep shape derivatives, deformation, AA, band, tint and sampling math
    // shared above; only the known-zero border/dispersion branches disappear.
    vec2 samplePx = magPx;
    if (zoneMask >= 0.5) {
        float zoneT = 1.0 - clamp(distAbsPx / max(zoneLimit, EPS), 0.0, 1.0);
        samplePx = computeRefractedPosition(
            magPx, shapeData.normal, refrDistPx,
            u_refractionWidthPx, u_refractionIndex,
            REFRACTION_DEPTH_LOGICAL_PX * max(u_shapeAaPx, 1.0), zoneT
        );
    }
    vec3 preTintCol;
    return finalSample(samplePx, shapeMask, 0.0, xformed, preTintCol);
#elif defined(LIQUID_GLASS_DESKTOP)
    // Outside the band: the straight magnified sample, no dispersion. One sample and
    // one border call serve both sides, so each is compiled once.
    vec2 samplePx = magPx;
    float dispersionShift = 0.0;
    bool drawBase = true;
    if (zoneMask >= 0.5) {
        // ===============================
        // Distortion zone logic
        // ===============================
        float zoneT = 1.0 - clamp(distAbsPx / max(zoneLimit, EPS), 0.0, 1.0);

        // ===============================
        // Refracted position
        // ===============================

        vec2 refrPx = magPx;

        refrPx = computeRefractedPosition(
            magPx, shapeData.normal, refrDistPx,
            u_refractionWidthPx, u_refractionIndex,
            REFRACTION_DEPTH_LOGICAL_PX * max(u_shapeAaPx, 1.0), zoneT
        );
        samplePx = refrPx;
        // Confine dispersion to the distortion band and ramp it with
        // zoneT so the colour fringing is strongest at the shape edge.
        dispersionShift = u_dispersion * zoneT;
    }

    // ===============================
    // Final sample & border
    // ===============================
    vec3 preTintCol = vec3(0.0);
    vec4 base = vec4(0.0);
    if (drawBase) {
        base = finalSample(samplePx, shapeMask, dispersionShift, xformed, preTintCol);
    }

    vec4 borderPremul = getBorder(
        shapeData.orthoDist, shapeData.grad,
        rimTint, u_borderAlpha,
        preTintCol,
        u_borderWidth, u_borderSharpness, u_specular, u_specularColor,
        u_glowThickness, u_glow, u_glowColor,
        u_specular2, u_specular2Intensity, u_specular2Color,
        u_lightOpposite.xyz,
        u_shapeAaPx
    );

    // ===============================
    // Output composite
    // ===============================
    return overlayPremul(base, borderPremul);
#else
    if (zoneMask < 0.5) {
        // Outside distortion zone
        vec3 preTintCol = vec3(0.0);
        // No dispersion outside the distortion band.
        vec4 base = finalSample(magPx, shapeMask, 0.0, xformed, preTintCol);

        vec3 backdropCol = preTintCol;
        vec4 borderPremul = getBorder(
            shapeData.orthoDist, shapeData.grad,
            rimTint, u_borderAlpha,
            backdropCol,
            u_borderWidth, u_borderSharpness, u_specular, u_specularColor,
            u_glowThickness, u_glow, u_glowColor,
            u_specular2, u_specular2Intensity, u_specular2Color,
            u_lightOpposite.xyz,
            u_shapeAaPx
        );

        return overlayPremul(base, borderPremul);
    }

    // ===============================
    // Distortion zone logic
    // ===============================
    float zoneT = 1.0 - clamp(distAbsPx / max(zoneLimit, EPS), 0.0, 1.0);

    // ===============================
    // Refracted position
    // ===============================

    vec2 refrPx;

    refrPx = computeRefractedPosition(
        magPx, shapeData.normal, refrDistPx,
        u_refractionWidthPx, u_refractionIndex,
            REFRACTION_DEPTH_LOGICAL_PX * max(u_shapeAaPx, 1.0), zoneT
    );
    // ===============================
    // Final sample & border
    // ===============================
    vec3 preTintCol2 = vec3(0.0);
    // Confine dispersion to the distortion band and ramp it with
    // zoneT so the colour fringing is strongest at the shape edge (zoneT→1)
    // and fades to none at the band's inner boundary (zoneT→0).
    float dispersionShift = u_dispersion * zoneT;
    vec4 base = finalSample(refrPx, shapeMask, dispersionShift, xformed, preTintCol2);

    vec3 backdropCol2 = preTintCol2;
    vec4 borderPremul = getBorder(
        shapeData.orthoDist, shapeData.grad,
        rimTint, u_borderAlpha,
        backdropCol2,
        u_borderWidth, u_borderSharpness, u_specular, u_specularColor,
        u_glowThickness, u_glow, u_glowColor,
        u_specular2, u_specular2Intensity, u_specular2Color,
        u_lightOpposite.xyz,
        u_shapeAaPx
    );

    // ===============================
    // Output composite
    // ===============================
    return overlayPremul(base, borderPremul);
#endif
    return vec4(0.0);
}

void main() {
    frag_color = renderLiquidGlass();
}
