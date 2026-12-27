// bun tools/package-art.ts /path/to/site/frontend/src
// Keep the same engine, color tables, glyph selection and WASM acceleration as the web dialog.
import {resolve} from 'node:path';
const src = resolve(process.argv[2]);
const assets = resolve(import.meta.dir, '../app/src/main/assets/art');
const wasm = 'wasm_img2irc_bg.wasm';
const {groups} = await Bun.file(resolve(src, '../public/glyphs.json')).json();
const defaults = groups.find(group => group.name === 'default');
const bundle = await Bun.build({
  entrypoints: [resolve(import.meta.dir, 'render-art.ts')], target: 'browser', format: 'iife', minify: true,
  define: {SITE_DEFAULT_GLYPHS: JSON.stringify(String.fromCodePoint(...defaults.codepoints))},
  plugins: [{name: 'site', setup(builder) {
    builder.onResolve({filter: /^site\//}, ({path}) => ({path: resolve(src, 'lib', path.slice(5) + '.ts')}));
    // The generated wasm-bindgen wrapper normally looks up the binary relative to its ES module.
    builder.onLoad({filter: /wasm_img2irc\.js$/}, async ({path}) => ({
      contents: (await Bun.file(path).text()).replace('import.meta.url', 'location.href'), loader: 'js'
    }));
  }}],
});
if (!bundle.success) throw new AggregateError(bundle.logs);
await Bun.write(`${assets}/converter.js`, bundle.outputs[0]);
await Bun.write(`${assets}/${wasm}`, Bun.file(resolve(src, '../wasm-img2irc/pkg', wasm)));
