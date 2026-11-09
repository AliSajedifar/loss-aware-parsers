import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';
export const workerRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
export const sha = data => crypto.createHash('sha256').update(data).digest('hex');
export function artifactBinding() {
  const names = [];
  function walk(dir) {
    for (const entry of fs.readdirSync(path.join(workerRoot, dir), { withFileTypes: true })) {
      const name = (dir ? dir + '/' : '') + entry.name;
      if (entry.isSymbolicLink()) throw new Error('WORKER_ARTIFACT_LINK');
      if (entry.isDirectory()) walk(name); else if (entry.isFile()) names.push(name);
    }
  }
  walk('src'); walk('node_modules'); names.push('package.json', 'package-lock.json');
  return sha(names.sort().map(n => n + '\0' + sha(fs.readFileSync(path.join(workerRoot, n))) + '\n').join('') + 'node\0' + sha(fs.readFileSync(process.execPath)) + '\n');
}
