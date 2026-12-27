import {imageToIrcArt, collectGlyphAlphabet, serializeImg2IrcOptions, deserializeImg2IrcOptions} from 'site/img2irc';
import {selectGlyphsForImage} from 'site/aristotleGlyphs';
import {blockKindRanges} from 'site/blockKind';

const image = new Image();
image.src = '/source';
const encoder = new TextEncoder();
declare const SITE_DEFAULT_GLYPHS: string;
function glyphs(p) {
  if (p.pixelMode === 'braille') return;
  const chars = new Set<string>();
  if (p.glyphBraille) {
    for (let cp = 0x2800; cp <= 0x28ff; cp++) chars.add(String.fromCodePoint(cp));
  } else if (p.glyphBlocks?.length) {
    chars.add(' ');
    for (const block of p.glyphBlocks) for (const [lo, hi] of blockKindRanges(block)) {
      for (let cp = lo; cp <= hi; cp++) chars.add(String.fromCodePoint(cp));
    }
  } else if (p.glyphAlphabet && !Object.keys(p).some(key => key.startsWith('glyph') && key !== 'glyphAlphabet')) {
    return p.glyphAlphabet;
  }
  return collectGlyphAlphabet({
    glyphGroupsChars: [...chars].join('') || SITE_DEFAULT_GLYPHS,
    glyphInclude: p.glyphInclude?.replace(/[\x00-\x1f\x7f]/g, ''),
    glyphExclude: p.glyphExclude,
    glyphIncludeRanges: p.glyphIncludeRanges?.map(x => x.trim()).filter(Boolean),
    glyphExcludeRanges: p.glyphExcludeRanges?.map(x => x.trim()).filter(Boolean),
  });
}

let revision = 0;
window.render = async (settings, budget, fit) => {
  const generation = ++revision;
  window.result = null;
  try {
    await image.decode();
    const opts = deserializeImg2IrcOptions(settings);
    opts.renderMode = opts.midgardMode === 'truecolor' ? 'ansi24' : opts.midgardMode === '16' ? 'irc' : 'ansi';
    opts.glyphAlphabet = glyphs(opts);
    opts.dither = opts.ditherMode !== 'none';
    if (opts.pixelMode === 'smart') {
      const canvas = document.createElement('canvas');
      canvas.width = canvas.height = 64;
      const ctx = canvas.getContext('2d')!;
      ctx.drawImage(image, 0, 0, 64, 64);
      opts.smartGlyphSpec = selectGlyphsForImage(ctx.getImageData(0, 0, 64, 64).data, 64, 64,
        {cols: opts.width, budgetBytes: budget, colorMode: opts.midgardMode});
    }
    while (generation === revision) {
      const art = await imageToIrcArt(image, opts);
      const longest = Math.max(...art.split('\n').map(row => encoder.encode(row).length));
      if (generation !== revision) return;
      if (!fit || longest <= budget || opts.width <= 10) {
        window.result = {art, longest, params: serializeImg2IrcOptions(opts)};
        break;
      }
      opts.width = Math.max(10, Math.min(opts.width - 1, Math.floor(opts.width * budget / longest)));
    }
  } catch (e) {
    if (generation === revision) window.result = {error: e.message || String(e)};
  }
};
