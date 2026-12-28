import { chromium } from 'playwright';
import fs from 'fs';
const dir = process.argv[2];
const b = await chromium.launch();
async function shot(svg, w, h, out, alpha) {
  const p = await b.newPage({ viewport: { width: w, height: h } });
  await p.setContent(`<html><body style="margin:0">${fs.readFileSync(`${dir}/${svg}`,'utf8')}</body></html>`);
  await p.screenshot({ path: `${dir}/${out}`, omitBackground: alpha, clip:{x:0,y:0,width:w,height:h} });
  await p.close();
}
await shot('icon-512.svg', 512, 512, 'icon-512.png', true);
await shot('feature-1024x500.svg', 1024, 500, 'feature-1024x500.png', false);
await b.close();
