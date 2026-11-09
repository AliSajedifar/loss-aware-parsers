import { identity, makeBox } from './lib.js';
export function apply(callback, value) {
  return callback(value);
}
identity(2);
