import * as ns from './lib.mjs';
import { api } from './bridge.mjs';
import table from './lib.mjs';
ns.run(1);
ns['run'](2);
api.run(3);
table.run(4);
ns.marker;
table.marker;
function shadow(ns, key) { ns.run(5); return ns[key]; }
export const pending = import('./lib.mjs');
export function deferred(name) { return import(name); }
