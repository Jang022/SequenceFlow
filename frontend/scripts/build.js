import { build } from 'esbuild-wasm';
import { createHash } from 'node:crypto';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { resolve } from 'node:path';

const root = fileURLToPath(new URL('..', import.meta.url));
const output = resolve(root, 'dist');

async function buildFrontend() {
  await mkdir(output, { recursive: true });
  await build({
    absWorkingDir: root,
    entryPoints: ['src/main.jsx'],
    bundle: true,
    outdir: 'dist/assets',
    format: 'esm',
    minify: true,
    define: { 'process.env.NODE_ENV': '"production"' },
  });
  const [script, style, template] = await Promise.all([
    readFile(resolve(output, 'assets/main.js')),
    readFile(resolve(output, 'assets/main.css')),
    readFile(resolve(root, 'index.html'), 'utf8'),
  ]);
  const revision = createHash('sha256').update(script).update(style).digest('hex').slice(0, 12);
  const page = template
    .replace('</head>', `  <meta name="sequenceflow-revision" content="${revision}" />\n  </head>`)
    .replace('/assets/main.js', `/assets/main.js?v=${revision}`)
    .replace('/assets/main.css', `/assets/main.css?v=${revision}`);
  await writeFile(resolve(output, 'index.html'), page);
}

await buildFrontend();
console.log('SequenceFlow 화면 빌드 완료');
