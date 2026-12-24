// -----------------------------------------------------------------------------
// Metaball Liquid Glass — merged multi-lens glass surface.
//
// This is a SEPARATE shader from the production liquid_glass.frag (which it
// never modifies). It reuses the SAME glass math by #including the shared
// helper libraries, so the merged blob refracts, rims and tints exactly like
// a real liquid-glass lens — the only difference is the silhouette:
//
//   * liquid_glass.frag  → one rounded-rect ShapeData.
//   * metaball_glass.frag → the smooth-union (polynomial smin) of up to six
//     rounded-rect ShapeData, so neighbouring lenses fuse with a liquid
//     bridge and the glass flows across the merged outline.
//
// Everything downstream of the silhouette — coverage AA, the distortion band,
// magnification, the refraction modes (shape / radial / optical) and the
// sweep border — is the production code, called through the same helpers.
//
// Copyright © 2025 Ahmed Gamil. Free to use in any project.
// -----------------------------------------------------------------------------

#include <flutter/runtime_effect.glsl>
// The merged metaball field's gradient comes from hardware derivatives (1 SDF
// tap) on Impeller, or an analytic propagation (the h-weighted blend of the
// per-lens gradients — no dFdx, no extra taps) on Skia. The backend is chosen
// OUTSIDE the shader (in Dart) by loading the matching entry, because dFdx
// cannot even COMPILE in SkSL — a runtime uniform can't help, the whole
// program must be free of it on Skia:
//
//   * metaball_glass.frag      (this file) → Impeller. dFdx is valid, so opt
//     into the derivative shapeFrom1Tap (1-tap) BEFORE the shared header.
//   * metaball_glass_skia.frag → Skia/web. It #includes THIS file with
//     METABALL_SKIA pre-defined, which leaves GLASS_USE_DERIVATIVE_GRAD undefined
//     (dFdx never compiled → loads on Skia) and selects the ANALYTIC gradient:
//     the smooth-union's gradient is the h-weighted blend of the per-lens
//     rounded-rect gradients (exact, single pass, no dFdx and no 5-tap).
// SKIA_GRAPHICS_BACKEND (impellerc's SkSL-target define): take the analytic
// branch so this entry compiles as valid SkSL on `flutter build web` (3.44+).
// Desktop (Impeller on GLES) takes the analytic branch too: derivatives read
// back as zero there, which drops refraction.
#if !defined(METABALL_SKIA) && !defined(SKIA_GRAPHICS_BACKEND) && !defined(LIQUID_GLASS_DESKTOP)
#define GLASS_USE_DERIVATIVE_GRAD
#define SHAPE_GRAD_1TAP 1
#else
#define SHAPE_GRAD_1TAP 0
#define METABALL_GRAD_ANALYTIC 1
#endif
// Default off (Impeller path uses the derivative 1-tap); the Skia entry above
// turns it on. When 1, the merged field carries its own analytic gradient.
#ifndef METABALL_GRAD_ANALYTIC
#define METABALL_GRAD_ANALYTIC 0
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

// Opt the shared border into the half-Lambert rim wrap for the MERGED shape.
// Single-lens shaders don't define this, so their border compiles unchanged.
#define LIQUID_GLASS_RIM_WRAP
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
//
// IMPORTANT: the float-uniform DECLARATION ORDER below is the exact order
// `packMetaballGlassUniforms` writes them with `setFloat(i++, …)`. Keep the
// two in lockstep. The sampler does not consume a float index (it is bound
// via `setImageSampler(0, …)`), so it can sit anywhere.
// =====================================================
uniform vec2 u_resolution;
uniform sampler2D u_texture_input;

// --- Packed uniforms (Metal [[buffer(N)]] limit fix) -----------------------
// iOS 26 Impeller binds each runtime-effect uniform to its own Metal buffer
// and caps at ~30, so what is scarce here is DECLARATIONS, not floats.
//
// The per-lens data therefore rides in mat4s: one holds TWO members, as four
// vec4 columns — (lens, meta, lens, meta). Eight members cost four
// declarations where twelve vec4s used to carry six.
//
// mat4 and nothing else. Every matrix column aligns to 16 bytes, so a mat3
// occupies twelve floats to hold nine and a mat2 eight to hold four — and the
// backends need not agree about it. A mat4 is sixteen floats packed or
// padded, which is the only layout `setFloat` can address the same way
// everywhere. Same reason there is not a single vec3 in this file.
//
// Arrays (vec4[6]) were tried and reverted: Impeller's setFloat index mapping
// for uniform ARRAYS is what desynced the Dart packer (read as a too-large
// u_smoothness -> phantom centre blob + screen frost). A matrix is a
// different construct, addressed column-major as sixteen consecutive floats.
//
// Column layout of each u_lensPairN:
//   [0] lens A = (centerX, centerY, halfWidth, halfHeight) px
//   [1] meta A = (cornerRadius px, packedScale, cornerStyle, spare)
//   [2] lens B, [3] meta B — the same, for the odd member of the pair.
//
//   packedScale is that lens's flex (deformed/rest) as two 11-bit values
//   — see unpackScale; 0 means undeformed. It took over the old `enabled`
//   slot: an absent lens is packed all-zero, so the lens column's .z
//   (half-width) already IS the enabled bit and every guard reads that.
//   The meta's fourth slot is unused. It carried per-side blend activations
//   back when a continuous corner had to be flattened to blend cleanly.
uniform mat4 u_lensPair0;
uniform mat4 u_lensPair1;
uniform mat4 u_lensPair2;
uniform mat4 u_lensPair3;

// The original per-lens names, restored so the body below reads unchanged.
#define u_lens0     u_lensPair0[0]
#define u_lensMeta0 u_lensPair0[1]
#define u_lens1     u_lensPair0[2]
#define u_lensMeta1 u_lensPair0[3]
#define u_lens2     u_lensPair1[0]
#define u_lensMeta2 u_lensPair1[1]
#define u_lens3     u_lensPair1[2]
#define u_lensMeta3 u_lensPair1[3]
#define u_lens4     u_lensPair2[0]
#define u_lensMeta4 u_lensPair2[1]
#define u_lens5     u_lensPair2[2]
#define u_lensMeta5 u_lensPair2[3]
#define u_lens6     u_lensPair3[0]
#define u_lensMeta6 u_lensPair3[1]
#define u_lens7     u_lensPair3[2]
#define u_lensMeta7 u_lensPair3[3]

// Per-member TINT — one straight-alpha RGBA column each, four members per
// mat4. Two declarations for all eight, which is why this could be added
// without going back over the Metal binding cap.
//
// Every member always carries a colour: its own when it has an adaptive
// verdict, the group's otherwise. So the shader has one rule instead of two,
// and a group where nobody adapts blends eight identical colours back into
// exactly the group colour.
uniform mat4 u_lensTintA;
uniform mat4 u_lensTintB;

#define u_lensTint0 u_lensTintA[0]
#define u_lensTint1 u_lensTintA[1]
#define u_lensTint2 u_lensTintA[2]
#define u_lensTint3 u_lensTintA[3]
#define u_lensTint4 u_lensTintB[0]
#define u_lensTint5 u_lensTintB[1]
#define u_lensTint6 u_lensTintB[2]
#define u_lensTint7 u_lensTintB[3]

// Desktop walks the members in a loop: ANGLE's D3D compiler takes minutes on
// eight inlined copies. Mobile GL drivers run the loop ~10x slower.
#ifdef LIQUID_GLASS_DESKTOP
mat4 memberPair(int k) {
    if (k < 2) return u_lensPair0;
    if (k < 4) return u_lensPair1;
    if (k < 6) return u_lensPair2;
    return u_lensPair3;
}

vec4 memberLens(int k) { return memberPair(k)[2 * (k - 2 * (k / 2))]; }
vec4 memberMeta(int k) { return memberPair(k)[2 * (k - 2 * (k / 2)) + 1]; }
vec4 memberTint(int k) {
    return (k < 4) ? u_lensTintA[k] : u_lensTintB[k - 4];
}
#endif

// ── Shared glass block (same semantics as liquid_glass.frag) ──────────────
// All loose scalars are merged into vec4s to cut bindings; the #define block
// below restores their original names. The float-offset ORDER here is the exact
// order packMetaballGlassUniforms writes with setFloat(i++,…) — keep in lockstep.
// x=magnification  y=refractionIndex  z=refractionWidthPx  w=dispersion
uniform vec4 u_warp;
// x=smoothness (the metaball "gooeyness", px)  y=saturation  z=specularThickness  w=glowThickness
uniform vec4 u_warpB;
// x=borderAlpha  y=specularIntensity  z=specularAngle  w=honorBackdropAlpha
uniform vec4 u_warpC;
// x=blur (in-shader blur radius, fragment px)  y=shapeAaPx (edge-AA band)
// z=specularSpread  w=mergeEnabled (0 = hard union)
uniform vec4 u_warpD;

// Each light's own colour, straight alpha: alpha 0 keeps the picked-up
// colour, 1 draws the light in this colour as given.
uniform vec4  u_specularColor;
uniform vec4  u_glowColor;
uniform vec4  u_lensColor;
// The rim's tint: the blended member colour (lensTint).
#define rimTint lensTint
// x=glowAngle  y=glowSpread  z=borderSharpness  w=glowIntensity
uniform vec4 u_packA;
// The second specular: x=thicknessPx  y=sharpness  z=angle  w=spread.
// A zero thickness turns it off.
uniform vec4 u_specular2;
// The second specular's own colour, as u_specularColor.
uniform vec4 u_specular2Color;
// Far-arc strength per light: x=specular  y=glow  z=second specular;
// w=the second specular's intensity (folded in, one declaration fewer).
uniform vec4 u_lightOpposite;

// Capture-region mapping (see liquid_glass.frag): xy=offset, zw=size. Full-frame
// capture = offset (0,0), size u_resolution. MUST be the last uniform — see
// packMetaballGlassUniforms.
uniform vec4 u_imageRegion;

// --- Restore original names ------------------------------------------------
// u_lensN / u_lensMetaN are real individual uniforms, so they need no aliases;
// only the scalar vec4 packs are aliased back to their original names below.
#define u_magnification                u_warp.x
#define u_refractionIndex              u_warp.y
#define u_refractionWidthPx            u_warp.z
#define u_dispersion                   u_warp.w
#define u_saturation                   u_warpB.y
#define u_glowThickness                u_warpB.w
#define u_smoothness                   u_warpB.x
#define u_borderWidth                  u_warpB.z
#define u_borderAlpha                  u_warpC.x
#define u_specularIntensity            u_warpC.y
#define u_specularAngle                u_warpC.z
#define u_honorBackdropAlpha           u_warpC.w
#define u_blur                         u_warpD.x
#define u_shapeAaPx                    u_warpD.y
#define u_specularSpread               u_warpD.z
// 0 = the metaball is OFF: members are unioned hard, nearest wins outright,
// and none of the smin / influence-weight machinery runs. See nearestMember.
#define u_mergeEnabled                 u_warpD.w
#define u_imageOffset                  u_imageRegion.xy
#define u_imageSize                    u_imageRegion.zw
#define u_glowAngle                    u_packA.x
#define u_glowSpread                   u_packA.y
#define u_borderSharpness              u_packA.z
#define u_glowIntensity                u_packA.w
#define u_specular2Intensity           u_lightOpposite.w
// Each light as the border reads it: (angle in degrees, spread, intensity).
#define u_specular vec3(u_specularAngle, u_specularSpread, u_specularIntensity)
#define u_glow     vec3(u_glowAngle, u_glowSpread, u_glowIntensity)

out vec4 frag_color;


// Rim angular response for the MERGED shape. 0 = the production hard rim
// (front/back of the light axis, zero at 90°); 1 = half-Lambert wrap (0.5
// at 90°) so the concave neck — whose normals are perpendicular to the
// light — keeps a rim and the merged border stays connected. Tune 0..1.
#define METABALL_RIM_WRAP 0.0

// EXPERIMENT (lens-anywhere-v4): two approaches to the bad CONTINUOUS blend.
//
// METABALL_EIKONAL_CONTINUOUS: the continuous (capsule) shoulder is NOT a
// true distance field, so the smin — which places the bridge from the SDF
// VALUE, assuming it equals true distance — lands the bridge off the
// outline. Eikonal-renormalize the continuous value (f / |grad f|) before it
// enters the smin so the bridge tracks the real continuous corner. Squircle
// and circular lenses stay raw (already ~unit-gradient; squircle blends fine).
// Older approach (kept for comparison): eikonal-renormalize the continuous
// value before the smin. Fixes the bridge but the shoulder gradient spike
// paints a stray rim whisker, and gating it back to raw reintroduces the
// bridge warp at the transition — the two fight. Disabled.
#define METABALL_EIKONAL_CONTINUOUS 0

// Convert continuous → circular rounded rectangle at the blending corner.
// Disabled: keep the raw continuous corner through the blend.
#define METABALL_FLATTEN_CONTINUOUS_BLEND 0

// =====================================================
// Metaball field: smooth-union of the enabled lens SDFs
// =====================================================

// Polynomial smooth minimum — the metaball blend. As two SDFs come within ~k
// of each other their union grows a smooth bridge instead of a hard crease.
float smoothUnion(float a, float b, float k) {
    float kk = max(k, EPS);
    float h = clamp(0.5 + 0.5 * (b - a) / kk, 0.0, 1.0);
    return mix(b, a, h) - kk * h * (1.0 - h);
}

// One lens's signed distance.
//
// meta.z selects the corner SDF (0 = circular rounded rect, 1 = squircle,
// 2 = continuous), mirroring the single-lens shader's u_cornerStyle.
//
// CAVEAT: the SQUIRCLE SDF is not a true distance field (|grad| ~ 1), which
// the smooth-union assumes when it places a bridge — expect distortion when
// two squircle lenses fuse near their corners. Circular and continuous are
// both distances (the continuous corner divides by its own gradient), so
// they bridge correctly.
// Per-lens flex scale (deformed / rest), unpacked from meta.y.
// Two 11-bit values, radix 2048, over 0.5..2.0.
// 0 is the UNDEFORMED sentinel so a lens without flex is bit-identical
// to the pre-flex output rather than landing on 0.99988.
vec2 unpackScale(float p) {
    if (p <= 0.0) return vec2(1.0);
    float y = floor(p / 2048.0);
    float x = p - y * 2048.0;
    return (vec2(x, y) - 1.0) / 2046.0 * 1.5 + 0.5;
}

// The lens's REST half-size and this fragment in the lens's REST space.
// Evaluating there and letting the scale map the result back stretches the
// whole outline, so a squeezed circle is an ellipse and not a stadium —
// exactly what liquid_glass.frag does with u_shapeScale.
void lensRestSpace(vec2 p, vec4 lens, vec2 s, out vec2 halfSize, out vec2 pRest) {
    halfSize = max(lens.zw / s, vec2(EPS));
    pRest    = lens.xy + (p - lens.xy) / s;
}

// Rest-space distance back to screen px, so every member reaches smoothUnion
// in the SAME metric. Without this, u_smoothness means a different bridge
// width per member and the merged value stops being a distance.
// Direction from the centre stands in for the surface normal: exact when the
// scale is isotropic, and sub-pixel off near a corner diagonal.
float lensToScreen(float dRest, vec2 p, vec4 lens, vec2 s) {
    // Undeformed: return the distance untouched. Falling through would
    // multiply by length(normalize(rel)) — 1.0 only to within a rounding
    // error, so a lens with no flex would stop being bit-identical to
    // the pre-flex output for the sake of no effect at all.
    if (s.x == 1.0 && s.y == 1.0) return dRest;
    vec2 rel = p - lens.xy;
    float L = length(rel);
    if (L < EPS) return dRest * min(s.x, s.y);
    return dRest * length((rel / L) * s);
}

float lensDistance(vec2 p, vec4 lens, vec4 meta) {
    vec2 s = unpackScale(meta.y);
    vec2 halfSize, pRest;
    lensRestSpace(p, lens, s, halfSize, pRest);
    float maxCorner = min(halfSize.x, halfSize.y);
    float r = min(meta.x, maxCorner);

    float d;
    // Continuous (capsule-style) corners.
    if (meta.z > 1.5 && r > 0.5) {
        vec2 reach = continuousRoundedRectReach(r, halfSize);
        d = continuousRoundedRectShape(pRest, lens.xy, halfSize, r, reach);
    }
    // Squircle (Ln-norm) corners — full, fixed smoothing (1.0), matching the
    // single-lens squircle branch in liquid_glass.frag.
    else if (meta.z > 0.5 && meta.z < 1.5 && r > 0.5) {
        vec2 zn = squircleCornerParams(r, 1.0, maxCorner);
        d = squircleShape(pRest, lens.xy, halfSize, zn.x, zn.y);
    }
    else {
        d = roundedRectangleShape(pRest, lens.xy, halfSize, r);
    }
    return lensToScreen(d, p, lens, s);
}

// Analytic gradient DIRECTION (unit) of one lens, from rounded-rect geometry —
// the same construction as shapeFrom1TapAnalytic. Squircle/continuous reuse this
// rounded-rect direction (their SDF VALUE stays exact), matching the single-lens
// analytic path. Feeds the merged-field analytic gradient (no dFdx, Skia-safe).
vec2 lensGradDir(vec2 p, vec4 lens, vec4 meta) {
    vec2 halfSize = max(lens.zw, vec2(EPS));
    float r = min(meta.x, min(halfSize.x, halfSize.y));
    vec2 rel = p - lens.xy;
    vec2 sg  = sign(rel);
    vec2 q   = abs(rel) - halfSize + r;
    if (q.x > 0.0 && q.y > 0.0) return sg * normalize(max(q, vec2(EPS)));
    if (q.x > q.y) return vec2(sg.x, 0.0);
    return vec2(0.0, sg.y);
}

// The distance actually fed into the metaball smin. For CONTINUOUS lenses,
// renormalize the raw value to a first-order true distance (f / |grad f|) so
// the smin's bridge, which assumes value == distance, sits on the real
// outline. |grad f| is taken from hardware derivatives (the lens value across
// the 2x2 quad). Circular/squircle pass through unchanged. meta.z is uniform,
// so the dFdx/dFdy sit in uniform control flow.
float lensDistanceBlend(vec2 p, vec4 lens, vec4 meta) {
    float f = lensDistance(p, lens, meta);
#if METABALL_EIKONAL_CONTINUOUS
    if (meta.z > 1.5) {
        vec2 g = vec2(dFdx(f), dFdy(f));
        // Clamp the divisor. The shoulder makes |grad| SPIKE along a fixed
        // band; an unbounded f/|grad| collapses there and paints a stray rim
        // whisker flicking off the convex side (opposite the bridge). The
        // bridge correction only needs |grad| in a moderate range, so bound
        // it — gentle where it should be, no blow-up at the spike.
        f = f / clamp(length(g), 0.7, 1.4);
    }
#endif
    return f;
}

// Like lensDistance, but a CONTINUOUS lens (meta.z > 1.5) is replaced by the
// plain circular rounded-rect SDF — a true distance field that blends cleanly.
// Crossfading field() against this (by the bridge indicator) converts the
// continuous corner smoothly into a rounded rectangle exactly at the blending
// corner, and nowhere else. Squircle/circular lenses are unchanged.
float lensDistanceContFlat(vec2 p, vec4 lens, vec4 meta) {
    if (meta.z > 1.5) {
        vec2 s = unpackScale(meta.y);
        vec2 halfSize, pRest;
        lensRestSpace(p, lens, s, halfSize, pRest);
        float r = min(meta.x, min(halfSize.x, halfSize.y));
        return lensToScreen(
            roundedRectangleShape(pRest, lens.xy, halfSize, r), p, lens, s);
    }
    return lensDistance(p, lens, meta);
}

float field(vec2 p) {
    float d = 1e9;
    if (u_lens0.z > 0.0) d = smoothUnion(d, lensDistance(p, u_lens0, u_lensMeta0), u_smoothness);
    if (u_lens1.z > 0.0) d = smoothUnion(d, lensDistance(p, u_lens1, u_lensMeta1), u_smoothness);
    if (u_lens2.z > 0.0) d = smoothUnion(d, lensDistance(p, u_lens2, u_lensMeta2), u_smoothness);
    if (u_lens3.z > 0.0) d = smoothUnion(d, lensDistance(p, u_lens3, u_lensMeta3), u_smoothness);
    if (u_lens4.z > 0.0) d = smoothUnion(d, lensDistance(p, u_lens4, u_lensMeta4), u_smoothness);
    if (u_lens5.z > 0.0) d = smoothUnion(d, lensDistance(p, u_lens5, u_lensMeta5), u_smoothness);
    if (u_lens6.z > 0.0) d = smoothUnion(d, lensDistance(p, u_lens6, u_lensMeta6), u_smoothness);
    if (u_lens7.z > 0.0) d = smoothUnion(d, lensDistance(p, u_lens7, u_lensMeta7), u_smoothness);
    return d;
}

// EIKONAL smooth union — continuous lenses renormalized (lensDistanceBlend).
// Used ONLY inside the neck via fieldShape, so its shoulder artifacts never
// reach the exposed convex corners. Identical to field() for squircle/circular.
float fieldEik(vec2 p) {
    float d = 1e9;
    if (u_lens0.z > 0.0) d = smoothUnion(d, lensDistanceBlend(p, u_lens0, u_lensMeta0), u_smoothness);
    if (u_lens1.z > 0.0) d = smoothUnion(d, lensDistanceBlend(p, u_lens1, u_lensMeta1), u_smoothness);
    if (u_lens2.z > 0.0) d = smoothUnion(d, lensDistanceBlend(p, u_lens2, u_lensMeta2), u_smoothness);
    if (u_lens3.z > 0.0) d = smoothUnion(d, lensDistanceBlend(p, u_lens3, u_lensMeta3), u_smoothness);
    if (u_lens4.z > 0.0) d = smoothUnion(d, lensDistanceBlend(p, u_lens4, u_lensMeta4), u_smoothness);
    if (u_lens5.z > 0.0) d = smoothUnion(d, lensDistanceBlend(p, u_lens5, u_lensMeta5), u_smoothness);
    if (u_lens6.z > 0.0) d = smoothUnion(d, lensDistanceBlend(p, u_lens6, u_lensMeta6), u_smoothness);
    if (u_lens7.z > 0.0) d = smoothUnion(d, lensDistanceBlend(p, u_lens7, u_lensMeta7), u_smoothness);
    return d;
}

// Same smooth union as field(), but continuous corners flattened to circular
// (see lensDistanceContFlat). Identical to field() for squircle/circular
// lenses — only the continuous ones differ.
float fieldContFlat(vec2 p) {
    float d = 1e9;
    if (u_lens0.z > 0.0) d = smoothUnion(d, lensDistanceContFlat(p, u_lens0, u_lensMeta0), u_smoothness);
    if (u_lens1.z > 0.0) d = smoothUnion(d, lensDistanceContFlat(p, u_lens1, u_lensMeta1), u_smoothness);
    if (u_lens2.z > 0.0) d = smoothUnion(d, lensDistanceContFlat(p, u_lens2, u_lensMeta2), u_smoothness);
    if (u_lens3.z > 0.0) d = smoothUnion(d, lensDistanceContFlat(p, u_lens3, u_lensMeta3), u_smoothness);
    if (u_lens4.z > 0.0) d = smoothUnion(d, lensDistanceContFlat(p, u_lens4, u_lensMeta4), u_smoothness);
    if (u_lens5.z > 0.0) d = smoothUnion(d, lensDistanceContFlat(p, u_lens5, u_lensMeta5), u_smoothness);
    if (u_lens6.z > 0.0) d = smoothUnion(d, lensDistanceContFlat(p, u_lens6, u_lensMeta6), u_smoothness);
    if (u_lens7.z > 0.0) d = smoothUnion(d, lensDistanceContFlat(p, u_lens7, u_lensMeta7), u_smoothness);
    return d;
}

// HARD union (plain min) of the enabled lenses — the silhouette WITHOUT the
// smooth bridge. The smooth union is always <= this, and the gap between them
// (`hard - smooth`) is exactly the bridge the smin grew: ~0 on an isolated
// lens, peaking at the neck. We use it to localize the rim `wrap` to the
// blend only, so separated lenses keep the original two-sided hard rim.
float fieldHard(vec2 p) {
    float d = 1e9;
    if (u_lens0.z > 0.0) d = min(d, lensDistance(p, u_lens0, u_lensMeta0));
    if (u_lens1.z > 0.0) d = min(d, lensDistance(p, u_lens1, u_lensMeta1));
    if (u_lens2.z > 0.0) d = min(d, lensDistance(p, u_lens2, u_lensMeta2));
    if (u_lens3.z > 0.0) d = min(d, lensDistance(p, u_lens3, u_lensMeta3));
    if (u_lens4.z > 0.0) d = min(d, lensDistance(p, u_lens4, u_lensMeta4));
    if (u_lens5.z > 0.0) d = min(d, lensDistance(p, u_lens5, u_lensMeta5));
    if (u_lens6.z > 0.0) d = min(d, lensDistance(p, u_lens6, u_lensMeta6));
    if (u_lens7.z > 0.0) d = min(d, lensDistance(p, u_lens7, u_lensMeta7));
    return d;
}

// Rim wrap localized to the blend: 0 where lenses are isolated (keep the
// production two-sided hard rim), ramping to METABALL_RIM_WRAP at the neck
// (half-Lambert so the concave bridge stays lit/connected). The bridge
// amount is `hard - smooth`, normalized by the smin's peak subtraction
// (~smoothness * 0.25).
float bridgeWrap(vec2 fragPx, float smoothSdf) {
    float bridge = fieldHard(fragPx) - smoothSdf;            // >= 0
    float t = clamp(bridge / max(u_smoothness * 0.25, EPS), 0.0, 1.0);
    return t * METABALL_RIM_WRAP;
}

// Shape SDF used for the silhouette/refraction. Continuous corners survive
// where the lens is isolated, and crossfade to the flattened (circular) blend
// inside the neck so the capsule shoulder can't warp the bridge. Squircle and
// circular lenses are unaffected (field == fieldContFlat for them). The blend
// amount reuses the bridge indicator (`fieldHard - field`, ~0 isolated, ~1 at
// the neck).
float fieldShape(vec2 p) {
    // Metaball off: the silhouette IS the hard union, so none of the bridge
    // machinery below runs. bridgeWrap follows for free — with smooth == hard
    // its indicator is 0, which is exactly "no neck".
    if (u_mergeEnabled < 0.5) return fieldHard(p);
#if METABALL_FLATTEN_CONTINUOUS_BLEND
    float styled = field(p);
    float bridge = fieldHard(p) - styled;                       // >= 0, peaks at neck
    // Smooth S-curve ramp (not a linear clamp) so the continuous corner
    // converts into the rounded rectangle GRADUALLY across the blending
    // corner — C1 at both ends, no visible kink where the morph starts/ends.
    // Saturates a touch before the deepest neck so the bridge itself is fully
    // rounded-rect.
    float t = smoothstep(0.0, u_smoothness * 0.05, bridge);
    return mix(styled, fieldContFlat(p), t);                    // blend corner -> rounded rect
#elif METABALL_EIKONAL_CONTINUOUS
    // Gate the eikonal to the concave NECK. Raw continuous everywhere (correct
    // capsule corner, no whisker), crossfading to the eikonal-corrected field
    // only where the smin actually bridges — so the shoulder artifact can't
    // reach the exposed convex corners. Bridge indicator = fieldHard - field.
    float raw    = field(p);
    float bridge = fieldHard(p) - raw;                          // >= 0
    float t = clamp(bridge / max(u_smoothness * 0.25, EPS), 0.0, 1.0);
    return mix(raw, fieldEik(p), t);                            // neck -> eikonal
#else
    return field(p);
#endif
}

// Merged ShapeData for the NON-fused path only (an experiment macro on): a
// 1-tap derivative if SHAPE_GRAD_1TAP, else a 5-tap central difference.
ShapeData evaluateField(vec2 fragPx) {
#if SHAPE_GRAD_1TAP
    return shapeFrom1Tap(fieldShape(fragPx));
#else
    float h = 1.0;
    float fC  = fieldShape(fragPx);
    float fXp = fieldShape(fragPx + vec2(h, 0.0));
    float fXm = fieldShape(fragPx - vec2(h, 0.0));
    float fYp = fieldShape(fragPx + vec2(0.0, h));
    float fYm = fieldShape(fragPx - vec2(0.0, h));

    vec2 grad = 0.5 * vec2(fXp - fXm, fYp - fYm);
    float gL = max(length(grad), EPS);

    ShapeData d;
    d.sdf       = fC;
    d.grad      = grad;
    d.normal    = grad / gL;
    d.orthoDist = fC / gL;
    return d;
#endif
}

// Influence-weighted centroid: the magnification / radial-light anchor that
// flows with the merged shape instead of snapping between fixed centers.
// The influence weight `w` is the same quantity the anchor is built from, so
// the tint rides along on it for free: no second SDF, no second falloff to
// tune. A member owns its own interior (its w is 1 where its SDF is <= 0) and
// hands over across the bridge at exactly the rate u_smoothness set for the
// geometry — so the colour seam sits where the shape seam already is.
void accumulateAnchor(vec4 lens, vec4 meta, vec4 tint, vec2 p,
                      inout vec3 acc, inout float wsum, inout vec4 tintAcc) {
    if (lens.z <= 0.0) return;
    float w = exp(-max(lensDistance(p, lens, meta), 0.0) / max(u_smoothness, EPS));
    // z carries the member's refraction depth: half its largest side.
    acc  += vec3(lens.xy, min(lens.z, lens.w)) * w;
    wsum += w;
    // PREMULTIPLIED, because two members can differ in alpha as well as hue —
    // averaging straight alpha would drag the more transparent one's colour in
    // at full strength.
    tintAcc += vec4(tint.rgb * tint.a, tint.a) * w;
}

// Weighted premultiplied accumulation back to the straight-alpha colour
// applyLensTint expects. No members in reach (a fragment out past every
// blob's falloff) falls back to the group tint; it is masked out there anyway.
vec4 resolveTint(vec4 tintAcc, float wsum) {
    if (wsum <= EPS) return u_lensColor;
    vec4 pm = tintAcc / wsum;
    return (pm.a > EPS) ? vec4(pm.rgb / pm.a, pm.a) : vec4(0.0);
}

// ── Hard union (u_mergeEnabled == 0) ─────────────────────────────────────
//
// With the metaball off there is nothing to blend, so nothing needs blending
// maths: whichever member is nearest owns the fragment outright and hands over
// its distance, its centre and its colour. No smin, no per-member exp(), no
// accumulators — one compare per member instead.
//
// This is NOT the same as running the smooth path with smoothness 0. That
// degenerates correctly for the DISTANCE, but its weights collapse to a 0/1
// indicator, so two OVERLAPPING members both weigh 1 and their colours average
// 50/50 with a hard step at each outline. Nearest-wins has no such tie.
struct NearestMember {
    float dist;
    vec4  lens;
    vec4  meta;
    vec4  tint;
};

void keepNearest(vec2 p, vec4 lens, vec4 meta, vec4 tint, inout NearestMember n) {
    if (lens.z <= 0.0) return;
    float d = lensDistance(p, lens, meta);
    if (d >= n.dist) return;
    n.dist = d;
    n.lens = lens;
    n.meta = meta;
    n.tint = tint;
}

NearestMember nearestMember(vec2 p) {
    NearestMember n;
    n.dist = 1e9;
    n.lens = vec4(0.0);
    n.meta = vec4(0.0);
    n.tint = u_lensColor;
#ifdef LIQUID_GLASS_DESKTOP
    for (int k = 0; k < 8; k++) {
        keepNearest(p, memberLens(k), memberMeta(k), memberTint(k), n);
    }
    return n;
#endif
    keepNearest(p, u_lens0, u_lensMeta0, u_lensTint0, n);
    keepNearest(p, u_lens1, u_lensMeta1, u_lensTint1, n);
    keepNearest(p, u_lens2, u_lensMeta2, u_lensTint2, n);
    keepNearest(p, u_lens3, u_lensMeta3, u_lensTint3, n);
    keepNearest(p, u_lens4, u_lensMeta4, u_lensTint4, n);
    keepNearest(p, u_lens5, u_lensMeta5, u_lensTint5, n);
    keepNearest(p, u_lens6, u_lensMeta6, u_lensTint6, n);
    keepNearest(p, u_lens7, u_lensMeta7, u_lensTint7, n);
    return n;
}

vec2 anchorFor(vec2 p, out vec4 tint, out float depth) {
    // The branch is on a UNIFORM, so it costs nothing: every fragment in the
    // draw takes the same side of it.
    if (u_mergeEnabled < 0.5) {
        NearestMember n = nearestMember(p);
        tint = n.tint;
        depth = min(n.lens.z, n.lens.w);
        return (n.dist < 1e8) ? n.lens.xy : p;
    }
    vec3 acc = vec3(0.0);
    float wsum = 0.0;
    vec4 tintAcc = vec4(0.0);
    accumulateAnchor(u_lens0, u_lensMeta0, u_lensTint0, p, acc, wsum, tintAcc);
    accumulateAnchor(u_lens1, u_lensMeta1, u_lensTint1, p, acc, wsum, tintAcc);
    accumulateAnchor(u_lens2, u_lensMeta2, u_lensTint2, p, acc, wsum, tintAcc);
    accumulateAnchor(u_lens3, u_lensMeta3, u_lensTint3, p, acc, wsum, tintAcc);
    accumulateAnchor(u_lens4, u_lensMeta4, u_lensTint4, p, acc, wsum, tintAcc);
    accumulateAnchor(u_lens5, u_lensMeta5, u_lensTint5, p, acc, wsum, tintAcc);
    accumulateAnchor(u_lens6, u_lensMeta6, u_lensTint6, p, acc, wsum, tintAcc);
    accumulateAnchor(u_lens7, u_lensMeta7, u_lensTint7, p, acc, wsum, tintAcc);
    tint = resolveTint(tintAcc, wsum);
    depth = (wsum > EPS) ? acc.z / wsum : 0.0;
    return (wsum > EPS) ? acc.xy / wsum : p;
}

// =====================================================
// FUSED single-pass evaluation (perf): compute the smooth union (field),
// the hard min (fieldHard) and the influence-weighted anchor (anchorFor) in
// ONE loop over the lenses, from a SINGLE raw lensDistance() per lens.
//
// The original main() evaluated each lens's SDF up to three times at the
// same fragment — once for field(), once for fieldHard() and once for
// anchorFor(). lensDistance() is pure, so reusing
// its result here is bit-identical: smoothSdf == field(p), hardSdf ==
// fieldHard(p), anchor == anchorFor(p). No visual change; ~3x fewer SDFs.
//
// Used only on the DEFAULT path (1-tap gradient, no experiment macro). The
// 5-tap and EIKONAL/FLATTEN paths still go through the separate field*()
// functions above, which they need.
// =====================================================
struct MergedField {
    float smoothSdf;   // == field(p)
    float hardSdf;     // == fieldHard(p)
    vec2  anchor;      // == anchorFor(p)
    float depth;       // == anchorFor's depth out — the blended refraction depth
    vec4  tint;        // == anchorFor's tint out — the blended member colour
    vec2  grad;        // analytic merged gradient (METABALL_GRAD_ANALYTIC only)
};

void accumulateMerged(vec2 p, vec4 lens, vec4 meta, vec4 tint,
                      inout float smoothSdf, inout float hardSdf,
                      inout vec3 anchorAcc, inout float anchorW,
                      inout vec4 tintAcc, inout vec2 gradAcc) {
    if (lens.z <= 0.0) return;

    // The one raw SDF for this lens — shared by all three accumulators.
    float base = lensDistance(p, lens, meta);

    // Hard union (== fieldHard's min).
    hardSdf = min(hardSdf, base);

    // Anchor weight (== accumulateAnchor).
    float w = exp(-max(base, 0.0) / max(u_smoothness, EPS));
    anchorAcc += vec3(lens.xy, min(lens.z, lens.w)) * w;
    anchorW   += w;
    // Tint on the same weight — see accumulateAnchor.
    tintAcc   += vec4(tint.rgb * tint.a, tint.a) * w;

    // Smooth union, inlined so the blend weight h is shared with the gradient.
    // h and the value are bit-identical to smoothUnion(smoothSdf, base, k).
    float kk = max(u_smoothness, EPS);
    float h  = clamp(0.5 + 0.5 * (base - smoothSdf) / kk, 0.0, 1.0);
    smoothSdf = mix(base, smoothSdf, h) - kk * h * (1.0 - h);

#if METABALL_GRAD_ANALYTIC
    // Analytic merged gradient: the polynomial smin's gradient is exactly the
    // h-weighted blend of the two input gradients (the -k·h·(1-h) correction
    // term's derivative cancels). gradAcc carries the running accumulator's
    // gradient; lensGradDir is this lens's. The first lens lands h≈0 → gradAcc
    // takes its direction outright.
    gradAcc = mix(lensGradDir(p, lens, meta), gradAcc, h);
#endif
}

MergedField evaluateMerged(vec2 p) {
    MergedField m;
    // Metaball off: one pass of compares, then straight out — see nearestMember.
    if (u_mergeEnabled < 0.5) {
        NearestMember n = nearestMember(p);
        m.smoothSdf = n.dist;
        m.hardSdf   = n.dist;
        m.anchor    = (n.dist < 1e8) ? n.lens.xy : p;
        m.depth     = min(n.lens.z, n.lens.w);
        m.tint      = n.tint;
#if METABALL_GRAD_ANALYTIC
        // One gradient — the winner's own — instead of eight blended together.
        m.grad = (n.dist < 1e8) ? lensGradDir(p, n.lens, n.meta) : vec2(0.0);
#else
        m.grad = vec2(0.0);
#endif
        return m;
    }
    m.smoothSdf = 1e9;
    m.hardSdf   = 1e9;
    m.grad      = vec2(0.0);
    vec3 anchorAcc = vec3(0.0);
    float anchorW = 0.0;
    vec4 tintAcc = vec4(0.0);
#ifdef LIQUID_GLASS_DESKTOP
    for (int k = 0; k < 8; k++) {
        accumulateMerged(p, memberLens(k), memberMeta(k), memberTint(k),
                         m.smoothSdf, m.hardSdf, anchorAcc, anchorW, tintAcc,
                         m.grad);
    }
#else
    accumulateMerged(p, u_lens0, u_lensMeta0, u_lensTint0, m.smoothSdf,
                     m.hardSdf, anchorAcc, anchorW, tintAcc, m.grad);
    accumulateMerged(p, u_lens1, u_lensMeta1, u_lensTint1, m.smoothSdf,
                     m.hardSdf, anchorAcc, anchorW, tintAcc, m.grad);
    accumulateMerged(p, u_lens2, u_lensMeta2, u_lensTint2, m.smoothSdf,
                     m.hardSdf, anchorAcc, anchorW, tintAcc, m.grad);
    accumulateMerged(p, u_lens3, u_lensMeta3, u_lensTint3, m.smoothSdf,
                     m.hardSdf, anchorAcc, anchorW, tintAcc, m.grad);
    accumulateMerged(p, u_lens4, u_lensMeta4, u_lensTint4, m.smoothSdf,
                     m.hardSdf, anchorAcc, anchorW, tintAcc, m.grad);
    accumulateMerged(p, u_lens5, u_lensMeta5, u_lensTint5, m.smoothSdf,
                     m.hardSdf, anchorAcc, anchorW, tintAcc, m.grad);
    accumulateMerged(p, u_lens6, u_lensMeta6, u_lensTint6, m.smoothSdf,
                     m.hardSdf, anchorAcc, anchorW, tintAcc, m.grad);
    accumulateMerged(p, u_lens7, u_lensMeta7, u_lensTint7, m.smoothSdf,
                     m.hardSdf, anchorAcc, anchorW, tintAcc, m.grad);
#endif
    m.anchor = (anchorW > EPS) ? anchorAcc.xy / anchorW : p;
    m.depth  = (anchorW > EPS) ? anchorAcc.z / anchorW : 0.0;
    m.tint   = resolveTint(tintAcc, anchorW);
    return m;
}

// The fused path is exact only when fieldShape == field (no experiment macro)
// AND the gradient comes from a SINGLE per-fragment pass: the 1-tap derivative
// (Impeller) or the analytic merged gradient (Skia). The 5-tap needs field
// sampled at 4 neighbours, which the fused single-point pass doesn't give.
#define METABALL_FUSED_PATH \
    ((SHAPE_GRAD_1TAP || METABALL_GRAD_ANALYTIC) && !METABALL_EIKONAL_CONTINUOUS && !METABALL_FLATTEN_CONTINUOUS_BLEND)

// =====================================================
// Background sampling (dispersion + optional in-shader blur), saturation, tint —
// mirrors liquid_glass.frag's finalSample.
// =====================================================
// Engine-blur pass: u_imageRegion holds the pass clip, size negated. The input
// texture is then u_resolution (the engine writes its size there).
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

vec2 imageSizePx() { return composePass() ? u_resolution : u_imageSize; }

vec2 refractedToUv(vec2 refractedPx) {
    vec2 imageOffset = composePass() ? fragOrigin() : u_imageOffset;
    vec2 uv = clamp((refractedPx - imageOffset) / imageSizePx(),
                    vec2(0.001), vec2(0.999));
    // GLES sampler Y-flip — only on engines BEFORE the OpenGLES coordinate
    // unification (post-3.44.0 sets IMPELLER_OPENGLES_UNFLIPPED_DEPRECATED).
    #ifdef IMPELLER_TARGET_OPENGLES
    #ifndef IMPELLER_OPENGLES_UNFLIPPED_DEPRECATED
    uv.y = 1.0 - uv.y;
    #endif
    #endif
    return uv;
}

vec3 sampleDispersed(vec2 uv, float shift) {
    vec3 color = texture(u_texture_input, uv).rgb;
    if (shift < DISPERSION_MIN_LOGICAL_PX) return color;
    float luma = dot(color, vec3(0.2126, 0.7152, 0.0722));
    vec2 offset = dispersionOffsetUv(shift, luma, imageSizePx(), max(u_shapeAaPx, 1.0));
    float r = texture(u_texture_input, uv + offset).r;
    float g = texture(u_texture_input, uv).g;
    float b = texture(u_texture_input, uv - offset).b;
    return vec3(r, g, b);
}

// Two-ring blur where EACH tap is a dispersed sample, so dispersion happens BEFORE
// the blur — the colour fringe is diffused by the frost, not laid over it.
vec3 blurFieldDispersed(vec2 uv, float shift) {
    vec2 pxToUv = 1.0 / max(imageSizePx(), vec2(EPS));
    vec3 color = sampleDispersed(uv, shift);
    float count = 1.0;
    for (int ring = 1; ring <= 2; ring++) {
        float radius = u_blur * float(ring) * 0.5;
        for (int tap = 0; tap < 6; tap++) {
            float angle = 6.2831853 * float(tap) / 6.0 + float(ring) * 0.5;
            vec2 duv = vec2(cos(angle), sin(angle)) * radius * pxToUv;
            color += sampleDispersed(clamp(uv + duv, vec2(0.001), vec2(0.999)), shift);
            count += 1.0;
        }
    }
    return color / count;
}

vec3 sampleBackground(vec2 refractedPx, float dispersionShift) {
    vec2 uv = refractedToUv(refractedPx);
    // No in-shader blur (e.g. Impeller engine-blur path): dispersion on the sample.
    if (u_blur < 0.5) return sampleDispersed(uv, dispersionShift);
    // Skia in-shader blur: dispersion FIRST (each tap is a dispersed sample), then the
    // kernel averages — so the colour fringe is blurred along with the field.
    return blurFieldDispersed(uv, dispersionShift);
}

vec3 applySaturation(vec3 color, float saturation) {
    float luminance = dot(color, vec3(0.299, 0.587, 0.114));
    return mix(vec3(luminance), color, saturation);
}

vec4 finalSample(vec2 refractedPx, float shapeMask, float dispersionShift,
                 vec4 lensTint, out vec3 preTintColor) {
    vec3 refrColor = sampleBackground(refractedPx, dispersionShift);
    refrColor = applySaturation(refrColor, u_saturation);
    preTintColor = refrColor;

    vec2 uv = refractedToUv(refractedPx);
    float texA = (u_honorBackdropAlpha > 0.5) ? texture(u_texture_input, uv).a : 1.0;
    float coverage = shapeMask * texA;

    vec4 base = vec4(refrColor * shapeMask, coverage);
    base.rgb = applyLensTint(base.rgb, shapeMask, lensTint, u_borderAlpha);
    return base;
}

float computeShapeMask(float shapeDistPx) {
    float aa = max(u_shapeAaPx, 1.0);
    // Two thirds of the band sit inside the outline: the outline itself is
    // 74% faded, so over a dark backdrop the lighter glass shows a thin dark
    // hairline at its very edge. The optical rim measures from that centre.
    return 1.0 - smoothstep(-0.667 * aa, 0.333 * aa, shapeDistPx);
}

// =====================================================
// Main
// =====================================================
vec4 renderMetaballGlass() {
    vec2 fragPx   = FlutterFragCoord().xy + fragOrigin();
    float invResY = 1.0 / u_resolution.y;
    vec2 uvNorm   = fragPx * invResY;

    // Merged silhouette + flowing anchor.
#if METABALL_FUSED_PATH
    // Fast path: one per-lens pass yields the smooth union, the hard min and
    // the anchor together (see evaluateMerged). Bit-identical to the
    // separate-pass branch below for this config.
    MergedField mf      = evaluateMerged(fragPx);
#if METABALL_GRAD_ANALYTIC
    // Skia: build ShapeData from the merged ANALYTIC gradient (no dFdx). The
    // gradient is a blend of unit per-lens gradients, so |grad| <= 1 — dividing
    // by it inflates orthoDist at the neck exactly like a true distance field.
    ShapeData shapeData;
    shapeData.sdf       = mf.smoothSdf;
    shapeData.grad      = mf.grad;
    float gLen          = max(length(mf.grad), EPS);
    shapeData.normal    = mf.grad / gLen;
    shapeData.orthoDist = mf.smoothSdf / gLen;
#else
    ShapeData shapeData = shapeFrom1Tap(mf.smoothSdf);
#endif
    float shapeDistPx   = shapeData.orthoDist;
    float shapeMask     = computeShapeMask(shapeDistPx);

    // Rim wrap only at the blend neck; 0 on isolated lenses (== bridgeWrap,
    // reusing the hard min we already have).
    float bridge  = mf.hardSdf - mf.smoothSdf;                       // >= 0
    float rimWrap = clamp(bridge / max(u_smoothness * 0.25, EPS), 0.0, 1.0)
                    * METABALL_RIM_WRAP;

    vec2 anchorPx   = mf.anchor;
    vec2 anchorNorm = anchorPx * invResY;
    vec4 lensTint   = mf.tint;
    float refrDepth = mf.depth;
#else
    ShapeData shapeData = evaluateField(fragPx);
    float shapeDistPx   = shapeData.orthoDist;
    float shapeMask     = computeShapeMask(shapeDistPx);

    // Rim wrap only at the blend neck; 0 on isolated lenses.
    float rimWrap = bridgeWrap(fragPx, shapeData.sdf);

    vec4 lensTint;
    float refrDepth;
    vec2 anchorPx   = anchorFor(fragPx, lensTint, refrDepth);
    vec2 anchorNorm = anchorPx * invResY;
#endif

    float distAbsPx = abs(shapeDistPx);
    float zoneLimit = u_refractionWidthPx;
    float zoneMask  = step(distAbsPx, zoneLimit);

    vec2 magPx = applyLensMagnification(fragPx, anchorPx, u_magnification);

#ifdef LIQUID_GLASS_DESKTOP
    // Outside the band: the straight magnified sample, no dispersion. One sample and
    // one border call serve both sides, so each is compiled once.
    vec2 samplePx = magPx;
    float dispersionShift = 0.0;
    bool drawBase = true;
    if (zoneMask >= 0.5) {
        float zoneT = 1.0 - clamp(distAbsPx / max(zoneLimit, EPS), 0.0, 1.0);

        vec2 refrPx;
        refrPx = computeRefractedPosition(
            magPx, shapeData.normal, shapeData.sdf,
            u_refractionWidthPx, u_refractionIndex,
            REFRACTION_DEPTH_LOGICAL_PX * max(u_shapeAaPx, 1.0), zoneT
        );
        samplePx = refrPx;
        dispersionShift = u_dispersion * zoneT;
    }

    vec3 preTintCol = vec3(0.0);
    vec4 base = vec4(0.0);
    if (drawBase) {
        base = finalSample(samplePx, shapeMask, dispersionShift, lensTint, preTintCol);
    }

    vec4 borderPremul = getBorder(
        shapeData.orthoDist, shapeData.grad,
        rimTint, u_borderAlpha,
        preTintCol,
        u_borderWidth, u_borderSharpness, u_specular, u_specularColor,
        u_glowThickness, u_glow, u_glowColor,
        u_specular2, u_specular2Intensity, u_specular2Color,
        u_lightOpposite.xyz,
        u_shapeAaPx,
        rimWrap
    );

    return overlayPremul(base, borderPremul);
#else
    if (zoneMask < 0.5) {
        // Outside the distortion band — straight magnified sample + border.
        vec3 preTintCol = vec3(0.0);
        vec4 base = finalSample(magPx, shapeMask, 0.0, lensTint, preTintCol);

        vec4 borderPremul = getBorder(
            shapeData.orthoDist, shapeData.grad,
            rimTint, u_borderAlpha,
            preTintCol,
            u_borderWidth, u_borderSharpness, u_specular, u_specularColor,
            u_glowThickness, u_glow, u_glowColor,
            u_specular2, u_specular2Intensity, u_specular2Color,
            u_lightOpposite.xyz,
            u_shapeAaPx,
            rimWrap
        );

        return overlayPremul(base, borderPremul);
    }

    float zoneT = 1.0 - clamp(distAbsPx / max(zoneLimit, EPS), 0.0, 1.0);

    vec2 refrPx;
    refrPx = computeRefractedPosition(
        magPx, shapeData.normal, shapeData.sdf,
        u_refractionWidthPx, u_refractionIndex,
            REFRACTION_DEPTH_LOGICAL_PX * max(u_shapeAaPx, 1.0), zoneT
    );

    vec3 preTintCol2 = vec3(0.0);
    float dispersionShift = u_dispersion * zoneT;
    vec4 base = finalSample(refrPx, shapeMask, dispersionShift, lensTint, preTintCol2);

    vec4 borderPremul = getBorder(
        shapeData.orthoDist, shapeData.grad,
        rimTint, u_borderAlpha,
        preTintCol2,
        u_borderWidth, u_borderSharpness, u_specular, u_specularColor,
        u_glowThickness, u_glow, u_glowColor,
        u_specular2, u_specular2Intensity, u_specular2Color,
        u_lightOpposite.xyz,
        u_shapeAaPx,
        rimWrap
    );

    return overlayPremul(base, borderPremul);
#endif
    return vec4(0.0);
}

void main() {
    frag_color = renderMetaballGlass();
}
