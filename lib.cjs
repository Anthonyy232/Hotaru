const { chromium } = require('playwright');
const fs = require('fs');
const path = require('path');

const font = (family, file, weight) => `@font-face { font-family: ${family}; font-weight: ${weight};
  src: url(data:font/woff2;base64,${fs.readFileSync(path.join(__dirname, 'fonts', file)).toString('base64')}) format('woff2'); }`;

const fonts = [
  font('Figtree', 'figtree-latin.woff2', '300 900'),
  font('Inter', 'Inter.woff2', '100 900'),
].join('\n');

function logo(checkout, name) {
  const file = path.join(checkout, 'assets', name);
  if (!fs.existsSync(file)) throw new Error(`${file} not found: pass the path of a Hotaru checkout`);
  return fs.readFileSync(file, 'utf8')
    .replace(/<title.*?<\/title>/, '')
    .replace(/ width="\d+" height="\d+" role="img" aria-labelledby="title"/, '');
}

async function launch() {
  const browser = await chromium.launch({ args: ['--num-raster-threads=1'] });
  const shoot = async (html, { width, height, scale = 1, check, out, stage }) => {
    const page = await browser.newPage({ viewport: { width, height: height ?? 2000 }, deviceScaleFactor: scale });
    await page.setContent(`<!doctype html><meta charset="utf-8"><style>${fonts}</style>${html}`);
    await page.evaluate(() => Promise.all([...document.fonts].map(face => face.load())));
    if (!height) await page.setViewportSize({ width, height: Math.ceil(await page.evaluate(() => document.querySelector('.card').getBoundingClientRect().height)) });
    if (check) await check(page, out);
    await page.screenshot({ path: out, omitBackground: true });
    if (stage) {
      const clip = await page.locator('.stage').boundingBox();
      const png = await page.screenshot({ clip, omitBackground: true });
      const data = await page.evaluate(async src => {
        const img = new Image();
        img.src = src;
        await img.decode();
        const canvas = Object.assign(document.createElement('canvas'), { width: img.width, height: img.height });
        canvas.getContext('2d').drawImage(img, 0, 0);
        return canvas.toDataURL('image/webp', 0.9).split(',')[1];
      }, 'data:image/png;base64,' + png.toString('base64'));
      fs.writeFileSync(stage, Buffer.from(data, 'base64'));
    }
    await page.close();
  };
  return { shoot, close: () => browser.close() };
}

module.exports = { logo, launch };
