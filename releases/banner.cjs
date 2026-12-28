const fs = require('fs');
const { logo, launch } = require('../lib.cjs');

const dir = __dirname;
const file = `${dir}/banners.json`;
const banners = JSON.parse(fs.readFileSync(file, 'utf8'));
const [checkout, version, highlight] = process.argv.slice(2);
if (!checkout) throw new Error('usage: node releases/banner.cjs <checkout> [<version> "<highlight>"]');
if (version !== undefined && (!/^[\w.-]+$/.test(version) || !highlight?.trim())) {
  throw new Error('Pass a release version and a nonempty headline');
}
if (version) banners[version] = highlight;
const mark = logo(checkout, 'symbol.svg');

const html = (v, text) => `<style>
  * { box-sizing: border-box; }
  body { margin: 0; width: 1280px; height: 640px; overflow: hidden; display: grid; grid-template-columns: 1fr 470px; background: #17110E; color: #FFF6E8; font-family: Figtree, system-ui, sans-serif; }
  .copy { padding: 64px 40px 60px 80px; display: flex; flex-direction: column; }
  .brand { display: flex; align-items: center; gap: 10px; font-size: 26px; font-weight: 600; letter-spacing: -0.01em; }
  .brand svg { width: 36px; height: 36px; }
  .num { margin-top: auto; font: 500 18px ui-monospace, 'Cascadia Mono', monospace; color: #C2B4A3; }
  h1 { margin: 14px 0 0; font-size: 78px; font-weight: 600; line-height: 1.06; letter-spacing: -0.035em; text-wrap: balance; }
  h1 i { font-style: normal; color: #FFBE7A; }
  .stage { margin: 40px 40px 40px 0; border-radius: 24px; display: grid; place-items: center;
    background: radial-gradient(70% 60% at 18% 0%, #7A4418 0%, transparent 70%), radial-gradient(45% 40% at 60% 76%, rgb(255 190 122 / 0.3) 0%, transparent 70%), #2A1C14; }
  .stage svg { width: 250px; height: 250px; }
</style>
<div class="copy">
  <div class="brand">${mark}hotaru</div>
  <div class="num">Release ${v}</div>
  <h1>${text}</h1>
</div>
<div class="stage">${mark}</div>`;

const accent = text => text.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replace(/(\S+)$/, '<i>$1</i>');

(async () => {
  const { shoot, close } = await launch();
  for (const [v, text] of version ? [[version, highlight]] : Object.entries(banners)) {
    await shoot(html(v, accent(text)), { width: 1280, height: 640, scale: 2, out: `${dir}/v${v}.png` });
  }
  await close();
  if (version) fs.writeFileSync(file, JSON.stringify(banners, null, 2) + '\n');
})();
