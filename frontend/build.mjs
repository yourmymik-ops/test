import { copyFile, mkdir, cp } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

const root = dirname(fileURLToPath(import.meta.url));
const assets = ['index.html', 'app.js', 'knowledge.js', 'applications.js', 'app.css', 'demo.html', 'demo.js', 'demo.css'];
const output = join(root, 'dist');
await mkdir(output, { recursive: true });
await Promise.all(assets.map(name => copyFile(join(root, name), join(output, name))));
await cp(join(root, 'training'), join(output, 'training'), { recursive: true });
process.stdout.write('VyuhaTrace frontend built into dist/.\n');
