#!/usr/bin/env node
/*
 * Generates the BYD HUD maneuver icons (assets/byd-hud-icons/0x<gaode code>.png) that both
 * engines send to the BYD SOME/IP HUD as the guidance icon (BydHudBridge.iconFor). This script
 * is the source of those PNGs.
 *
 * They replace the BYDMate set (PolyForm Noncommercial 1.0.0), which could not be shipped in an
 * AGPL APK. Same file names, size (38x41 RGBA), codes and directions; new artwork:
 *  - glyphs taken from Material Symbols (Google, Apache License 2.0; package
 *    @material-symbols/svg-700 0.51.0, "outlined"), thickened with an outline of the same
 *    colour and, where noted, clipped, mirrored or combined;
 *  - the roundabouts, sharp turns and the tunnel drawn here from circles and lines, and the
 *    roundabout exit numbers set in Noto Sans Bold (SIL OFL 1.1).
 *
 * Run (needs Node and @resvg/resvg-js; nothing here is part of the Gradle build):
 *   npm install --prefix /some/dir @resvg/resvg-js
 *   NODE_PATH=/some/dir/node_modules node scripts/generate_byd_hud_icons.js [font.ttf]
 */
'use strict';
const fs = require('fs');
const path = require('path');
const { Resvg } = require('@resvg/resvg-js');

const FONT = process.argv[2] || '/usr/share/fonts/truetype/noto/NotoSans-Bold.ttf';
const ROOT = path.resolve(__dirname, '..');
const OUT_DIRS = [
  'vendor/diauto/app/src/main/assets/byd-hud-icons',
  'vendor/diplay/shared/src/main/assets/byd-hud-icons',
].map((d) => path.join(ROOT, d));
const W = 38, H = 41;
// The 960-unit Material grid (y from -960 to 0), cropped to the glyphs' box at the PNG's aspect.
const VIEW = { x: 50, y: -944, w: 860, h: 860 * H / W };

// ---- Material Symbols path data (Apache License 2.0, Copyright Google LLC) ------------------
const MS = {
  turn_left: 'M603-135v-376H275l90 89-67 67L95-558l203-203 67 66-90 90h328q38.77 0 66.39 27.61Q697-549.77 697-511v376h-94Z',
  turn_right: 'M263-135v-376q0-38.77 27.61-66.39Q318.23-605 357-605h328l-89-90 66-66 204 203-204 203-66-67 89-89H357v376h-94Z',
  turn_slight_left: 'M529-135v-313L312-664v127h-94v-289h288v95H379l216 217q13 13 20.5 30.38T623-448v313h-94Z',
  turn_slight_right: 'M343-135v-313q0-18.24 7.5-35.62T371-514l216-217H460v-95h289v289h-95v-127L437-448v313h-94Z',
  u_turn_left: 'M648-124v-481q0-69-48.5-117.5t-118-48.5q-69.5 0-118 48.5T315-605v172l90-88 66 64-203 203L65-457l66-66 90 90v-172q0-108 76-184.5T481.5-866q108.5 0 185 76.5T743-605v481h-95Z',
  u_turn_right: 'M221-124v-481q0-108 76-184.5T481.5-866q108.5 0 185 76.5T743-605v172l90-90 66 66-204 203-203-203 66-64 90 88v-172q0-69-48.5-117.5t-118-48.5q-69.5 0-118 48.5T315-605v481h-94Z',
  straight: 'M433-95v-591l-90 90-66-66 203-204 203 204-66 66-90-90v591h-94Z',
  merge: 'm241-95-66-66 223-223q21-21 28-38t7-53v-211l-90 90-66-66 203-203 203 203-66 66-90-90v211q0 36 7 53t28 38l223 223-66 66-239-239L241-95Z',
  location_on: 'M535.5-505q22.5-22 22.5-55t-22.5-55.5Q513-638 480-638t-55 22.5Q403-593 403-560t22 55q22 22 55 22t55.5-22ZM480-179q128-115 189.5-204T731-555q0-113-73-184.5T480-811q-105 0-178 71.5T229-555q0 83 63 171.5T480-179Zm0 124Q307-199 221-318.5T135-555q0-160 104.5-255.5T480-906q136 0 241 95.5T826-555q0 117-86.5 236.5T480-55Zm0-505Z',
  local_parking: 'M215-95v-771h304q117 0 192 74t75 181.5q0 107.5-75 181T519-356H380v261H215Zm165-403h123q48 0 80-32.5t32-80.21q0-47.71-32-79.5T503-722H380v224Z',
  local_cafe: 'M135-95v-94h691v94H135Zm171-159q-72.11 0-121.56-49.5Q135-353 135-424v-442h677q38.78 0 66.39 27.89Q906-810.21 906-772v160q0 38.75-27.61 66.37Q850.78-518 812-518h-82v94q0 71-50.17 120.5T558-254H306Zm1-95h249.98q31.07 0 55.05-23.39Q636-395.77 636-425v-346H229v346q0 29.23 23.71 52.61Q276.42-349 307-349Zm423-263h81v-160h-81v160ZM307-349h-78 407-329Z',
  toll: 'M353.25-235.5Q252-336 252-479.75q0-143.76 101.25-245Q454.49-826 598.25-826 742-826 842.5-724.75 943-623.51 943-479.75 943-336 842.5-235.5T598.25-135q-143.76 0-245-100.5ZM266-147Q151-166 84-263T17-480q0-120 67-217t182-117v95q-74 22-114.5 90T111-480q0 80 41 148t114 91v94Zm332-333Zm177 177.18q74-73.83 74-177Q849-583 775.18-657q-73.83-74-177-74Q495-731 421-657.18q-74 73.83-74 177Q347-377 420.82-303q73.83 74 177 74Q701-229 775-302.82Z',
  sports_score: 'M398-747h65v-64h-65v64Zm129 0v-64h65v64h-65ZM398-489v-64h65v64h-65Zm258-129v-64h65v64h-65Zm0 129v-64h65v64h-65Zm-129 0v-64h65v64h-65Zm129-258v-64h65v64h-65Zm-193 65v-65h64v65h-64ZM239-137v-674h95v64h64v64.67h-64v64.66h64V-553h-64v416h-95Zm353-416v-65h64v65h-64Zm-129 0v-65h64v65h-64Zm-65-65v-64h65v64h-65Zm129 0v-64h65v64h-65Zm65-64v-65h64v65h-64Z',
  cycle: 'M333-126q-113-43-182-143.5T82-494q0-25 3.5-49.5T96-591l-53 31-47-81 202-117 117 201-81 48-42-70q-7 21-11 42t-4 43q0 101 57.5 179T382-208l-49 82Zm282-480v-94h82q-41-46-97.5-71.5T480-797q-56 0-105 20t-87 54l-48-84q49-40 110.5-62T480-891q79 0 150 30t125 85v-64h95v234H615ZM601 0 399-117l117-202 80 48-37 67q99-24 161.5-104.5T783-493q0-13-2-25t-5-25h95q3 13 5 25.5t2 24.5q0 133-80 238T591-114l58 34-48 80Z',
  road: 'M135-135v-691h94v691h-94Zm299 0v-178h94v178h-94Zm297 0v-691h95v691h-95ZM434-393v-175h94v175h-94Zm0-255v-178h94v178h-94Z',
};
// ---- end of Material Symbols data -----------------------------------------------------------

const THICKEN = 34; // outline added to Material glyphs, so they read like the HUD's bold arrows
const LINE = 130; // stroke of the drawn shapes, matching a thickened Material arrow
const ms = (name, extra = '') => `<path d="${MS[name]}" fill="#fff" stroke="#fff" stroke-width="${THICKEN}" stroke-linejoin="round"${extra}/>`;
const mirror = (svg) => `<g transform="translate(960 0) scale(-1 1)">${svg}</g>`;
const place = (svg, x, y, s) => `<g transform="translate(${x} ${y}) scale(${s})">${svg}</g>`;

/** Filled arrowhead with its tip at (x, y) pointing at angle a (degrees, screen: 0 right, 90 down). */
function head(x, y, a, len = 250, half = 185) {
  const r = (a * Math.PI) / 180, c = Math.cos(r), s = Math.sin(r);
  const bx = x - c * len, by = y - s * len;
  return `<path d="M${x} ${y}L${bx - s * half} ${by + c * half}L${bx + s * half} ${by - c * half}Z" fill="#fff"/>`;
}
const line = (d, w = LINE) => `<path d="${d}" fill="none" stroke="#fff" stroke-width="${w}" stroke-linejoin="round"/>`;

// Sharp turn: up the right, then back down to the left; the arrow points down-left.
function sharpLeft() {
  return line('M640 -85V-800L330 -490') + head(153, -313, 135);
}

// Roundabout: grey ring, blue route entering from the bottom and running along the ring.
const RC = { x: 480, y: -470 }, RR = 215, RW = 110;
const pt = (deg) => [RC.x + RR * Math.cos((deg * Math.PI) / 180), RC.y - RR * Math.sin((deg * Math.PI) / 180)];
/** Arc from the bottom (270°) to `to` degrees; ccw = anticlockwise on screen (right-hand traffic). */
function arcFromBottom(to, ccw) {
  const sweep = ccw ? to - 270 : 270 - to; // degrees travelled
  const [x, y] = pt(to);
  const large = sweep > 180 ? 1 : 0;
  // SVG sweep-flag 0 runs anticlockwise on screen.
  return `M${RC.x} -40V${RC.y + RR}A${RR} ${RR} 0 ${large} ${ccw ? 0 : 1} ${x} ${y}`;
}
const ring = `<circle cx="${RC.x}" cy="${RC.y}" r="${RR}" fill="none" stroke="#fff" stroke-width="${RW}"/>`;
function roundabout(kind, ccw) {
  // kind: enter | left | right | straight | uturn  (exit side in screen terms)
  let route, arrow;
  const L = RC.x - RR, R = RC.x + RR, T = RC.y - RR;
  switch (kind) {
    case 'enter': {
      const to = ccw ? 360 + 15 : 180 - 15;
      const [x, y] = pt(to);
      route = arcFromBottom(to, ccw);
      arrow = head(x + (ccw ? 40 : -40), y - 200, ccw ? -80 : -100, 230, 170);
      break;
    }
    case 'left': route = arcFromBottom(ccw ? 540 : 180, ccw) + `H${L - 120}`; arrow = head(40, RC.y, 180); break;
    case 'right': route = arcFromBottom(ccw ? 360 : 0, ccw) + `H${R + 120}`; arrow = head(920, RC.y, 0); break;
    case 'straight': route = arcFromBottom(ccw ? 450 : 90, ccw) + `V${T - 80}`; arrow = head(RC.x, -930, -90); break;
    case 'uturn': {
      const x = ccw ? L : R;
      route = arcFromBottom(ccw ? 540 : 0, ccw) + `V-260`;
      arrow = head(x, -60, 90, 230, 170);
      break;
    }
  }
  return { gray: ring, blue: line(route, RW) + arrow };
}

// Numbered roundabout exit: Material "cycle" (clockwise) around the exit number.
function numbered(n, ccw) {
  const cyc = `<path d="${MS.cycle}" fill="#fff"/>`;
  const size = n >= 10 ? 330 : 400;
  const text = `<text x="480" y="${-480 + size * 0.36}" font-family="Noto Sans" font-weight="700" font-size="${size}" text-anchor="middle" fill="#fff"${n >= 10 ? ' letter-spacing="-20"' : ''}>${n}</text>`;
  return (ccw ? mirror(cyc) : cyc) + text;
}

// Merge: Material "merge" with the other road's leg grey.
function merge(blueLeft) {
  const g = (id) => `<g clip-path="url(#${id})">${ms('merge')}</g>`;
  const otherLeg = `<clipPath id="leg"><rect x="480" y="-475" width="500" height="500"/></clipPath>`;
  const rest = `<clipPath id="rest"><path d="M-20 -980H980V-475H480V20H-20Z"/></clipPath>`;
  const blue = g('rest'), gray = g('leg');
  return blueLeft
    ? { defs: otherLeg + rest, blue, gray }
    : { defs: otherLeg + rest, blue: mirror(blue), gray: mirror(gray) };
}

// Straight on from the start of the route: the arrow's tail drawn as three bars.
function straightStart() {
  const clip = `<clipPath id="top"><rect x="0" y="-980" width="960" height="600"/></clipPath>`;
  const bars = [-345, -245, -145].map((y) => `<rect x="${433 - THICKEN / 2}" y="${y}" width="${94 + THICKEN}" height="50" fill="#fff"/>`).join('');
  return { defs: clip, blue: `<g clip-path="url(#top)">${ms('straight')}</g>` + bars };
}

function tunnel() {
  const portal = '<path fill-rule="evenodd" fill="#fff" d="M110 -70V-520A370 370 0 0 1 850 -520V-70ZM250 -70V-500A230 230 0 0 1 710 -500V-70Z"/>';
  const lane = '<path fill="#fff" d="M462 -70h36v-110h-36ZM462 -240h36v-110h-36Z"/>';
  return portal + lane;
}

const ICONS = {
  0x0: '',
  0x1: ms('turn_left'),
  0x2: ms('turn_right'),
  0x3: ms('turn_slight_left'),
  0x4: ms('turn_slight_right'),
  0x7: sharpLeft(),
  0x8: mirror(sharpLeft()),
  0x9: ms('u_turn_left'),
  0xa: ms('u_turn_right'),
  0xb: ms('straight'),
  0xc: straightStart(),
  0xd: roundabout('enter', true),
  0xe: roundabout('enter', false),
  0xf: roundabout('left', true),
  0x10: roundabout('left', false),
  0x11: roundabout('right', false),
  0x12: roundabout('right', true),
  0x13: roundabout('straight', false),
  0x14: roundabout('straight', true),
  0x15: roundabout('uturn', false),
  0x16: roundabout('uturn', true),
  0x17: merge(true),
  0x18: merge(false),
  0x2d: place(ms('location_on'), 0, -330, 0.68) + place(ms('road'), 470, -40, 0.5),
  0x2e: place(ms('local_parking'), -60, -40, 0.8) + place(ms('local_cafe'), 540, -20, 0.42),
  0x2f: ms('toll'),
  0x30: ms('sports_score'),
  0x31: tunnel(),
};
// Roundabout exits 1..10: anticlockwise (right-hand traffic) at 0x19.., clockwise at 0x23...
for (let n = 1; n <= 10; n++) {
  ICONS[0x18 + n] = numbered(n, true);
  ICONS[0x22 + n] = numbered(n, false);
}

function svg(icon) {
  const { blue = '', gray = '', defs = '' } = typeof icon === 'string' ? { blue: icon } : icon;
  const v = VIEW;
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${W}" height="${H}" viewBox="${v.x} ${v.y} ${v.w} ${v.h}">
<defs>${defs}
<linearGradient id="hud" gradientUnits="userSpaceOnUse" x1="${v.x}" y1="${v.y}" x2="${v.x + v.w}" y2="${v.y + v.h}">
<stop offset="0" stop-color="#b3ddff"/><stop offset="1" stop-color="#2ea3ff"/></linearGradient>
<mask id="blue">${blue}</mask><mask id="gray">${gray}</mask></defs>
<rect x="${v.x}" y="${v.y}" width="${v.w}" height="${v.h}" fill="#808080" mask="url(#gray)"/>
<rect x="${v.x}" y="${v.y}" width="${v.w}" height="${v.h}" fill="url(#hud)" mask="url(#blue)"/>
</svg>`;
}

module.exports = { ICONS, svg };

if (require.main === module) {
  for (const [code, icon] of Object.entries(ICONS)) {
    const png = new Resvg(svg(icon), {
      font: { fontFiles: [FONT], loadSystemFonts: false, defaultFontFamily: 'Noto Sans' },
    }).render().asPng();
    const name = `0x${Number(code).toString(16)}.png`;
    for (const dir of OUT_DIRS) fs.writeFileSync(path.join(dir, name), png);
  }
  console.log(`wrote ${Object.keys(ICONS).length} icons to ${OUT_DIRS.length} folders`);
}
